package com.archangel.assistant

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedButton
import com.archangel.assistant.ui.CardShape
import com.archangel.assistant.ui.DoneLabel
import com.archangel.assistant.ui.HaloTitle
import com.archangel.assistant.ui.SectionLabel
import com.archangel.assistant.ui.StepCard
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.archangel.assistant.spotify.SpotifyAuth
import com.archangel.assistant.llm.LlmModelManager
import com.archangel.assistant.llm.LlmModelState
import com.archangel.assistant.service.OverlayService
import com.archangel.assistant.settings.ArchangelPrefs
import com.archangel.assistant.ui.theme.ArchangelTheme
import com.archangel.assistant.voice.VoiceOutputManager
import com.archangel.assistant.wakeword.ModelState
import com.archangel.assistant.wakeword.WakeWordModelManager

/** The app's three panes. An enum so rememberSaveable can keep it across rotation. */
private enum class Pane { Home, Settings, Help }

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ArchangelTheme {
                // Android 15+ draws apps edge to edge, so scrolled content would otherwise
                // slide under the status bar's clock and icons.
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    // Two panes rather than a second Activity or a navigation library:
                    // the app has exactly one screen today and the service is started
                    // from it. rememberSaveable so a rotation doesn't dump the user back
                    // to onboarding, and BackHandler so the system Back button returns
                    // here instead of leaving the app from the settings pane.
                    var pane by rememberSaveable { mutableStateOf(Pane.Home) }
                    BackHandler(enabled = pane != Pane.Home) { pane = Pane.Home }

                    when (pane) {
                        Pane.Home -> HomeScreen(
                            onOpenSettings = { pane = Pane.Settings },
                            onOpenHelp = { pane = Pane.Help },
                        )
                        Pane.Settings -> SettingsScreen(onBack = { pane = Pane.Home })
                        Pane.Help -> HelpScreen(onBack = { pane = Pane.Home })
                    }
                }
            }
        }
    }
}

