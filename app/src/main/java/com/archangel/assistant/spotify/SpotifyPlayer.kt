package com.archangel.assistant.spotify

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.archangel.assistant.BuildConfig
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import org.json.JSONObject

/** Why an attempt to play did not result in music, in terms the user can act on. */
internal enum class PlayFailure {
    /** No account connected, or the connection was revoked. */
    NotConnected,

    /** Nothing to play it on — Spotify is not running or is not the active device. */
    NoDevice,

    /** Spotify found nothing for the query. */
    NotFound,

    /** Network down, timeout, or Spotify refused (Premium is required to start a track). */
    Unavailable,
}

/**
 * Starts a named song playing on the user's Spotify.
 *
 * This exists because it is the only thing that works. Every on-device route was
 * measured first: `MEDIA_PLAY_FROM_SEARCH` starts no audio in Spotify, and in YouTube it
 * starts a *sponsored video* rather than the song; Spotify's `MediaSession` accepts
 * `play()` but ignores `playFromSearch` unless the caller is the system assistant. The
 * Web API is the remaining door, and unlike the others it does exactly what was asked.
 *
 * Three calls, in order — search for the track, find something to play it on, then play:
 * the middle one is the part people forget. Spotify's API plays on an *active device*,
 * and a phone whose app is closed has none, which is why the caller opens the app first.
 *
 * Every failure is typed rather than a bare false, so the assistant can say which thing
 * went wrong instead of a shrug, and the caller can still fall back to opening the song.
 */
internal class SpotifyPlayer(context: Context) {

    private val auth = SpotifyAuth(context)
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun isConnected() = auth.isConnected()

    /**
     * [onResult] fires once, on the main thread; null means it is playing.
     *
     * [ensureAppRunning] is called, on the main thread, **only if** Spotify is not
     * already a device this account knows about. Opening it unconditionally was the
     * previous behaviour and it cost twice over: the screen jumped to a search page
     * nobody asked for, and the freshly-started app then had to be waited on for
     * several seconds before it could be played to.
     */
    fun play(
        query: String,
        playlist: Boolean = false,
        ensureAppRunning: () -> Unit = {},
        onResult: (PlayFailure?) -> Unit,
    ) {
        executor.execute {
            val failure = playBlocking(query, playlist, ensureAppRunning)
            // Logged unconditionally, including success: without it a song that does not
            // play gives no clue which of the four steps gave up, and the shape of the
            // failure is exactly what tells a timing problem from a refusal.
            Log.d(TAG, "play('$query', playlist=$playlist) -> ${failure?.name ?: "playing"}")
            mainHandler.post { onResult(failure) }
        }
    }

    private fun playBlocking(
        query: String,
        playlist: Boolean,
        ensureAppRunning: () -> Unit,
    ): PlayFailure? {
        val token = auth.accessToken() ?: return PlayFailure.NotConnected

        // A playlist is not a longer list of tracks to Spotify — it is a *context* to
        // play within, sent as a different field. Getting this wrong plays one song from
        // the playlist and stops, which looks like the playlist "not working".
        val body = if (playlist) {
            playlistBody(token, query) ?: return searchFailure
        } else {
            val uri = searchTrack(token, query) ?: return searchFailure
            JSONObject().put("uris", listOf(uri).toJsonArray()).toString()
        }

        // The fast path, and the common one once Spotify has been used at all: the
        // phone is already registered, so there is nothing to launch and nothing to wait
        // for — the song simply starts.
        val device = phoneDevice(token) ?: run {
            Log.d(TAG, "phone is not a known device yet; launching Spotify")
            mainHandler.post(ensureAppRunning)
            awaitDevice(token)
        } ?: return PlayFailure.NoDevice
        val code = request(
            url = "$API/me/player/play?device_id=${Uri.encode(device)}",
            method = "PUT",
            token = token,
            body = body,
        )?.first ?: return PlayFailure.Unavailable

        Log.d(TAG, "play -> $code")
        return when {
            code in 200..299 -> null
            // 403 is what a free account gets for an on-demand track, and what a
            // restricted one gets. Either way it is not something to retry.
            code == 403 -> PlayFailure.Unavailable
            code == 404 -> PlayFailure.NoDevice
            else -> PlayFailure.Unavailable
        }
    }

