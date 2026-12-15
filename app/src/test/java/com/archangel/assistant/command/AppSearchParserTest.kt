package com.archangel.assistant.command

import com.archangel.assistant.apps.FakeAppsRepository
import com.archangel.assistant.apps.LaunchableApp
import com.archangel.assistant.contacts.FakeContactsRepository
import com.archangel.assistant.contacts.contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppSearchParserTest {

    private val youtube = LaunchableApp("YouTube", "com.google.android.youtube")
    private val spotify = LaunchableApp("Spotify", "com.spotify.music")
    private val line = LaunchableApp("LINE", "jp.naver.line.android")

    private val downstream = KeywordDeepActionParser(
        RuleBasedActionParser(
            FakeAppsRepository(
                apps = listOf(youtube, spotify, line),
                aliases = mapOf(
                    "com.google.android.youtube" to listOf("ยูทูป", "ยูทูบ", "youtube"),
                    "com.spotify.music" to listOf("สปอติฟาย", "spotify"),
                    "jp.naver.line.android" to listOf("ไลน์", "line"),
                ),
            )
        ),
        FakeContactsRepository(listOf(contact("แม่", number = "0811111111"))),
    )
    private val parser = AppSearchParser(downstream)

    private fun parse(command: String, with: ActionParser = parser): Action {
        var result: Action? = null
        with.parse(command) { result = it }
        return requireNotNull(result) { "parser produced no action" }
    }

    private fun search(app: SearchApp, query: String) = Action.SearchInApp(app, query)

    @Test fun `verb then query then app`() {
        assertEquals(search(SearchApp.YOUTUBE, "แมว"), parse("หาคลิปแมวในยูทูป"))
        assertEquals(search(SearchApp.YOUTUBE, "วิธีทำต้มยำ"), parse("ค้นหาวิธีทำต้มยำในยูทูบ"))
        assertEquals(search(SearchApp.MAPS, "ที่จอดรถ"), parse("หาที่จอดรถในแผนที่"))
        assertEquals(search(SearchApp.PLAY_STORE, "สแกนเอกสาร"), parse("ค้นหาแอปสแกนเอกสารใน play store"))
        assertEquals(search(SearchApp.SPOTIFY, "แสงสุดท้าย"), parse("หาเพลงแสงสุดท้ายในสปอติฟาย"))
    }

    @Test fun `open the app then search`() {
        assertEquals(search(SearchApp.YOUTUBE, "บอดี้สแลม"), parse("เปิดยูทูปหาเพลงบอดี้สแลม"))
        assertEquals(search(SearchApp.YOUTUBE, "สูตรผัดกะเพรา"), parse("เปิดยูทูปแล้วค้นหาสูตรผัดกะเพรา"))
        assertEquals(search(SearchApp.MAPS, "ร้านกาแฟ"), parse("เปิดแผนที่หาร้านกาแฟ"))
    }

    @Test fun `spacing, english and politeness do not matter`() {
        assertEquals(search(SearchApp.YOUTUBE, "แมว"), parse("หาคลิป แมว ใน ยูทูป ให้หน่อย"))
        assertEquals(search(SearchApp.YOUTUBE, "cats"), parse("search cats on YouTube"))
        assertEquals(search(SearchApp.MAPS, "coffee"), parse("find coffee in google maps"))
        assertEquals(search(SearchApp.YOUTUBE, "แมว"), parse("ช่วยหาคลิปแมวในยูทูปหน่อยครับ"))
    }

    @Test fun `shopee in its spoken spellings`() {
        assertEquals(search(SearchApp.SHOPEE, "ร่มกันแดด"), parse("หาร่มกันแดดในช้อปปี้"))
        assertEquals(search(SearchApp.SHOPEE, "คีย์บอร์ด"), parse("ค้นหาคีย์บอร์ดในช็อปปี้"))
        assertEquals(search(SearchApp.SHOPEE, "เคสมือถือ"), parse("เปิดช้อปปี้หาเคสมือถือ"))
        assertEquals(search(SearchApp.SHOPEE, "phone case"), parse("search phone case on Shopee"))
        assertEquals(parse("เปิดช้อปปี้", downstream), parse("เปิดช้อปปี้"))
    }

    @Test fun `a kind word alone is kept as the query`() {
        // "หาเพลงในสปอติฟาย": there is nothing but "เพลง" to search for, so keep it
        // rather than searching for nothing.
        assertEquals(search(SearchApp.SPOTIFY, "เพลง"), parse("หาเพลงในสปอติฟาย"))
    }

    @Test fun `opening an app without a query is left to the app matcher`() {
        assertEquals(parse("เปิดยูทูป", downstream), parse("เปิดยูทูป"))
        assertEquals(parse("ยูทูป", downstream), parse("ยูทูป"))
        assertNull(parser.match("เปิดยูทูปหา"))
        assertNull(parser.match("หาในยูทูป"))
    }

    @Test fun `a search with no app named stays a web search`() {
        assertEquals(parse("ค้นหาร้านกาแฟแถวนี้", downstream), parse("ค้นหาร้านกาแฟแถวนี้"))
        assertNull(parser.match("หาร้านกาแฟที่สยาม"))
    }

    @Test fun `an app outside the table is not searched`() {
        assertNull(parser.match("หาเพื่อนในเฟซบุ๊ก"))
        assertNull(parser.match("เปิดไลน์หาแม่"))
    }

    @Test fun `an english connector needs its own word`() {
        // "lion" ends in "on"; without the leading space it would read as "li" + "on youtube".
        assertNull(parser.match("search lion youtube"))
    }

    @Test fun `music and messages still reach their own parsers`() {
        for (command in listOf("เปิดเพลงแสงสุดท้าย", "เปิดเพลงแสงสุดท้ายในสปอติฟาย", "บอกแม่ว่าเดี๋ยวถึง", "โทรหาแม่")) {
            assertEquals("changed the result for '$command'", parse(command, downstream), parse(command))
        }
    }

    /** Every command the layers below already handle comes out of them unchanged. */
    @Test fun `passes through everything downstream already handles`() {
        val commands = listOf(
            "เปิด YouTube", "เปิดไลน์", "เปิด youtub", "เปิดแอพที่ไม่มีอยู่จริง", "   ",
            "นำทางไปสยาม", "ค้นหาวิธีทำต้มยำ", "เปิด wifi", "ส่งไลน์หาแม่ว่าถึงแล้ว",
        )
        for (command in commands) {
            assertEquals("changed the result for '$command'", parse(command, downstream), parse(command))
        }
    }
}
