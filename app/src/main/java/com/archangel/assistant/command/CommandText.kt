package com.archangel.assistant.command

import kotlin.math.min

/** Lead phrases stripped from the front of a command before matching a target name. */
private val OPEN_PHRASES = listOf(
    "เปิดแอพ", "เปิด", "ไปที่", "open app", "open", "launch", "start",
)

/**
 * Text handling shared by everything that has to turn a spoken phrase into a thing on
 * the device — apps, settings screens, contacts.
 *
 * Extracted verbatim from [RuleBasedActionParser], which now delegates here, so the
 * several parsers that need the same normalisation cannot drift apart. Note that only
 * the *primitives* are shared: how far apart two strings may be before they count as
 * the same is a per-domain judgement and deliberately stays with each caller. Matching
 * the wrong app is a shrug; matching the wrong person is a privacy leak, so contacts
 * use a far stricter budget than apps do.
 */
internal object CommandText {

    /** Lowercased, trimmed, runs of whitespace collapsed. */
    fun normalize(text: String): String =
        text.trim().lowercase().replace(Regex("\\s+"), " ")

    /** Drops a leading "เปิด"/"open"/… if present, leaving the target name. */
    fun stripLeadPhrase(text: String): String {
        val phrase = OPEN_PHRASES.map(::normalize).firstOrNull { text.startsWith(it) }
            ?: return text
        return text.removePrefix(phrase).trim()
    }

    /** Edit distance between [a] and [b]. */
    fun levenshteinDistance(a: String, b: String): Int {
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = min(min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost)
            }
        }
        return dp[a.length][b.length]
    }
}
