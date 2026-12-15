package com.archangel.assistant.command

/**
 * An app Archangel can search *inside*: "หาคลิปแมวในยูทูป" lands on YouTube's results,
 * not on its home screen.
 *
 * A closed enum for the same reason as [SystemScreen]: the destination URI is fixed
 * here, never assembled from anything a model produced. An app gets an entry only once
 * its search link has been seen landing on a results screen on the device — a link
 * that opens the app's home page instead would look like it worked while losing the
 * query, which is exactly the failure this exists to fix.
 *
 * Pure Kotlin: the executor turns [searchUri] into an Intent, and the spoken name lives
 * in string resources.
 */
enum class SearchApp(
    val packageName: String,
    /** The query is appended already URI-encoded. */
    val searchUriPrefix: String,
    /** How the user may say it; matched after [CommandText.normalize]. */
    val spokenNames: List<String>,
) {
    YOUTUBE(
        "com.google.android.youtube",
        "https://www.youtube.com/results?search_query=",
        listOf("ยูทูป", "ยูทูบ", "youtube"),
    ),
    MAPS(
        "com.google.android.apps.maps",
        "geo:0,0?q=",
        listOf("แผนที่", "google maps", "กูเกิลแมพ", "กูเกิ้ลแมพ", "กูเกิลแมปส์", "maps"),
    ),
    PLAY_STORE(
        "com.android.vending",
        "market://search?q=",
        listOf("play store", "เพลย์สโตร์", "เพลสโตร์", "เพลย์สโตร", "google play"),
    ),

    /** The search page only — playing is [Action.PlayMedia]'s job, and "หาเพลง…ใน
     *  สปอติฟาย" asks to look, not to start music. */
    SPOTIFY(
        "com.spotify.music",
        "spotify:search:",
        listOf("สปอติฟาย", "spotify"),
    ),

    /** The web link, not `shopeeth://search`: probed on device, the custom scheme
     *  opens the home screen and drops the query, while this one lands on results
     *  both cold and warm. Searching only — nothing is added to a cart. */
    SHOPEE(
        "com.shopee.th",
        "https://shopee.co.th/search?keyword=",
        listOf("ช้อปปี้", "ช็อปปี้", "ชอปปี้", "shopee"),
    ),
}
