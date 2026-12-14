package com.archangel.assistant.apps

import android.content.Intent

/**
 * In-memory [AppsRepository] — lets the command parsers be tested as plain JVM code,
 * with no PackageManager, Robolectric, or mocking framework.
 *
 * Shared by [com.archangel.assistant.command.RuleBasedActionParserTest] and
 * [com.archangel.assistant.command.LlmActionParserTest]; they must agree on what
 * "installed" means, and two copies would drift.
 */
internal class FakeAppsRepository(
    private val apps: List<LaunchableApp>,
    private val aliases: Map<String, List<String>> = emptyMap(),
) : AppsRepository {
    override fun getLaunchableApps(): List<LaunchableApp> = apps
    override fun getAliasesFor(packageName: String): List<String> = aliases[packageName].orEmpty()

    /** Unused by the parsers, which only resolve names; launching is
     *  [com.archangel.assistant.command.ActionExecutor]'s concern. */
    override fun getLaunchIntentFor(packageName: String): Intent? = null
}
