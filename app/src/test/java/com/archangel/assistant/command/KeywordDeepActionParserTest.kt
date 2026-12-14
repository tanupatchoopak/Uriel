package com.archangel.assistant.command

import com.archangel.assistant.apps.FakeAppsRepository
import com.archangel.assistant.apps.LaunchableApp
import com.archangel.assistant.contacts.ContactTarget
import com.archangel.assistant.contacts.FakeContactsRepository
import com.archangel.assistant.contacts.contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordDeepActionParserTest {

    private val youtube = LaunchableApp("YouTube", "com.google.android.youtube")
    private val line = LaunchableApp("LINE", "jp.naver.line.android")
    private val settings = LaunchableApp("Settings", "com.android.settings")

    // Includes the clock app precisely because it collides with the ALARMS trigger on
    // a real device — without it here, the alarm assertion below would pass in tests
    // and behave differently on the phone.
    private val clock = LaunchableApp("นาฬิกา", "com.sec.android.app.clockpackage")

    private val rules = RuleBasedActionParser(
        FakeAppsRepository(
            apps = listOf(youtube, line, settings, clock),
            aliases = mapOf(
                "jp.naver.line.android" to listOf("ไลน์", "line"),
                "com.google.android.youtube" to listOf("ยูทูป", "ยูทูบ", "youtube"),
                "com.android.settings" to listOf("ตั้งค่า", "settings"),
                "com.sec.android.app.clockpackage" to listOf("นาฬิกา", "clock", "ปลุก"),
            ),
        )
    )
    private val mom = contact("แม่", number = "0811111111")
    private val contacts = FakeContactsRepository(listOf(mom))
    private val parser = KeywordDeepActionParser(rules, contacts)

    private fun parserWithoutContacts() = KeywordDeepActionParser(
        rules, FakeContactsRepository(listOf(mom), permitted = false)
    )

    private fun parse(command: String, with: ActionParser = parser): Action {
        var result: Action? = null
        with.parse(command) { result = it }
        return requireNotNull(result) { "parser produced no action" }
    }

    @Test fun `navigation phrases yield a place`() {
        assertEquals(Action.Navigate("สยาม"), parse("นำทางไปสยาม"))
        assertEquals(Action.Navigate("เซ็นทรัลลาดพร้าว"), parse("พาไปเซ็นทรัลลาดพร้าว"))
    }

    @Test fun `search phrases yield a query`() {
        assertEquals(Action.WebSearch("ราคาทอง"), parse("ค้นหาราคาทอง"))
        assertEquals(Action.WebSearch("gold price"), parse("search gold price"))
    }

    @Test fun `a bare verb with nothing after it is not a deep action`() {
        // "ค้นหา" alone is not a search for anything; it should fall through rather
        // than launching an empty query.
        assertTrue(parse("ค้นหา") is Action.Unrecognized)
    }

    @Test fun `settings names resolve once app matching fails`() {
        assertEquals(Action.OpenSystemScreen(SystemScreen.WIFI), parse("เปิด wifi"))
        assertEquals(Action.OpenSystemScreen(SystemScreen.WIFI), parse("เปิดไวไฟ"))
        assertEquals(Action.OpenSystemScreen(SystemScreen.BLUETOOTH), parse("เปิดบลูทูธ"))
        assertEquals(Action.OpenSystemScreen(SystemScreen.BATTERY), parse("เปิดแบต"))
    }

    @Test fun `an installed app wins over a settings trigger`() {
        // "ตั้งค่า" is an alias of the Settings app, so it must resolve as an app and
        // never reach the settings table.
        assertEquals(Action.OpenApp(settings), parse("เปิดตั้งค่า"))

        // Same rule, and the case that actually bites: the clock app claims "ปลุก", so
        // "เปิดนาฬิกาปลุก" opens the clock rather than the alarm list. Verified on
        // device — asserted here so the precedence is deliberate rather than incidental.
        assertEquals(Action.OpenApp(clock), parse("เปิดนาฬิกาปลุก"))
    }

    @Test fun `call phrases resolve a contact to a dial action`() {
        assertEquals(Action.Dial(ContactTarget("แม่", "0811111111")), parse("โทรหาแม่"))
    }

    @Test fun `calling an unknown name fails rather than opening an empty dialer`() {
        assertEquals(
            Action.Failed(FailureReason.ContactNotFound, "คนที่ไม่มีอยู่จริง"),
            parse("โทรหาคนที่ไม่มีอยู่จริง"),
        )
    }

    @Test fun `calling without contacts permission says so`() {
        assertEquals(
            Action.Failed(FailureReason.ContactsPermissionDenied, "แม่"),
            parse("โทรหาแม่", parserWithoutContacts()),
        )
    }

    @Test fun `message to a known contact becomes an sms`() {
        assertEquals(
            Action.ComposeSms(ContactTarget("แม่", "0811111111"), "เดี๋ยวถึง"),
            parse("บอกแม่ว่าเดี๋ยวถึง"),
        )
    }

    @Test fun `naming line routes to line regardless of the contact`() {
        assertEquals(Action.ShareToLine("แม่", "เดี๋ยวถึง"), parse("ส่งไลน์หาแม่ว่าเดี๋ยวถึง"))
    }

    @Test fun `message to an unknown name still prepares something useful`() {
        // Unlike calling, there is a genuinely useful degradation here: LINE's share
        // screen lets the user pick the person, so the text is not wasted.
        assertEquals(
            Action.ShareToLine("คนแปลกหน้า", "ถึงแล้ว"),
            parse("ส่งข้อความหาคนแปลกหน้าว่าถึงแล้ว"),
        )
    }

    @Test fun `messaging works with contacts permission denied`() {
        assertEquals(
            Action.ShareToLine("แม่", "เดี๋ยวถึง"),
            parse("บอกแม่ว่าเดี๋ยวถึง", parserWithoutContacts()),
        )
    }

    @Test fun `a message with no body is not a message`() {
        // "ส่งข้อความ" with nothing after it should fall through to app matching
        // rather than preparing an empty message.
        assertTrue(parse("ส่งข้อความ") is Action.Unrecognized)
    }

    /**
     * The property that discharges "this decorator does not disturb Phase 1": every
     * command the rule parser already handles must produce an identical action through
     * the decorated chain. If this fails, the decorator is intercepting something it
     * shouldn't.
     */
    @Test fun `passes through everything the rule parser already handles`() {
        val phase1Commands = listOf(
            "เปิด YouTube", "เปิดไลน์", "เปิด youtub", "เปิดตั้งค่า",
            "เปิดแอพที่ไม่มีอยู่จริง", "   ",
        )
        for (command in phase1Commands) {
            assertEquals(
                "decorated chain changed the result for '$command'",
                parse(command, rules),
                parse(command, parser),
            )
        }
    }

    /**
     * The distinction the user asked for: "เปิด <แอป>" launches an app, "เปิดเพลง" asks
     * for music. Thai treats these as different requests and so must the parser.
     */
    @Test fun `asking for music is not asking to open an app`() {
        assertEquals(Action.PlayMedia("แสงสุดท้าย"), parse("เปิดเพลงแสงสุดท้าย"))
        assertEquals(Action.PlayMedia("บอดี้สแลม"), parse("เล่นเพลงของบอดี้สแลม"))
        assertEquals(Action.PlayMedia(null), parse("เปิดเพลง"))
        assertEquals(Action.PlayMedia(null), parse("ฟังเพลง"))
    }

    /** "เล่น" on its own is not a music word — it opens games and videos too, so a
     *  request built on it must not be turned into a song search. */
    @Test fun `play phrases stay anchored on a music word`() {
        assertTrue(parse("เล่นเกม") is Action.Unrecognized)
    }

    /**
     * A playlist and a song are different requests to Spotify, and the words around the
     * name are the only thing that separates them — which is why the kind is read from
     * the raw command rather than from the name the model returns.
     */
    @Test fun `a playlist request is distinguished from a song request`() {
        assertEquals(
            Action.PlayMedia("โปรด", Action.PlayMedia.Kind.Playlist),
            parse("เปิดเพลย์ลิสต์โปรด"),
        )
        assertEquals(
            Action.PlayMedia("แสงสุดท้าย", Action.PlayMedia.Kind.Track),
            parse("เปิดเพลงแสงสุดท้าย"),
        )
    }

    /** Naming a collection without the word "playlist" — the case that sent
     *  "เปิดเพลงที่ถูกใจ" to the music app's home screen instead of playing anything. */
    @Test fun `favourites are a collection even without the word playlist`() {
        assertEquals(
            Action.PlayMedia.Kind.Playlist,
            (parse("เปิดเพลงที่ถูกใจ") as Action.PlayMedia).kind,
        )
        assertEquals(
            Action.PlayMedia.Kind.Playlist,
            (parse("เปิดเพลงโปรด") as Action.PlayMedia).kind,
        )
    }
}
