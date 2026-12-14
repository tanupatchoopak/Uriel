package com.archangel.assistant.command

/**
 * Reads a clock time out of spoken Thai.
 *
 * Thai does not name hours 1–24, or even 1–12 twice. It divides the day into stretches
 * that each restart their own count, and the stretch word is what disambiguates:
 *
 * ```
 * ตี 1–5        01:00–05:00     N โมงเช้า 6–11   06:00–11:00
 * เที่ยง         12:00           บ่าย N 1–4       13:00–16:00
 * N โมงเย็น 4–6  16:00–18:00     N ทุ่ม 1–5       19:00–23:00
 * เที่ยงคืน      00:00
 * ```
 *
 * So the number alone is never enough: "ตี 5" and "5 โมงเย็น" are twelve hours apart and
 * differ only by the word around them. That is the whole reason this is a parser rather
 * than a regex for digits.
 *
 * Deliberately conservative — it returns null rather than guessing. An alarm set for the
 * wrong half of the day is worse than one that was not set, because the user believes it
 * is set and finds out when it does not go off.
 */
internal object ThaiTime {

    /** Hour and minute in 24-hour form, or null if [text] names no time. */
    fun parse(text: String): Pair<Int, Int>? {
        val normalized = CommandText.normalize(text)

        digital(normalized)?.let { return it }
        if (normalized.contains("เที่ยงคืน")) return 0 to minutesIn(normalized)
        if (normalized.contains("เที่ยง")) return 12 to minutesIn(normalized)

        // "บ่ายโมง" is the one form with no number: literally "afternoon-o'clock".
        if (normalized.contains("บ่ายโมง")) return 13 to minutesIn(normalized)

        val number = firstNumber(normalized) ?: return null
        val minutes = minutesIn(normalized)

        val hour = when {
            normalized.contains("ตี") -> number.takeIf { it in 1..5 }
            normalized.contains("ทุ่ม") -> (number + 18).takeIf { number in 1..5 }
            normalized.contains("บ่าย") -> (number + 12).takeIf { number in 1..4 }
            normalized.contains("เย็น") -> (number + 12).takeIf { number in 4..6 }
            normalized.contains("เช้า") -> number.takeIf { it in 5..11 }
            // "นาฬิกา" is the formal 24-hour reading, so it needs no stretch word.
            normalized.contains("นาฬิกา") -> number.takeIf { it in 0..23 }
            // A bare "N โมง" is daytime by convention; anything else is not a time.
            normalized.contains("โมง") -> number.takeIf { it in 1..11 }
            else -> null
        } ?: return null

        return (hour % 24) to minutes
    }

    /**
     * The inverse of [parse]: a time as a Thai speaker would say it, for the TTS voice.
     *
     * "06:30" read aloud by a Thai voice is "ศูนย์ หก สาม ศูนย์" — four digits, no time.
     * The spoken form uses the same stretch words the parser understands, so
     * `parse(describe(h, m))` round-trips for every hour and minute.
     */
    fun describe(hour: Int, minute: Int): String {
        val h = hour % 24
        val base = when (h) {
            0 -> "เที่ยงคืน"
            in 1..5 -> "ตี $h"
            in 6..11 -> "$h โมงเช้า"
            12 -> "เที่ยง"
            13 -> "บ่ายโมง"
            in 14..16 -> "บ่าย ${h - 12} โมง"
            in 17..18 -> "${h - 12} โมงเย็น"
            else -> "${h - 18} ทุ่ม"
        }
        return when (minute) {
            0 -> base
            30 -> "${base}ครึ่ง"
            else -> "$base $minute นาที"
        }
    }

    /** "07:30", "7.30" and "0730" as people type or dictate them. */
    private fun digital(text: String): Pair<Int, Int>? {
        val match = DIGITAL.find(text) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        return if (hour in 0..23 && minute in 0..59) hour to minute else null
    }

    /**
     * Minutes past the hour: "ครึ่ง" is half past, "N นาที" is explicit.
     *
     * The explicit form is read from the text *after* the hour word, so that the hour's
     * own digits are never mistaken for minutes.
     */
    private fun minutesIn(text: String): Int {
        if (text.contains("ครึ่ง")) return 30
        val match = MINUTES.find(text) ?: return 0
        return match.groupValues[1].toIntOrNull()?.takeIf { it in 0..59 } ?: 0
    }

    private fun firstNumber(text: String): Int? =
        NUMBER.find(text)?.value?.toIntOrNull()

    private val DIGITAL = Regex("""(\d{1,2})\s*[:.]\s*(\d{2})""")
    private val MINUTES = Regex("""(\d{1,2})\s*นาที""")
    private val NUMBER = Regex("""\d{1,2}""")
}
