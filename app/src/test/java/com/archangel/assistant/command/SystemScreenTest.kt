package com.archangel.assistant.command

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The negative cases here matter more than the positive ones. The settings triggers
 * compete with real app names for the same phrases, and a table that quietly swallowed
 * "ยูทูป" or "spotify" would break app launching in a way that looks like the matcher
 * failing rather than the table over-reaching.
 */
class SystemScreenTest {

    @Test fun `resolves english and thai triggers`() {
        assertEquals(SystemScreen.WIFI, SystemScreens.resolve("wifi"))
        assertEquals(SystemScreen.WIFI, SystemScreens.resolve("ไวไฟ"))
        assertEquals(SystemScreen.BLUETOOTH, SystemScreens.resolve("บลูทูธ"))
        assertEquals(SystemScreen.ALARMS, SystemScreens.resolve("นาฬิกาปลุก"))
        assertEquals(SystemScreen.BATTERY, SystemScreens.resolve("แบต"))
    }

    @Test fun `ignores case and surrounding whitespace`() {
        assertEquals(SystemScreen.WIFI, SystemScreens.resolve("  Wi-Fi  "))
        assertEquals(SystemScreen.DISPLAY, SystemScreens.resolve("Brightness"))
    }

    @Test fun `does not claim app names`() {
        assertNull(SystemScreens.resolve("ยูทูป"))
        assertNull(SystemScreens.resolve("spotify"))
        assertNull(SystemScreens.resolve("ไลน์"))
        assertNull(SystemScreens.resolve("แผนที่"))
        assertNull(SystemScreens.resolve("กล้อง"))
    }

    @Test fun `does not claim the settings app itself`() {
        // "ตั้งค่า" stays an app alias — routing it here would send the user to a
        // specific screen when they asked for the settings app.
        assertNull(SystemScreens.resolve("ตั้งค่า"))
    }

    @Test fun `matching is exact, never fuzzy`() {
        assertNull(SystemScreens.resolve("wif"))
        assertNull(SystemScreens.resolve("เปิด wifi"))
        assertNull(SystemScreens.resolve(""))
    }
}