    /**
     * The request body for a playlist request, or null when nothing matched.
     *
     * Two sources, tried in that order, because "เพลย์ลิสต์โปรด" is genuinely ambiguous:
     * it might be a playlist the user named "โปรด", or it might mean their Liked Songs.
     * A real playlist of that name is the more specific reading, so it wins; the liked
     * fallback only applies when the words themselves mean "the ones I like".
     *
     * Liked Songs is not a playlist and has no `context_uri` — Spotify models it as a
     * library, so it has to be fetched and sent as track URIs.
     */
    private fun playlistBody(token: String, rawQuery: String): String? {
        searchFailure = PlayFailure.NotFound

        // The model returns the user's words, framing included: "เปิดเพลย์ลิสต์โปรด"
        // arrives as "เพลย์ลิสต์โปรด". Matching that against playlist *names* would never
        // find one called "โปรด", so the framing word is stripped first.
        val query = PLAYLIST_WORDS.fold(rawQuery) { acc, word ->
            acc.replace(word, "", ignoreCase = true)
        }.trim().ifBlank { rawQuery }
        if (query != rawQuery) Log.d(TAG, "playlist name '$rawQuery' -> '$query'")

        ownedPlaylist(token, query)?.let { uri ->
            Log.d(TAG, "playlist('$query') -> $uri")
            return JSONObject().put("context_uri", uri).toString()
        }
        if (LIKED_WORDS.none { normalize(query).contains(normalize(it)) }) return null

        val uris = likedTrackUris(token) ?: return null
        if (uris.isEmpty()) return null
        Log.d(TAG, "playlist('$query') -> liked songs (${uris.size})")
        return JSONObject().put("uris", uris.toJsonArray()).toString()
    }

    /** The user's own playlists, matched by name the same way tracks are: exact, then
     *  prefix, then anything containing it. */
    private fun ownedPlaylist(token: String, query: String): String? {
        val response = request("$API/me/playlists?limit=50", "GET", token) ?: return null
        if (response.first !in 200..299) {
            // A 403 here means the connection predates the playlist scopes.
            if (response.first == 403) searchFailure = PlayFailure.NotConnected
            return null
        }
        val items = runCatching {
            JSONObject(response.second).getJSONArray("items")
        }.getOrNull() ?: return null

        val wanted = normalize(query)
        val lists = (0 until items.length()).mapNotNull { i ->
            runCatching { items.getJSONObject(i) }.getOrNull()
        }
        // Named, because "playlist not found" has two very different causes — the name
        // did not match, or the list came back empty because the connection predates the
        // playlist scopes — and only seeing what was fetched tells them apart.
        Log.d(TAG, "playlists(${lists.size}): " + lists.joinToString { it.optString("name") })
        val match = lists.firstOrNull { normalize(it.optString("name")) == wanted }
            ?: lists.firstOrNull { normalize(it.optString("name")).startsWith(wanted) }
            ?: lists.firstOrNull { normalize(it.optString("name")).contains(wanted) }
        return match?.optString("uri")?.takeIf { it.isNotBlank() }
    }

