package com.archangel.assistant.contacts

/**
 * Reduces a name to a rough phonetic key, so a Thai spelling and a Latin one can be
 * compared as the same person.
 *
 * The problem this exists for: speech recognition runs in Thai, so every spoken name
 * arrives in Thai script, while a real address book is a mix — on the target device,
 * 756 contacts written in both scripts. Saying "จอห์น" could never reach a contact
 * stored as "JOHN", and saying "บอย" could never reach one stored as "Boy". Nothing
 * about that is visible to the user; the name simply does not exist as far as the
 * assistant is concerned.
 *
 * Both sides are pushed through the same reducer and compared for **exact equality**.
 * There is deliberately no fuzzy matching on top: a phonetic key is already a lossy,
 * approximate thing, and allowing edits on top of an approximation is how a message
 * ends up prepared for the wrong person. Misses are the acceptable failure here.
 *
 * The transliteration is not linguistically correct Thai romanisation — it does not
 * try to be. It only has to be *consistently wrong in the same way* on both sides,
 * which is a far weaker requirement than being right.
 */
internal object NamePhonetics {

    /**
     * A key for [name], or null when the name is too short to risk matching on sound
     * alone. Two-letter keys collide constantly across hundreds of contacts.
     */
    fun key(name: String): String? {
        val latin = if (isThaiScript(name)) transliterate(name) else name
        val canonical = canonicalize(latin)
        return if (canonical.length < MIN_KEY_LENGTH) null else canonical
    }

    /**
     * Thai script to a Latin approximation.
     *
     * Thai does not write every vowel: a consonant with nothing attached carries an
     * inherent one, and whether a consonant opens a syllable or closes the previous
     * one is context. Both are guessed here with two rules that are right often enough
     * for names — see [flush].
     */
    private fun transliterate(name: String): String {
        val chars = reorderLeadingVowels(name)
        val out = StringBuilder()

        // The consonant seen but not yet written: it cannot be written until we know
        // whether a vowel follows it, closes it, or another consonant does.
        var pending: String? = null
        var lastWasVowel = false

        fun emit(text: String, endsWithVowel: Boolean) {
            out.append(text)
            lastWasVowel = endsWithVowel
        }

        for ((index, char) in chars.withIndex()) {
            when {
                char in TONE_MARKS -> Unit

                // Thanthakhat: the consonant it sits on is not pronounced at all.
                char == THANTHAKHAT -> pending = null

                // "อ" is two things. Leading a syllable it is a silent carrier that
                // exists only to hold a vowel; after a consonant it *is* the vowel.
                char == O_ANG -> {
                    if (pending != null) {
                        emit(pending + "o", true)
                        pending = null
                    } else {
                        pending = ""
                    }
                }

                char in VOWELS -> {
                    emit((pending ?: "") + VOWELS.getValue(char), true)
                    pending = null
                }

                char in CONSONANTS -> {
                    pending?.let { flush(it, lastWasVowel, chars, index, ::emit) }
                    pending = CONSONANTS.getValue(char)
                }
            }
        }
        pending?.let { out.append(it) }
        return out.toString()
    }

    /**
     * Writes a consonant that turned out to be followed by another consonant.
     *
     * Two guesses, in order:
     * - If a vowel was just written, this consonant closes that syllable and takes no
     *   vowel of its own — the "น" of "วัญ" in "วัญชลี".
     * - Otherwise it opens a syllable and carries an unwritten vowel: "a" when the next
     *   consonant starts its own syllable (it has a vowel of its own), "o" when the next
     *   consonant is instead the closing one — "ชล" is *chon*, not *chala*.
     */
    private inline fun flush(
        consonant: String,
        lastWasVowel: Boolean,
        chars: List<Char>,
        index: Int,
        emit: (String, Boolean) -> Unit,
    ) {
        if (lastWasVowel) {
            emit(consonant, false)
            return
        }
        val nextTakesVowel = chars.getOrNull(index + 1).let { it in VOWELS || it == O_ANG }
        emit(consonant + if (nextTakesVowel) "a" else "o", true)
    }

    /**
     * Thai writes these vowels *before* the consonant they are pronounced after, so
     * "เมย์" reads m-e, not e-m. Swapping them up front keeps the main walk linear.
     */
    private fun reorderLeadingVowels(name: String): List<Char> {
        val chars = name.toMutableList()
        var index = 0
        while (index < chars.size - 1) {
            if (chars[index] in LEADING_VOWELS && chars[index + 1] in CONSONANTS) {
                val vowel = chars[index]
                chars[index] = chars[index + 1]
                chars[index + 1] = vowel
                index += 2
            } else {
                index++
            }
        }
        return chars
    }

