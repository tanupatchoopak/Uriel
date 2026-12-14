package com.archangel.assistant.contacts

import com.archangel.assistant.command.CommandText

/** Outcome of looking a spoken name up in the address book. */
sealed interface ContactMatch {
    data class Found(val target: ContactTarget) : ContactMatch

    data object NotFound : ContactMatch

    /** Distinct from [NotFound] on purpose: telling the user their contact doesn't
     *  exist when the app simply can't read the address book sends them hunting for a
     *  problem that isn't there. */
    data object PermissionDenied : ContactMatch
}

/**
 * Resolves a spoken name to a person to call or message.
 *
 * Pure Kotlin, so all of it is unit tested — which matters more here than anywhere else
 * in the app. Getting an app wrong is a shrug; getting a *person* wrong means a message
 * prepared for the wrong human.
 *
 * That is also why this deliberately does **not** reuse [com.archangel.assistant.command.RuleBasedActionParser]'s
 * scoring. That threshold is proportional (`length * 0.34`, floored at 1), so a
 * three-character query like "แม่" would accept any single-edit neighbour — "แม้",
 * "แม", "แมว" — and across a few hundred contacts something always matches. Here the
 * ladder is tiered and the fuzzy rung is both last and narrow.
 */
object ContactMatcher {

    /**
     * Kinship words, expanded before comparison because the address book is usually in
     * a different language from the request: the user says "แม่", the entry says "Mom".
     *
     * These live here rather than in the repository because they are language data
     * keyed by the spoken word — unlike app aliases, which are device data keyed by
     * package and therefore belong with the device.
     */
    private val KINSHIP: Map<String, List<String>> = mapOf(
        "แม่" to listOf("mom", "mother", "mama", "mum", "คุณแม่", "มารดา", "แม่จ๋า"),
        "พ่อ" to listOf("dad", "father", "papa", "คุณพ่อ", "บิดา", "พ่อจ๋า"),
        "พี่สาว" to listOf("sister", "พี่"),
        "พี่ชาย" to listOf("brother", "พี่"),
        "น้องสาว" to listOf("sister", "น้อง"),
        "น้องชาย" to listOf("brother", "น้อง"),
        "ภรรยา" to listOf("wife", "เมีย", "ที่รัก"),
        "สามี" to listOf("husband", "ผัว", "ที่รัก"),
        "แฟน" to listOf("ที่รัก", "honey", "darling"),
        "ลูก" to listOf("son", "daughter", "child"),
    )

    /** Titles Thai speakers put before a name; stripping them lets "พี่สมชาย" find "สมชาย". */
    private val HONORIFICS = listOf("คุณ", "พี่", "น้อง", "คุณพี่", "คุณน้อง")

    /** Politeness and filler that speech-to-text tends to append to a command. */
    private val TRAILING_FILLER = listOf("ครับ", "ค่ะ", "คะ", "หน่อย", "ด้วย", "ที")

    /** How the query matched, best first. Ranking by tier keeps a weak fuzzy hit from
     *  ever beating an exact one, however starred or frequently-contacted it is.
     *
     *  [PHONETIC] sits last on purpose. It is the only tier that can match across
     *  scripts, and also the only one comparing an approximation rather than the
     *  written name — so a contact spelled the way the user said it always wins over
     *  one that merely sounds like it. That ordering is what makes the tier safe to
     *  have at all: on this device both "พิม" and "PIM" exist as different people, and
     *  saying either must reach the one actually spelled that way. */
    private enum class Tier { EXACT, KINSHIP, TOKEN, PREFIX, FUZZY, PHONETIC }

    fun resolve(query: String, repository: ContactsRepository): ContactMatch {
        if (!repository.hasPermission()) return ContactMatch.PermissionDenied

        val candidates = queryVariants(query)
        if (candidates.isEmpty()) return ContactMatch.NotFound

        // Paired with the script each came from: sound-alike matching is only ever
        // applied *across* scripts (see [isPhoneticMatch]).
        val phoneticKeys = candidates
            .mapNotNull { candidate ->
                NamePhonetics.key(candidate)?.let { it to NamePhonetics.isThaiScript(candidate) }
            }
            .distinct()
        val scored = repository.getContacts()
            .mapNotNull { contact ->
                score(contact, candidates, phoneticKeys)?.let { tier -> contact to tier }
            }

        // Ties are broken here rather than refused, [Tier.PHONETIC] included.
        //
        // Refusing on a phonetic tie was tried and removed: a real address book holds
        // "สมชาย" and "สมชาย ช" as separate entries, so saying the name in Thai ties
        // them at a written tier and picks one, while saying it in Latin tied them by
        // sound and refused. Same underlying ambiguity, opposite answers — and the
        // refusal was the useless one. Deterministic choice plus a confirmation that
        // names the person is the answer the phase already settled on, and it holds
        // here for the same reason it holds elsewhere: nothing is sent until the user
        // looks at the composer and taps.
        val best = scored
            // Deterministic all the way down, so the same words always reach the same
            // person — both for tests and so the assistant is predictable in use.
            .minWithOrNull(
                compareBy(
                    { (_, tier) -> tier.ordinal },
                    { (contact, _) -> if (contact.isStarred) 0 else 1 },
                    { (contact, _) -> -contact.timesContacted },
                    { (contact, _) -> contact.displayName },
                )
            )
            ?.first
            ?: return ContactMatch.NotFound

        val number = best.numbers.firstOrNull { it.isMobile } ?: best.numbers.firstOrNull()
        return if (number == null) ContactMatch.NotFound
        else ContactMatch.Found(ContactTarget(best.displayName, number.number.filter(::isDialable)))
    }

