package com.archangel.assistant.command

/** What the model asked for, recovered from its raw text output. */
sealed interface LlmIntent {
    /** Open an app. [query] is the name as the *user* said it, not a package name —
     *  resolving it to an installed app is [RuleBasedActionParser]'s job. */
    data class OpenAppQuery(val query: String) : LlmIntent

    /** Phone someone. [name] is as the user said it, resolved against contacts later. */
    data class CallQuery(val name: String) : LlmIntent

    /** Send [body] to [recipient]. [recipient] may be blank if the model gave only text. */
    data class MessageQuery(val recipient: String, val body: String) : LlmIntent

    /** Play [query] — a song, artist or album. Blank when the user named none. */
    data class PlayQuery(val query: String) : LlmIntent

    /** Show [place] on a map. */
    data class NavigateQuery(val place: String) : LlmIntent

    /** Look [query] up on the web — the honest answer to anything an offline model
     *  cannot know, like a price or the weather. */
    data class SearchQuery(val query: String) : LlmIntent

    /** Answer the user directly with [text]. */
    data class Answer(val text: String) : LlmIntent

    /** The model explicitly declined to interpret the request. */
    data object None : LlmIntent

    /** No protocol marker found. [raw] is the cleaned output, which may still be a
     *  usable answer the model simply forgot to prefix. */
    data class Unparseable(val raw: String) : LlmIntent
}

/**
 * Turns the model's raw output into an [LlmIntent].
 *
 * The protocol is one line: `APP: <name>`, `SAY: <answer>`, or `NONE` (see
 * [com.archangel.assistant.llm.LlmPrompt]). Decoding is constrained to that shape at
 * the sampler, so well-formed output is the norm rather than the hope — but this stays
 * deliberately tolerant anyway, because the constraint can only be applied where the
 * engine supports it, and a parser that throws away a good answer over a stray asterisk
 * is worse than one that shrugs.
 *
 * Pure Kotlin by design: this holds the logic most likely to need tuning against real
 * model output, so it must be testable without a device or a 2.6GB model.
 */
object LlmResponseParser {

    /** Answers longer than this are truncated: they are spoken aloud, and a small
     *  model that starts rambling should not hold the microphone hostage. */
    const val MAX_ANSWER_CHARS = 400

