package com.archangel.assistant.command

/** Words that mean "wake me", as opposed to "show me the clock". */
private val ALARM_WORDS = listOf("ปลุก", "นาฬิกาปลุก", "alarm")

/** Lead words that make it a *setting* rather than a viewing request. */
private val SET_WORDS = listOf("ตั้ง", "set", "ปลุกตอน", "ปลุกที่", "ปลุกเวลา")

/**
 * Recognises "set an alarm for <time>" before anything else gets a chance.
 *
 * Sits **outermost**, above the language model, which is unusual here and deliberate.
 * Everything downstream sees only what the model returns, and the model's honest answer
 * to "ตั้งปลุก 7 โมง" is `APP: นาฬิกาปลุก` — it opens the clock, which is exactly the
 * behaviour that prompted this: the alarm list appears and no alarm is set. The time is
 * in the user's own words and nowhere else, so it has to be read before those words are
 * thrown away.
 *
 * High precision by construction: it fires only when the command contains both an alarm
 * word and a time [ThaiTime] can actually read. "เปิดนาฬิกาปลุก" has no time and falls
 * through to the app matcher, which opens the clock exactly as it did before.
 */
class AlarmActionParser(private val fallback: ActionParser) : ActionParser {

    override fun parse(rawCommand: String, onResult: (Action) -> Unit) {
        val normalized = CommandText.normalize(rawCommand)
        val mentionsAlarm = ALARM_WORDS.any { normalized.contains(CommandText.normalize(it)) }
        val asksToSet = SET_WORDS.any { normalized.contains(CommandText.normalize(it)) }

        if (mentionsAlarm && asksToSet) {
            ThaiTime.parse(normalized)?.let { (hour, minute) ->
                onResult(Action.SetAlarm(hour, minute))
                return
            }
        }
        fallback.parse(rawCommand, onResult)
    }
}
