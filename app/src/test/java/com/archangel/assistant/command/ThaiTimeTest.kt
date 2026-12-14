package com.archangel.assistant.command

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Thai names hours by the stretch of day they fall in, and each stretch restarts its own
 * count. The number alone is therefore never enough — which is what these cases pin down.
 */
class ThaiTimeTest {

    private fun at(text: String) = ThaiTime.parse(text)

    @Test fun `the stretch word decides the half of the day`() {
        // Same digit, twelve hours apart. This pair is the reason the parser exists.
        assertEquals(5 to 0, at("ตี 5"))
        assertEquals(17 to 0, at("5 โมงเย็น"))
    }

    @Test fun `morning hours`() {
        assertEquals(7 to 0, at("7 โมงเช้า"))
        assertEquals(6 to 0, at("6 โมง"))
        assertEquals(11 to 0, at("11 โมงเช้า"))
    }

    @Test fun `afternoon and evening`() {
        assertEquals(13 to 0, at("บ่ายโมง"))
        assertEquals(14 to 0, at("บ่าย 2"))
        assertEquals(16 to 0, at("บ่าย 4 โมง"))
        assertEquals(18 to 0, at("6 โมงเย็น"))
    }

    @Test fun `evening counts restart at one thum`() {
        assertEquals(19 to 0, at("1 ทุ่ม"))
        assertEquals(23 to 0, at("5 ทุ่ม"))
    }

    @Test fun `noon and midnight`() {
        assertEquals(12 to 0, at("เที่ยง"))
        // "เที่ยงคืน" contains "เที่ยง", so order of checks matters.
        assertEquals(0 to 0, at("เที่ยงคืน"))
    }

    @Test fun `minutes come from ครึ่ง or an explicit count`() {
        assertEquals(6 to 30, at("6 โมงครึ่ง"))
        assertEquals(7 to 15, at("7 โมง 15 นาที"))
        assertEquals(12 to 30, at("เที่ยงครึ่ง"))
    }

    @Test fun `the formal 24-hour reading needs no stretch word`() {
        assertEquals(20 to 0, at("20 นาฬิกา"))
        assertEquals(7 to 30, at("7 นาฬิกา 30 นาที"))
    }

    @Test fun `digital times are read as written`() {
        assertEquals(7 to 30, at("07:30"))
        assertEquals(23 to 45, at("23.45"))
    }

    /**
     * The property that matters most: silence rather than a guess. An alarm set for the
     * wrong half of the day is worse than one that was never set, because the user
     * believes it is set and finds out when it does not go off.
     */
    @Test fun `an unreadable time is refused`() {
        assertNull(at("ตั้งปลุกให้หน่อย"))
        assertNull(at("เปิดนาฬิกาปลุก"))
        assertNull(at("ตี 9"))
        assertNull(at("บ่าย 9"))
        assertNull(at("25 นาฬิกา"))
        assertNull(at("99:99"))
    }

    @Test fun `describe says it the way a Thai speaker would`() {
        assertEquals("เที่ยงคืน", ThaiTime.describe(0, 0))
        assertEquals("ตี 5", ThaiTime.describe(5, 0))
        assertEquals("6 โมงเช้าครึ่ง", ThaiTime.describe(6, 30))
        assertEquals("เที่ยง", ThaiTime.describe(12, 0))
        assertEquals("บ่ายโมง", ThaiTime.describe(13, 0))
        assertEquals("บ่าย 3 โมง", ThaiTime.describe(15, 0))
        assertEquals("5 โมงเย็น", ThaiTime.describe(17, 0))
        assertEquals("2 ทุ่ม 15 นาที", ThaiTime.describe(20, 15))
    }

    /** The spoken form must be one the parser reads back — every hour, several minutes. */
    @Test fun `describe round-trips through parse`() {
        for (hour in 0..23) for (minute in listOf(0, 5, 30, 45)) {
            val spoken = ThaiTime.describe(hour, minute)
            assertEquals(spoken, hour to minute, at(spoken))
        }
    }
}
