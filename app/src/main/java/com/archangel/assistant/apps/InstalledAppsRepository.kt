package com.archangel.assistant.apps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * An installed, launchable app: its display label and package name.
 */
data class LaunchableApp(
    val label: String,
    val packageName: String,
)

/**
 * Common Thai/English nicknames that don't match an app's on-device display label
 * closely enough for fuzzy matching alone (e.g. the LINE app is labelled "LINE",
 * but users say "ไลน์"). Keys are normalized (lowercase, no spaces).
 */
private val ALIASES: Map<String, List<String>> = mapOf(
    // LINE ships as jp.naver.line.android, not com.linecorp.line — this row was keyed
    // wrong and so never applied. It looked fine only because LINE localises its
    // launcher label to "ไลน์" on a Thai device, so the exact-label match covered for
    // it. Phase 3 shares text to LINE by package name, where a wrong one is a hard
    // ActivityNotFoundException.
    "jp.naver.line.android" to listOf("ไลน์", "line"),
    "com.google.android.youtube" to listOf("ยูทูป", "ยูทูบ", "youtube"),
    "com.google.android.apps.maps" to listOf("แผนที่", "google maps", "maps"),
    "com.google.android.gm" to listOf("จีเมล", "gmail", "อีเมล"),
    "com.sec.android.app.camera" to listOf("กล้อง", "camera"),
    "com.sec.android.gallery3d" to listOf("แกลเลอรี่", "gallery", "รูปภาพ"),
    "com.android.chrome" to listOf("โครม", "chrome", "เบราว์เซอร์"),
    "com.facebook.katana" to listOf("เฟซบุ๊ก", "facebook", "เฟส"),
    "com.instagram.android" to listOf("อินสตาแกรม", "ไอจี", "instagram"),
    "com.whatsapp" to listOf("วอทส์แอพ", "whatsapp"),
    "com.spotify.music" to listOf("สปอติฟาย", "spotify"),
    "com.sec.android.app.myfiles" to listOf("ไฟล์", "my files", "files"),
    "com.android.settings" to listOf("ตั้งค่า", "settings"),
    "com.sec.android.app.clockpackage" to listOf("นาฬิกา", "clock", "alarm", "ปลุก"),
)

/**
 * Everything [com.archangel.assistant.command.RuleBasedActionParser] and
 * [com.archangel.assistant.command.ActionExecutor] need to know about installed
 * apps, extracted as an interface so the parsing logic can be unit tested against
 * an in-memory fake instead of a real [PackageManager].
 */
interface AppsRepository {
    fun getLaunchableApps(): List<LaunchableApp>
    fun getAliasesFor(packageName: String): List<String>
    fun getLaunchIntentFor(packageName: String): Intent?
}

/**
 * Looks up all apps the user can launch from the home screen, for use by
 * [com.archangel.assistant.command.RuleBasedActionParser] when matching a spoken or
 * typed command to an app to open.
 */
class InstalledAppsRepository(private val context: Context) : AppsRepository {

    override fun getLaunchableApps(): List<LaunchableApp> {
        val packageManager = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

        @Suppress("DEPRECATION")
        val resolvedActivities = packageManager.queryIntentActivities(launcherIntent, 0)

        return resolvedActivities.map { resolveInfo ->
            LaunchableApp(
                label = resolveInfo.loadLabel(packageManager).toString(),
                packageName = resolveInfo.activityInfo.packageName,
            )
        }.distinctBy { it.packageName }
    }

    override fun getAliasesFor(packageName: String): List<String> = ALIASES[packageName].orEmpty()

    override fun getLaunchIntentFor(packageName: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(packageName)
}
