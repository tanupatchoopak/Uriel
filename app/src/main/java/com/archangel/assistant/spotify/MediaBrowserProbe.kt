package com.archangel.assistant.spotify

import android.content.ComponentName
import android.content.Context
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Tries the mechanism Google Assistant actually uses to play a named song in another
 * app: connect to that app's [MediaBrowser] service, take its session token, and send
 * `playFromSearch`.
 *
 * Worth trying because the Android documentation is explicit that **this API is not
 * privileged** — any app may connect. What gates it is the *media app's own* check
 * inside `onGetRoot`, which Google's docs invite media apps to restrict to a list of
 * package names and signing certificates, Assistant's among them. So the question is not
 * "are we allowed by Android" but "does Spotify's list include us", and that is a
 * question only the device can answer.
 *
 * If it connects, this route beats the Web API outright: no OAuth, no Premium
 * requirement, no network round trip of our own. If `onGetRoot` refuses, the connection
 * fails and we learn that definitively instead of guessing.
 */
internal class MediaBrowserProbe(private val context: Context) {

    private val handler = Handler(Looper.getMainLooper())
    private var browser: MediaBrowser? = null

    /** Connects, reports what happened, and — if allowed in — asks for [query]. */
    fun run(service: String, query: String) {
        val component = ComponentName(SPOTIFY_PACKAGE, service)
        val callback = object : MediaBrowser.ConnectionCallback() {
            override fun onConnected() {
                val token = browser?.sessionToken
                Log.d(TAG, "CONNECTED to ${component.shortClassName}; token=${token != null}")
                if (token == null) return

                val controller = MediaController(context, token)
                val before = controller.playbackState?.state
                runCatching { controller.transportControls.playFromSearch(query, null) }
                    .onFailure { Log.w(TAG, "playFromSearch threw", it) }

                // The app is allowed several seconds to react; a refusal shows up as the
                // state simply never changing, which is indistinguishable from "ignored"
                // without waiting.
                handler.postDelayed({
                    Log.d(
                        TAG,
                        "after playFromSearch('$query'): $before -> " +
                            "${controller.playbackState?.state} " +
                            "'${controller.metadata?.description?.title}'",
                    )
                    disconnect()
                }, SETTLE_MS)
            }

            override fun onConnectionFailed() {
                // This is what a package not on the allowlist looks like.
                Log.d(TAG, "CONNECTION FAILED to ${component.shortClassName}")
                disconnect()
            }

            override fun onConnectionSuspended() {
                Log.d(TAG, "connection suspended")
            }
        }

        disconnect()
        browser = MediaBrowser(context, component, callback, null).also { it.connect() }
    }

    private fun disconnect() {
        runCatching { browser?.disconnect() }
        browser = null
    }

    private companion object {
        const val TAG = "MediaBrowserProbe"
        const val SPOTIFY_PACKAGE = "com.spotify.music"
        const val SETTLE_MS = 6_000L
    }
}
