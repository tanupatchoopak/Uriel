package com.archangel.assistant.command

import com.archangel.assistant.contacts.ContactMatch
import com.archangel.assistant.contacts.ContactMatcher
import com.archangel.assistant.contacts.ContactTarget
import com.archangel.assistant.contacts.ContactsRepository

/** Words that mean the user specifically wants LINE rather than a text message. */
private val LINE_MENTIONS = listOf("ไลน์", "line")

/**
 * Builds the contact-bearing actions.
 *
 * Exists so the keyword parser and the LLM parser cannot disagree: the digits guard,
 * the permission handling and the SMS-vs-LINE choice are security-relevant decisions,
 * and two copies of them would eventually drift. Pure Kotlin, so all of it is testable.
 */
internal object DeepActionFactory {

    /** Everything that could be a hand-dictated phone number rather than a name. */
    private val DIALABLE = Regex("""^[\d\s\-()+]+$""")

    /**
     * "Call <name>" → a dialer screen, or a [Action.Failed] explaining why not.
     *
     * Unlike [message], a missing contact is a hard failure here: with no number there
     * is simply nothing to prepare, and opening an empty dialer would be worse than
     * saying so.
     */
    fun dial(name: String, rawCommand: String, contacts: ContactsRepository): Action {
        literalNumber(name, rawCommand)?.let { number ->
            return Action.Dial(ContactTarget(number, number))
        }
        return when (val match = ContactMatcher.resolve(name, contacts)) {
            is ContactMatch.Found -> Action.Dial(match.target)
            ContactMatch.NotFound -> Action.Failed(FailureReason.ContactNotFound, name)
            ContactMatch.PermissionDenied ->
                Action.Failed(FailureReason.ContactsPermissionDenied, name)
        }
    }

    /**
     * "Tell <recipient> <body>" → a composer with the message written.
     *
     * Channel choice, in order: the user naming LINE wins; otherwise a resolvable
     * contact gets an SMS, which can target them directly; otherwise LINE, whose share
     * screen lets the user pick the person themselves.
     *
     * That last fallback is why this degrades where [dial] fails — an unresolvable name
     * still leaves something genuinely useful to prepare, so a denied contacts
     * permission costs messaging nothing at all.
     */
    fun message(
        recipient: String,
        body: String,
        rawCommand: String,
        contacts: ContactsRepository,
    ): Action {
        val normalizedCommand = CommandText.normalize(rawCommand)
        if (LINE_MENTIONS.any { normalizedCommand.contains(it) }) {
            return Action.ShareToLine(recipient.ifBlank { null }, body)
        }

        literalNumber(recipient, rawCommand)?.let { number ->
            return Action.ComposeSms(ContactTarget(number, number), body)
        }
        return when (val match = ContactMatcher.resolve(recipient, contacts)) {
            is ContactMatch.Found -> Action.ComposeSms(match.target, body)
            ContactMatch.NotFound, ContactMatch.PermissionDenied ->
                Action.ShareToLine(recipient.ifBlank { null }, body)
        }
    }

    /**
     * [name] as a literal phone number, but only if those same digits appear in what the
     * user actually said.
     *
     * Reading a number aloud is a reasonable thing to do, and the dialer makes it safe.
     * A number the *model* produced is a different matter — it would be plausible,
     * unverifiable, and one tap from calling a stranger. Requiring the digits to be
     * present in the raw command means an invented one can never reach the dialer.
     */
    private fun literalNumber(name: String, rawCommand: String): String? {
        if (!DIALABLE.matches(name.trim())) return null
        val digits = name.filter { it.isDigit() }
        if (digits.length < MIN_PHONE_DIGITS) return null
        val spokenDigits = rawCommand.filter { it.isDigit() }
        return if (spokenDigits.contains(digits)) digits else null
    }

    private const val MIN_PHONE_DIGITS = 6
}
