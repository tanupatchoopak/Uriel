package com.archangel.assistant.wakeword

import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File

/**
 * The exact trigger phrases Archangel wakes up on (see project scoping).
 *
 * **Only words in the model's lexicon can ever match.** Vosk doesn't guess a
 * pronunciation for unknown spellings — it drops them from the grammar outright,
 * logging `Ignoring word missing in vocabulary: '<word>'`, which makes any phrase
 * containing them permanently unmatchable (silently, apart from that one warning).
 * An on-device probe of candidate spellings established that "uriel" IS in the
 * lexicon, while "phariel" is not (nor are respellings like "fariel"/"ooriel" —
 * those were an earlier wrong guess that only broke a working "uriel").
 *
 * So "Uriel" is spelled normally, and "Gabriel" — also in-lexicon, and a fellow
 * archangel name, so it fits the project's naming — replaces the unusable "Phariel".
 * Before adding a new trigger word here, probe it the same way and confirm no
 * "missing in vocabulary" warning appears for it.
 */
/** The names Archangel answers to. Detection keys off these alone — see [WAKE_PHRASES]. */
private val WAKE_NAMES = listOf("uriel", "gabriel")

/** Optional lead-ins the user naturally says before the name. */
private val WAKE_PREFIXES = listOf("hey", "hello", "ok")

/**
 * Grammar entries: every prefix+name pair, and deliberately **not** the bare names.
 *
 * In grammar-constrained mode the decoder must map audio onto some grammar entry (or
 * `[unk]`), so a bare "uriel"/"gabriel" entry let a single stray syllable — just "u",
 * just "ga" — snap onto the whole name and fire the wake word. Requiring the two-word
 * phrase gives the decoder a much longer acoustic pattern to match, which a fragment
 * can't satisfy.
 */
private val WAKE_PHRASES =
    WAKE_PREFIXES.flatMap { prefix -> WAKE_NAMES.map { name -> "$prefix $name" } }

private const val SAMPLE_RATE = 16000.0f

/**
 * The confidence bars a decode has to clear, as fractions of 1.
 *
 * @param withContext when something else was decoded alongside the name — a lead-in, or
 *   an `[unk]` standing for speech the grammar could not map.
 * @param alone when the decode is nothing but the name, the one shape a stray syllable
 *   can produce, so it is held higher.
 */
data class WakeThresholds(val withContext: Double, val alone: Double)

/**
 * Continuous, fully-offline wake-word spotter built on Vosk's grammar-constrained
 * recognition: the recognizer is restricted to [WAKE_PHRASES] (plus `[unk]` for
 * everything else), which is far more reliable for invented names like "Phariel"/
 * "Uriel" than open-vocabulary transcription would be.
 *
 * Only one of this or [com.archangel.assistant.voice.VoiceInputManager] may hold the
 * microphone at a time — callers must [pause] this before starting a command
 * recognition and [resume] it after, which [com.archangel.assistant.service.OverlayService]
 * handles.
 */
/**
 * @param thresholds read fresh on every decode rather than captured once, so moving the
 *   sensitivity slider takes effect on the next utterance — no service restart, and no
 *   rebuilding the recognizer. The word list cannot work this way: it is baked into the
 *   Vosk grammar when the [Recognizer] is constructed.
 */
