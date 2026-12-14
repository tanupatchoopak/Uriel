package com.archangel.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.archangel.assistant.R
import com.archangel.assistant.util.logPrivate

/**
 * Wraps [SpeechRecognizer] to listen for a single offline-preferred utterance and
 * hand back the recognized text (or an error) via callbacks.
 *
 * Offline recognition requires the device's offline language pack for the active
 * locale to be installed (Settings > System > Languages > On-device recognition on
 * Samsung/stock Android) — otherwise SpeechRecognizer transparently falls back to
 * an online recognizer.
 */
class VoiceInputManager(private val context: Context) {

    private var recognizer: SpeechRecognizer? = null

    fun startListening(onResult: (List<String>) -> Unit, onError: (String) -> Unit) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError(context.getString(R.string.stt_unavailable))
            return
        }

        stopListening()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            // More than one hypothesis, because the top one is often wrong on names
            // the Thai recogniser has never seen: "bocchi the rock" came back as
            // "bouti the rock" and searched for a completely different song. The
            // alternatives are logged so it can be seen whether the right words were
            // there all along, one rank down.
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, MAX_HYPOTHESES)
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) {
                val heard = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    .orEmpty()
                    .filter { it.isNotBlank() }
                logPrivate(TAG) { "heard: " + heard.joinToString(" | ") }
                if (heard.isEmpty()) onError(context.getString(R.string.stt_no_speech_heard)) else onResult(heard)
            }

            override fun onError(error: Int) = onError(context.getString(R.string.stt_recognition_error))

            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        recognizer.startListening(intent)
    }

    fun stopListening() {
        recognizer?.destroy()
        recognizer = null
    }

    private companion object {
        const val TAG = "VoiceInputManager"

        /** Alternatives are cheap to ask for and are the only place a mis-heard name
         *  might still be recorded correctly. */
        const val MAX_HYPOTHESES = 5
    }
}
