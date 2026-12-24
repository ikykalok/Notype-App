package com.ikykalok.notype.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.ikykalok.notype.BuildConfig
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ikykalok.notype.data.ApiProviderEntity
import com.ikykalok.notype.data.NotypeLanguages
import com.ikykalok.notype.data.OverlayTriggerMode
import com.ikykalok.notype.data.ProviderProtocol
import com.ikykalok.notype.data.SttEngineMode
import com.ikykalok.notype.data.ThemePreference
import com.ikykalok.notype.offline.OfflineModelCatalog
import com.ikykalok.notype.ui.theme.NotypeColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    onOpenOverlaySettings: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val status by viewModel.systemStatus.collectAsState()
    val voiceProfile by viewModel.voiceProfile.collectAsState()
    val downloadedOfflineModels by viewModel.downloadedOfflineModels.collectAsState()
    val modelProgress by viewModel.modelDownloadProgress.collectAsState()
    val offlineMessage by viewModel.offlineActionMessage.collectAsState()
    val updateResult by viewModel.updateResult.collectAsState()
    val isCheckingUpdate by viewModel.isCheckingUpdate.collectAsState()
    val updateMessage by viewModel.updateStatusMessage.collectAsState()
    val diagnosticsSummary by viewModel.diagnosticsSummary.collectAsState()
    var showDiagnostics by remember { mutableStateOf(false) }
    val context = LocalContext.current

    val importBinLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: "custom_model.bin"
            viewModel.importLocalModelUri(context, uri, name)
        }
    }

    var showProviderSheet by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<ApiProviderEntity?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)

        // 1. API Providers & Split Routing
        SettingsCard(title = "API Providers & Routing") {
            Text(
                "Keys live in Android Keystore AES-256-GCM encrypted storage. Zero Notype servers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // STT Source selector
            SettingSwitch(
                title = "Use Android On-Device Speech for STT",
                subtitle = "Pair with FreeLLMAPI or Ollama without needing a Whisper API key",
                checked = settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE,
                onCheckedChange = { useDevice ->
                    viewModel.updateSettings {
                        it.copy(
                            sttEngineMode = if (useDevice) SttEngineMode.ANDROID_ON_DEVICE else SttEngineMode.API_PROVIDER
                        )
                    }
                }
            )

            SettingSwitch(
                title = "Split STT & LLM Providers",
                subtitle = "Use one provider for speech-to-text and another (e.g. FreeLLMAPI) for cleanup",
                checked = settings.splitProvidersEnabled,
                onCheckedChange = { split ->
                    viewModel.updateSettings { it.copy(splitProvidersEnabled = split) }
                }
            )

            HorizontalDivider()

            providers.forEach { provider ->
                val isSttActive = settings.sttEngineMode == SttEngineMode.API_PROVIDER &&
                    settings.activeSttProviderId == provider.id
                val effectiveLlmId = if (settings.splitProvidersEnabled) settings.activeLlmProviderId else settings.activeSttProviderId
                val isLlmActive = effectiveLlmId == provider.id

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .clickable {
                            editingProvider = provider
                            showProviderSheet = true
                        }
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(provider.name, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${provider.baseUrl} · ${provider.llmModel.ifBlank { "default" }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                            if (provider.supportsStt) {
                                RoleBadge(
                                    label = if (isSttActive) "STT Active" else "Set STT",
                                    active = isSttActive,
                                    onClick = {
                                        viewModel.updateSettings {
                                            it.copy(
                                                sttEngineMode = SttEngineMode.API_PROVIDER,
                                                activeSttProviderId = provider.id
                                            )
                                        }
                                    }
                                )
                            }
                            RoleBadge(
                                label = if (isLlmActive) "LLM Active" else "Set LLM",
                                active = isLlmActive,
                                onClick = {
                                    viewModel.updateSettings {
                                        if (it.splitProvidersEnabled) it.copy(activeLlmProviderId = provider.id)
                                        else it.copy(
                                            activeLlmProviderId = provider.id,
                                            activeSttProviderId = if (provider.supportsStt) provider.id else it.activeSttProviderId
                                        )
                                    }
                                }
                            )
                        }
                    }
                    IconButton(onClick = {
                        editingProvider = provider
                        showProviderSheet = true
                    }) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit provider", modifier = Modifier.size(18.dp))
                    }
                }
            }

            OutlinedButton(
                onClick = {
                    editingProvider = null
                    showProviderSheet = true
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add Custom / Preset Provider")
            }

            LanguageDropdown(
                label = "Spoken Dictation Language",
                selectedCode = settings.transcriptionLanguage,
                includeAuto = true,
                onSelect = { code -> viewModel.updateSettings { it.copy(transcriptionLanguage = code) } }
            )

            LanguageDropdown(
                label = "Output Translation Language (Optional)",
                selectedCode = settings.outputLanguage,
                includeAuto = false,
                useNameAsValue = true,
                onSelect = { langName -> viewModel.updateSettings { it.copy(outputLanguage = langName) } }
            )

            SettingSwitch(
                title = "Translation Dictation Mode",
                subtitle = "Automatically translate clean speech into your chosen output language",
                checked = settings.translationMode,
                onCheckedChange = { enabled -> viewModel.updateSettings { it.copy(translationMode = enabled) } }
            )

            val activeStt = providers.firstOrNull { it.id == settings.activeSttProviderId }
            if (activeStt?.protocol == ProviderProtocol.SARVAM_AI.name) {
                Text("Sarvam Saaras Mode", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("codemix", "transcribe", "verbatim", "translate", "translit").forEach { mode ->
                        ChoiceChip(
                            label = mode,
                            selected = settings.sarvamMode == mode,
                            onClick = { viewModel.updateSettings { it.copy(sarvamMode = mode) } }
                        )
                    }
                }
            }
        }

        // 2. Triggers, Keyboard & Overlay
        SettingsCard(title = "Triggers & System Integration") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenImeSettings, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Keyboard, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (status.isImeEnabled) "Keyboard On" else "Enable Keyboard")
                }
                OutlinedButton(onClick = onOpenOverlaySettings, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (status.hasOverlayPermission) "Overlay Granted" else "Allow Overlay")
                }
            }

            OutlinedButton(onClick = onOpenAccessibilitySettings, modifier = Modifier.fillMaxWidth()) {
                Icon(
                    imageVector = if (status.isAccessibilityEnabled) Icons.Default.CheckCircle else Icons.Default.Security,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(if (status.isAccessibilityEnabled) "Accessibility Service Enabled" else "Enable Accessibility Service (Optional)")
            }

            Text("Floating Overlay Gesture", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OverlayTriggerMode.entries.forEach { mode ->
                    val selected = settings.overlayTriggerMode == mode
                    ChoiceChip(
                        label = mode.label,
                        selected = selected,
                        onClick = { viewModel.updateSettings { it.copy(overlayTriggerMode = mode) } }
                    )
                }
            }

            SettingSwitch(
                title = "Notch-Style Live Indicator Pill",
                subtitle = "Shows waveform, mode, and Paste Again controls at top of screen",
                checked = settings.showNotchIndicator,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(showNotchIndicator = v) } }
            )
            SettingSwitch(
                title = "Haptic Feedback",
                subtitle = "Subtle tactile click when starting or stopping dictation",
                checked = settings.hapticsEnabled,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(hapticsEnabled = v) } }
            )
            SettingSwitch(
                title = "VAD Silence Trimming",
                subtitle = "Automatically trim leading/trailing dead air before uploading for faster latency",
                checked = settings.vadTrimSilence,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(vadTrimSilence = v) } }
            )
            SettingSwitch(
                title = "Auto-Endpoint on Speech Pause",
                subtitle = "Hands-free auto-finish when you pause after speaking",
                checked = settings.autoEndpointEnabled,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(autoEndpointEnabled = v) } }
            )
        }

        // 3. Privacy & Opt-In Features (all disabled by default)
        SettingsCard(title = "Privacy & Opt-In Features") {
            SettingSwitch(
                title = "Insert into Original Field",
                subtitle = "Off by default. Keeps dictation tied to the field where it started; uses Paste Again pill if focus changed.",
                checked = settings.originalFieldInsertionEnabled,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(originalFieldInsertionEnabled = v) } }
            )
            SettingSwitch(
                title = "Clipboard Fallback",
                subtitle = "Copy transcript to clipboard automatically if direct field insertion is unavailable",
                checked = settings.copyToClipboardFallback,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(copyToClipboardFallback = v) } }
            )
            SettingSwitch(
                title = "Voice Profile (Local Stats Only)",
                subtitle = "Off by default. Counts words spoken, pace, and mid-sentence names locally — never raw sentences.",
                checked = settings.voiceProfileEnabled,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(voiceProfileEnabled = v) } }
            )
            SettingSwitch(
                title = "Learn from Corrections",
                subtitle = "Off by default. Adds small spelling fixes you make right after dictation to Custom Vocabulary.",
                checked = settings.learnFromCorrectionsEnabled,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(learnFromCorrectionsEnabled = v) } }
            )
            SettingSwitch(
                title = "Attach Screen Context in Voice Assistant",
                subtitle = "Off by default. Includes visible Accessibility screen text when asking Voice Assistant.",
                checked = settings.assistantAttachContext,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(assistantAttachContext = v) } }
            )
            SettingSwitch(
                title = "Retain Audio Clips in Run Log",
                subtitle = "Off by default. Saves local WAV clips for playback in Run Log (trimmed at 500 entries).",
                checked = settings.retainAudioInRunLog,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(retainAudioInRunLog = v) } }
            )

            if (settings.voiceProfileEnabled) {
                val pace = viewModel.container.voiceProfileRepository.speakingPaceWpm(voiceProfile)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("Voice Profile Summary", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "${voiceProfile.spokenWords} words · ${voiceProfile.dictations} dictations · ${if (pace > 0) "$pace WPM" else "– WPM"}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (voiceProfile.topWords.isNotEmpty()) {
                        val top3 = voiceProfile.topWords.entries.take(3).joinToString(", ") { "${it.key} (${it.value})" }
                        Text("Top words: $top3", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { viewModel.clearVoiceProfile() }) {
                        Text("Reset Voice Profile", color = NotypeColors.Red)
                    }
                }
            }
        }

        // 4. Appearance
        SettingsCard(title = "Offline Mode & GGML Models") {
            Text(
                "Run 100% offline with zero API keys or internet via native whisper.cpp + Silero GGML VAD.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SettingSwitch(
                title = "Use Offline Whisper Engine",
                subtitle = "Zero-API local speech recognition (${settings.offlineModelId})",
                checked = settings.sttEngineMode == SttEngineMode.OFFLINE_WHISPER_CPP,
                onCheckedChange = { useOffline ->
                    viewModel.updateSettings {
                        it.copy(
                            sttEngineMode = if (useOffline) SttEngineMode.OFFLINE_WHISPER_CPP else SttEngineMode.API_PROVIDER
                        )
                    }
                }
            )
            SettingSwitch(
                title = "Hybrid LLM Polish",
                subtitle = "Off = 100% offline rules + snippets. On = pair offline STT with FreeLLMAPI/Ollama/Groq cleanup.",
                checked = settings.offlineHybridLlm,
                onCheckedChange = { hybrid -> viewModel.updateSettings { it.copy(offlineHybridLlm = hybrid) } }
            )
            SettingSwitch(
                title = "GGML Silero Neural VAD",
                subtitle = "Filter dead silence before decoding (download ggml-silero-v6.2.0 below)",
                checked = settings.offlineVadEnabled,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(offlineVadEnabled = v) } }
            )
            SettingSwitch(
                title = "Offline TinyDiarize (-tdrz)",
                subtitle = "Zero-token speaker turn detection when using small.en-tdrz",
                checked = settings.offlineTdrzEnabled,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(offlineTdrzEnabled = v) } }
            )

            if (!offlineMessage.isNullOrBlank()) {
                Text(offlineMessage!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }

            if (modelProgress != null) {
                val p = modelProgress!!
                val ratio = if (p.totalBytes > 0) (p.downloadedBytes.toFloat() / p.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Downloading ${p.modelId}: ${(ratio * 100).toInt()}% · ${String.format("%.1f", p.mbPerSecond)} MB/s",
                        style = MaterialTheme.typography.labelSmall
                    )
                    LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = { viewModel.cancelModelDownload() }) {
                        Text("Cancel Download", color = NotypeColors.Red)
                    }
                }
            }

            OfflineModelCatalog.entries.forEach { spec ->
                val isDownloaded = downloadedOfflineModels.contains(spec.id)
                val isSelected = settings.offlineModelId == spec.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(spec.title, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${spec.tier.label} · ${spec.sizeMb} MB · ${if (spec.multilingual) "99 Langs" else "English"}${if (spec.supportsTinyDiarize) " · TinyDiarize" else ""}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isDownloaded) {
                        if (spec.tier != com.ikykalok.notype.offline.OfflineModelTier.VAD) {
                            RoleBadge(
                                label = if (isSelected) "Active" else "Use",
                                active = isSelected,
                                onClick = {
                                    viewModel.updateSettings {
                                        it.copy(
                                            offlineModelId = spec.id,
                                            sttEngineMode = SttEngineMode.OFFLINE_WHISPER_CPP
                                        )
                                    }
                                }
                            )
                        }
                        IconButton(onClick = { viewModel.deleteOfflineModel(spec.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete model", tint = NotypeColors.Red, modifier = Modifier.size(18.dp))
                        }
                    } else {
                        IconButton(onClick = { viewModel.downloadOfflineModel(spec) }) {
                            Icon(Icons.Default.Download, contentDescription = "Download model", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { importBinLauncher.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Import .bin")
                }
                OutlinedButton(
                    onClick = { viewModel.unloadOfflineModel() },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Unload RAM")
                }
            }
        }

        // 5. Appearance
        SettingsCard(title = "Appearance") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ThemePreference.entries.forEach { pref ->
                    ChoiceChip(
                        label = pref.label,
                        selected = settings.themePreference == pref,
                        onClick = { viewModel.updateSettings { it.copy(themePreference = pref) } }
                    )
                }
            }
        }

        // 6. Updates & Local Diagnostics (Zero Telemetry)
        SettingsCard(title = "Updates & Diagnostics") {
            Text(
                "Installed: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!updateMessage.isNullOrBlank()) {
                Text(
                    updateMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (updateResult?.hasUpdate == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                )
            }
            if (updateResult?.hasUpdate == true && !updateResult?.releaseNotes.isNullOrBlank()) {
                Text(
                    updateResult!!.releaseNotes.lines().take(6).joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { viewModel.checkForUpdates() },
                    enabled = !isCheckingUpdate,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (isCheckingUpdate) "Checking..." else "Check Updates")
                }
                if (updateResult?.hasUpdate == true) {
                    OutlinedButton(
                        onClick = {
                            val target = updateResult?.apkDownloadUrl ?: updateResult?.releasePageUrl
                            if (!target.isNullOrBlank()) {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Download APK")
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        viewModel.refreshDiagnostics()
                        showDiagnostics = !showDiagnostics
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (showDiagnostics) "Hide Diagnostics" else "Local Diagnostics")
                }
                if (showDiagnostics && diagnosticsSummary.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Notype Diagnostics", diagnosticsSummary))
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Copy")
                    }
                }
            }
            if (showDiagnostics && diagnosticsSummary.isNotBlank()) {
                Text(
                    diagnosticsSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(onClick = { viewModel.clearCrashDiagnostics() }) {
                    Text("Clear Crash Log", color = NotypeColors.Red)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }

    if (showProviderSheet) {
        ApiProviderSheet(
            viewModel = viewModel,
            editingProvider = editingProvider,
            onDismiss = { showProviderSheet = false }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun SettingSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun RoleBadge(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun ChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun LanguageDropdown(
    label: String,
    selectedCode: String,
    includeAuto: Boolean,
    useNameAsValue: Boolean = false,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val display = if (selectedCode.isBlank()) {
        if (includeAuto) "Auto-detect" else "None (Keep spoken language)"
    } else if (useNameAsValue) {
        selectedCode
    } else {
        NotypeLanguages.nameForCode(selectedCode).ifBlank { selectedCode }
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                .clickable { expanded = true }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(display, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            }
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }

        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            NotypeLanguages.options.forEach { opt ->
                val value = if (useNameAsValue) (if (opt.code.isEmpty()) "" else opt.name) else opt.code
                val itemLabel = if (opt.code.isEmpty() && !includeAuto) "None (Keep spoken language)" else opt.name
                DropdownMenuItem(
                    text = { Text(itemLabel) },
                    onClick = {
                        onSelect(value)
                        expanded = false
                    }
                )
            }
        }
    }
}