    private val APP_LINE = Regex("""^app\s*[:：\-–—]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val SAY_LINE = Regex("""^say\s*[:：\-–—]\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val CALL_LINE = Regex("""^call\s*[:：\-–—]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val MSG_LINE = Regex("""^msg\s*[:：\-–—]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val NAV_LINE = Regex("""^nav\s*[:：\-–—]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val PLAY_LINE = Regex("""^play\s*[:：\-–—]\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val WEB_LINE =
        Regex("""^(?:web|search)\s*[:：\-–—]\s*(.+)$""", RegexOption.IGNORE_CASE)

    /** Separates recipient from body. `|` is absent from Thai script and Thai keyboard
     *  layouts, so it cannot collide with a dictated message; `｜` is the full-width
     *  form models emit near CJK and Thai text. `ว่า` is the spoken equivalent, kept as
     *  a fallback for when the model drops the delimiter and reproduces natural speech. */
    private val MSG_DELIMITERS = listOf("|", "｜")
    private val CODE_FENCE = Regex("""^```[a-zA-Z]*$|^```$""")
    private val EMPHASIS = Regex("""\*\*|__""")
    private val LEADING_BULLET = Regex("""^[-*•>]\s*""")
    private val SURROUNDING_QUOTES = Regex("""^["'「『]+|["'」』]+$""")
    private val TRAILING_PUNCTUATION = Regex("""[.,!?。ๆ\s]+$""")

    fun parse(rawOutput: String?): LlmIntent {
        val lines = clean(rawOutput)
        if (lines.isEmpty()) return LlmIntent.Unparseable("")

        val first = lines.first()

        APP_LINE.find(first)?.let { match ->
            // An app name is never multi-line, so only this line is considered — any
            // trailing chatter the model added is discarded rather than concatenated.
            val query = match.groupValues[1].stripQuotes().stripTrailingPunctuation()
            return if (query.isBlank()) LlmIntent.Unparseable(lines.joinToString(" "))
            else LlmIntent.OpenAppQuery(query)
        }

        CALL_LINE.find(first)?.let { match ->
            val name = match.groupValues[1].stripQuotes().stripTrailingPunctuation()
            return if (name.isBlank()) LlmIntent.Unparseable(lines.joinToString(" "))
            else LlmIntent.CallQuery(name)
        }

        MSG_LINE.find(first)?.let { match ->
            // Deliberately one line only, unlike SAY: below. A message body that
            // swallowed the model's trailing commentary would be handed to a person.
            return parseMessage(match.groupValues[1]) ?: LlmIntent.Unparseable(lines.joinToString(" "))
        }

        // Unlike the others this accepts an empty payload: "play some music" is a
        // complete request, and the executor knows what to do without a name.
        PLAY_LINE.find(first)?.let { match ->
            return LlmIntent.PlayQuery(
                match.groupValues[1].stripQuotes().stripTrailingPunctuation()
            )
        }

        NAV_LINE.find(first)?.let { match ->
            val place = match.groupValues[1].stripQuotes().stripTrailingPunctuation()
            return if (place.isBlank()) LlmIntent.Unparseable(lines.joinToString(" "))
            else LlmIntent.NavigateQuery(place)
        }

        WEB_LINE.find(first)?.let { match ->
            val query = match.groupValues[1].stripQuotes().stripTrailingPunctuation()
            return if (query.isBlank()) LlmIntent.Unparseable(lines.joinToString(" "))
            else LlmIntent.SearchQuery(query)
        }

        SAY_LINE.find(first)?.let { match ->
            // An answer, by contrast, absorbs the remaining lines: models wrap prose
            // even when told not to, and dropping the tail would truncate mid-sentence.
            val body = (listOf(match.groupValues[1]) + lines.drop(1))
                .joinToString(" ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            return if (body.isBlank()) LlmIntent.Unparseable(lines.joinToString(" "))
            else LlmIntent.Answer(body.take(MAX_ANSWER_CHARS))
        }

        val whole = lines.joinToString(" ").trim()
        if (whole.stripTrailingPunctuation().equals("none", ignoreCase = true)) {
            return LlmIntent.None
        }
        return LlmIntent.Unparseable(whole)
    }

    /**
     * Whether unmarked output reads as a real answer rather than a stray fragment.
     * Used to decide whether a missing `SAY:` prefix is worth recovering from instead
     * of discarding a perfectly good reply.
     */
    fun looksLikeProse(text: String): Boolean =
        text.length >= MIN_PROSE_CHARS && text.any { it.isLetter() }

    /**
     * Splits a `MSG:` payload into recipient and body, on the first delimiter only so
     * that a body containing another one survives intact.
     *
     * A payload with no delimiter is not a failure: a composer opened to the right
     * person with nothing written is still useful, so the whole payload becomes the
     * recipient. Returns null only when there is nothing usable at all.
     */
    private fun parseMessage(payload: String): LlmIntent? {
        val trimmed = payload.trim()
        if (trimmed.isBlank()) return null

        val delimiter = MSG_DELIMITERS.map { trimmed.indexOf(it) }.filter { it > 0 }.minOrNull()
        if (delimiter != null) {
            val recipient = trimmed.take(delimiter).stripQuotes().stripTrailingPunctuation()
            val body = trimmed.drop(delimiter + 1).trim().stripQuotes()
            if (recipient.isNotBlank()) {
                return LlmIntent.MessageQuery(recipient, body.take(MAX_ANSWER_CHARS))
            }
        }

        // The model dropped the delimiter and just wrote what a person would say.
        val spoken = trimmed.indexOf(SPOKEN_DELIMITER)
        if (spoken > 0) {
            val recipient = trimmed.take(spoken).stripQuotes().stripTrailingPunctuation()
            val body = trimmed.drop(spoken + SPOKEN_DELIMITER.length).trim().stripQuotes()
            if (recipient.isNotBlank() && body.isNotBlank()) {
                return LlmIntent.MessageQuery(recipient, body.take(MAX_ANSWER_CHARS))
            }
        }

        return LlmIntent.MessageQuery(trimmed.stripQuotes().stripTrailingPunctuation(), "")
    }

    /** Strips the markdown and decoration small models add unbidden, and drops blanks. */
    private fun clean(rawOutput: String?): List<String> =
        rawOutput.orEmpty()
            .lineSequence()
            .filterNot { CODE_FENCE.matches(it.trim()) }
            .map { line ->
                line.replace(EMPHASIS, "")
                    .trim()
                    .replace(LEADING_BULLET, "")
                    .trim()
            }
            .filter { it.isNotBlank() }
            .toList()

    private fun String.stripQuotes() = replace(SURROUNDING_QUOTES, "").trim()

    private fun String.stripTrailingPunctuation() = replace(TRAILING_PUNCTUATION, "").trim()

    private const val MIN_PROSE_CHARS = 8
    private const val SPOKEN_DELIMITER = "ว่า"
}