class WakeWordListener(
    private val modelDir: File,
    private val thresholds: () -> WakeThresholds = { DEFAULT_THRESHOLDS },
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var speechService: SpeechService? = null
    private var recognizer: Recognizer? = null
    private var lastTriggerAtMs = 0L

    fun start(onWakeWordDetected: (String) -> Unit, onError: (String) -> Unit) {
        Thread {
            try {
                val loadedModel = Model(modelDir.absolutePath)
                val grammar = buildGrammarJson()
                val createdRecognizer = Recognizer(loadedModel, SAMPLE_RATE, grammar).apply {
                    // Adds per-word confidence to final results. Grammar-constrained
                    // decoding always has to pick *some* grammar entry, so ambient
                    // speech reliably produces syntactically perfect wake phrases;
                    // confidence is the only signal that separates those from a real
                    // utterance.
                    setWords(true)
                }
                val service = SpeechService(createdRecognizer, SAMPLE_RATE)

                model = loadedModel
                recognizer = createdRecognizer
                speechService = service

                mainHandler.post {
                    Log.d(TAG, "listener started, grammar=${WAKE_PHRASES.size} phrases")
                    service.startListening(object : RecognitionListener {
                        override fun onPartialResult(hypothesis: String?) =
                            handleHypothesis(hypothesis, "partial", onWakeWordDetected)

                        override fun onResult(hypothesis: String?) =
                            handleHypothesis(hypothesis, "text", onWakeWordDetected)

                        override fun onFinalResult(hypothesis: String?) =
                            handleHypothesis(hypothesis, "text", onWakeWordDetected)

                        override fun onError(exception: Exception) {
                            Log.e(TAG, "recognizer error", exception)
                            onError(exception.message ?: "wake word listener error")
                        }

                        override fun onTimeout() {
                            Log.d(TAG, "recognizer timeout")
                        }
                    })
                }
            } catch (e: Exception) {
                Log.e(TAG, "failed to start wake word listener", e)
                mainHandler.post { onError(e.message ?: "failed to load wake word model") }
            }
        }.start()
    }

    /** Stops feeding the mic to this listener without releasing the model, so [resume] is cheap. */
    fun pause() {
        speechService?.setPause(true)
    }

    /**
     * Resumes listening, first clearing the recognizer's in-progress hypothesis.
     *
     * That reset is essential, not hygiene: Vosk carries the partial hypothesis across
     * a pause, so the very utterance that just fired the wake word ("hey uriel") is
     * still in the buffer when listening resumes and immediately matches again. On
     * device that showed up as the panel re-opening every few seconds on its own, one
     * spoken phrase getting two spoken replies, and partials visibly accumulating
     * ("hey uriel" → "hey uriel uriel"). The debounce in [handleHypothesis] can't cover
     * it — the loop period is longer than any sane debounce window.
     */
    fun resume() {
        runCatching { recognizer?.reset() }
        speechService?.setPause(false)
    }

    fun destroy() {
        speechService?.stop()
        speechService?.shutdown()
        speechService = null
        recognizer = null
        model = null
    }

    private fun handleHypothesis(
        hypothesis: String?,
        jsonField: String,
        onWakeWordDetected: (String) -> Unit,
    ) {
        val text = hypothesis
            ?.runCatching { JSONObject(this).optString(jsonField, "") }
            ?.getOrNull()
            ?.trim()
            ?.lowercase()
            ?: return

        // Only settled results can trigger. Partial hypotheses are the decoder's running
        // guess at speech it hasn't finished hearing, so they latch onto fragments — a
        // stray "u" or "ga" would surface as a full name mid-utterance and fire the wake
        // word before the person had said it. They also carry no confidence scores.
        // They stay logged (the most useful diagnostic signal) but no longer act.
        if (jsonField == "partial") {
            if (text.isNotEmpty()) Log.d(TAG, "heard (partial): '$text'")
            return
        }

        val scored = hypothesis.scoredWords()
        if (text.isNotEmpty()) Log.d(TAG, "heard (text): '$text' $scored")

        // A name must appear; a lead-in by itself ("hey"/"ok") never triggers.
        val words = scored.map { it.word }
        val nameIndex = words.indexOfFirst { it in WAKE_NAMES }
        if (nameIndex < 0) return

        // The lead-in is preferred but not required. Requiring it silently threw away
        // real utterances: the decoder routinely fails to map "hey" onto the grammar and
        // reports `[unk]`, or drops it entirely.
        //
        // The confidence gate is what actually separates a real utterance from the phone
        // overhearing a video. Grammar-constrained decoding must map audio onto *some*
        // grammar entry, so background speech produces syntactically perfect wake
        // phrases that no amount of pattern-matching can catch. Measured on device,
        // ambient false positives scored ~0.61 against 0.89–1.00 for genuine speech.
        //
        // What varies is how much evidence there is that a *phrase* was spoken at all:
        //
        // - "hey uriel"   — a recognised lead-in agrees with the name.
        // - "[unk] uriel" — something was said first, just not mapped to the grammar.
        //   That is still a phrase, and this is the common shape of a genuine wake: a
        //   real one measured 0.89 here and was wrongly rejected by a stricter bar.
        // - "uriel"       — nothing else in the decode. The weakest case, and the one
        //   that a stray syllable snapping onto a name looks like, so it alone is held
        //   to a higher standard.
        val hasLeadIn = nameIndex > 0 && words[nameIndex - 1] in WAKE_PREFIXES
        val alone = nameIndex == 0 && words.size == 1
        val confidence =
            if (hasLeadIn) minOf(scored[nameIndex - 1].confidence, scored[nameIndex].confidence)
            else scored[nameIndex].confidence
        val bars = thresholds()
        val required = if (alone) bars.alone else bars.withContext

        if (confidence < required) {
            // Logged in every rejection path. The silent `return` this replaces is why
            // the failure was invisible from outside: the name was heard perfectly and
            // nothing happened, with nothing in the log to say why.
            Log.d(TAG, "rejected '$text' conf=$confidence < $required")
            return
        }

        val matched = words[nameIndex]

        // Debounce: partial + final results can both fire for the same utterance, and a
        // full turn (acknowledgment, command recognition, panel teardown) takes a few
        // seconds — a window shorter than that let the tail of one turn start another.
        val now = System.currentTimeMillis()
        if (now - lastTriggerAtMs < DEBOUNCE_MS) return
        lastTriggerAtMs = now

        onWakeWordDetected(matched)
    }

    /** One decoded word and how sure the recognizer was of it. */
    private data class ScoredWord(val word: String, val confidence: Double) {
        override fun toString() = "$word=%.2f".format(confidence)
    }

    /**
     * The words of a final result paired with their confidences (needs `setWords(true)`).
     * Empty when the payload has no word array — a partial result, or a build where
     * word scoring is off — which callers must treat as "cannot verify", not "confident".
     */
    private fun String?.scoredWords(): List<ScoredWord> =
        this?.runCatching {
            val words = JSONObject(this).optJSONArray("result") ?: return@runCatching emptyList()
            (0 until words.length()).mapNotNull { index ->
                val entry = words.optJSONObject(index) ?: return@mapNotNull null
                val word = entry.optString("word").lowercase()
                val confidence = entry.optDouble("conf")
                if (word.isBlank() || confidence.isNaN()) null else ScoredWord(word, confidence)
            }
        }?.getOrNull().orEmpty()

    private fun buildGrammarJson(): String {
        val phrases = WAKE_PHRASES.map { "\"$it\"" } + "\"[unk]\""
        return "[${phrases.joinToString(",")}]"
    }

    companion object {
        private const val DEBOUNCE_MS = 5000L

        /**
         * Minimum confidence for the lead-in + name pair. Chosen from on-device
         * measurements: ambient speech from a playing video produced valid-looking wake
         * phrases at ~0.61, while genuine utterances scored 1.0. Sits well clear of the
         * noise while leaving room for a real utterance heard imperfectly.
         */
        private const val MIN_CONFIDENCE = 0.85

        /** The bar when the decode is *nothing but* the name — no lead-in, no `[unk]`,
         *  no other word. The one shape a stray syllable can produce, so it is held
         *  higher than everything else. */
        private const val MIN_CONFIDENCE_ALONE = 0.95

        /** What the listener uses when no provider is supplied — the measured values
         *  above, so a caller that does not care about settings behaves as before. */
        val DEFAULT_THRESHOLDS = WakeThresholds(MIN_CONFIDENCE, MIN_CONFIDENCE_ALONE)

        private const val TAG = "WakeWordListener"
    }
}
