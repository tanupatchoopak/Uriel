package com.archangel.assistant.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.archangel.assistant.settings.ArchangelPrefs
import java.util.Locale

/**
 * Wraps [TextToSpeech] for spoken confirmations. Android's TTS engine works fully
 * offline once its voice data is installed (Settings > General management >
 * Text-to-speech on Samsung), which is the case by default on most devices.
 *
 * Three things decide how clear the result sounds, and this class owns all of them:
 *
 * - **Which engine and voice.** The phone carries more than one Thai voice and they are
 *   not equal. The user's choice ([ArchangelPrefs.ttsEngine], [ArchangelPrefs.ttsVoice])
 *   wins; otherwise [bestThaiVoice] picks the highest-quality *offline* Thai voice the
 *   engine reports, rather than whatever the system happens to default to.
 * - **What text.** Everything goes through [SpeechText.prepare] first, so known Latin
 *   names are read as Thai words.
 * - **Which language per run.** Latin that survives preparation — a song title, a
 *   contact saved in English — is queued as its own utterance in an English voice
 *   (when [ArchangelPrefs.englishVoiceForLatin] is on) instead of being sounded out by
 *   the Thai one.
 */
class VoiceOutputManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = ArchangelPrefs(context)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var tts: TextToSpeech? = null
    /** Engine package [tts] was built for; null is the system default. */
    private var engine: String? = null
    private var ready = false

    /** Speech requested before the engine finished initialising; at most one, like QUEUE_FLUSH. */
    private var pendingUtterance: Pair<String, (() -> Unit)?>? = null
    private var pendingOnDone: (() -> Unit)? = null
    /** Only the last segment of a multi-voice utterance counts as "done". */
    private var lastUtteranceId: String? = null
    private var utteranceCounter = 0
    private var onReady: (() -> Unit)? = null

    /** Cached [bestThaiVoice]/named lookup; enumerating voices is not free. */
    private var resolvedVoice: Voice? = null
    private var resolvedFor: String? = null

    init {
        startEngine(prefs.ttsEngine)
    }

    /**
     * (Re)creates the engine. The init callback is not guaranteed on the main thread and
     * may belong to an instance that has since been replaced, so it is posted and checked
     * against the current one before anything is trusted.
     */
    private fun startEngine(enginePackage: String?) {
        tts?.let { runCatching { it.stop(); it.shutdown() } }
        ready = false
        engine = enginePackage
        resolvedFor = null

        var created: TextToSpeech? = null
        val listener = TextToSpeech.OnInitListener { status ->
            mainHandler.post { if (tts === created) onInit(status, enginePackage) }
        }
        created = if (enginePackage == null) TextToSpeech(appContext, listener)
        else TextToSpeech(appContext, listener, enginePackage)
        created.setOnUtteranceProgressListener(progressListener)
        tts = created
    }

    private fun onInit(status: Int, enginePackage: String?) {
        if (status != TextToSpeech.SUCCESS) {
            Log.w(TAG, "engine ${enginePackage ?: "(default)"} failed to init: $status")
            // A chosen engine that no longer exists must not leave the app mute.
            if (enginePackage != null) startEngine(null) else dropPending()
            return
        }
        ready = true
        tts?.language = THAI
        onReady?.invoke()
        onReady = null
        pendingUtterance?.let { (text, onDone) ->
            pendingUtterance = null
            speakNow(text, onDone)
        }
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}
        override fun onDone(utteranceId: String?) {
            if (utteranceId == lastUtteranceId) dispatchPendingOnDone()
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            // Any segment failing ends the utterance; later segments may or may not play.
            dispatchPendingOnDone()
        }
    }

    /**
     * [UtteranceProgressListener] callbacks aren't guaranteed to run on the main thread.
     * Callers that chain main-thread-only work off [speak]'s onDone (e.g.
     * [com.archangel.assistant.service.OverlayService] starting a [android.speech.SpeechRecognizer]
     * right after the wake-word acknowledgment) need it posted there — otherwise that
     * work can silently no-op, leaving the caller waiting forever.
     */
    private fun dispatchPendingOnDone() {
        val onDone = pendingOnDone
        pendingOnDone = null
        lastUtteranceId = null
        if (onDone != null) mainHandler.post(onDone)
    }

    private fun dropPending() {
        val onDone = pendingUtterance?.second
        pendingUtterance = null
        onDone?.let { mainHandler.post(it) }
    }

    /** Runs [block] once the engine is usable — immediately if it already is. */
    fun whenReady(block: () -> Unit) {
        if (ready) block() else onReady = block
    }

    /**
     * Picks up a changed engine/voice setting now rather than at the next [speak], then
     * runs [block] once the (possibly new) engine is ready — for the settings screen to
     * refresh its voice list.
     */
    fun reload(block: () -> Unit) {
        val wanted = prefs.ttsEngine
        if (wanted != engine) startEngine(wanted)
        resolvedFor = null
        whenReady(block)
    }

    /**
     * Speaks [text]. If [onDone] is given, it fires once playback finishes — callers
     * that are about to start listening on the mic right after (e.g. after a wake-word
     * acknowledgment) should wait for it, otherwise the tail of the phone's own speech
     * can get picked back up as if it were the start of the user's command.
     *
     * Before the engine is ready the request is held (one at a time) rather than
     * dropped, and given up on after [INIT_TIMEOUT_MS] so [onDone] still fires on a
     * phone with no working TTS.
     */
    fun speak(text: String, onDone: (() -> Unit)? = null) {
        val wanted = prefs.ttsEngine
        if (wanted != engine) startEngine(wanted)
        if (!ready) {
            dropPending()
            val request = text to onDone
            pendingUtterance = request
            mainHandler.postDelayed({ if (pendingUtterance === request) dropPending() }, INIT_TIMEOUT_MS)
            return
        }
        speakNow(text, onDone)
    }

    private fun speakNow(text: String, onDone: (() -> Unit)?) {
        val tts = tts ?: run { onDone?.invoke(); return }
        // Applied per utterance rather than once in init: these are user settings, and
        // setting them at construction would mean a change made in the settings screen
        // did nothing until the foreground service was restarted.
        tts.setSpeechRate(prefs.speechRate)
        tts.setPitch(prefs.speechPitch)

        val prepared = SpeechText.prepare(text)
        val segments =
            if (prefs.englishVoiceForLatin) SpeechText.segments(prepared)
            else listOf(SpeechText.Segment(prepared, latin = false))

        pendingOnDone = onDone
        var queueMode = TextToSpeech.QUEUE_FLUSH
        for (segment in segments) {
            // Each speak() snapshots the language/voice in force at the time it is
            // queued, so switching between segments is safe. An English voice that is
            // not installed leaves the Thai one in place.
            val english = segment.latin && tts.setLanguage(Locale.US) >= 0
            if (!english) applyThaiVoice(tts)
            val id = "archangel-${++utteranceCounter}"
            lastUtteranceId = id
            tts.speak(segment.text, queueMode, null, id)
            queueMode = TextToSpeech.QUEUE_ADD
        }
        if (segments.isEmpty()) dispatchPendingOnDone()
    }

    private fun applyThaiVoice(tts: TextToSpeech) {
        val key = "$engine|${prefs.ttsVoice}"
        if (resolvedFor != key) {
            val wanted = prefs.ttsVoice
            val voices = thaiVoicesOf(tts)
            resolvedVoice = wanted?.let { name -> voices.firstOrNull { it.name == name } }
                ?: bestThaiVoice(voices)
            resolvedFor = key
        }
        val voice = resolvedVoice
        if (voice != null) tts.voice = voice else tts.language = THAI
    }

    /** Installed Thai voices of the current engine; empty until ready or if it has none. */
    fun thaiVoices(): List<Voice> = tts?.let { thaiVoicesOf(it) }.orEmpty()

    /** Engines on the phone, as `packageName to label`. */
    fun engines(): List<Pair<String, String>> =
        tts?.engines.orEmpty().map { it.name to it.label }

    /** The voice [speak] will use when none is chosen — for the settings screen to show. */
    fun defaultThaiVoice(): Voice? = bestThaiVoice(thaiVoices())

    private fun thaiVoicesOf(tts: TextToSpeech): List<Voice> =
        runCatching { tts.voices }.getOrNull().orEmpty().filter {
            it.locale.language == THAI.language &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
        }

    /**
     * Highest quality voice that works offline. A network voice may score higher, but
     * this app's promise is to work with no connection, and a voice that silently falls
     * back to something worse when the signal drops is a worse default than one that
     * sounds the same every time.
     */
    private fun bestThaiVoice(voices: List<Voice>): Voice? =
        voices.filter { !it.isNetworkConnectionRequired }.ifEmpty { voices }
            .maxWithOrNull(compareBy<Voice> { it.quality }.thenByDescending { it.latency })

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
    }

    private companion object {
        const val TAG = "VoiceOutputManager"
        const val INIT_TIMEOUT_MS = 4_000L
        val THAI = Locale("th", "TH")
    }
}