private fun hasMicPermission(context: android.content.Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

// minSdk 30 already exceeds M (23), where the overlay permission check was introduced.
private fun hasOverlayPermission(context: android.content.Context) = Settings.canDrawOverlays(context)

/**
 * POST_NOTIFICATIONS is a runtime permission only from Android 13 (API 33) on; below
 * that, notifications aren't gated by a runtime permission and this is always true.
 * Without it, [com.archangel.assistant.service.OverlayService]'s foreground-service
 * notification — including its "Stop Archangel" action — never becomes visible, even
 * though the service itself keeps running unaffected; that silent gap (service alive,
 * only its one on-screen control invisible) is exactly what motivated adding this check.
 */
/** Optional: only "โทรหา…"/"ส่งข้อความหา…" need it, and both degrade without it. */
private fun hasContactsPermission(context: android.content.Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

private fun hasNotificationPermission(context: android.content.Context) =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ContextCompat.checkSelfPermission(
        context, Manifest.permission.POST_NOTIFICATIONS
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED


/** One labelled slider with its current value shown, committed when the drag ends. */
@Composable
private fun SliderSetting(
    label: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
    onCommit: () -> Unit,
) {
    Column {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f))
            Text(valueLabel, style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            // Written to disk on release, not on every frame of the drag.
            onValueChangeFinished = onCommit,
        )
    }
}

/**
 * The tunable knobs, split out from onboarding because they are a different question:
 * onboarding asks "can this run at all", settings asks "how should it behave".
 */
@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { ArchangelPrefs(context) }

    // Its own engine, so the sliders can be judged by ear here without going through a
    // wake word. Shut down on dispose — a TextToSpeech left open holds a service binding.
    val voice = remember { VoiceOutputManager(context) }
    DisposableEffect(Unit) { onDispose { voice.shutdown() } }

    var speechRate by remember { mutableStateOf(prefs.speechRate) }
    var speechPitch by remember { mutableStateOf(prefs.speechPitch) }
    var wakeConfidence by remember { mutableStateOf(prefs.wakeConfidencePercent.toFloat()) }
    var wakeConfidenceAlone by remember {
        mutableStateOf(prefs.wakeConfidenceAlonePercent.toFloat())
    }
    var llmEnabled by remember { mutableStateOf(prefs.llmEnabled) }
    val llmModelManager = remember { LlmModelManager(context) }
    var llmModelPresent by remember { mutableStateOf(llmModelManager.isModelReady()) }
    var confirmDeleteModel by remember { mutableStateOf(false) }

    var ttsEngine by remember { mutableStateOf(prefs.ttsEngine) }
    var ttsVoice by remember { mutableStateOf(prefs.ttsVoice) }
    var englishForLatin by remember { mutableStateOf(prefs.englishVoiceForLatin) }
    var engines by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var voices by remember { mutableStateOf<List<VoiceOption>>(emptyList()) }
    var autoVoiceName by remember { mutableStateOf<String?>(null) }

    // The lists exist only once the engine has bound, and change when the engine does.
    fun refreshVoices() = voice.reload {
        engines = voice.engines()
        voices = voice.thaiVoices().map { VoiceOption(it.name, it.quality, it.isNetworkConnectionRequired) }
            .sortedWith(compareBy<VoiceOption> { it.network }.thenByDescending { it.quality })
        autoVoiceName = voice.defaultThaiVoice()?.name
    }
    DisposableEffect(Unit) {
        refreshVoices()
        onDispose { }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(
                stringResource(R.string.onboarding_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onBack) { Text(stringResource(R.string.settings_back)) }
        }

        HorizontalDivider()
        Text(
            stringResource(R.string.settings_voice_section),
            style = MaterialTheme.typography.titleMedium,
        )

        SliderSetting(
            label = stringResource(R.string.settings_speech_rate),
            valueLabel = stringResource(R.string.settings_multiplier, speechRate),
            value = speechRate,
            valueRange = ArchangelPrefs.Defaults.MIN_SPEECH_RATE..ArchangelPrefs.Defaults.MAX_SPEECH_RATE,
            steps = SPEECH_SLIDER_STEPS,
            onValueChange = { speechRate = it },
            onCommit = { prefs.speechRate = speechRate },
        )

        SliderSetting(
            label = stringResource(R.string.settings_speech_pitch),
            valueLabel = stringResource(R.string.settings_multiplier, speechPitch),
            value = speechPitch,
            valueRange = ArchangelPrefs.Defaults.MIN_SPEECH_PITCH..ArchangelPrefs.Defaults.MAX_SPEECH_PITCH,
            steps = SPEECH_SLIDER_STEPS,
            onValueChange = { speechPitch = it },
            onCommit = { prefs.speechPitch = speechPitch },
        )

        DropdownSetting(
            label = stringResource(R.string.settings_tts_engine),
            selected = engines.firstOrNull { it.first == ttsEngine }?.second
                ?: stringResource(R.string.settings_tts_system_default),
            options = listOf<Pair<String?, String>>(null to stringResource(R.string.settings_tts_system_default)) +
                engines.map { it.first to it.second },
            onSelect = { pkg ->
                ttsEngine = pkg
                ttsVoice = null
                prefs.ttsEngine = pkg
                prefs.ttsVoice = null
                refreshVoices()
            },
        )

        DropdownSetting(
            label = stringResource(R.string.settings_tts_voice),
            selected = ttsVoice ?: stringResource(R.string.settings_tts_voice_auto, autoVoiceName ?: "…"),
            options = listOf<Pair<String?, String>>(
                null to stringResource(R.string.settings_tts_voice_auto, autoVoiceName ?: "…")
            ) + voices.map { it.name to it.label(context) },
            onSelect = { name ->
                ttsVoice = name
                prefs.ttsVoice = name
                refreshVoices()
            },
        )

        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(stringResource(R.string.settings_english_for_latin), modifier = Modifier.weight(1f))
            Switch(
                checked = englishForLatin,
                onCheckedChange = {
                    englishForLatin = it
                    prefs.englishVoiceForLatin = it
                },
            )
        }
        Text(
            stringResource(R.string.settings_english_for_latin_hint),
            style = MaterialTheme.typography.bodySmall,
        )

        Button(onClick = { voice.speak(context.getString(R.string.settings_voice_sample)) }) {
            Text(stringResource(R.string.settings_test_voice))
        }

        HorizontalDivider()
        Text(
            stringResource(R.string.settings_wake_section),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            stringResource(R.string.settings_wake_hint),
            style = MaterialTheme.typography.bodySmall,
        )

        SliderSetting(
            label = stringResource(R.string.settings_wake_confidence),
            valueLabel = stringResource(R.string.settings_percent, wakeConfidence.toInt()),
            value = wakeConfidence,
            valueRange = CONFIDENCE_RANGE,
            steps = CONFIDENCE_SLIDER_STEPS,
            onValueChange = { wakeConfidence = it },
            onCommit = { prefs.wakeConfidencePercent = wakeConfidence.toInt() },
        )

        SliderSetting(
            label = stringResource(R.string.settings_wake_confidence_alone),
            valueLabel = stringResource(R.string.settings_percent, wakeConfidenceAlone.toInt()),
            value = wakeConfidenceAlone,
            valueRange = CONFIDENCE_RANGE,
            steps = CONFIDENCE_SLIDER_STEPS,
            onValueChange = { wakeConfidenceAlone = it },
            onCommit = { prefs.wakeConfidenceAlonePercent = wakeConfidenceAlone.toInt() },
        )

        HorizontalDivider()
        Text(
            stringResource(R.string.settings_llm_section),
            style = MaterialTheme.typography.titleMedium,
        )

        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(stringResource(R.string.settings_llm_enabled), modifier = Modifier.weight(1f))
            Switch(
                checked = llmEnabled,
                onCheckedChange = {
                    llmEnabled = it
                    prefs.llmEnabled = it
                },
            )
        }
        Text(
            stringResource(R.string.settings_llm_hint),
            style = MaterialTheme.typography.bodySmall,
        )

        HorizontalDivider()
        Text(
            stringResource(R.string.settings_model_section),
            style = MaterialTheme.typography.titleMedium,
        )
        // Behind a confirmation, and on this pane rather than the home screen: it is
        // the one action in the app that throws away a 2.6 GB download.
        if (llmModelPresent) {
            OutlinedButton(onClick = { confirmDeleteModel = true }) {
                Text(stringResource(R.string.llm_model_delete), color = MaterialTheme.colorScheme.error)
            }
        } else {
            Text(
                stringResource(R.string.settings_model_absent),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (confirmDeleteModel) {
        AlertDialog(
            onDismissRequest = { confirmDeleteModel = false },
            title = { Text(stringResource(R.string.settings_model_delete_confirm_title)) },
            text = { Text(stringResource(R.string.settings_model_delete_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteModel = false
                    llmModelManager.deleteModel()
                    llmModelPresent = false
                }) {
                    Text(stringResource(R.string.settings_model_delete_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteModel = false }) {
                    Text(stringResource(R.string.llm_model_cancel))
                }
            },
        )
    }
}

/** One installed Thai voice, as the settings screen shows it. */
private data class VoiceOption(val name: String, val quality: Int, val network: Boolean) {
    fun label(context: android.content.Context): String =
        if (network) context.getString(R.string.settings_tts_voice_network, name) else name
}

/**
 * A labelled value that opens a menu of choices. Material's `ExposedDropdownMenuBox` is
 * still experimental; a plain [DropdownMenu] anchored to a button is not.
 */
@Composable
private fun DropdownSetting(
    label: String,
    selected: String,
    options: List<Pair<String?, String>>,
    onSelect: (String?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label)
        TextButton(onClick = { open = true }) { Text(selected) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        open = false
                        onSelect(value)
                    },
                )
            }
        }
    }
}

