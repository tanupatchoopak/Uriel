package com.archangel.assistant

import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.archangel.assistant.ui.CardShape

/** One thing Uriel can do: a name, what happens, and phrases that work. */
private data class Capability(
    @StringRes val title: Int,
    @StringRes val body: Int,
    @StringRes val examples: Int,
)

private val CAPABILITIES = listOf(
    Capability(R.string.help_apps_title, R.string.help_apps_body, R.string.help_apps_examples),
    Capability(R.string.help_music_title, R.string.help_music_body, R.string.help_music_examples),
    Capability(R.string.help_call_title, R.string.help_call_body, R.string.help_call_examples),
    Capability(R.string.help_message_title, R.string.help_message_body, R.string.help_message_examples),
    Capability(R.string.help_alarm_title, R.string.help_alarm_body, R.string.help_alarm_examples),
    Capability(R.string.help_nav_title, R.string.help_nav_body, R.string.help_nav_examples),
    Capability(R.string.help_search_title, R.string.help_search_body, R.string.help_search_examples),
    Capability(R.string.help_settings_title, R.string.help_settings_body, R.string.help_settings_examples),
)

/**
 * "What can Uriel do" — the answer to the first question anyone has after setup, and
 * the reason the home screen is no longer a wall of permission rows. Ends with what it
 * will *not* do, because the prepare-only design is the thing a new user would
 * otherwise mistake for a bug ("it didn't actually call").
 */
@Composable
internal fun HelpScreen(onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.help_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onBack) { Text(stringResource(R.string.settings_back)) }
        }
        Text(
            stringResource(R.string.help_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        CAPABILITIES.forEach { CapabilityCard(it) }

        Card(
            shape = CardShape,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.primary, CardShape),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.help_safety_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(stringResource(R.string.help_safety_body), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun CapabilityCard(capability: Capability) {
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(capability.title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(capability.body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.help_examples_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.padding(top = 6.dp),
            )
            Text(
                stringResource(capability.examples),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
