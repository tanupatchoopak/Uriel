package com.archangel.assistant.command

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The model's output is the least controllable input in the app, so these cases are
 * mostly drawn from what small instruction-tuned models actually do wrong: markdown
 * they were told not to use, bullets, quotes, wrapped lines, and full-width colons
 * that arrive with Thai text.
 */
class LlmResponseParserTest {

    private fun appQuery(raw: String?) = LlmResponseParser.parse(raw) as LlmIntent.OpenAppQuery
    private fun answer(raw: String?) = LlmResponseParser.parse(raw) as LlmIntent.Answer
    private fun call(raw: String?) = LlmResponseParser.parse(raw) as LlmIntent.CallQuery
    private fun message(raw: String?) = LlmResponseParser.parse(raw) as LlmIntent.MessageQuery
    private fun navigate(raw: String?) = LlmResponseParser.parse(raw) as LlmIntent.NavigateQuery
    private fun play(raw: String?) = LlmResponseParser.parse(raw) as LlmIntent.PlayQuery
    private fun search(raw: String?) = LlmResponseParser.parse(raw) as LlmIntent.SearchQuery

    @Test fun `parses a well-formed app line`() {
        assertEquals("ยูทูป", appQuery("APP: ยูทูป").query)
    }

    @Test fun `app marker is case-insensitive`() {
        assertEquals("spotify", appQuery("app: spotify").query)
    }

    @Test fun `accepts a full-width colon`() {
        assertEquals("กล้อง", appQuery("APP：กล้อง").query)
    }

    @Test fun `accepts a dash separator`() {
        assertEquals("camera", appQuery("APP - camera").query)
    }

    @Test fun `strips a markdown code fence`() {
        assertEquals("LINE", appQuery("```\nAPP: LINE\n```").query)
    }

    @Test fun `strips bold markers`() {
        assertEquals("LINE", appQuery("**APP:** LINE").query)
    }

    @Test fun `strips a leading bullet`() {
        assertEquals("LINE", appQuery("- APP: LINE").query)
    }

