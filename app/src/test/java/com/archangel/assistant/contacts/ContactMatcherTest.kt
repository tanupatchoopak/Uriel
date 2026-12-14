package com.archangel.assistant.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactMatcherTest {

    private fun resolve(query: String, vararg contacts: Contact, permitted: Boolean = true) =
        ContactMatcher.resolve(query, FakeContactsRepository(contacts.toList(), permitted))

    private fun foundName(query: String, vararg contacts: Contact): String =
        (resolve(query, *contacts) as ContactMatch.Found).target.displayName

    @Test fun `exact name match`() {
        assertEquals("สมชาย ใจดี", foundName("สมชาย ใจดี", contact("สมชาย ใจดี")))
    }

    @Test fun `matches a single name token`() {
        // Contacts are stored full-name; people say the first name.
        assertEquals("สมชาย ใจดี", foundName("สมชาย", contact("สมชาย ใจดี")))
    }

    @Test fun `kinship word finds an english entry`() {
        assertEquals("Mom", foundName("แม่", contact("Mom")))
        assertEquals("Dad", foundName("พ่อ", contact("Dad")))
    }

    @Test fun `strips an honorific`() {
        assertEquals("สมชาย ใจดี", foundName("พี่สมชาย", contact("สมชาย ใจดี")))
    }

    @Test fun `strips trailing speech filler`() {
        assertEquals("สมชาย", foundName("สมชายหน่อย", contact("สมชาย")))
        assertEquals("สมชาย", foundName("สมชายครับ", contact("สมชาย")))
    }

    /**
     * The most important test in the file. "แม่" and "แม้" differ by one edit and are
     * different people; the app matcher's proportional threshold would accept this.
     */
    @Test fun `a three letter name does not fuzzy match a near neighbour`() {
        assertEquals(ContactMatch.NotFound, resolve("แม่", contact("แม้")))
    }

    @Test fun `fuzzy matching applies only from four characters`() {
        // 4+ chars, within budget → matches.
        assertTrue(resolve("สมชายย", contact("สมชาย")) is ContactMatch.Found)
        // Short query, one edit away → refused.
        assertEquals(ContactMatch.NotFound, resolve("มชา", contact("สมชา")))
    }

    @Test fun `an exact match beats a starred fuzzy one`() {
        val exact = contact("สมชาย", number = "0811111111")
        val starredNear = contact("สมชายย", number = "0822222222", isStarred = true)
        assertEquals("สมชาย", foundName("สมชาย", starredNear, exact))
    }

    @Test fun `starred wins between equally good matches`() {
        val plain = contact("สมชาย ใจดี", number = "0811111111", id = 1)
        val starred = contact("สมชาย ดีใจ", number = "0822222222", id = 2, isStarred = true)
        assertEquals("สมชาย ดีใจ", foundName("สมชาย", plain, starred))
    }

    @Test fun `more contacted wins when neither is starred`() {
        val rare = contact("สมชาย ก", id = 1, timesContacted = 1)
        val frequent = contact("สมชาย ข", id = 2, timesContacted = 50)
        assertEquals("สมชาย ข", foundName("สมชาย", rare, frequent))
    }

    @Test fun `prefers a mobile number`() {
        val target = contact(
            "แม่",
            number = "021234567",
            isMobile = false,
            extraNumbers = listOf(PhoneNumber("0899999999", isMobile = true)),
        )
        val match = resolve("แม่", target) as ContactMatch.Found
        assertEquals("0899999999", match.target.phoneNumber)
    }

    @Test fun `strips formatting from the number`() {
        val match = resolve("แม่", contact("แม่", number = "081-234 5678")) as ContactMatch.Found
        assertEquals("0812345678", match.target.phoneNumber)
    }

    @Test fun `unknown name is not found`() {
        assertEquals(ContactMatch.NotFound, resolve("คนที่ไม่มีอยู่จริง", contact("สมชาย")))
    }

    @Test fun `blank query is not found`() {
        assertEquals(ContactMatch.NotFound, resolve("   ", contact("สมชาย")))
    }

    @Test fun `denied permission is distinct from not found`() {
        // Saying "no such contact" when the app simply cannot read the address book
        // would send the user looking for a problem that doesn't exist.
        assertEquals(ContactMatch.PermissionDenied, resolve("แม่", contact("Mom"), permitted = false))
    }

    @Test fun `a contact with no number cannot be a target`() {
        val noNumber = Contact(1, "แม่", emptyList(), isStarred = true, timesContacted = 99)
        assertEquals(ContactMatch.NotFound, resolve("แม่", noNumber))
    }

    @Test fun `target redacts the number when logged`() {
        val match = resolve("แม่", contact("แม่", number = "0812345678")) as ContactMatch.Found
        val rendered = match.target.toString()
        assertTrue("should keep the name", rendered.contains("แม่"))
        assertTrue("should keep only the last four digits", rendered.contains("***5678"))
        assertTrue("should not leak the full number", !rendered.contains("0812345678"))
    }

    // --- Cross-script matching -------------------------------------------------
    //
    // Speech recognition runs in Thai, so a spoken name always arrives in Thai script
    // while the address book is a mix. Before this tier existed, every Latin-spelled
    // contact was simply unreachable by voice — confirmed on the real device.

    @Test fun `a thai spoken name reaches a latin-spelled contact`() {
        assertEquals("JOHN", foundName("จอห์น", contact("JOHN")))
        assertEquals("Boy", foundName("บอย", contact("Boy")))
        assertEquals("Wanchalee", foundName("วัญชลี", contact("Wanchalee")))
    }

    @Test fun `a latin spoken name reaches a thai-spelled contact`() {
        assertEquals("สมชาย", foundName("Somchai", contact("สมชาย")))
    }

    @Test fun `sound matching also reaches a name token`() {
        assertEquals("John Smith", foundName("จอห์น", contact("John Smith")))
    }

    /**
     * The ordering that makes the tier safe to have at all. Both spellings exist as
     * *different people* on the target device, so saying either must reach the one
     * actually spelled that way rather than whichever sounds alike.
     */
    @Test fun `an exactly spelled contact beats a sound-alike one`() {
        val thai = contact("พิม", number = "0811111111")
        val latin = contact("PIM", number = "0822222222")
        assertEquals("พิม", foundName("พิม", thai, latin))
        assertEquals("PIM", foundName("PIM", thai, latin))
    }

    /**
     * Tone is not in a phonetic key, so two Thai names one tone apart sound identical.
     * Restricting the tier to cross-script comparison is what keeps that from
     * resurrecting the "แม่ matches แม้" problem the fuzzy rung was narrowed to avoid.
     */
    @Test fun `two thai names are never matched by sound`() {
        assertTrue(resolve("ปาน", contact("ป่าน")) is ContactMatch.NotFound)
    }

    /**
     * A sound-alike tie is broken, not refused — the same way every other tier breaks
     * one. Refusing was tried and reverted: a real address book holds several entries
     * whose names share a token, so refusing on sound made a Latin query fail where the
     * identical Thai query succeeded. What keeps this safe is unchanged from the rest of
     * the phase: the choice is deterministic, the confirmation names the person, and
     * nothing is sent without a tap.
     */
    @Test fun `a sound-alike tie is broken deterministically`() {
        val john = contact("John", number = "0811111111", timesContacted = 9)
        val jon = contact("Jon", number = "0822222222")
        assertEquals("John", foundName("จอห์น", john, jon))
        assertEquals("John", foundName("จอห์น", jon, john))
    }

    @Test fun `a written match still beats a sound-alike one`() {
        assertEquals(
            "จอห์น",
            foundName("จอห์น", contact("John"), contact("Jon"), contact("จอห์น")),
        )
    }

    /** The device case that reverted the refusal: two entries sharing a name token must
     *  resolve the same way whichever script the query arrives in. */
    @Test fun `entries sharing a token resolve in either script`() {
        val plain = contact("สมชาย", number = "0811111111", timesContacted = 5)
        val suffixed = contact("สมชาย ช", number = "0822222222")
        assertEquals("สมชาย", foundName("สมชาย", plain, suffixed))
        assertEquals("สมชาย", foundName("Somchai", plain, suffixed))
    }
}
