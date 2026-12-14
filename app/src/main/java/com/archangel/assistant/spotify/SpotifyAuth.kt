package com.archangel.assistant.spotify

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.archangel.assistant.BuildConfig
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import org.json.JSONObject

/**
 * Holds the user's Spotify authorisation, so playback can actually be commanded.
 *
 * This is the one part of Archangel that talks to a server during normal use, and it is
 * here only because every offline route was measured and rejected — no Intent starts a
 * chosen song, and Spotify's `MediaSession` ignores `playFromSearch` from an app that is
 * not the system assistant. Streaming music needs the network anyway, so the dependency
 * is real but not new *for this feature*. Everything else in the app stays offline, and
 * when this fails for any reason the caller falls back to opening the song for a tap.
 *
 * **PKCE, no client secret.** A sideloaded APK cannot keep a secret — anyone can unzip
 * it — so the flow is the one designed for exactly that: a random verifier is generated
 * per attempt, only its SHA-256 hash travels in the authorize URL, and the verifier is
 * presented at token exchange to prove the same app finished what it started.
 */
internal class SpotifyAuth(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether the user has connected an account. Read fresh: they can disconnect. */
    fun isConnected(): Boolean = prefs.getString(KEY_REFRESH, null) != null

    fun isConfigured(): Boolean = BuildConfig.SPOTIFY_CLIENT_ID.isNotBlank()

    /** The URL to send the user to, having stashed the verifier this attempt will need. */
    fun authorizeUrl(): String {
        val verifier = randomVerifier()
        prefs.edit().putString(KEY_VERIFIER, verifier).apply()
        return Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", BuildConfig.SPOTIFY_CLIENT_ID)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challengeFor(verifier))
            .appendQueryParameter("scope", SCOPES)
            .build()
            .toString()
    }

    /** Exchanges the redirect's `code` for tokens. Blocking — call off the main thread. */
    fun completeLogin(code: String): Boolean {
        val verifier = prefs.getString(KEY_VERIFIER, null) ?: return false
        val body = "grant_type=authorization_code" +
            "&code=${Uri.encode(code)}" +
            "&redirect_uri=${Uri.encode(REDIRECT_URI)}" +
            "&client_id=${Uri.encode(BuildConfig.SPOTIFY_CLIENT_ID)}" +
            "&code_verifier=${Uri.encode(verifier)}"
        val json = postToken(body) ?: return false
        prefs.edit().remove(KEY_VERIFIER).apply()
        store(json)
        return true
    }

    /**
     * A usable access token, refreshing if the stored one has expired. Blocking.
     *
     * Refreshed a minute early rather than on expiry: a token that dies between this
     * check and the play call would surface as a mysterious failure to play.
     */
    fun accessToken(): String? {
        val current = prefs.getString(KEY_ACCESS, null)
        val expiry = prefs.getLong(KEY_EXPIRY, 0L)
        if (current != null && System.currentTimeMillis() < expiry - EXPIRY_MARGIN_MS) return current

        val refresh = prefs.getString(KEY_REFRESH, null) ?: return null
        val body = "grant_type=refresh_token" +
            "&refresh_token=${Uri.encode(refresh)}" +
            "&client_id=${Uri.encode(BuildConfig.SPOTIFY_CLIENT_ID)}"
        val json = postToken(body) ?: return null
        store(json)
        return prefs.getString(KEY_ACCESS, null)
    }

    fun disconnect() = prefs.edit().clear().apply()

    private fun store(json: JSONObject) {
        prefs.edit().apply {
            putString(KEY_ACCESS, json.optString("access_token"))
            // A refresh response may omit the refresh token, meaning "keep the old one".
            json.optString("refresh_token").takeIf { it.isNotBlank() }
                ?.let { putString(KEY_REFRESH, it) }
            putLong(KEY_EXPIRY, System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000)
        }.apply()
    }

    private fun postToken(body: String): JSONObject? = runCatching {
        val connection = (URL(TOKEN_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        OutputStreamWriter(connection.outputStream).use { it.write(body) }
        val ok = connection.responseCode in 200..299
        val text = (if (ok) connection.inputStream else connection.errorStream)
            .bufferedReader().use { it.readText() }
        connection.disconnect()
        if (!ok) {
            // The body carries Spotify's own reason ("invalid_grant" and friends), which
            // is the difference between "reconnect" and "something else is wrong".
            Log.w(TAG, "token request failed ${connection.responseCode}: $text")
            null
        } else {
            JSONObject(text)
        }
    }.onFailure { Log.w(TAG, "token request threw", it) }.getOrNull()

    private fun randomVerifier(): String {
        val bytes = ByteArray(64).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(bytes, URL_SAFE_NO_PADDING)
    }

    private fun challengeFor(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())
        return Base64.encodeToString(digest, URL_SAFE_NO_PADDING)
    }

    companion object {
        /** Must match the redirect URI registered in the Spotify dashboard exactly. */
        const val REDIRECT_URI = "archangel://spotify"

        private const val TAG = "SpotifyAuth"
        private const val PREFS = "spotify_auth"
        private const val KEY_ACCESS = "access_token"
        private const val KEY_REFRESH = "refresh_token"
        private const val KEY_EXPIRY = "expires_at"
        private const val KEY_VERIFIER = "pkce_verifier"
        private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
        private const val TIMEOUT_MS = 15_000

        /**
         * Only what playing what was asked for needs: control playback, see the devices,
         * and read the playlists to look a name up in. No profile, no listening history,
         * no write access to anything.
         *
         * Changing this list invalidates nothing automatically — an existing connection
         * keeps its old, narrower grant and starts returning 403 on the new endpoints.
         * Reconnecting is what picks the additions up.
         */
        private const val SCOPES = "user-modify-playback-state user-read-playback-state " +
            "playlist-read-private playlist-read-collaborative user-library-read"

        private const val EXPIRY_MARGIN_MS = 60_000L
        private const val URL_SAFE_NO_PADDING =
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
    }
}
