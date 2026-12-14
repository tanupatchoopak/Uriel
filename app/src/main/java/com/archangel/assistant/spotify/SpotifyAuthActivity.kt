package com.archangel.assistant.spotify

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import com.archangel.assistant.R
import java.util.concurrent.Executors

/**
 * Catches Spotify's redirect back into the app and finishes the login.
 *
 * A separate activity rather than an intent filter on `MainActivity`: the redirect
 * carries an authorisation code in the URL, and keeping that on a screen of its own
 * means it cannot end up in the onboarding activity's state, its recents snapshot, or a
 * future refactor of it. This activity has no UI and lives for about a second.
 */
class SpotifyAuthActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val data = intent?.data
        val code = data?.getQueryParameter("code")
        val error = data?.getQueryParameter("error")

        if (code == null) {
            // The user pressed "cancel" on Spotify's consent screen, or it failed.
            Log.d(TAG, "no code in redirect (error=$error)")
            toast(R.string.spotify_connect_failed)
            finish()
            return
        }

        // The token exchange is a network call, so it cannot run on the main thread.
        Executors.newSingleThreadExecutor().execute {
            val ok = SpotifyAuth(applicationContext).completeLogin(code)
            runOnUiThread {
                toast(if (ok) R.string.spotify_connected else R.string.spotify_connect_failed)
                finish()
            }
        }
    }

    private fun toast(message: Int) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private companion object {
        const val TAG = "SpotifyAuthActivity"
    }
}
