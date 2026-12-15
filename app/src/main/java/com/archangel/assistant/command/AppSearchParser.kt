package com.archangel.assistant.command

/** "Look for". Longest first, so "ค้นหา" is not read as "ค้น" + "หา…". */
private val SEARCH_VERBS = listOf(
    "ช่วยค้นหา", "ช่วยหา", "ค้นหา", "ค้น", "หา", "search for", "search", "find",
)

/** Joins the query to the app in "<verb> X ใน <app>". The English ones carry their
 *  leading space, so "search lion youtube" does not read "on" off the end of "lion". */
private val CONNECTORS = listOf("ใน", "บน", "ที่", "จาก", "ทาง", " in", " on")

/** Leads of the other shape, "เปิด <app> หา X". */
private val OPEN_LEADS = listOf("เปิดแอพ", "เปิดแอป", "เปิด", "เข้า", "open")

/** Politeness at the end of a request, which is never part of what to search for. */
private val TRAILING_FILLER = listOf(
    "ให้หน่อย", "หน่อย", "ให้ที", "ที", "ครับ", "ค่ะ", "คะ", "นะ", "จ้า", "please",
)

/**
 * Words that say *what kind* of thing to look for, which the app already implies:
 * YouTube has clips, Spotify has songs, the Play Store has apps. Left in, they make
 * the search worse ("เพลงบอดี้สแลม" finds less than "บอดี้สแลม"), so they are dropped
 * from the front of the query — but never when they are all there is.
 */
private val KIND_WORDS = listOf(
    "คลิปวิดีโอ", "คลิป", "วิดีโอ", "วีดีโอ", "เพลง", "แอพ", "แอป", "video", "clip", "app",
)

/**
 * Recognises "search for X in <app>" and turns it into [Action.SearchInApp].
 *
 * Sits outside the language model, beside [AlarmActionParser], and for the same
 * reason: the model's honest answer to "หาคลิปแมวในยูทูป" is `APP: ยูทูป`, which opens
 * YouTube and throws the query away. The query is in the user's words and nowhere else,
 * so it has to be read before those words are handed on.
 *
 * High precision by construction. It fires only when the sentence has **both** a
 * search verb **and** the name of a [SearchApp], in one of two shapes:
 * - `<verb> X ใน|บน|ที่|จาก <app>` — "หาคลิปแมวในยูทูป"
 * - `เปิด <app> (แล้ว) <verb> X` — "เปิดยูทูปหาเพลงบอดี้สแลม"
 *
 * Everything else — "เปิดยูทูป", "ค้นหาร้านกาแฟแถวนี้", an app not in the table — is
 * passed on untouched.
 */
class AppSearchParser(private val fallback: ActionParser) : ActionParser {

    override fun parse(rawCommand: String, onResult: (Action) -> Unit) {
        val match = match(rawCommand)
        if (match != null) onResult(match) else fallback.parse(rawCommand, onResult)
    }

    /** The action for [rawCommand], or null if it is not an in-app search. */
    internal fun match(rawCommand: String): Action.SearchInApp? {
        val text = stripTrailing(CommandText.normalize(rawCommand))
        if (text.isEmpty()) return null
        return queryBeforeApp(text) ?: queryAfterApp(text)
    }

    /** `<verb> X <connector> <app>` */
    private fun queryBeforeApp(text: String): Action.SearchInApp? {
        val verb = SEARCH_VERBS.firstOrNull { text.startsWith(it) } ?: return null
        for (app in SearchApp.entries) {
            for (name in app.spokenNames.sortedByDescending { it.length }) {
                if (!text.endsWith(name)) continue
                val beforeApp = text.dropLast(name.length).trimEnd()
                val connector = CONNECTORS.firstOrNull { beforeApp.endsWith(it) } ?: continue
                val query = beforeApp.dropLast(connector.length).removePrefix(verb)
                return build(app, query)
            }
        }
        return null
    }

    /** `<open> <app> (แล้ว) <verb> X` */
    private fun queryAfterApp(text: String): Action.SearchInApp? {
        val lead = OPEN_LEADS.firstOrNull { text.startsWith(it) } ?: return null
        val afterLead = text.removePrefix(lead).trimStart()
        for (app in SearchApp.entries) {
            val name = app.spokenNames.sortedByDescending { it.length }
                .firstOrNull { afterLead.startsWith(it) } ?: continue
            val rest = afterLead.removePrefix(name).trimStart().removePrefix("แล้ว").trimStart()
            val verb = SEARCH_VERBS.firstOrNull { rest.startsWith(it) } ?: return null
            return build(app, rest.removePrefix(verb))
        }
        return null
    }

    private fun build(app: SearchApp, rawQuery: String): Action.SearchInApp? {
        val query = dropKindWord(rawQuery.trim())
        return if (query.isEmpty()) null else Action.SearchInApp(app, query)
    }

    private fun dropKindWord(query: String): String {
        val kind = KIND_WORDS.firstOrNull { query.startsWith(it) } ?: return query
        val rest = query.removePrefix(kind).trim()
        return rest.ifEmpty { query }
    }

    private fun stripTrailing(text: String): String {
        var result = text
        var changed = true
        while (changed) {
            changed = false
            for (filler in TRAILING_FILLER) {
                if (result.length > filler.length && result.endsWith(filler)) {
                    result = result.dropLast(filler.length).trimEnd()
                    changed = true
                }
            }
        }
        return result
    }
}
