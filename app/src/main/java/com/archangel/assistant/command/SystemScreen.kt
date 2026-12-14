package com.archangel.assistant.command

/**
 * A device screen Archangel can open on the user's behalf.
 *
 * A closed enum rather than a free-form settings action string, because the model must
 * never be able to name the destination itself — a hallucinated `android.settings.FOO`
 * is a guaranteed crash-or-nothing. Everything the assistant can reach is listed here
 * and nowhere else.
 *
 * Named `SystemScreen` rather than `SettingsScreen` because [ALARMS] is not a settings
 * screen. Opening a screen is also all Archangel can do: apps have not been able to
 * toggle Wi-Fi, Bluetooth or aeroplane mode since Android 10, which is a fact the
 * spoken confirmations have to be honest about.
 */
enum class SystemScreen {
    WIFI, BLUETOOTH, MOBILE_DATA, AIRPLANE, LOCATION, SOUND, DISPLAY, BATTERY, ALARMS
}

/**
 * Maps a spoken name to a [SystemScreen], or null if it isn't one.
 *
 * Matching is exact against a curated trigger list — never fuzzy. These words compete
 * with real app names for the same user phrase ("เปิดเสียง", "เปิดนาฬิกาปลุก"), so a
 * loose match here would quietly steal commands meant for an installed app. Callers
 * must therefore consult this *after* app matching has already failed;
 * [KeywordDeepActionParser] is what enforces that ordering.
 */
internal object SystemScreens {

    private val TRIGGERS: Map<SystemScreen, List<String>> = mapOf(
        SystemScreen.WIFI to listOf("wifi", "wi-fi", "ไวไฟ", "วายฟาย"),
        SystemScreen.BLUETOOTH to listOf("bluetooth", "บลูทูธ", "บลูทูท"),
        SystemScreen.MOBILE_DATA to
            listOf("mobile data", "เน็ตมือถือ", "ข้อมูลมือถือ", "อินเทอร์เน็ตมือถือ"),
        SystemScreen.AIRPLANE to listOf("airplane mode", "โหมดเครื่องบิน", "เครื่องบิน"),
        SystemScreen.LOCATION to listOf("location", "gps", "ตำแหน่ง", "โลเคชั่น"),
        SystemScreen.SOUND to listOf("sound", "volume", "เสียง", "ระดับเสียง"),
        SystemScreen.DISPLAY to listOf("display", "brightness", "หน้าจอ", "ความสว่าง"),
        SystemScreen.BATTERY to listOf("battery", "แบตเตอรี่", "แบต"),
        SystemScreen.ALARMS to listOf("alarm", "นาฬิกาปลุก", "ตั้งปลุก", "ปลุก"),
    )

    private val BY_TRIGGER: Map<String, SystemScreen> =
        TRIGGERS.flatMap { (screen, triggers) ->
            triggers.map { CommandText.normalize(it) to screen }
        }.toMap()

    fun resolve(name: String): SystemScreen? = BY_TRIGGER[CommandText.normalize(name)]
}
