package com.archangel.assistant.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The cases here are drawn from the target device's real address book, where 756
 * contacts are written in a mix of Thai and Latin script. Speech recognition runs in
 * Thai, so every spoken name arrives in Thai — which made every Latin-spelled contact
 * unreachable until this existed.
 */
class NamePhoneticsTest {

    private fun assertSameSound(thai: String, latin: String) {
        val thaiKey = NamePhonetics.key(thai)
        val latinKey = NamePhonetics.key(latin)
        assertEquals("'$thai' and '$latin' should reduce to the same key", thaiKey, latinKey)
        assertNotEquals("key should not be null for '$thai'", null, thaiKey)
    }

    @Test fun `thai and latin spellings of the same name agree`() {
        // Verified failing on device before this existed: saying "จอห์น" could not
        // reach the contact stored as "JOHN".
        assertSameSound("จอห์น", "John")
        assertSameSound("บอย", "Boy")
        assertSameSound("พิม", "Pim")
        assertSameSound("วัญชลี", "Wanchalee")
        assertSameSound("สมชาย", "Somchai")
        assertSameSound("นก", "Nok")
    }

    @Test fun `case and spacing do not matter`() {
        assertEquals(NamePhonetics.key("JOHN"), NamePhonetics.key("john"))
        assertEquals(NamePhonetics.key("Som Chai"), NamePhonetics.key("somchai"))
    }

    /** Aspiration is written in Thai romanisation and usually dropped by whoever typed
     *  the contact in, so both spellings have to land in the same place. */
    @Test fun `aspiration spelling variants agree`() {
        assertEquals(NamePhonetics.key("Phim"), NamePhonetics.key("Pim"))
        assertEquals(NamePhonetics.key("Thanya"), NamePhonetics.key("Tanya"))
    }

    /** A doubled vowel stands in for length in Thai romanisation. */
    @Test fun `doubled vowels agree with single ones`() {
        // Both spellings must produce a key, not merely agree by both being refused.
        assertEquals("lina", NamePhonetics.key("Leena"))
        assertEquals(NamePhonetics.key("Leena"), NamePhonetics.key("Lina"))
        assertEquals(NamePhonetics.key("Noon"), NamePhonetics.key("Nun"))
    }

    @Test fun `the thanthakhat silences its consonant`() {
        // Without handling ์ this reduces to "chohn" and stops matching "John".
        assertEquals("chon", NamePhonetics.key("จอห์น"))
    }

    /**
     * Thai writes these vowels before the consonant they follow in speech, so without
     * reordering "เมนู" would key as *e-m-…* and never line up with anything Latin.
     * Asserted on the mechanism rather than through a cross-script pair: names using
     * these vowels are also the ones where romanisation varies most, so a pair would be
     * testing the reduction table as much as the reordering.
     */
    @Test fun `leading vowels are reordered`() {
        assertEquals("menu", NamePhonetics.key("เมนู"))
        assertEquals("dan", NamePhonetics.key("แดน"))
    }

    /**
     * The guard that keeps this tier from being a liability. Two-letter keys collide
     * across hundreds of contacts, and a name that short carries too little sound to
     * identify anyone.
     */
    @Test fun `keys shorter than three characters are refused`() {
        assertNull(NamePhonetics.key("ก"))
        assertNull(NamePhonetics.key("Al"))
        assertNull(NamePhonetics.key(""))
        assertNull(NamePhonetics.key("   "))
    }

    /** The point of the whole exercise is *not* matching different people. */
    @Test fun `clearly different names do not collide`() {
        val distinct = listOf("สมชาย", "สมหญิง", "วัญชลี", "จอห์น", "บอย", "Michael", "Sarah")
        val keys = distinct.mapNotNull { NamePhonetics.key(it) }
        assertEquals("two of $distinct reduced to the same key", keys.size, keys.distinct().size)
    }

    /**
     * Two Thai names one tone apart reduce to the same sound, which is exactly why
     * [ContactMatcher] only applies this tier across scripts. Recorded here so the
     * limitation stays visible at its source rather than only at the call site.
     */
    @Test fun `tone is not represented in a key`() {
        assertEquals(NamePhonetics.key("ปาน"), NamePhonetics.key("ป่าน"))
    }

    @Test fun `latin-only names still produce a usable key`() {
        assertEquals(NamePhonetics.key("Michael"), NamePhonetics.key("michael"))
        assertNotEquals(null, NamePhonetics.key("Sarah"))
    }
}