    /**
     * Collapses the spelling choices that differ between a Thai romanisation and how
     * someone actually typed a name into their phone: aspiration written as an `h`
     * (Phim/Pim), `j` where Thai romanisation uses `ch` (John/จอห์น), doubled vowels
     * standing in for length (Wanchalee/วัญชลี).
     *
     * Applied to *both* sides, so it is a shared reduction rather than a translation.
     */
    private fun canonicalize(text: String): String {
        var result = text.lowercase().filter { it.isLetter() }
        for ((from, to) in REDUCTIONS) result = result.replace(from, to)

        // Whatever "h" is left is not aspiration and not part of "ch"/"sh" — it is the
        // silent h of "John" or "Thanh", which the Thai side never writes.
        val kept = StringBuilder()
        for ((index, char) in result.withIndex()) {
            val precededByC = index > 0 && (result[index - 1] == 'c' || result[index - 1] == 's')
            if (char == 'h' && !precededByC) continue
            if (kept.isNotEmpty() && kept.last() == char) continue
            kept.append(char)
        }
        return kept.toString()
    }

    /** Whether [text] is written in Thai, which is how the caller decides two names are
     *  worth comparing by sound at all — see [ContactMatcher]. */
    fun isThaiScript(text: String) = text.any { it in '฀'..'๿' }

    private const val O_ANG = 'อ'
    private const val THANTHAKHAT = '์'
    private const val MIN_KEY_LENGTH = 3

    private val TONE_MARKS = setOf('่', '้', '๊', '๋', '็', 'ํ')

    private val LEADING_VOWELS = setOf('เ', 'แ', 'โ', 'ใ', 'ไ')

    private val VOWELS = mapOf(
        'ะ' to "a", 'ั' to "a", 'า' to "a",
        'ิ' to "i", 'ี' to "i",
        'ึ' to "ue", 'ื' to "ue",
        'ุ' to "u", 'ู' to "u",
        'เ' to "e", 'แ' to "ae", 'โ' to "o",
        'ใ' to "ai", 'ไ' to "ai",
        'ำ' to "am", 'ๅ' to "",
    )

    /** Initial-position sounds. Final position differs in real Thai, but a key only has
     *  to be consistent, and names are dominated by initials. */
    private val CONSONANTS = mapOf(
        'ก' to "k", 'ข' to "kh", 'ฃ' to "kh", 'ค' to "kh", 'ฅ' to "kh", 'ฆ' to "kh",
        'ง' to "ng",
        'จ' to "ch", 'ฉ' to "ch", 'ช' to "ch", 'ซ' to "s", 'ฌ' to "ch",
        // "ญ" is "y" opening a syllable but "n" closing one, and in names it closes far
        // more often than it opens — "วัญชลี", "ปัญญา", "กัญญา".
        'ญ' to "n",
        'ฎ' to "d", 'ฏ' to "t", 'ฐ' to "th", 'ฑ' to "th", 'ฒ' to "th", 'ณ' to "n",
        'ด' to "d", 'ต' to "t", 'ถ' to "th", 'ท' to "th", 'ธ' to "th", 'น' to "n",
        'บ' to "b", 'ป' to "p", 'ผ' to "ph", 'ฝ' to "f", 'พ' to "ph", 'ฟ' to "f",
        'ภ' to "ph", 'ม' to "m", 'ย' to "y", 'ร' to "r", 'ล' to "l", 'ว' to "w",
        'ศ' to "s", 'ษ' to "s", 'ส' to "s", 'ห' to "h", 'ฬ' to "l", 'ฮ' to "h",
    )

    /** Order matters: aspiration and "j" must go before the leftover-h pass. */
    private val REDUCTIONS = listOf(
        "ph" to "p", "th" to "t", "kh" to "k", "gh" to "g",
        "j" to "ch",
        "ee" to "i", "oo" to "u", "ou" to "u", "ck" to "k", "x" to "ks",
        // Thai romanisation writes แ as "ae" and a final ย as "y"; whoever typed the
        // contact in almost always wrote "a" and "i" — Dan for แดน, Somchai for สมชาย.
        "ae" to "a", "y" to "i",
    )
}
