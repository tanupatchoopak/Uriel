package com.archangel.assistant.command

/**
 * Turns a raw spoken/typed command into a structured [Action] and hands it to
 * [ActionParser.parse]'s `onResult`. Callback-shaped — matching every other async
 * seam in this codebase (see [com.archangel.assistant.voice.VoiceInputManager.startListening],
 * [com.archangel.assistant.wakeword.WakeWordListener.start]) — rather than a
 * direct return value, because Phase 1's rule-based matching is fast enough to
 * call [onResult] synchronously, but Phase 2's on-device LLM parsing will run
 * inference on a background thread and post its result back. This interface
 * should not need to change shape when that lands.
 *
 * **Implementations must invoke `onResult` on the main thread**, however long they
 * take to get there. Consumers act on it immediately — starting activities, speaking
 * through [android.speech.tts.TextToSpeech], touching overlay views — none of which
 * tolerate a background thread.
 */
fun interface ActionParser {
    fun parse(rawCommand: String, onResult: (Action) -> Unit)
}