    @Test fun `strips surrounding quotes`() {
        assertEquals("LINE", appQuery("""APP: "LINE"""").query)
    }

    @Test fun `strips trailing punctuation from an app name`() {
        assertEquals("ยูทูป", appQuery("APP: ยูทูป.").query)
    }

    @Test fun `ignores chatter after the app line`() {
        assertEquals("ยูทูป", appQuery("APP: ยูทูป\nกำลังเปิดให้ค่ะ").query)
    }

    @Test fun `parses a single-line answer`() {
        assertEquals("สวัสดีค่ะ", answer("SAY: สวัสดีค่ะ").text)
    }

    @Test fun `joins a wrapped answer`() {
        val text = answer("SAY: เมืองหลวงของญี่ปุ่น\nคือกรุงโตเกียวค่ะ").text
        assertEquals("เมืองหลวงของญี่ปุ่น คือกรุงโตเกียวค่ะ", text)
    }

    @Test fun `truncates an over-long answer`() {
        val long = "SAY: " + "ก".repeat(LlmResponseParser.MAX_ANSWER_CHARS * 2)
        assertEquals(LlmResponseParser.MAX_ANSWER_CHARS, answer(long).text.length)
    }

    @Test fun `an empty answer body is unparseable`() {
        assertTrue(LlmResponseParser.parse("SAY:") is LlmIntent.Unparseable)
    }

    @Test fun `an empty app name is unparseable`() {
        assertTrue(LlmResponseParser.parse("APP:   ") is LlmIntent.Unparseable)
    }

    @Test fun `recognizes none`() {
        assertEquals(LlmIntent.None, LlmResponseParser.parse("NONE"))
        assertEquals(LlmIntent.None, LlmResponseParser.parse("none."))
        assertEquals(LlmIntent.None, LlmResponseParser.parse("  NONE  "))
    }

    @Test fun `blank and null output is unparseable`() {
        assertEquals(LlmIntent.Unparseable(""), LlmResponseParser.parse(null))
        assertEquals(LlmIntent.Unparseable(""), LlmResponseParser.parse(""))
        assertEquals(LlmIntent.Unparseable(""), LlmResponseParser.parse("   \n  "))
    }

    @Test fun `unmarked prose is unparseable but recognized as prose`() {
        val intent = LlmResponseParser.parse("เมืองหลวงของญี่ปุ่นคือกรุงโตเกียวค่ะ")
        assertTrue(intent is LlmIntent.Unparseable)
        assertTrue(LlmResponseParser.looksLikeProse((intent as LlmIntent.Unparseable).raw))
    }

    @Test fun `a stray short token is not prose`() {
        val intent = LlmResponseParser.parse("ok") as LlmIntent.Unparseable
        assertFalse(LlmResponseParser.looksLikeProse(intent.raw))
    }

    @Test fun `punctuation alone is not prose`() {
        assertFalse(LlmResponseParser.looksLikeProse("..........."))
    }

    @Test fun `parses a call line`() {
        assertEquals("แม่", call("CALL: แม่").name)
    }

    @Test fun `call marker tolerates the same decoration as app`() {
        assertEquals("พ่อ", call("- **CALL：** \"พ่อ\"").name)
    }

    @Test fun `parses a message with a pipe delimiter`() {
        val msg = message("MSG: แม่ | เดี๋ยวถึงแล้ว")
        assertEquals("แม่", msg.recipient)
        assertEquals("เดี๋ยวถึงแล้ว", msg.body)
    }

    @Test fun `parses a message with a full-width pipe`() {
        val msg = message("MSG: พ่อ｜กลับดึกนะ")
        assertEquals("พ่อ", msg.recipient)
        assertEquals("กลับดึกนะ", msg.body)
    }

    /** The delimiter is split on once, so a body that happens to contain another
     *  arrives whole rather than being truncated at it. */
    @Test fun `only the first delimiter splits the message`() {
        val msg = message("MSG: แม่ | เอา A | B | C นะ")
        assertEquals("แม่", msg.recipient)
        assertEquals("เอา A | B | C นะ", msg.body)
    }

    /** Models drop the delimiter and write what a person would say. Splitting on the
     *  spoken "ว่า" recovers the same two halves. */
    @Test fun `falls back to the spoken delimiter`() {
        val msg = message("MSG: แม่ว่าเดี๋ยวถึง")
        assertEquals("แม่", msg.recipient)
        assertEquals("เดี๋ยวถึง", msg.body)
    }

    /** A recipient with no message is not a failure: a composer opened to the right
     *  person is still most of the work, and the user can type the rest. */
    @Test fun `a recipient with no body is still a message`() {
        val msg = message("MSG: แม่")
        assertEquals("แม่", msg.recipient)
        assertEquals("", msg.body)
    }

    /**
     * The property that separates MSG: from SAY: — and the reason it is written
     * separately rather than reusing the answer path. SAY: absorbs the model's trailing
     * chatter because a truncated sentence is worse than a long one; a message body
     * that did the same would put that chatter in front of another person.
     */
    @Test fun `a message never absorbs the following lines`() {
        val msg = message("MSG: แม่ | เดี๋ยวถึง\nหวังว่าจะช่วยได้นะคะ")
        assertEquals("เดี๋ยวถึง", msg.body)
    }

    @Test fun `truncates an over-long message body`() {
        val msg = message("MSG: แม่ | " + "ก".repeat(600))
        assertEquals(LlmResponseParser.MAX_ANSWER_CHARS, msg.body.length)
    }

    @Test fun `parses a navigation line`() {
        assertEquals("สยามพารากอน", navigate("NAV: สยามพารากอน").place)
    }

    @Test fun `parses a web line`() {
        assertEquals("ราคาทองวันนี้", search("WEB: ราคาทองวันนี้").query)
    }

    /** The model reaches for the more obvious English word often enough that accepting
     *  it costs nothing and saves a retry. */
    @Test fun `accepts search as a synonym for web`() {
        assertEquals("gold price", search("SEARCH: gold price").query)
    }

    @Test fun `an empty deep-verb payload is unparseable`() {
        assertTrue(LlmResponseParser.parse("CALL:") is LlmIntent.Unparseable)
        assertTrue(LlmResponseParser.parse("MSG:  ") is LlmIntent.Unparseable)
        assertTrue(LlmResponseParser.parse("NAV: ") is LlmIntent.Unparseable)
        assertTrue(LlmResponseParser.parse("WEB: ") is LlmIntent.Unparseable)
    }

    /**
     * The verbs are matched on the first line only, so a model that answers in prose
     * and *mentions* one further down cannot have an action read out of its commentary.
     */
    @Test fun `a verb below the first line is not an action`() {
        val intent = LlmResponseParser.parse("SAY: ได้ค่ะ เดี๋ยวจัดการให้\nCALL: แม่")
        assertTrue(intent is LlmIntent.Answer)
    }

    @Test fun `parses a play line`() {
        assertEquals("แสงสุดท้าย", play("PLAY: แสงสุดท้าย").query)
    }

    /** Alone among the verbs, an empty payload is valid here: "play some music" is a
     *  complete request, so it must not be treated as a malformed line. */
    @Test fun `an empty play payload is still a play`() {
        assertEquals("", play("PLAY:").query)
        assertEquals("", play("PLAY: ").query)
    }
}
