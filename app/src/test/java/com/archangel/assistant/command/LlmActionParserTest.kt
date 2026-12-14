package com.archangel.assistant.command

import com.archangel.assistant.apps.FakeAppsRepository
import com.archangel.assistant.apps.LaunchableApp
import com.archangel.assistant.contacts.ContactTarget
import com.archangel.assistant.contacts.FakeContactsRepository
import com.archangel.assistant.contacts.contact
import com.archangel.assistant.llm.LlmClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the whole fallback table as plain JVM code.
 *
 * Possible only because the timeout lives inside the engine and surfaces here as a
 * plain `null` — so "the model timed out" is expressible without a clock, a scheduler,
 * or a real inference run — and because [LlmActionParser] itself touches no Android
 * APIs.
 */
class LlmActionParserTest {

    private val youtube = LaunchableApp("YouTube", "com.google.android.youtube")
    private val line = LaunchableApp("LINE", "com.linecorp.line")

    // Mirrors the shape of the real alias table: Thai nicknames that no amount of
    // fuzzy matching would get from the English display label on its own.
    private val rules = RuleBasedActionParser(
        FakeAppsRepository(
            apps = listOf(youtube, line),
            aliases = mapOf(
                "com.linecorp.line" to listOf("ไลน์", "line"),
                "com.google.android.youtube" to listOf("ยูทูป", "ยูทูบ", "youtube"),
            ),
        )
    )

    private val mom = contact("แม่", number = "0811111111")
    private val contacts = FakeContactsRepository(listOf(mom))

    /** Answers with [output] without ever touching a model, and counts invocations so
     *  tests can assert the model was skipped entirely. */
    private class FakeClient(private val output: String?) : LlmClient {
        var calls = 0
            private set

        override fun generate(userText: String, onResult: (String?) -> Unit) {
            calls++
            onResult(output)
        }
    }

    private fun parseWith(
        output: String?,
        command: String,
        available: Boolean = true,
        client: FakeClient = FakeClient(output),
    ): Pair<Action, FakeClient> {
        val parser = LlmActionParser(
            fallback = rules,
            llmClient = client,
            isLlmAvailable = { available },
            contacts = contacts,
        )
        var result: Action? = null
        parser.parse(command) { result = it }
        return requireNotNull(result) { "parser did not produce an action" } to client
    }

    @Test fun `app query is resolved through the rule-based matcher`() {
        val (action, _) = parseWith("APP: ยูทูป", "อยากดูคลิป")
        assertEquals(Action.OpenApp(youtube), action)
    }

    @Test fun `app query resolves through the Thai alias table`() {
        val (action, _) = parseWith("APP: ไลน์", "แชทหน่อย")
        assertEquals(Action.OpenApp(line), action)
    }

    @Test fun `an app the phone does not have is unrecognized`() {
        val (action, _) = parseWith("APP: แอพที่ไม่มีอยู่จริง", "เปิดอะไรสักอย่าง")
        assertTrue(action is Action.Unrecognized)
    }

    @Test fun `an answer becomes a spoken action`() {
        val (action, _) = parseWith("SAY: สวัสดีค่ะ", "ทักทายหน่อย")
        assertEquals(Action.Speak("สวัสดีค่ะ"), action)
    }

    @Test fun `none still gets a rule-based second chance`() {
        val (action, _) = parseWith("NONE", "เปิดไลน์")
        assertEquals(Action.OpenApp(line), action)
    }

    @Test fun `a timeout falls back to the rules`() {
        // null is exactly what LlmEngine reports for a timeout, a throw, or a model
        // that never initialized.
        val (action, _) = parseWith(null, "เปิด YouTube")
        assertEquals(Action.OpenApp(youtube), action)
    }

    @Test fun `an unavailable engine is never called`() {
        val client = FakeClient("APP: ยูทูป")
        val parser = LlmActionParser(rules, client, isLlmAvailable = { false }, contacts = contacts)
        parser.parse("เปิดไลน์") { }
        assertEquals(0, client.calls)
    }

    @Test fun `unmarked prose is spoken when the rules find nothing`() {
        val (action, _) = parseWith(
            "เมืองหลวงของญี่ปุ่นคือกรุงโตเกียวค่ะ",
            "เมืองหลวงญี่ปุ่นคืออะไร",
        )
        assertEquals(Action.Speak("เมืองหลวงของญี่ปุ่นคือกรุงโตเกียวค่ะ"), action)
    }

