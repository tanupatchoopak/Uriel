package com.archangel.assistant.command

import android.util.Log
import com.archangel.assistant.contacts.ContactsRepository
import com.archangel.assistant.llm.LlmClient
import com.archangel.assistant.util.logPrivate

/**
 * Phase 2's [ActionParser]: interprets a command with the on-device model, falling
 * back to [fallback] (Phase 1's rule-based matching) whenever the model can't help.
 *
 * A decorator rather than a generic "try these parsers in order" composite, because
 * the interesting case isn't sequential at all: when the model recognizes an
 * app-opening request, its *output* becomes the fallback parser's *input*. The model
 * extracts the app name from natural speech ("อยากดูคลิป" → "ยูทูป"); the rule-based
 * matcher, with its alias table and fuzzy matching, resolves that to something
 * installed. Neither half can do the other's job, and the model is never asked to
 * produce a package name it could hallucinate.
 *
 * Every path ends in [fallback] or a concrete [Action], so the assistant is never
 * worse than it was in Phase 1 — a missing model, a failed engine, a timeout and a
 * garbled reply all degrade to keyword matching rather than to an error.
 */
class LlmActionParser(
    private val fallback: ActionParser,
    private val llmClient: LlmClient,
    private val isLlmAvailable: () -> Boolean,
    private val contacts: ContactsRepository,
) : ActionParser {

    override fun parse(rawCommand: String, onResult: (Action) -> Unit) {
        if (!isLlmAvailable()) {
            Log.d(TAG, "llm unavailable; using rules")
            // Called inline: this runs on the main thread (every caller parses there)
            // and so does the fallback, which satisfies ActionParser's main-thread
            // contract without needing a Handler. Keeping this class free of Android
            // plumbing is also what makes the whole fallback table unit-testable.
            fallback.parse(rawCommand, onResult)
            return
        }

        llmClient.generate(rawCommand) { output ->
            when (val intent = LlmResponseParser.parse(output)) {
                is LlmIntent.OpenAppQuery -> {
                    // "เปิดเพลงที่ถูกใจ" comes back as APP: Spotify — correct by the
                    // model's own rules, since no song was named, but wrong about what
                    // was asked for. The user named a *collection*, and after the model
                    // has stripped the framing only the raw command still says so.
                    val kind = PlayIntent.kindOf(rawCommand)
                    if (kind == Action.PlayMedia.Kind.Playlist &&
                        PlayIntent.isMusicRequest(rawCommand)
                    ) {
                        Log.d(TAG, "llm → open, but the command names a collection")
                        onResult(
                            // Never the model's answer here: it is an app name
                            // ("Spotify"), which names no collection at all.
                            Action.PlayMedia(PlayIntent.nameFrom(rawCommand) ?: rawCommand, kind)
                        )
                    } else {
                        Log.d(TAG, "llm → open")
                        logPrivate(TAG) { "  query: '${intent.query}'" }
                        fallback.parse(intent.query, onResult)
                    }
                }

                // Contact-bearing intents go through the same factory the keyword path
                // uses, so the digits guard, the permission handling and the SMS-vs-LINE
                // choice cannot differ depending on which parser happened to run.
                is LlmIntent.CallQuery -> {
                    Log.d(TAG, "llm → call")
                    onResult(DeepActionFactory.dial(intent.name, rawCommand, contacts))
                }

                is LlmIntent.MessageQuery -> {
                    Log.d(TAG, "llm → message")
                    onResult(
                        DeepActionFactory.message(intent.recipient, intent.body, rawCommand, contacts)
                    )
                }

                is LlmIntent.PlayQuery -> {
                    Log.d(TAG, "llm → play")
                    val kind = PlayIntent.kindOf(rawCommand)
                    // For a playlist the spoken name wins over the model's version of
                    // it; for a song the model's cleanup is usually the better input.
                    val name = if (kind == Action.PlayMedia.Kind.Playlist) {
                        PlayIntent.nameFrom(rawCommand) ?: intent.query
                    } else {
                        intent.query
                    }
                    onResult(Action.PlayMedia(name.ifBlank { null }, kind))
                }

                is LlmIntent.NavigateQuery -> {
                    Log.d(TAG, "llm → navigate")
                    onResult(Action.Navigate(intent.place))
                }

                is LlmIntent.SearchQuery -> {
                    Log.d(TAG, "llm → search")
                    onResult(Action.WebSearch(intent.query))
                }

                is LlmIntent.Answer -> {
                    Log.d(TAG, "llm → answer")
                    onResult(Action.Speak(intent.text))
                }

                // The model declined, but the rules may still recognize a plain
                // "เปิด X" it talked itself out of. Cheap second chance.
                LlmIntent.None -> {
                    Log.d(TAG, "llm → none; using rules")
                    fallback.parse(rawCommand, onResult)
                }

                is LlmIntent.Unparseable -> {
                    // Either the model produced no usable text (timeout, error) or it
                    // answered without the marker. Try the rules first, and only if
                    // they find nothing fall back to speaking what it said — throwing
                    // away a good answer over a missing prefix would be worse.
                    Log.d(TAG, "llm → unparseable; using rules")
                    fallback.parse(rawCommand) { action ->
                        val recoverable = action is Action.Unrecognized &&
                            LlmResponseParser.looksLikeProse(intent.raw)
                        if (recoverable) {
                            onResult(Action.Speak(intent.raw.take(LlmResponseParser.MAX_ANSWER_CHARS)))
                        } else {
                            onResult(action)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "LlmActionParser"
    }
}
