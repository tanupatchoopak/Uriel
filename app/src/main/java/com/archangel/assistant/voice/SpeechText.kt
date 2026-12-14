package com.archangel.assistant.voice

/**
 * Turns a confirmation string into something a Thai TTS voice can read cleanly.
 *
 * The strings in `strings.xml` are already Thai, but the values interpolated into them
 * at runtime are not: app labels come from the launcher ("Spotify", "Google Maps"),
 * people's names from the contact list ("Wanchalee"), song titles from Spotify. A Thai
 * voice reading Latin letters produces syllables that are neither language, which is the
 * single biggest reason Archangel sounds unclear. Two fixes, applied in order:
 *
 * 1. [prepare] rewrites the Latin names it *knows* into their standard Thai spellings,
 *    so they are read as ordinary Thai words with no voice switch at all.
 * 2. [segments] splits whatever Latin is left into its own runs, so the caller can hand
 *    those to an English voice instead of the Thai one.
 *
 * Pure functions with no Android dependency, so they are unit-testable on the JVM.
 */
internal object SpeechText {

    /** A run of text and which voice should read it. */
    data class Segment(val text: String, val latin: Boolean)

    /**
     * Latin names with an accepted Thai spelling. Matched case-insensitively and only as
     * whole words — but "whole word" is judged against Latin letters alone, because a
     * Thai word abutting a Latin one ("แอพSpotify") has no boundary that `\b` would see.
     *
     * Ordered longest-first so "Google Maps" is rewritten before "Google" can claim its
     * first half.
     */
    private val KNOWN_NAMES = listOf(
        "Google Maps" to "กูเกิลแมปส์",
        "Google Play" to "กูเกิลเพลย์",
        "Archangel" to "อาร์คแองเจิล",
        "Instagram" to "อินสตาแกรม",
        "Messenger" to "เมสเซนเจอร์",
        "Bluetooth" to "บลูทูธ",
        "Facebook" to "เฟซบุ๊ก",
        "WhatsApp" to "วอตส์แอป",
        "Telegram" to "เทเลแกรม",
        "Premium" to "พรีเมียม",
        "Spotify" to "สปอติฟาย",
        "YouTube" to "ยูทูบ",
        "Netflix" to "เน็ตฟลิกซ์",
        "Shopee" to "ช้อปปี้",
        "Lazada" to "ลาซาด้า",
        "TikTok" to "ติ๊กต็อก",
        "Gabriel" to "กาเบรียล",
        "Chrome" to "โครม",
        "Google" to "กูเกิล",
        "Uriel" to "ยูเรียล",
        "Gmail" to "จีเมล",
        "Wi-Fi" to "ไวไฟ",
        "WiFi" to "ไวไฟ",
        "LINE" to "ไลน์",
        "Maps" to "แมปส์",
    ).sortedByDescending { it.first.length }
        .map { (latin, thai) ->
            Regex("(?<![A-Za-z])" + Regex.escape(latin) + "(?![A-Za-z])", RegexOption.IGNORE_CASE) to thai
        }

    /**
     * A maximal run of Latin words. Words may be joined by spaces and light punctuation
     * ("Bocchi the Rock", "Don't Stop Me Now") so a title is read as one phrase rather
     * than switching voices on every word. Digits may follow letters ("S25") but not
     * start a run, so the Thai voice keeps "6 โมง".
     */
    private val LATIN_RUN =
        Regex("""[A-Za-z][A-Za-z0-9'’\-]*(?:[ ,.&!?:]+[A-Za-z][A-Za-z0-9'’\-]*)*""")

    /** [text] with every known Latin name replaced by its Thai spelling. */
    fun prepare(text: String): String =
        KNOWN_NAMES.fold(text) { acc, (regex, thai) -> regex.replace(acc, thai) }

    /**
     * Splits [text] into alternating Thai and Latin runs, in order. A "Latin" run needs at
     * least two letters — a stray single letter is not worth a voice switch, and reads
     * acceptably in Thai anyway.
     */
    fun segments(text: String): List<Segment> {
        val out = mutableListOf<Segment>()
        var cursor = 0
        for (match in LATIN_RUN.findAll(text)) {
            if (match.value.count { it.isLetter() } < 2) continue
            if (match.range.first > cursor) {
                addIfNotBlank(out, text.substring(cursor, match.range.first), latin = false)
            }
            addIfNotBlank(out, match.value, latin = true)
            cursor = match.range.last + 1
        }
        if (cursor < text.length) addIfNotBlank(out, text.substring(cursor), latin = false)
        return out
    }

    private fun addIfNotBlank(out: MutableList<Segment>, text: String, latin: Boolean) {
        val trimmed = text.trim()
        if (trimmed.isNotEmpty()) out += Segment(trimmed, latin)
    }
}
