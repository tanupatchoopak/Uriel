package com.archangel.assistant.command

import com.archangel.assistant.apps.LaunchableApp
import com.archangel.assistant.contacts.ContactTarget

/**
 * A structured, executable outcome of interpreting a raw command. Phase 1's
 * [RuleBasedActionParser] only ever produces [OpenApp] or [Unrecognized]; Phase 2
 * (LLM-based parsing) and Phase 3 (in-app control via accessibility/Intents) will
 * add more cases here. Because this is a sealed interface, [ActionExecutor]'s
 * `when` over it won't compile once a new case is added until that case is
 * handled — a deliberate forcing function for those later phases.
 */
sealed interface Action {
    data class OpenApp(val app: LaunchableApp) : Action

    /**
     * Nothing to launch — the assistant just replies with [text]. Produced by Phase 2's
     * LLM parser when the user asked a question rather than giving a command, and
     * reusable later for Phase 4's confirmation prompts. How it reaches the user
     * (spoken, shown, or both) is [ActionExecutor]'s and the UI's decision, not this
     * type's — which is why there is one case here and not a separate "answer" case.
     */
    data class Speak(val text: String) : Action

    /**
     * Show [place] on a map. Only shows it — deliberately not turn-by-turn navigation,
     * which takes over the screen and commits to a route, and would be alarming from a
     * false wake-word trigger.
     */
    data class Navigate(val place: String) : Action

    /** Search the web for [query] — the honest answer to anything the offline model
     *  cannot know, like a price, the weather, or today's news. */
    data class WebSearch(val query: String) : Action

    /** Open [app] on its own results for [query] — "หาคลิปแมวในยูทูป". Only searches;
     *  never plays, buys or installs anything it finds. */
    data class SearchInApp(val app: SearchApp, val query: String) : Action

    /** Open a device screen. Opening is all Archangel can do; it cannot toggle the
     *  setting itself, and the spoken confirmation must not imply otherwise. */
    data class OpenSystemScreen(val screen: SystemScreen) : Action

    /**
     * Open the dialer with [target]'s number filled in.
     *
     * Named after the Intent rather than the verb the user said ("โทรหา"), because the
     * name is a promise visible at every call site: nothing here places a call. Calling
     * it `Call` would make `ACTION_CALL` look like the obvious implementation, and that
     * would turn every probabilistic layer above it — a wake word that can false-trigger,
     * a model that can mis-parse, a matcher that can pick the wrong person — into an
     * irreversible phone call.
     */
    data class Dial(val target: ContactTarget) : Action

    /** Open the messaging app addressed to [target] with [body] written, ready to send. */
    data class ComposeSms(val target: ContactTarget, val body: String) : Action

    /**
     * Open LINE with [body] ready to send. No recipient: LINE's URL scheme can carry
     * text *or* target a person, never both, so the user picks who from LINE's own
     * share screen.
     */
    /**
     * Set an alarm for [hour]:[minute], 24-hour.
     *
     * Unlike the dial and message actions this one completes on its own rather than
     * stopping for a tap. An alarm is local and reversible — the opposite of a call
     * placed or a message sent — so the prepare-only rule that governs those does not
     * apply, and stopping short would be the annoying choice rather than the safe one.
     */
    data class SetAlarm(val hour: Int, val minute: Int) : Action

    /**
     * Start listening to [query] — a song, an artist, an album — as opposed to merely
     * opening a music app, which is what "เปิด spotify" asks for. Thai draws the line
     * between them plainly: "เปิดเพลง" means make music happen, not launch something.
     *
     * [query] is null when the user asked for music without naming any.
     */
    data class PlayMedia(val query: String?, val kind: Kind = Kind.Track) : Action {
        /**
         * A named song and a named playlist are different requests to Spotify — one
         * plays a list of track URIs, the other sets a playback *context* — and they
         * cannot be told apart from the name alone. "โปรด" is a plausible song title.
         */
        enum class Kind { Track, Playlist }
    }

    /**
     * Open LINE's share sheet with [body] written.
     *
     * [recipient] is who the user asked for, carried purely so the confirmation can
     * name them — LINE exposes no way to preselect a friend, and its friend list is
     * not in the address book at all, so a LINE-only contact can never be resolved.
     * Saying "เลือก X แล้วกดส่ง" is the difference between the assistant looking like
     * it understood and looking like it ignored the name. Null when the user named
     * nobody.
     */
    data class ShareToLine(val recipient: String?, val body: String) : Action

    /** Something the assistant understood but couldn't carry out. Carries a reason
     *  rather than a message because parsing happens with no `Context` and so cannot
     *  produce Thai copy; [ActionExecutor] maps it to a string. */
    data class Failed(val reason: FailureReason, val subject: String) : Action

    data class Unrecognized(val rawCommand: String) : Action
}

/** Why a deep action could not be prepared. */
enum class FailureReason { ContactNotFound, ContactsPermissionDenied }