    @Test fun `a rule match wins over unmarked prose`() {
        val (action, _) = parseWith("กำลังเปิดให้ค่ะ รอสักครู่นะคะ", "เปิดไลน์")
        assertEquals(Action.OpenApp(line), action)
    }

    @Test fun `a call query resolves the contact and prepares the dialer`() {
        val (action, _) = parseWith("CALL: แม่", "โทรหาแม่ที")
        assertEquals(Action.Dial(ContactTarget("แม่", "0811111111")), action)
    }

    @Test fun `a call query for an unknown name fails rather than dialing nothing`() {
        val (action, _) = parseWith("CALL: สมชาย", "โทรหาสมชาย")
        assertEquals(Action.Failed(FailureReason.ContactNotFound, "สมชาย"), action)
    }

    @Test fun `a number the user actually spoke reaches the dialer`() {
        val (action, _) = parseWith("CALL: 0812345678", "โทร 081 234 5678")
        assertEquals(Action.Dial(ContactTarget("0812345678", "0812345678")), action)
    }

    /**
     * The digits guard, exercised through the path that makes it matter. A small model
     * completing "โทรหาหมอ" with a plausible-looking clinic number is exactly the
     * failure this phase must not have, and nothing downstream of here could tell that
     * number apart from one the user read aloud.
     */
    @Test fun `a number the model invented never reaches the dialer`() {
        val (action, _) = parseWith("CALL: 0899999999", "โทรหาหมอหน่อย")
        assertEquals(Action.Failed(FailureReason.ContactNotFound, "0899999999"), action)
    }

    @Test fun `a message query becomes an sms to the matched contact`() {
        val (action, _) = parseWith("MSG: แม่ | เดี๋ยวถึง", "บอกแม่ว่าเดี๋ยวถึง")
        assertEquals(Action.ComposeSms(ContactTarget("แม่", "0811111111"), "เดี๋ยวถึง"), action)
    }

    /** The channel comes from what the *user* said, not from what the model returned:
     *  naming LINE has to win even though the recipient resolves perfectly well. */
    @Test fun `naming line in the command routes the message to line`() {
        val (action, _) = parseWith("MSG: แม่ | เดี๋ยวถึง", "ส่งไลน์หาแม่ว่าเดี๋ยวถึง")
        assertEquals(Action.ShareToLine("แม่", "เดี๋ยวถึง"), action)
    }

    @Test fun `a message to an unknown name degrades to line rather than failing`() {
        val (action, _) = parseWith("MSG: สมชาย | ถึงแล้ว", "บอกสมชายว่าถึงแล้ว")
        assertEquals(Action.ShareToLine("สมชาย", "ถึงแล้ว"), action)
    }

    @Test fun `a navigate query becomes a place`() {
        val (action, _) = parseWith("NAV: สยามพารากอน", "พาไปสยามพารากอนหน่อย")
        assertEquals(Action.Navigate("สยามพารากอน"), action)
    }

    @Test fun `a web query becomes a search`() {
        val (action, _) = parseWith("WEB: ราคาทองวันนี้", "ทองวันนี้ราคาเท่าไหร่")
        assertEquals(Action.WebSearch("ราคาทองวันนี้"), action)
    }

    /**
     * The deep verbs must not cost Phase 2 its safety net: a malformed CALL: is still
     * only a malformed line, so it lands in the rules like anything else rather than
     * preparing an action out of nothing.
     */
    @Test fun `a deep verb with an empty payload falls back to the rules`() {
        val (action, _) = parseWith("CALL:", "เปิดไลน์")
        assertEquals(Action.OpenApp(line), action)
    }

    @Test fun `a play query becomes a media action`() {
        val (action, _) = parseWith("PLAY: แสงสุดท้าย", "เปิดเพลงแสงสุดท้าย")
        assertEquals(Action.PlayMedia("แสงสุดท้าย"), action)
    }

    @Test fun `a play query with no song asks for music generally`() {
        val (action, _) = parseWith("PLAY:", "อยากฟังเพลง")
        assertEquals(Action.PlayMedia(null), action)
    }
}
