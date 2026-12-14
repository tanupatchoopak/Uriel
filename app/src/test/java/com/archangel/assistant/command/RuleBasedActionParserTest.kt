package com.archangel.assistant.command

import com.archangel.assistant.apps.FakeAppsRepository
import com.archangel.assistant.apps.LaunchableApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleBasedActionParserTest {

    private val youtube = LaunchableApp("YouTube", "com.google.android.youtube")
    private val line = LaunchableApp("LINE", "com.linecorp.line")

    private val parser = RuleBasedActionParser(
        FakeAppsRepository(
            apps = listOf(youtube, line),
            aliases = mapOf("com.linecorp.line" to listOf("ไลน์", "line")),
        )
    )

    /** [ActionParser.parse] is callback-shaped; [RuleBasedActionParser] must call
     *  onResult synchronously, so this just unwraps it for asserts. */
    private fun parse(rawCommand: String): Action {
        var result: Action? = null
        parser.parse(rawCommand) { result = it }
        return result ?: error("RuleBasedActionParser must call onResult synchronously")
    }

    @Test fun `strips lead phrase and exact-matches an app label`() {
        assertEquals(Action.OpenApp(youtube), parse("เปิด YouTube"))
    }

    @Test fun `matches a Thai alias`() {
        assertEquals(Action.OpenApp(line), parse("เปิดไลน์"))
    }

    @Test fun `fuzzy-matches a near-miss spelling`() {
        assertEquals(Action.OpenApp(youtube), parse("เปิด youtub"))
    }

    @Test fun `unmatched command is Unrecognized`() {
        assertTrue(parse("เปิดแอพที่ไม่มีอยู่จริง") is Action.Unrecognized)
    }

    @Test fun `blank command is Unrecognized`() {
        assertTrue(parse("   ") is Action.Unrecognized)
    }
}
