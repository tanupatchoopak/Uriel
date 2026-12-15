package com.archangel.assistant.command

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import com.archangel.assistant.R
import com.archangel.assistant.apps.AppsRepository
import com.archangel.assistant.apps.LaunchableApp
import com.archangel.assistant.contacts.ContactTarget
import com.archangel.assistant.spotify.PlayFailure
import com.archangel.assistant.spotify.SpotifyPlayer
import com.archangel.assistant.util.logPrivate
import com.archangel.assistant.voice.VoiceOutputManager

/**
 * Dispatches a parsed [Action] to whatever performs it, speaking a confirmation
 * (or failure) through [VoiceOutputManager]. Phase 1 only handles [Action.OpenApp]
 * and [Action.Unrecognized]; Phase 3 will add branches here for in-app actions
 * (accessibility-tree taps/typing, or Intent-based deep actions) without touching
 * [ActionParser] or the callers below.
 */
class ActionExecutor(
    private val context: Context,
    private val appsRepository: AppsRepository,
    private val voiceOutputManager: VoiceOutputManager,
    private val actionParser: ActionParser,
) {

    /**
     * Parses [rawCommand] then executes the result.
     *
     * [onComplete] fires once the turn is fully finished — after the spoken response
     * has actually played, not when this method returns. Callers must wait for it
     * before releasing turn-scoped resources: [ActionParser] may take seconds (an
     * on-device LLM does), and
     * [com.archangel.assistant.service.OverlayService] resumes the wake-word listener
     * on teardown, so tearing down early leaves the microphone live while
     * text-to-speech is still talking — the assistant then hears itself.
     * It receives the [Action] that ran, so callers can vary teardown by outcome.
     *
     * [alternates] are the speech recognizer's lower-ranked guesses for the same
     * utterance, most likely first. They are retry material, not parsed themselves:
     * used only when [rawCommand]'s own parse resolves to a playlist/liked-songs
     * search that Spotify reports as not found, since the right word sometimes lands
     * one rank down rather than at the top — see [playMedia].
     *
     * [onParsed] fires as soon as the command is understood, before anything runs or is
     * spoken — so a caller can put an answer on screen while it is being read out,
     * rather than only once the voice has finished.
     */
    fun execute(
        rawCommand: String,
        alternates: List<String> = emptyList(),
        onParsed: ((Action) -> Unit)? = null,
        onComplete: ((Action) -> Unit)? = null,
    ) {
        logPrivate(TAG) { "command: '$rawCommand'" }
        lastCommand = rawCommand
        actionParser.parse(rawCommand) { action ->
            onParsed?.invoke(action)
            execute(action, alternates, onComplete)
        }
    }

    /** Only ever read back into a debug log line, to tie a result to the words that
     *  produced it. Turns are strictly sequential — [execute] is called from the
     *  service's single turn at a time — so this cannot interleave. */
    private var lastCommand: String = ""

    /** Executes an already-parsed [Action]. See [execute] for [onComplete]'s and
     *  [alternates]'s contracts. */
    fun execute(action: Action, alternates: List<String> = emptyList(), onComplete: ((Action) -> Unit)? = null) {
        // The type alone says which branch ran and is safe to keep in release; the
        // action's own toString carries the message body, the place, and the answer.
        Log.d(TAG, "action: ${action::class.simpleName}")
        // Command and result on one line. Reading them from separate log lines is only
        // safe when nothing else is driving the assistant, and that assumption broke the
        // moment the phone's owner used it while a test was running: the newest
        // "detail:" line belonged to their turn, not the one under test, and it looked
        // exactly like a wrong-contact bug. One line cannot be mismatched.
        logPrivate(TAG) { "  detail: '$lastCommand' -> $action" }
        val done: () -> Unit = { onComplete?.invoke(action) }
        when (action) {
            is Action.OpenApp -> openApp(action.app, done)
            is Action.Speak -> voiceOutputManager.speak(action.text, done)
            is Action.Navigate -> navigate(action.place, done)
            is Action.WebSearch -> webSearch(action.query, done)
            is Action.SearchInApp -> searchInApp(action.app, action.query, done)
            is Action.OpenSystemScreen -> openSystemScreen(action.screen, done)
            is Action.Dial -> dial(action.target, done)
            is Action.ComposeSms -> composeSms(action.target, action.body, done)
            is Action.ShareToLine -> shareToLine(action.recipient, action.body, done)
            is Action.PlayMedia -> playMedia(action.query, action.kind, alternates, done)
            is Action.SetAlarm -> setAlarm(action.hour, action.minute, done)
            is Action.Failed -> voiceOutputManager.speak(failureMessage(action), done)
            is Action.Unrecognized ->
                voiceOutputManager.speak(context.getString(R.string.app_not_found), done)
        }
    }

    /**
     * Opens the dialer with the number filled in — [Intent.ACTION_DIAL], never
     * `ACTION_CALL`.
     *
     * The user still has to press the call button, which is the entire safety model of
     * this phase: it makes a misheard wake word, a mis-parsed command or a wrongly
     * matched contact cost nothing, because the name and number are on screen before
     * anything happens. `ACTION_CALL` would make each of those a real call to a real
     * person. It would also need the `CALL_PHONE` permission, which this app
     * deliberately does not hold.
     */
    private fun dial(target: ContactTarget, onDone: () -> Unit) {
        val opened = launch(
            Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", target.phoneNumber, null))
        )
        val message =
            if (opened) context.getString(R.string.dial_prepared, target.displayName)
            else context.getString(R.string.dial_failed)
        voiceOutputManager.speak(message, onDone)
    }

    private fun composeSms(target: ContactTarget, body: String, onDone: () -> Unit) {
        val opened = launch(
            Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", target.phoneNumber, null))
                .putExtra("sms_body", body)
                .putExtra(Intent.EXTRA_TEXT, body)
        )
        val message =
            if (opened) context.getString(R.string.sms_prepared, target.displayName)
            else context.getString(R.string.sms_failed)
        voiceOutputManager.speak(message, onDone)
    }

    /**
     * Opens the music the user asked for, on that song, one tap from playing.
     *
     * **Auto-playing a named song is not achievable here, and every route was measured
     * rather than assumed.** Recorded so it is not retried blind:
     *
     * - `MEDIA_PLAY_FROM_SEARCH` opens a screen. Spotify, YouTube Music, SoundCloud and
     *   JOOX start no audio at all, with any `EXTRA_MEDIA_FOCUS`, with the artist, and
     *   whether package-targeted or system-resolved.
     * - **YouTube does start audio, and that is the trap.** It opens the search results
     *   and autoplays whatever sits on top — which is frequently a *sponsored video*:
     *   asked for "ยาพิษ บอดี้สแลม" it played "D GERRARD - พระจันทร์เต็มดวง", labelled
     *   ได้รับการสนับสนุน, while the real Bodyslam track sat unplayed underneath. It
     *   happens to play the right thing when no ad is served, so a stream counter reads
     *   as success. Unpredictably playing an advert instead of the requested song is
     *   worse than predictably not playing.
     * - Spotify's `MediaSession` accepts `play()` but ignores `playFromSearch` — three
     *   sends over six seconds left it PAUSED, and mid-playback it did not change track,
     *   though it *advertises* `ACTION_PLAY_FROM_SEARCH`. The refusal is about who is
     *   asking: the system assistant is exempt via `MEDIA_CONTENT_CONTROL`, which is
     *   `signature|privileged` and cannot be granted to a sideloaded app at all.
     *
     * So this lands on the right song and stops, which is the honest and repeatable
     * outcome — and the same prepare-only shape as the rest of the phase.
     */
    private val spotifyPlayer = SpotifyPlayer(context)

    /**
     * Creates the alarm outright rather than opening the clock with it filled in.
     *
     * `EXTRA_SKIP_UI` is the whole difference between this and what the app did before:
     * without it the clock app appears and waits for a save that the user, who is
     * usually not looking at the screen, never gives. The permission for this
     * (`SET_ALARM`) has been in the manifest since Phase 3 and was never used.
     */
    private fun setAlarm(hour: Int, minute: Int, onDone: () -> Unit) {
        val opened = launch(
            Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        )
        // Spoken, not "%02d:%02d": the TTS voice reads "06:30" as four bare digits.
        val time = ThaiTime.describe(hour, minute)
        val message =
            if (opened) context.getString(R.string.alarm_set, time)
            else context.getString(R.string.alarm_failed)
        voiceOutputManager.speak(message, onDone)
    }

    private fun playMedia(
        query: String?,
        kind: Action.PlayMedia.Kind,
        alternates: List<String>,
        onDone: () -> Unit,
    ) {
        if (query.isNullOrBlank()) {
            val opened = context.packageManager.getLaunchIntentForPackage(MUSIC_PACKAGE)
                ?.let { launch(it) } == true
            voiceOutputManager.speak(
                context.getString(if (opened) R.string.play_opened else R.string.play_failed),
                onDone,
            )
            return
        }

        // Opens Spotify on the song. Needed as the whole answer when no account is
        // connected, as the fallback when playback fails, and as the way to get Spotify
        // running when it is not — but *not* on the happy path, where the song just
        // starts and the screen has no reason to move.
        var openedSongPage = false
        val openSongPage = {
            openedSongPage = true
            launch(
                Intent(Intent.ACTION_VIEW, Uri.parse(SPOTIFY_SEARCH_URL + Uri.encode(query)))
                    .setPackage(MUSIC_PACKAGE)
            )
        }

        if (!spotifyPlayer.isConnected()) {
            if (openSongPage()) {
                voiceOutputManager.speak(context.getString(R.string.play_prepared, query), onDone)
            } else {
                // No music app at all is still a question worth answering, just not by
                // playing anything.
                webSearch(query, onDone)
            }
            return
        }

        val wantsPlaylist = kind == Action.PlayMedia.Kind.Playlist

        // Retry material for a playlist/liked-songs search that comes back not-found:
        // each lower-ranked recognizer alternative, put through the same framing-strip
        // as the primary query. Measured on device: asked for "เพลย์ลิสต์โปรด", the top
        // hypothesis mangled "โปรด" into an English-sounding "โหลด"/"sports", but the
        // correct word was sitting in the third alternative the whole time. Track search
        // is not retried this way — its own bestMatch() prefix fallback already tolerates
        // a slightly-off title, so retrying would just repeat the same search cosmetically.
        val retryQueries = if (wantsPlaylist) {
            alternates.map { PlayIntent.nameFrom(it) ?: it }
                .filter { it.isNotBlank() && !it.equals(query, ignoreCase = true) }
                .distinct()
        } else {
            emptyList()
        }

        fun attempt(candidate: String, remaining: List<String>) {
            spotifyPlayer.play(candidate, wantsPlaylist, ensureAppRunning = { openSongPage() }) { failure ->
                if (failure == PlayFailure.NotFound && remaining.isNotEmpty()) {
                    Log.d(TAG, "playlist '$candidate' not found; trying next alternative")
                    attempt(remaining.first(), remaining.drop(1))
                    return@play
                }
                // Anything that went wrong still leaves the user somewhere useful, even
                // if the fast path meant Spotify was never brought forward.
                if (failure != null && !openedSongPage) openSongPage()
                val message = when (failure) {
                    null -> context.getString(R.string.play_playing, candidate)
                    // Naming the right kind of thing matters when nothing was found: the
                    // user hears whether their *playlist* or their *song* is missing.
                    // Reports what they actually said, not the last alternative tried.
                    PlayFailure.NotFound -> context.getString(
                        if (wantsPlaylist) R.string.play_playlist_not_found
                        else R.string.play_not_found,
                        query,
                    )
                    PlayFailure.NoDevice -> context.getString(R.string.play_no_device)
                    // Not connected, offline, or Spotify refused: the song is on screen
                    // regardless, so say the honest thing rather than naming a cause the
                    // user cannot act on.
                    PlayFailure.NotConnected, PlayFailure.Unavailable ->
                        context.getString(R.string.play_prepared, candidate)
                }
                voiceOutputManager.speak(message, onDone)
            }
        }

        attempt(query, retryQueries)
    }

    /**
     * Opens LINE with the text ready and lets the user choose the recipient, because
     * LINE's URL scheme can carry text or address a person but never both.
     */
    private fun shareToLine(recipient: String?, body: String, onDone: () -> Unit) {
        val opened = launch(
            Intent(Intent.ACTION_VIEW, Uri.parse(LINE_SHARE_URL + Uri.encode(body)))
                .setPackage(LINE_PACKAGE)
        ) || launch(
            // LINE missing or unable to handle it: the system share sheet still gets
            // the text to whichever messaging app the user does have.
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body),
                null,
            )
        )
        val message = when {
            !opened -> context.getString(R.string.line_not_installed)
            // Naming the person confirms the assistant heard it, which matters most
            // precisely when it cannot act on it — a LINE-only friend is invisible to
            // the address book, so this is the only acknowledgement the user gets.
            recipient != null -> context.getString(R.string.line_prepared_for, recipient)
            else -> context.getString(R.string.line_prepared)
        }
        voiceOutputManager.speak(message, onDone)
    }

    private fun failureMessage(failure: Action.Failed): String = when (failure.reason) {
        // Echoes the name back, because when speech recognition mishears it, hearing
        // the misheard word is what tells the user what actually went wrong.
        FailureReason.ContactNotFound ->
            context.getString(R.string.contact_not_found, failure.subject)
        // Never "not found" for this — that would send the user hunting through their
        // address book for a contact that is right there.
        FailureReason.ContactsPermissionDenied ->
            context.getString(R.string.contacts_permission_needed)
    }

    /**
     * Shows [place] on a map. `geo:` rather than `google.navigation:` — the latter
     * starts turn-by-turn guidance immediately, which is a lot to inflict on someone
     * whose phone merely misheard them.
     */
    private fun navigate(place: String, onDone: () -> Unit) {
        val shown = launch(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place))))
        if (shown) {
            voiceOutputManager.speak(context.getString(R.string.navigate_prepared, place), onDone)
        } else {
            // No map handler: searching the place name is still useful, so degrade into
            // the other action rather than giving up.
            voiceOutputManager.speak(context.getString(R.string.navigate_fallback_web, place)) {
                webSearch(place, onDone)
            }
        }
    }

    /**
     * Opens [app] on its own results for [query]. Pinned to the app's package so the
     * link cannot be taken by a browser — YouTube's is an https URL any browser accepts,
     * and the user asked for the app. If the app is missing, a web search for the same
     * words is still useful, so this degrades rather than failing, as [navigate] does.
     */
    private fun searchInApp(app: SearchApp, query: String, onDone: () -> Unit) {
        val opened = launch(
            Intent(Intent.ACTION_VIEW, Uri.parse(app.searchUriPrefix + Uri.encode(query)))
                .setPackage(app.packageName)
        )
        if (opened) {
            val name = context.getString(app.labelRes())
            voiceOutputManager.speak(context.getString(R.string.search_in_app_prepared, query, name), onDone)
        } else {
            webSearch(query, onDone)
        }
    }

    private fun webSearch(query: String, onDone: () -> Unit) {
        val searched = launch(
            Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, query)
        ) || launch(
            Intent(Intent.ACTION_VIEW, Uri.parse(GOOGLE_SEARCH_URL + Uri.encode(query)))
        )
        val message =
            if (searched) context.getString(R.string.search_prepared, query)
            else context.getString(R.string.search_failed)
        voiceOutputManager.speak(message, onDone)
    }

    private fun openSystemScreen(screen: SystemScreen, onDone: () -> Unit) {
        val name = context.getString(screen.labelRes())
        if (launch(Intent(screen.settingsAction()))) {
            // Deliberately "opened the settings screen", never "turned it on" — apps
            // cannot toggle these, and the user is usually not looking at the phone.
            voiceOutputManager.speak(context.getString(R.string.system_screen_prepared, name), onDone)
            return
        }
        // Some of these actions vary by OEM build; the settings home is always there.
        launch(Intent(Settings.ACTION_SETTINGS))
        voiceOutputManager.speak(context.getString(R.string.system_screen_fallback), onDone)
    }

    /**
     * Starts [intent], reporting whether anything handled it.
     *
     * Catches rather than pre-checking with `resolveActivity()`: the check is subject to
     * package-visibility rules and is a separate code path that can disagree with the
     * launch, and only the catch survives a handler disappearing in between.
     */
    private fun launch(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "no handler for ${intent.action}", e)
        false
    }

    private fun SystemScreen.settingsAction(): String = when (this) {
        SystemScreen.WIFI -> Settings.ACTION_WIFI_SETTINGS
        SystemScreen.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
        SystemScreen.MOBILE_DATA -> Settings.ACTION_DATA_ROAMING_SETTINGS
        SystemScreen.AIRPLANE -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
        SystemScreen.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
        SystemScreen.SOUND -> Settings.ACTION_SOUND_SETTINGS
        SystemScreen.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
        SystemScreen.BATTERY -> Intent.ACTION_POWER_USAGE_SUMMARY
        SystemScreen.ALARMS -> AlarmClock.ACTION_SHOW_ALARMS
    }

    /** Screen names stay in strings.xml so [SystemScreen] itself has no Thai copy in it
     *  and remains unit-testable as plain data. */
    private fun SearchApp.labelRes(): Int = when (this) {
        SearchApp.YOUTUBE -> R.string.search_app_youtube
        SearchApp.MAPS -> R.string.search_app_maps
        SearchApp.PLAY_STORE -> R.string.search_app_play_store
        SearchApp.SPOTIFY -> R.string.search_app_spotify
        SearchApp.SHOPEE -> R.string.search_app_shopee
    }

    private fun SystemScreen.labelRes(): Int = when (this) {
        SystemScreen.WIFI -> R.string.system_screen_wifi
        SystemScreen.BLUETOOTH -> R.string.system_screen_bluetooth
        SystemScreen.MOBILE_DATA -> R.string.system_screen_mobile_data
        SystemScreen.AIRPLANE -> R.string.system_screen_airplane
        SystemScreen.LOCATION -> R.string.system_screen_location
        SystemScreen.SOUND -> R.string.system_screen_sound
        SystemScreen.DISPLAY -> R.string.system_screen_display
        SystemScreen.BATTERY -> R.string.system_screen_battery
        SystemScreen.ALARMS -> R.string.system_screen_alarms
    }

    private fun openApp(app: LaunchableApp, onDone: () -> Unit) {
        val launchIntent = appsRepository.getLaunchIntentFor(app.packageName)
        if (launchIntent == null) {
            voiceOutputManager.speak(context.getString(R.string.open_app_failed, app.label), onDone)
            return
        }

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        voiceOutputManager.speak(context.getString(R.string.open_app_success, app.label), onDone)
    }

    private companion object {
        const val TAG = "ActionExecutor"
        const val GOOGLE_SEARCH_URL = "https://www.google.com/search?q="
        const val LINE_SHARE_URL = "https://line.me/R/share?text="

        /** Verified on device — LINE is jp.naver.line.android, not com.linecorp.*.
         *  A wrong package here is a hard ActivityNotFoundException, not a silent miss. */
        const val LINE_PACKAGE = "jp.naver.line.android"

        const val MUSIC_PACKAGE = "com.spotify.music"
        const val SPOTIFY_SEARCH_URL = "https://open.spotify.com/search/"
    }
}
