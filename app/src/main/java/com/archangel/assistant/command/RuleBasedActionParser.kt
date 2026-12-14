package com.archangel.assistant.command

import com.archangel.assistant.apps.AppsRepository

/**
 * Phase 1's [ActionParser]: turns a raw spoken/typed command ("เปิด YouTube",
 * "open camera") into an [Action.OpenApp] by stripping a leading trigger phrase
 * and fuzzy-matching the remainder against installed app labels and their
 * aliases, or [Action.Unrecognized] when nothing matched closely enough.
 */
class RuleBasedActionParser(private val appsRepository: AppsRepository) : ActionParser {

    /** How close a fuzzy match must be (0 = exact, higher = looser) relative to query length. */
    private val maxRelativeDistance = 0.34

    override fun parse(rawCommand: String, onResult: (Action) -> Unit) {
        onResult(resolve(rawCommand))
    }

    private fun resolve(rawCommand: String): Action {
        val query = CommandText.stripLeadPhrase(CommandText.normalize(rawCommand))
        if (query.isBlank()) return Action.Unrecognized(rawCommand)

        val apps = appsRepository.getLaunchableApps()

        val exactMatch = apps.firstOrNull { app ->
            CommandText.normalize(app.label) == query || appsRepository.getAliasesFor(app.packageName)
                .any { CommandText.normalize(it) == query }
        }
        if (exactMatch != null) return Action.OpenApp(exactMatch)

        val containsMatch = apps.firstOrNull { app ->
            val candidates = listOf(CommandText.normalize(app.label)) +
                appsRepository.getAliasesFor(app.packageName).map(CommandText::normalize)
            candidates.any { it.contains(query) || query.contains(it) }
        }
        if (containsMatch != null) return Action.OpenApp(containsMatch)

        val bestFuzzy = apps
            .flatMap { app ->
                val candidates = listOf(CommandText.normalize(app.label)) +
                    appsRepository.getAliasesFor(app.packageName).map(CommandText::normalize)
                candidates.map { candidate -> app to CommandText.levenshteinDistance(candidate, query) }
            }
            .minByOrNull { (_, distance) -> distance }

        if (bestFuzzy != null) {
            val (app, distance) = bestFuzzy
            val threshold = (query.length * maxRelativeDistance).coerceAtLeast(1.0)
            if (distance <= threshold) return Action.OpenApp(app)
        }

        return Action.Unrecognized(rawCommand)
    }
}