    private fun likedTrackUris(token: String): List<String>? {
        val response = request("$API/me/tracks?limit=$LIKED_LIMIT", "GET", token) ?: return null
        if (response.first !in 200..299) {
            if (response.first == 403) searchFailure = PlayFailure.NotConnected
            return null
        }
        val items = runCatching {
            JSONObject(response.second).getJSONArray("items")
        }.getOrNull() ?: return null
        return (0 until items.length()).mapNotNull { i ->
            runCatching {
                items.getJSONObject(i).getJSONObject("track").optString("uri")
            }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    }

    /** Distinguishes "Spotify has no such song" from "we could not ask", which need
     *  different answers: rephrase, versus try again later. */
    private var searchFailure: PlayFailure = PlayFailure.NotFound

    private fun searchTrack(token: String, query: String): String? {
        searchFailure = PlayFailure.Unavailable
        val response = request(
            url = "$API/search?q=${Uri.encode(query)}&type=track&limit=$SEARCH_RESULTS",
            method = "GET",
            token = token,
        ) ?: return null
        if (response.first !in 200..299) return null

        searchFailure = PlayFailure.NotFound
        val items = runCatching {
            JSONObject(response.second).getJSONObject("tracks").getJSONArray("items")
        }.getOrNull() ?: return null
        if (items.length() == 0) return null

        val track = bestMatch(items, query)
        // The chosen track is logged by name, not just by URI. Every wrong-song bug in
        // this feature's history looked identical to a right-song one until something
        // printed what was actually picked.
        val artist = runCatching {
            track.getJSONArray("artists").getJSONObject(0).optString("name")
        }.getOrDefault("")
        Log.d(TAG, "search('$query') -> '${track.optString("name")}' by '$artist'")
        return track.optString("uri").takeIf { it.isNotBlank() }
    }

    /**
     * Picks the result whose title actually matches, rather than trusting rank order.
     *
     * Spotify's top hit is not always the song asked for: searching "แสงสุดท้าย"
     * returned "เสี้ยววินาที" first — same artist, different song — which played
     * perfectly and looked like a bug in this app. Ranking is tuned for browsing, and a
     * spoken request is not browsing: the user named one song and expects that one.
     *
     * Exact title first, then a title that starts with what was said (which catches the
     * remaster and live-version suffixes), then rank order as the last resort.
     */
    private fun bestMatch(items: org.json.JSONArray, query: String): JSONObject {
        val wanted = normalize(query)
        val tracks = (0 until items.length()).map { items.getJSONObject(it) }
        return tracks.firstOrNull { normalize(it.optString("name")) == wanted }
            ?: tracks.firstOrNull { normalize(it.optString("name")).startsWith(wanted) }
            ?: tracks.first()
    }

    /** Spacing and case vary between how a name is spoken and how it is catalogued. */
    private fun normalize(text: String) = text.lowercase().filterNot { it.isWhitespace() }

    /**
     * Waits for a device to exist, because the caller has just launched Spotify and it
     * does not register with Spotify's servers the instant its window appears.
     *
     * Asking once fails almost every time the app was closed — measured: the first
     * lookup after a cold start returns an empty device list, and the song silently
     * does not play. Retrying for a few seconds is the difference between the feature
     * working and appearing to do nothing.
     */
    private fun awaitDevice(token: String): String? {
        // This phone wins, always. Deferring to whatever was "already playing" was tried
        // and removed within one test: the thing playing elsewhere was a laptop *this
        // feature had just sent music to*, so every subsequent request went there too —
        // a loop of its own making. The user is holding the phone and talking to it;
        // moving playback elsewhere is a thing Spotify itself does well.
        repeat(DEVICE_ATTEMPTS) { attempt ->
            phoneDevice(token)?.let { return it }
            Log.d(TAG, "phone not registered yet (${(attempt + 1) * DEVICE_WAIT_MS}ms)")
            Thread.sleep(DEVICE_WAIT_MS)
        }
        // No phone after the wait: better to play somewhere than nowhere.
        return activeDevice(token)
    }

    /**
     * This phone, by device type.
     *
     * Preferring it over whatever Spotify calls "active" is the whole point: a laptop
     * left signed in stays `is_active` indefinitely with nothing playing, so asking the
     * phone for a song sent it to the laptop — `play -> 204`, and silence here. Worse,
     * finding that device immediately meant the wait for the phone to register never
     * happened.
     */
    private fun phoneDevice(token: String): String? {
        val response = request("$API/me/player/devices", "GET", token) ?: return null
        if (response.first !in 200..299) return null
        val devices = runCatching {
            JSONObject(response.second).getJSONArray("devices")
        }.getOrNull() ?: return null

        for (i in 0 until devices.length()) {
            val device = devices.getJSONObject(i)
            if (!device.optString("type").equals("Smartphone", ignoreCase = true)) continue
            val id = device.optString("id").takeIf { it.isNotBlank() } ?: continue
            Log.d(TAG, "using phone '${device.optString("name")}'")
            return id
        }
        return null
    }

    /** Last resort when no phone has registered: whatever Spotify considers active,
     *  else any unrestricted device. See [awaitDevice] for why this is not preferred. */
    private var fallbackName: String = ""

    private fun activeDevice(token: String): String? {
        val response = request("$API/me/player/devices", "GET", token) ?: return null
        if (response.first !in 200..299) return null
        val devices = runCatching {
            JSONObject(response.second).getJSONArray("devices")
        }.getOrNull() ?: return null

        // Logged by name, because "which device" is the difference between music and
        // silence: the API accepts a play command aimed at a registered-but-absent
        // device (an old desktop, a closed web player) with a 2xx and simply does
        // nothing audible. That looked exactly like a broken playlist feature.
        val all = (0 until devices.length()).map { devices.getJSONObject(it) }
        Log.d(
            TAG,
            "devices: " + all.joinToString { d ->
                "${d.optString("name")}/${d.optString("type")}" +
                    (if (d.optBoolean("is_active")) "*" else "")
            }.ifEmpty { "(none)" },
        )

        var fallback: String? = null
        for (device in all) {
            val id = device.optString("id").takeIf { it.isNotBlank() } ?: continue
            if (device.optBoolean("is_active")) {
                Log.d(TAG, "using active device '${device.optString("name")}'")
                return id
            }
            if (fallback == null && !device.optBoolean("is_restricted")) {
                fallback = id
                fallbackName = device.optString("name")
            }
        }
        if (fallback != null) Log.d(TAG, "no active device; using '$fallbackName'")
        return fallback
    }

    /** Returns status code and body, or null if the call could not be made at all. */
    private fun request(
        url: String,
        method: String,
        token: String,
        body: String? = null,
    ): Pair<Int, String>? = runCatching {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        body?.let { OutputStreamWriter(connection.outputStream).use { w -> w.write(it) } }
        val code = connection.responseCode
        // A successful play returns 204 with no body, so an empty read is not an error.
        val text = runCatching {
            (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
        }.getOrDefault("")
        connection.disconnect()
        if (code !in 200..299) Log.w(TAG, "$method ${url.substringBefore('?')} -> $code $text")
        code to text
    }.onFailure { Log.w(TAG, "$method failed", it) }.getOrNull()

    private fun List<String>.toJsonArray() = org.json.JSONArray().also { array ->
        forEach { array.put(it) }
    }

    internal companion object {
        const val TAG = "SpotifyPlayer"
        private const val REAL_API = "https://api.spotify.com/v1"

        /**
         * A host that cannot resolve, by RFC 2606 — `.invalid` is reserved precisely so
         * that it never exists. Pointing at it produces the same `UnknownHostException`
         * a phone with no network produces, so the offline path can be exercised without
         * taking anyone's connection away. That matters here: the development machine
         * tethers from this very phone.
         */
        private const val OFFLINE_API = "https://offline.invalid/v1"

        /** Debug-only, set from the DEBUG_OFFLINE broadcast. */
        @Volatile
        var simulateOffline = false

        val API: String
            get() = if (BuildConfig.DEBUG && simulateOffline) OFFLINE_API else REAL_API
        const val TIMEOUT_MS = 12_000

        /** ~6s of waiting for a freshly-launched Spotify to register itself. The turn
         *  watchdog fires at 20s, so this stays comfortably inside one turn. */
        const val DEVICE_ATTEMPTS = 6
        const val DEVICE_WAIT_MS = 1_000L

        /** Enough to look past a mis-ranked top hit without weighing a long list. */
        const val SEARCH_RESULTS = 8

        /** Framing, not name: stripped before matching against real playlist names. */
        val PLAYLIST_WORDS = listOf("เพลย์ลิสต์", "เพลยลิสต์", "playlist", "รายการเพลง")

        /** Words that mean "the songs I like" rather than a playlist of that name. */
        val LIKED_WORDS =
            listOf("โปรด", "ที่ชอบ", "ที่ถูกใจ", "ถูกใจ", "ชื่นชอบ", "favourite", "favorite", "liked")

        /** Spotify's own maximum for this endpoint. Playing the 50 most recently liked
         *  songs is what a person means by "play my liked songs" far more often than
         *  paging their entire library would be. */
        const val LIKED_LIMIT = 50
    }
}