/** 50–100% in steps of 5: ten intervals, so nine stops in between. */
private val CONFIDENCE_RANGE =
    ArchangelPrefs.Defaults.MIN_CONFIDENCE_PERCENT.toFloat()..
        ArchangelPrefs.Defaults.MAX_CONFIDENCE_PERCENT.toFloat()
private const val CONFIDENCE_SLIDER_STEPS = 9

/** 0.5–2.0 in steps of 0.1: fifteen intervals, so fourteen stops in between. */
private const val SPEECH_SLIDER_STEPS = 14

/**
 * The home screen, organised around the one question a user opening it has: *can I use
 * it yet, and if not, what is left?*
 *
 * - A status card at the top answers that directly, and holds the start button — at
 *   the top, where it cannot be scrolled out of reach.
 * - Required steps come next, each a card with a tick once done.
 * - Optional extras come last, clearly labelled as optional.
 *
 * The destructive "delete model" action that used to sit directly above the start
 * button is gone from here; it lives in settings, behind a confirmation.
 */
@Composable
private fun HomeScreen(onOpenSettings: () -> Unit, onOpenHelp: () -> Unit) {
    val context = LocalContext.current

    var micGranted by remember { mutableStateOf(hasMicPermission(context)) }
    var overlayGranted by remember { mutableStateOf(hasOverlayPermission(context)) }
    var notificationGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    var contactsGranted by remember { mutableStateOf(hasContactsPermission(context)) }
    var started by remember { mutableStateOf(false) }

    // Not a permission: an account link, undone from here or from Spotify's own site.
    // Re-read on return because the consent screen happens in the browser.
    val spotifyAuth = remember { SpotifyAuth(context) }
    var spotifyConnected by remember { mutableStateOf(spotifyAuth.isConnected()) }

    val modelManager = remember { WakeWordModelManager(context) }
    var modelState by remember {
        mutableStateOf<ModelState>(if (modelManager.isModelReady()) ModelState.Ready else ModelState.NotDownloaded)
    }

    val llmModelManager = remember { LlmModelManager(context) }
    var llmState by remember {
        mutableStateOf<LlmModelState>(
            if (llmModelManager.isModelReady()) LlmModelState.Ready else LlmModelState.NotDownloaded
        )
    }
    var pendingMeteredDownload by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> micGranted = granted }

    val overlayPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { overlayGranted = hasOverlayPermission(context) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> notificationGranted = granted }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> contactsGranted = granted }

    // Recomposition alone will not notice a grant made in system settings or a link
    // made in the browser, so re-read everything whenever this screen comes back.
    // The model is re-read too: it can be deleted from the settings pane.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        spotifyConnected = spotifyAuth.isConnected()
        overlayGranted = hasOverlayPermission(context)
        if (llmState !is LlmModelState.Downloading) {
            llmState = if (llmModelManager.isModelReady()) LlmModelState.Ready else LlmModelState.NotDownloaded
        }
        onPauseOrDispose { }
    }

    val wakeReady = modelState is ModelState.Ready
    val remaining = listOf(micGranted, overlayGranted, notificationGranted, wakeReady).count { !it }
    val ready = remaining == 0

    // Scrollable because the list of cards is taller than the screen.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onOpenSettings) { Text(stringResource(R.string.settings_open)) }
        }
        HaloTitle(stringResource(R.string.app_name), stringResource(R.string.home_tagline))

        Card(
            shape = CardShape,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .then(
                    if (ready) Modifier.border(1.dp, MaterialTheme.colorScheme.primary, CardShape)
                    else Modifier
                ),
        ) {
            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (ready) stringResource(R.string.home_ready_title)
                    else stringResource(R.string.home_not_ready_title, remaining),
                    style = MaterialTheme.typography.titleLarge,
                    color = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    stringResource(
                        when {
                            started -> R.string.home_started
                            ready -> R.string.home_ready_body
                            else -> R.string.home_not_ready_body
                        }
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    enabled = ready,
                    onClick = {
                        val serviceIntent = Intent(context, OverlayService::class.java)
                        ContextCompat.startForegroundService(context, serviceIntent)
                        started = true
                    },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Text(stringResource(R.string.start_assistant), style = MaterialTheme.typography.titleMedium)
                }
                OutlinedButton(onClick = onOpenHelp, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.home_help_button))
                }
            }
        }

        SectionLabel(stringResource(R.string.home_required_section))

        PermissionStep(
            title = stringResource(R.string.step_mic_title),
            body = stringResource(R.string.step_mic_body),
            granted = micGranted,
            onGrant = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
        )
        PermissionStep(
            title = stringResource(R.string.step_overlay_title),
            body = stringResource(R.string.step_overlay_body),
            granted = overlayGranted,
            onGrant = {
                overlayPermissionLauncher.launch(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            },
        )
        PermissionStep(
            title = stringResource(R.string.step_notification_title),
            body = stringResource(R.string.step_notification_body),
            granted = notificationGranted,
            onGrant = { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
        )
        StepCard(
            title = stringResource(R.string.step_wake_title),
            body = stringResource(R.string.step_wake_body),
            done = wakeReady,
            trailing = {
                when (val state = modelState) {
                    is ModelState.Ready -> DoneLabel(stringResource(R.string.step_done))
                    is ModelState.Downloading -> DoneLabel("${state.progressPercent}%")
                    else -> Button(onClick = { modelManager.ensureModel { s -> modelState = s } }) {
                        Text(stringResource(R.string.download_model))
                    }
                }
            },
            below = {
                if (modelState is ModelState.Error) {
                    Text(
                        stringResource(R.string.model_download_error),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
        )

        // Optional, and deliberately not part of the start gate: the gate asks "will the
        // assistant work at all", and each of these fails that test for only some of
        // its actions. Mixing optional sensitive permissions in with the required ones
        // would also train reflexive granting.
        SectionLabel(stringResource(R.string.home_optional_section))

        PermissionStep(
            title = stringResource(R.string.step_contacts_title),
            body = stringResource(R.string.step_contacts_body),
            granted = contactsGranted,
            onGrant = { contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS) },
        )

        // The only thing in normal use that talks to a server. Stated plainly in the
        // card's own text, including the Premium requirement, because a connection that
        // silently does nothing on a free account would look like a bug.
        if (spotifyAuth.isConfigured()) {
            StepCard(
                title = stringResource(R.string.step_spotify_title),
                body = stringResource(R.string.step_spotify_body),
                done = spotifyConnected,
                trailing = {
                    if (spotifyConnected) {
                        DoneLabel(stringResource(R.string.step_done))
                    } else {
                        Button(onClick = {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(spotifyAuth.authorizeUrl()))
                            )
                        }) { Text(stringResource(R.string.spotify_connect)) }
                    }
                },
                // Below the text rather than beside it: as a trailing button the long
                // label squeezed the description into a narrow column.
                below = {
                    if (spotifyConnected) {
                        TextButton(onClick = {
                            spotifyAuth.disconnect()
                            spotifyConnected = false
                        }) {
                            Text(
                                stringResource(R.string.spotify_disconnect),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            )
        }

        // A ~2.6GB download; requiring it would hide a fully working keyword-based
        // assistant behind a quarter-hour setup. LlmEngine picks the model up lazily,
        // so downloading it later needs no restart.
        StepCard(
            title = stringResource(R.string.step_ai_title),
            body = stringResource(R.string.step_ai_body),
            done = llmState is LlmModelState.Ready,
            trailing = {
                when (val state = llmState) {
                    is LlmModelState.Ready -> DoneLabel(stringResource(R.string.step_done))
                    is LlmModelState.Downloading -> DoneLabel("${state.percent()}%")
                    else -> Button(onClick = {
                        when {
                            !llmModelManager.hasEnoughFreeSpace() ->
                                llmState = LlmModelState.Error(
                                    context.getString(
                                        R.string.llm_model_no_space,
                                        llmModelManager.freeSpaceBytes() / BYTES_PER_GB,
                                    )
                                )
                            // Never silently spend 2.6GB of the user's mobile data.
                            !llmModelManager.isOnUnmeteredNetwork() -> pendingMeteredDownload = true
                            else -> llmModelManager.ensureModel { s -> llmState = s }
                        }
                    }) { Text(stringResource(R.string.llm_model_download)) }
                }
            },
            below = {
                when (val state = llmState) {
                    is LlmModelState.Downloading -> {
                        LinearProgressIndicator(
                            progress = { state.fraction() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            stringResource(
                                R.string.llm_model_progress,
                                state.downloadedBytes / BYTES_PER_MB,
                                state.totalBytes / BYTES_PER_MB,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            stringResource(R.string.llm_model_keep_screen_on),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { llmModelManager.cancel() }) {
                            Text(stringResource(R.string.llm_model_cancel))
                        }
                    }
                    // Says "tap to continue downloading", not "try again": the partial
                    // file is kept deliberately, so a failure at 90% resumes.
                    is LlmModelState.Error -> Text(
                        state.message.ifBlank { stringResource(R.string.llm_model_error) },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    else -> {}
                }
            },
        )

        if (pendingMeteredDownload) {
            AlertDialog(
                onDismissRequest = { pendingMeteredDownload = false },
                title = { Text(stringResource(R.string.llm_model_metered_title)) },
                text = { Text(stringResource(R.string.llm_model_metered_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        pendingMeteredDownload = false
                        llmModelManager.ensureModel { state -> llmState = state }
                    }) { Text(stringResource(R.string.llm_model_metered_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingMeteredDownload = false }) {
                        Text(stringResource(R.string.llm_model_cancel))
                    }
                },
            )
        }
    }
}

/** A step that is one runtime permission: done once granted, otherwise an "allow" button. */
@Composable
private fun PermissionStep(title: String, body: String, granted: Boolean, onGrant: () -> Unit) {
    StepCard(
        title = title,
        body = body,
        done = granted,
        trailing = {
            if (granted) DoneLabel(stringResource(R.string.step_done))
            else Button(onClick = onGrant) { Text(stringResource(R.string.grant_permission)) }
        },
    )
}

private const val BYTES_PER_MB = 1024L * 1024
private const val BYTES_PER_GB = BYTES_PER_MB * 1024

private fun LlmModelState.Downloading.fraction(): Float =
    if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f

private fun LlmModelState.Downloading.percent(): Int = (fraction() * 100).toInt()
