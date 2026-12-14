package com.archangel.assistant.command

/** Enough to know the sentence is about music at all. */
private val MUSIC_WORDS = listOf("เพลง", "เพลย์ลิสต์", "playlist", "อัลบั้ม", "song", "music")

/** Longest first, so "เปิดเพลย์ลิสต์" is not swallowed by "เปิด". */
private val LEAD_PHRASES = listOf(
    "เปิดเพลย์ลิสต์", "เล่นเพลย์ลิสต์", "ฟังเพลย์ลิสต์", "ขอเพลย์ลิสต์",
    "เปิดเพลยลิสต์", "เล่นเพลยลิสต์", "เปิดรายการเพลง", "เปิดอัลบั้ม",
    // Plain music leads too, so "เปิดเพลงที่ถูกใจ" reduces to "ที่ถูกใจ" — which is
    // what says *which* collection — rather than keeping the framing and matching
    // nothing. The longest matching lead wins, so these never shadow the playlist ones.
    "เปิดเพลงของ", "เล่นเพลงของ", "ฟังเพลงของ", "ขอเพลงของ",
    "เปิดเพลง", "เล่นเพลง", "ฟังเพลง", "ขอเพลง",
    // The Thai speech recognizer sometimes transliterates "playlist" as the English
    // loanword instead of "เพลย์ลิสต์", producing a mixed-language lead like "เปิด
    // playlist ...". Without these, nameFrom() found no matching prefix and fell back
    // to the *entire* raw command (verb included) as the search query — measured on
    // device: "เปิด playlist โหลด" searched Spotify for "เปิด  โหลด".
    "เปิด playlist", "เล่น playlist", "ฟัง playlist", "ขอ playlist",
    "open playlist", "play playlist", "playlist",
)

/**
 * Ways of naming a *collection* without using the word "playlist": "เปิดเพลงที่ถูกใจ" is
 * a request for the songs the user has liked, not for a song called "ถูกใจ".
 *
 * These matter because the model cannot tell: with no title in the sentence its honest
 * answer is `APP: Spotify` — open the music app — which is what it was told to do and
 * is not what the user meant.
 */
private val LIKED_PHRASES = listOf("ที่ถูกใจ", "ที่ชอบ", "ชื่นชอบ", "เพลงโปรด", "liked", "favourite", "favorite")

/** Words that mean the user wants a whole playlist rather than one song. */
private val PLAYLIST_WORDS = listOf("เพลย์ลิสต์", "เพลยลิสต์", "playlist", "รายการเพลง", "อัลบั้ม")

/**
 * Decides whether a music request is for a track or a playlist.
 *
 * Read from the **raw command**, never from the model's output, for the same reason the
 * LINE-versus-SMS choice is: the model returns the *name* the user asked for, with the
 * framing stripped, so "เปิดเพลย์ลิสต์โปรด" and "เปิดเพลงโปรด" both arrive as "โปรด".
 * Only what the user actually said distinguishes them, and doing it here means the
 * keyword path and the model path cannot disagree.
 */
internal object PlayIntent {

    /**
     * The playlist name as the user actually said it, with the framing removed.
     *
     * Preferred over the model's payload for playlists because a playlist name is a
     * proper noun and the model rewrites unfamiliar ones: "เปิดเพลย์ลิสต์เจป็อป" came
     * back as "เจแปน", which matches nothing. Song titles are different — there the
     * model's cleanup usually helps — so this is used only for playlists.
     *
     * Returns null when nothing is left after stripping, so the caller keeps whatever
     * the model produced rather than searching for an empty name.
     */
    fun nameFrom(rawCommand: String): String? {
        val normalized = CommandText.normalize(rawCommand)
        val lead = LEAD_PHRASES.map(CommandText::normalize)
            .filter { normalized.startsWith(it) }
            .maxByOrNull { it.length }
            ?: return null
        return normalized.removePrefix(lead).trim().takeIf { it.isNotBlank() }
    }

    fun kindOf(rawCommand: String): Action.PlayMedia.Kind {
        val normalized = CommandText.normalize(rawCommand)
        val collection = (PLAYLIST_WORDS + LIKED_PHRASES)
            .any { normalized.contains(CommandText.normalize(it)) }
        return if (collection) Action.PlayMedia.Kind.Playlist else Action.PlayMedia.Kind.Track
    }

    /** Whether this is a music request at all — used to catch the case where the model
     *  answered `APP: <music app>` because no song was named. */
    fun isMusicRequest(rawCommand: String): Boolean {
        val normalized = CommandText.normalize(rawCommand)
        return MUSIC_WORDS.any { normalized.contains(CommandText.normalize(it)) }
    }
}