    /** The spoken name plus everything it might be stored as. */
    private fun queryVariants(query: String): List<String> {
        val normalized = CommandText.normalize(query)
            .let { stripTrailingFiller(it) }
            .trim()
        if (normalized.isBlank()) return emptyList()

        val stripped = HONORIFICS
            .map(CommandText::normalize)
            .filter { normalized.startsWith(it) && normalized.length > it.length }
            .maxByOrNull { it.length }
            ?.let { normalized.removePrefix(it).trim() }

        return buildList {
            add(normalized)
            stripped?.let { add(it) }
            KINSHIP[normalized]?.let { addAll(it.map(CommandText::normalize)) }
            stripped?.let { KINSHIP[it]?.let { aliases -> addAll(aliases.map(CommandText::normalize)) } }
        }.distinct()
    }

    private fun stripTrailingFiller(text: String): String {
        var result = text
        var changed = true
        while (changed) {
            changed = false
            for (filler in TRAILING_FILLER) {
                if (result.length > filler.length && result.endsWith(filler)) {
                    result = result.removeSuffix(filler).trim()
                    changed = true
                }
            }
        }
        return result
    }

    /** Best tier this contact achieves against any query variant, or null for no match. */
    private fun score(
        contact: Contact,
        candidates: List<String>,
        phoneticKeys: List<Pair<String, Boolean>>,
    ): Tier? {
        if (contact.numbers.isEmpty()) return null
        val name = CommandText.normalize(contact.displayName)
        val tokens = name.split(" ").filter { it.isNotBlank() }

        var best: Tier? = null
        fun consider(tier: Tier) {
            if (best == null || tier.ordinal < best!!.ordinal) best = tier
        }

        for ((index, candidate) in candidates.withIndex()) {
            // The first variant is what the user actually said; later ones are kinship
            // expansions, which are a slightly weaker signal and rank accordingly.
            val exactTier = if (index == 0) Tier.EXACT else Tier.KINSHIP
            when {
                name == candidate -> consider(exactTier)
                tokens.any { it == candidate } -> consider(Tier.TOKEN)
                name.startsWith(candidate) && candidate.length >= MIN_PREFIX_LENGTH ->
                    consider(Tier.PREFIX)
                tokens.any { it.startsWith(candidate) && candidate.length >= MIN_PREFIX_LENGTH } ->
                    consider(Tier.PREFIX)
                isFuzzyMatch(name, tokens, candidate) -> consider(Tier.FUZZY)
            }
        }

        // Checked once per contact rather than per variant: the key is a property of
        // the name, and the kinship expansions are already in [phoneticKeys].
        if (best == null && phoneticKeys.isNotEmpty() && isPhoneticMatch(contact, phoneticKeys)) {
            consider(Tier.PHONETIC)
        }
        return best
    }

    /**
     * Whole name first, then each token, so "จอห์น" reaches a contact stored as
     * "John Smith" the same way the written tiers reach "สมชาย" inside "พี่สมชาย".
     *
     * **Only across scripts.** Bridging Thai and Latin spellings is the entire reason
     * this tier exists; between two Thai names it would add nothing but risk, because a
     * phonetic key drops tone marks and "แม่" and "แม้" are then the same sound. Those
     * are different people, and the written tiers already tell them apart perfectly.
     */
    private fun isPhoneticMatch(
        contact: Contact,
        phoneticKeys: List<Pair<String, Boolean>>,
    ): Boolean {
        val contactIsThai = NamePhonetics.isThaiScript(contact.displayName)
        val crossScript = phoneticKeys.filter { (_, keyIsThai) -> keyIsThai != contactIsThai }
        if (crossScript.isEmpty()) return false

        val keys = crossScript.map { (key, _) -> key }
        NamePhonetics.key(contact.displayName)?.let { if (it in keys) return true }
        return contact.displayName.split(" ", "-").any { token ->
            NamePhonetics.key(token)?.let { it in keys } == true
        }
    }

    /**
     * Fuzzy matching, kept deliberately hard to reach: only for queries of at least
     * [MIN_FUZZY_LENGTH] characters, and with a fixed edit budget rather than one that
     * grows with length. Short names are exactly where a proportional budget goes
     * wrong — "แม่" and "แม้" are one edit apart and are different people.
     */
    private fun isFuzzyMatch(name: String, tokens: List<String>, candidate: String): Boolean {
        if (candidate.length < MIN_FUZZY_LENGTH) return false
        val budget = if (candidate.length <= 7) 1 else 2
        if (CommandText.levenshteinDistance(name, candidate) <= budget) return true
        return tokens.any { CommandText.levenshteinDistance(it, candidate) <= budget }
    }

    private fun isDialable(character: Char) = character.isDigit() || character == '+'

    private const val MIN_FUZZY_LENGTH = 4
    private const val MIN_PREFIX_LENGTH = 3
}
