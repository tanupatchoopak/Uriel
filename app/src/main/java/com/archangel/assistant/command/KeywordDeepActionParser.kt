package com.archangel.assistant.command

import com.archangel.assistant.contacts.ContactsRepository

/** Lead phrases that mean "show me this place on a map". */
private val NAVIGATE_PHRASES = listOf("นำทางไปยัง", "นำทางไป", "นำทาง", "พาไปที่", "พาไป", "ไปยัง")

/** Lead phrases that mean "look this up". */
private val SEARCH_PHRASES = listOf("ค้นหาข้อมูล", "ค้นหา", "หาข้อมูล", "search for", "search", "google")

/**
 * Lead phrases that mean "make music happen", as distinct from opening a music app.
 *
 * All of them are anchored on a music word rather than including a bare "เล่น": "เล่น"
 * alone opens games, videos and anything else, and turning "เล่นเกม" into a song search
 * would be a worse failure than not recognising it.
 */
private val PLAY_PHRASES = listOf(
    "เปิดเพลย์ลิสต์", "เล่นเพลย์ลิสต์", "เปิดรายการเพลง", "เปิดอัลบั้ม",
    "เปิดเพลงของ", "เล่นเพลงของ", "ฟังเพลงของ", "ขอเพลงของ",
    "เปิดเพลง", "เล่นเพลง", "ฟังเพลง", "ขอเพลง",
)

/** Lead phrases that mean "phone this person". */
private val CALL_PHRASES = listOf("โทรหา", "โทรไปหา", "โทรไปที่", "ต่อสายหา", "โทร", "call")

/**
 * Lead phrases that start a message, paired with the word that separates recipient
 * from body. Longest first, so "ส่งข้อความหา" is not swallowed by "ส่ง".
 */
private val MESSAGE_PHRASES = listOf(
    "ส่งข้อความหา", "ส่งข้อความไปหา", "ส่งไลน์หา", "ส่งไลน์ไปหา", "ไลน์หา", "ส่งข้อความ", "บอก",
)

/** Separates recipient from message body in spoken Thai: "บอกแม่ว่าเดี๋ยวถึง". */
private const val BODY_SEPARATOR = "ว่า"

/**
 * Recognises Phase 3's deep actions from explicit phrasing, with no model involved.
 *
 * Exists so the four new capabilities work for a user who never downloads the 2.6GB
 * model, and so each one could be built and proven on device before the prompt was
 * touched — which is what let the riskiest change in the phase come last.
 *
 * Wraps [RuleBasedActionParser] rather than replacing it, and is a **pure pass-through
 * for every input that parser already handles**: it only intercepts commands that would
 * otherwise come back [Action.Unrecognized]. `KeywordDeepActionParserTest` asserts that
 * property directly against the Phase 1 test cases.
 */
class KeywordDeepActionParser(
    private val fallback: ActionParser,
    private val contacts: ContactsRepository,
) : ActionParser {

    override fun parse(rawCommand: String, onResult: (Action) -> Unit) {
        val normalized = CommandText.normalize(rawCommand)

        // Messages before calls: "โทร" is a prefix of nothing here, but "ส่งไลน์หาแม่ว่า…"
        // must not be mistaken for a plain app launch, and its separator makes it the
        // most specific pattern of the four.
        matchPrefixed(normalized, MESSAGE_PHRASES)?.let { remainder ->
            val separator = remainder.indexOf(BODY_SEPARATOR)
            if (separator > 0) {
                val recipient = remainder.take(separator).trim()
                val body = remainder.drop(separator + BODY_SEPARATOR.length).trim()
                if (recipient.isNotBlank() && body.isNotBlank()) {
                    onResult(DeepActionFactory.message(recipient, body, rawCommand, contacts))
                    return
                }
            }
            // A recipient with nothing to say is not a message — fall through, so
            // "ส่งข้อความ" alone can still open a messaging app by name.
        }

        matchPrefixed(normalized, CALL_PHRASES)?.let { name ->
            onResult(DeepActionFactory.dial(name, rawCommand, contacts))
            return
        }

        // Explicit verb prefixes are high-precision, so they go first: someone who says
        // "นำทางไปสยาม" means the place, even if an installed app happens to be called
        // something similar.
        matchPrefixed(normalized, NAVIGATE_PHRASES)?.let { place ->
            onResult(Action.Navigate(place))
            return
        }
        matchPrefixed(normalized, SEARCH_PHRASES)?.let { query ->
            onResult(Action.WebSearch(query))
            return
        }

        // Music is checked before the app matcher, not after it like settings: "เปิดเพลง"
        // is a request for *music*, and letting an app named something like "เพลง" claim
        // it would answer a different question than the one asked.
        if (PLAY_PHRASES.any { normalized == CommandText.normalize(it) }) {
            onResult(Action.PlayMedia(null))
            return
        }
        matchPrefixed(normalized, PLAY_PHRASES)?.let { query ->
            onResult(Action.PlayMedia(query, PlayIntent.kindOf(rawCommand)))
            return
        }

        fallback.parse(rawCommand) { action ->
            // Settings only get a look once app matching has failed. The trigger list is
            // lower-precision than a real app label — "เสียง", "ปลุก" and friends could
            // plausibly be app names — so apps win ties and settings take the leftovers.
            if (action is Action.Unrecognized) {
                val name = CommandText.stripLeadPhrase(normalized)
                val screen = SystemScreens.resolve(name)
                if (screen != null) {
                    onResult(Action.OpenSystemScreen(screen))
                    return@parse
                }
            }
            onResult(action)
        }
    }

    /** The remainder after the longest matching lead phrase, or null if none match or
     *  nothing follows it (a bare "ค้นหา" is not a search for anything). */
    private fun matchPrefixed(normalized: String, phrases: List<String>): String? =
        phrases.asSequence()
            .map(CommandText::normalize)
            .filter { normalized.startsWith(it) }
            .maxByOrNull { it.length }
            ?.let { normalized.removePrefix(it).trim() }
            ?.takeIf { it.isNotBlank() }
}
