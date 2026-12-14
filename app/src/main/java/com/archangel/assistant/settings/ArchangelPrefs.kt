package com.archangel.assistant.settings

import android.content.Context

/**
 * The user's tunable settings, and the app's first real preferences store.
 *
 * Modelled on [com.archangel.assistant.spotify.SpotifyAuth]: one named prefs file, typed
 * accessors, no DataStore. A single file of scalars does not justify a new dependency, a
 * coroutine scope, or a ViewModel layer that nothing else in this app has.
 *
 * Read through on every access rather than cached. The values are read at most once per
 * spoken turn — a wake-word evaluation or a TTS call — so the cost is irrelevant, and it
 * means a change made in the settings screen reaches the running
 * [com.archangel.assistant.service.OverlayService] with no listener, no broadcast and no
 * restart. That mattered enough to shape the design: the whole point of these knobs is
 * being tunable by ear, and a setting that needs a service restart to take effect would
 * not be.
 */
class ArchangelPrefs(context: Context) {

    // The application context, not the caller's: this is constructed from both a
    // composable and a long-lived foreground service.
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Confidence bars for the wake word, as whole percent.
     *
     * Stored as `Int` percent rather than a float deliberately. It is the unit the slider
     * works in anyway, and `85 / 100.0` is exactly the same `Double` as the literal `0.85`
     * this replaced, whereas round-tripping through `Float` would not be — a default that
     * is *almost* the old constant is a worse starting point than one that is identical.
     */
    var wakeConfidencePercent: Int
        get() = prefs.getInt(KEY_WAKE_CONFIDENCE, Defaults.WAKE_CONFIDENCE_PERCENT)
        set(value) = prefs.edit().putInt(KEY_WAKE_CONFIDENCE, value).apply()

    /** The bar when the decode is *nothing but* the name — held higher. See the listener. */
    var wakeConfidenceAlonePercent: Int
        get() = prefs.getInt(KEY_WAKE_CONFIDENCE_ALONE, Defaults.WAKE_CONFIDENCE_ALONE_PERCENT)
        set(value) = prefs.edit().putInt(KEY_WAKE_CONFIDENCE_ALONE, value).apply()

    /**
     * Whether commands go through the on-device model at all.
     *
     * Off means the keyword parser handles everything, which is what the pipeline already
     * falls back to whenever the model is missing or slow. The 2.6 GB model stays on disk
     * either way — this is a "use it" switch, not a "delete it" one.
     */
    var llmEnabled: Boolean
        get() = prefs.getBoolean(KEY_LLM_ENABLED, Defaults.LLM_ENABLED)
        set(value) = prefs.edit().putBoolean(KEY_LLM_ENABLED, value).apply()

    /** Passed straight to `TextToSpeech.setSpeechRate`; 1.0 is the engine's normal speed. */
    var speechRate: Float
        get() = prefs.getFloat(KEY_SPEECH_RATE, Defaults.SPEECH_RATE)
        set(value) = prefs.edit().putFloat(KEY_SPEECH_RATE, value).apply()

    /** Passed straight to `TextToSpeech.setPitch`; 1.0 is the engine's normal pitch. */
    var speechPitch: Float
        get() = prefs.getFloat(KEY_SPEECH_PITCH, Defaults.SPEECH_PITCH)
        set(value) = prefs.edit().putFloat(KEY_SPEECH_PITCH, value).apply()

    /**
     * Package name of the TTS engine to use, or null for the system default.
     *
     * The phone ships more than one (Samsung's and Google's), and the Thai voices they
     * carry differ audibly. Null rather than a hardcoded package so an install that never
     * opens the settings screen behaves exactly as before.
     */
    var ttsEngine: String?
        get() = prefs.getString(KEY_TTS_ENGINE, null)
        set(value) = prefs.edit().putString(KEY_TTS_ENGINE, value).apply()

    /**
     * `Voice.name` of the Thai voice to use within [ttsEngine], or null to let
     * [com.archangel.assistant.voice.VoiceOutputManager] pick the best installed one.
     */
    var ttsVoice: String?
        get() = prefs.getString(KEY_TTS_VOICE, null)
        set(value) = prefs.edit().putString(KEY_TTS_VOICE, value).apply()

    /**
     * Whether Latin-script runs (an English song title, a contact saved in English) are
     * read by an English voice instead of the Thai one. The switch costs a short pause
     * mid-sentence; whether that beats the Thai voice's rendering of English is a matter
     * of ear, hence a setting.
     */
    var englishVoiceForLatin: Boolean
        get() = prefs.getBoolean(KEY_ENGLISH_FOR_LATIN, Defaults.ENGLISH_VOICE_FOR_LATIN)
        set(value) = prefs.edit().putBoolean(KEY_ENGLISH_FOR_LATIN, value).apply()

    /**
     * Exactly the values that were hardcoded before this class existed, so an install
     * that never opens the settings screen behaves identically to the previous build.
     */
    object Defaults {
        const val WAKE_CONFIDENCE_PERCENT = 85
        const val WAKE_CONFIDENCE_ALONE_PERCENT = 95
        const val LLM_ENABLED = true
        const val SPEECH_RATE = 1.0f
        const val SPEECH_PITCH = 1.0f
        const val ENGLISH_VOICE_FOR_LATIN = true

        /** Slider bounds. Below ~50% the wake word fires on ambient speech; above 100 is
         *  not a thing the recognizer can report. */
        const val MIN_CONFIDENCE_PERCENT = 50
        const val MAX_CONFIDENCE_PERCENT = 100

        /** What the TTS engine actually honours: half speed to double speed. */
        const val MIN_SPEECH_RATE = 0.5f
        const val MAX_SPEECH_RATE = 2.0f
        const val MIN_SPEECH_PITCH = 0.5f
        const val MAX_SPEECH_PITCH = 2.0f
    }

    private companion object {
        const val PREFS = "archangel_settings"
        const val KEY_WAKE_CONFIDENCE = "wake_confidence_percent"
        const val KEY_WAKE_CONFIDENCE_ALONE = "wake_confidence_alone_percent"
        const val KEY_LLM_ENABLED = "llm_enabled"
        const val KEY_SPEECH_RATE = "speech_rate"
        const val KEY_SPEECH_PITCH = "speech_pitch"
        const val KEY_TTS_ENGINE = "tts_engine"
        const val KEY_TTS_VOICE = "tts_voice"
        const val KEY_ENGLISH_FOR_LATIN = "english_voice_for_latin"
    }
}
