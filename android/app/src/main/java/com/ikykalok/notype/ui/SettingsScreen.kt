package com.ikykalok.notype.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ikykalok.notype.BuildConfig
import com.ikykalok.notype.data.ApiProviderEntity
import com.ikykalok.notype.data.NotypeLanguages
import com.ikykalok.notype.data.OverlayTriggerMode
import com.ikykalok.notype.data.OverlayVisibilityMode
import com.ikykalok.notype.data.ProviderProtocol
import com.ikykalok.notype.data.SttEngineMode
import com.ikykalok.notype.data.ThemePreference
import com.ikykalok.notype.offline.OfflineModelCatalog
import com.ikykalok.notype.offline.OfflineModelTier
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
    val autoDetectResult by viewModel.autoDetectResult.collectAsState()
    val isAutoDetecting by viewModel.isAutoDetecting.collectAsState()
    val updateResult by viewModel.updateResult.collectAsState()
    val isCheckingUpdate by viewModel.isCheckingUpdate.collectAsState()
    val updateMessage by viewModel.updateStatusMessage.collectAsState()
    val diagnosticsSummary by viewModel.diagnosticsSummary.collectAsState()

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var showProviderSheet by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<ApiProviderEntity?>(null) }
    var quickApiKey by remember { mutableStateOf("") }
    var quickCustomUrl by remember { mutableStateOf("") }
    var showQuickKey by remember { mutableStateOf(false) }
    var showCustomUrlBox by remember { mutableStateOf(false) }
    var showAllOfflineModels by remember { mutableStateOf(false) }
    var showAdvancedSettings by remember { mutableStateOf(false) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var testAutoShowText by remember { mutableStateOf("") }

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

    val isOfflineTab = settings.sttEngineMode == SttEngineMode.OFFLINE_WHISPER_CPP
    val activeSttProvider = providers.firstOrNull { it.id == settings.activeSttProviderId }
    val activeOfflineSpec = OfflineModelCatalog.findByIdOrFilename(settings.offlineModelId)
    val needsMultilingualOffline = isOfflineTab &&
        activeOfflineSpec?.multilingual == false &&
        settings.transcriptionLanguage.isNotBlank() &&
        !settings.transcriptionLanguage.equals("en", ignoreCase = true)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)

        // 1. Voice & AI (Simple Cloud vs Offline Switch + Auto-Detect)
        SettingsCard(title = "1. Voice & AI") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ChoiceChip(
                    label = "Cloud API",
                    selected = !isOfflineTab,
                    onClick = {
                        viewModel.updateSettings { it.copy(sttEngineMode = SttEngineMode.API_PROVIDER) }
                    }
                )
                ChoiceChip(
                    label = "100% Offline",
                    selected = isOfflineTab,
                    onClick = {
                        viewModel.updateSettings { it.copy(sttEngineMode = SttEngineMode.OFFLINE_WHISPER_CPP) }
                    }
                )
            }

            if (!isOfflineTab) {
                val activeLabel = activeSttProvider?.let {
                    "${it.name} · ${it.sttModel.ifBlank { "On-Device STT" }}"
                } ?: "Groq"
                Text(
                    "Active: $activeLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )

                OutlinedTextField(
                    value = quickApiKey,
                    onValueChange = {
                        quickApiKey = it
                        viewModel.clearConnectionTestState()
                    },
                    label = { Text("Paste any API key (Auto-Detect)") },
                    placeholder = { Text("gsk_... or sk-... or AIza...") },
                    singleLine = true,
                    visualTransformation = if (showQuickKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row {
                            IconButton(onClick = {
                                clipboard.getText()?.text?.let {
                                    quickApiKey = it.trim()
                                    viewModel.clearConnectionTestState()
                                }
                            }) {
                                Icon(Icons.Default.ContentPaste, contentDescription = "Paste key")
                            }
                            IconButton(onClick = { showQuickKey = !showQuickKey }) {
                                Icon(
                                    if (showQuickKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "Toggle visibility"
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showCustomUrlBox = !showCustomUrlBox }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "FreeLLMAPI / Ollama / Custom Server",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Icon(
                        if (showCustomUrlBox) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                AnimatedVisibility(visible = showCustomUrlBox) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = quickCustomUrl,
                            onValueChange = { quickCustomUrl = it },
                            label = { Text("Base URL (Optional)") },
                            placeholder = { Text("http://127.0.0.1:31415/v1") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { quickCustomUrl = "http://127.0.0.1:31415/v1" }) {
                                Text("FreeLLMAPI")
                            }
                            OutlinedButton(onClick = { quickCustomUrl = "http://127.0.0.1:11434/v1" }) {
                                Text("Ollama")
                            }
                        }
                    }
                }

                if (autoDetectResult != null) {
                    Text(
                        autoDetectResult!!.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (autoDetectResult!!.success) MaterialTheme.colorScheme.primary else NotypeColors.Red,
                        fontWeight = FontWeight.Medium
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.autoDetectAndConnect(quickApiKey, quickCustomUrl) },
                        enabled = !isAutoDetecting && (quickApiKey.isNotBlank() || quickCustomUrl.isNotBlank()),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isAutoDetecting) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(if (isAutoDetecting) "Verifying..." else "Connect")
                    }
                    OutlinedButton(onClick = {
                        editingProvider = null
                        showProviderSheet = true
                    }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Presets")
                    }
                }
            } else {
                Text(
                    "Zero API keys or internet needed. Silero VAD is built-in.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (needsMultilingualOffline) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.1f))
                            .padding(10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "Selected language needs a Multilingual model (current model is English-only).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            val multiSpec = OfflineModelCatalog.entries.firstOrNull { it.id == "base-q5_1" }
                            if (multiSpec != null) {
                                OutlinedButton(onClick = {
                                    if (downloadedOfflineModels.contains(multiSpec.id)) {
                                        viewModel.updateSettings { it.copy(offlineModelId = multiSpec.id) }
                                    } else {
                                        viewModel.downloadOfflineModel(multiSpec)
                                    }
                                }) {
                                    Text(
                                        if (downloadedOfflineModels.contains(multiSpec.id)) "Switch to Base Multilingual"
                                        else "Download Base Multilingual (57 MB)"
                                    )
                                }
                            }
                        }
                    }
                }

                if (!offlineMessage.isNullOrBlank()) {
                    Text(offlineMessage!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }

                if (modelProgress != null) {
                    val p = modelProgress!!
                    val dlMb = p.downloadedBytes / (1024f * 1024f)
                    val totalMb = p.totalBytes / (1024f * 1024f)
                    val ratio = if (p.totalBytes > 0) (p.downloadedBytes.toFloat() / p.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "Downloading ${p.modelId}: ${String.format("%.1f", dlMb)} / ${String.format("%.1f", totalMb)} MB (${(ratio * 100).toInt()}%) · ${String.format("%.1f", p.mbPerSecond)} MB/s",
                            style = MaterialTheme.typography.labelSmall
                        )
                        LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                        TextButton(onClick = { viewModel.cancelModelDownload() }) {
                            Text("Cancel Download", color = NotypeColors.Red)
                        }
                    }
                }

                val recommendedIds = setOf("tiny.en-q5_1", "tiny-q5_1", "base.en-q5_1", "base-q5_1", "small-q5_1", "small.en-tdrz")
                val visibleModels = if (showAllOfflineModels) {
                    OfflineModelCatalog.entries
                } else {
                    OfflineModelCatalog.entries.filter { it.id in recommendedIds }
                }

                visibleModels.forEach { spec ->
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
                                "${spec.sizeMb} MB · ${if (spec.multilingual) "Hindi & 99+ Langs" else "English Only"}${if (spec.supportsTinyDiarize) " · Speakers" else ""}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isDownloaded) {
                            if (spec.tier != OfflineModelTier.VAD) {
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
                    OutlinedButton(onClick = { showAllOfflineModels = !showAllOfflineModels }, modifier = Modifier.weight(1f)) {
                        Text(if (showAllOfflineModels) "Recommended Only" else "More Models")
                    }
                    OutlinedButton(onClick = { importBinLauncher.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Import .bin")
                    }
                }
            }
        }

        // 2. Dictation Everywhere
        SettingsCard(title = "2. Dictation Everywhere") {
            SettingSwitch(
                title = "Smart Floating Mic",
                subtitle = if (status.hasOverlayPermission) {
                    "Auto-appears when tapping any text box (WhatsApp, Gmail, Chrome)"
                } else {
                    "Grant Display Over Other Apps permission to enable"
                },
                checked = status.isOverlayRunning,
                onCheckedChange = { enable ->
                    if (!status.hasOverlayPermission) {
                        onOpenOverlaySettings()
                    } else {
                        viewModel.toggleFloatingOverlay(enable)
                    }
                }
            )

            SettingSwitch(
                title = "Show Mic Only When Typing",
                subtitle = "Automatically hide when keyboard/text box closes",
                checked = settings.overlayVisibilityMode == OverlayVisibilityMode.AUTO_ON_TEXT_FOCUS,
                onCheckedChange = { autoOnly ->
                    viewModel.updateSettings {
                        it.copy(
                            overlayVisibilityMode = if (autoOnly) {
                                OverlayVisibilityMode.AUTO_ON_TEXT_FOCUS
                            } else {
                                OverlayVisibilityMode.ALWAYS_VISIBLE
                            }
                        )
                    }
                }
            )

            if (!status.hasOverlayPermission || !status.isAccessibilityEnabled) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!status.hasOverlayPermission) {
                        OutlinedButton(onClick = onOpenOverlaySettings, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Enable Overlay")
                        }
                    }
                    if (!status.isAccessibilityEnabled) {
                        OutlinedButton(onClick = onOpenAccessibilitySettings, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Enable Typing Detect")
                        }
                    }
                }
            }

            // Live Smart Auto-Show Mic Status + Battery Optimization + 2-Second Test Box
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (status.isAccessibilityEnabled) "Accessibility: Active" else "Accessibility: Tap to Enable",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (status.isAccessibilityEnabled) MaterialTheme.colorScheme.primary else NotypeColors.Red,
                    modifier = Modifier.clickable(enabled = !status.isAccessibilityEnabled) { onOpenAccessibilitySettings() }
                )
                Text("·", style = MaterialTheme.typography.labelSmall)
                Text(
                    text = if (status.hasMicPermission) "Mic: Granted" else "Mic: Needed",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (status.hasMicPermission) MaterialTheme.colorScheme.primary else NotypeColors.Red
                )
                Text("·", style = MaterialTheme.typography.labelSmall)
                Text(
                    text = if (status.isBatteryOptimizationIgnored) "Battery: Unrestricted" else "Battery: Exempt",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (status.isBatteryOptimizationIgnored) MaterialTheme.colorScheme.primary else NotypeColors.Red,
                    modifier = Modifier.clickable(enabled = !status.isBatteryOptimizationIgnored) {
                        runCatching {
                            val intent = Intent(
                                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        }
                    }
                )
            }

            OutlinedTextField(
                value = testAutoShowText,
                onValueChange = { testAutoShowText = it },
                placeholder = { Text("Tap here to test Auto-Show Mic") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focusState ->
                        com.ikykalok.notype.service.NotypeAccessibilityService.setTestBoxFocused(focusState.isFocused)
                    }
            )

            OutlinedButton(onClick = onOpenImeSettings, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Keyboard, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (status.isImeEnabled) "Notype Voice Keyboard (Enabled)" else "Enable Voice Keyboard")
            }

            Text(
                "Tip: Highlight text in any app and tap \"Notype Edit\" in Android's selection menu to rewrite with your voice.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 3. Language & Writing Style
        SettingsCard(title = "3. Language & Writing Style") {
            Text("Quick Spoken Language", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    "" to "Auto-Detect",
                    "en" to "English",
                    "hi" to "Hindi",
                    "hinglish" to "Hinglish",
                    "es" to "Spanish"
                ).forEach { (code, label) ->
                    ChoiceChip(
                        label = label,
                        selected = settings.transcriptionLanguage == code,
                        onClick = { viewModel.updateSettings { it.copy(transcriptionLanguage = code) } }
                    )
                }
            }

            LanguageDropdown(
                label = "All 99+ Spoken Languages",
                selectedCode = settings.transcriptionLanguage,
                includeAuto = true,
                onSelect = { code -> viewModel.updateSettings { it.copy(transcriptionLanguage = code) } }
            )

            SettingSwitch(
                title = "Preserve Exact Wording",
                subtitle = "Output words verbatim without AI cleanup",
                checked = settings.preserveExactWording,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(preserveExactWording = v) } }
            )

            SettingSwitch(
                title = "Dictate & Translate",
                subtitle = "Speak naturally and output in your chosen target language",
                checked = settings.translationMode,
                onCheckedChange = { v -> viewModel.updateSettings { it.copy(translationMode = v) } }
            )

            if (settings.translationMode) {
                LanguageDropdown(
                    label = "Translate Output To",
                    selectedCode = settings.outputLanguage,
                    includeAuto = false,
                    useNameAsValue = true,
                    onSelect = { langName -> viewModel.updateSettings { it.copy(outputLanguage = langName) } }
                )
            }
        }

        // 4. More & Advanced (Collapsible — Clean by Default)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAdvancedSettings = !showAdvancedSettings },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "4. More & Advanced",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Icon(
                        if (showAdvancedSettings) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                AnimatedVisibility(visible = showAdvancedSettings) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        HorizontalDivider()

                        // Saved Providers & Split STT/LLM Routing
                        Text("Saved Providers & Split Routing", style = MaterialTheme.typography.labelLarge)
                        SettingSwitch(
                            title = "Use Separate STT & LLM Providers",
                            subtitle = "e.g., Groq/Offline STT + FreeLLMAPI/Ollama Cleanup",
                            checked = settings.splitProvidersEnabled,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(splitProvidersEnabled = v) } }
                        )
                        providers.forEach { provider ->
                            val isStt = settings.activeSttProviderId == provider.id
                            val isLlm = (if (settings.splitProvidersEnabled) settings.activeLlmProviderId else settings.activeSttProviderId) == provider.id
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(provider.name, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        provider.baseUrl,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (provider.supportsStt) {
                                    RoleBadge(label = "STT", active = isStt) {
                                        viewModel.updateSettings { it.copy(activeSttProviderId = provider.id, sttEngineMode = SttEngineMode.API_PROVIDER) }
                                    }
                                    Spacer(Modifier.width(4.dp))
                                }
                                RoleBadge(label = "LLM", active = isLlm) {
                                    viewModel.updateSettings {
                                        if (it.splitProvidersEnabled) it.copy(activeLlmProviderId = provider.id)
                                        else it.copy(activeSttProviderId = provider.id, activeLlmProviderId = provider.id)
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

                        if (activeSttProvider?.protocol == ProviderProtocol.SARVAM_AI.name) {
                            Text("Sarvam Saaras Mode", style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("codemix", "transcribe", "verbatim", "translate", "translit").forEach { mode ->
                                    ChoiceChip(
                                        label = mode.replaceFirstChar { it.uppercase() },
                                        selected = settings.sarvamMode == mode,
                                        onClick = { viewModel.updateSettings { it.copy(sarvamMode = mode) } }
                                    )
                                }
                            }
                        }

                        HorizontalDivider()

                        // Trigger & Audio Options
                        Text("Triggers, VAD & Audio", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OverlayTriggerMode.entries.forEach { mode ->
                                ChoiceChip(
                                    label = mode.label,
                                    selected = settings.overlayTriggerMode == mode,
                                    onClick = { viewModel.updateSettings { it.copy(overlayTriggerMode = mode) } }
                                )
                            }
                        }
                        SettingSwitch(
                            title = "Hide Mic While Typing Manually",
                            subtitle = "Optional: step aside while typing characters manually",
                            checked = settings.hideMicWhileTypingManually,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(hideMicWhileTypingManually = v) } }
                        )
                        SettingSwitch(
                            title = "Per-App Auto-Mode Memory",
                            subtitle = "Remember your preferred dictation mode for WhatsApp, Gmail, Notes, etc.",
                            checked = settings.perAppAutoModeEnabled,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(perAppAutoModeEnabled = v) } }
                        )
                        SettingSwitch(
                            title = "Spoken Punctuation & Undo Commands",
                            subtitle = "Say \"new line\", \"new paragraph\", or \"scratch that\" (works offline too)",
                            checked = settings.spokenCommandsEnabled,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(spokenCommandsEnabled = v) } }
                        )
                        SettingSwitch(
                            title = "VAD Silence Trimming",
                            subtitle = "Trim dead silence before transcription",
                            checked = settings.vadTrimSilence,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(vadTrimSilence = v) } }
                        )
                        SettingSwitch(
                            title = "Auto-Endpoint on Speech Pause",
                            subtitle = "Stop hands-free dictation after a pause",
                            checked = settings.autoEndpointEnabled,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(autoEndpointEnabled = v) } }
                        )
                        SettingSwitch(
                            title = "Hybrid Offline + Cloud LLM Cleanup",
                            subtitle = "Transcribe offline, polish with configured LLM",
                            checked = settings.offlineHybridLlm,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(offlineHybridLlm = v) } }
                        )
                        SettingSwitch(
                            title = "Offline TinyDiarize (-tdrz)",
                            subtitle = "Speaker turn detection when using small.en-tdrz",
                            checked = settings.offlineTdrzEnabled,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(offlineTdrzEnabled = v) } }
                        )
                        OutlinedButton(onClick = { viewModel.unloadOfflineModel() }, modifier = Modifier.fillMaxWidth()) {
                            Text("Unload Offline Model RAM")
                        }

                        HorizontalDivider()

                        // Privacy & Opt-In
                        Text("Privacy & Context", style = MaterialTheme.typography.labelLarge)
                        SettingSwitch(
                            title = "Context-Aware Cleanup",
                            subtitle = "Use nearby app text as spelling reference",
                            checked = settings.contextAwareCleanup,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(contextAwareCleanup = v) } }
                        )
                        SettingSwitch(
                            title = "Original-Field Insertion",
                            subtitle = "Insert only into the field where dictation started",
                            checked = settings.originalFieldInsertionEnabled,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(originalFieldInsertionEnabled = v) } }
                        )
                        SettingSwitch(
                            title = "Voice Profile & Learning (Opt-In)",
                            subtitle = "On-device word stats (${voiceProfile.dictations} runs)",
                            checked = settings.voiceProfileEnabled,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(voiceProfileEnabled = v) } }
                        )
                        SettingSwitch(
                            title = "Keep Audio in Run Log",
                            subtitle = "Store local audio clips with history",
                            checked = settings.retainAudioInRunLog,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(retainAudioInRunLog = v) } }
                        )

                        HorizontalDivider()

                        // Appearance & Haptics
                        Text("Theme & Feedback", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ThemePreference.entries.forEach { pref ->
                                ChoiceChip(
                                    label = pref.label,
                                    selected = settings.themePreference == pref,
                                    onClick = { viewModel.updateSettings { it.copy(themePreference = pref) } }
                                )
                            }
                        }
                        SettingSwitch(
                            title = "Haptic Feedback",
                            subtitle = "Subtle vibration on mic press and completion",
                            checked = settings.hapticsEnabled,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(hapticsEnabled = v) } }
                        )
                        SettingSwitch(
                            title = "Typewriter Key Sounds",
                            subtitle = "Mechanical sound in Typewriter Desk",
                            checked = settings.typewriterSoundEnabled,
                            onCheckedChange = { v -> viewModel.updateSettings { it.copy(typewriterSoundEnabled = v) } }
                        )

                        HorizontalDivider()

                        // Updates & Diagnostics
                        Text("Updates & Diagnostics", style = MaterialTheme.typography.labelLarge)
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
                                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target))) }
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
                            Text(diagnosticsSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { viewModel.clearCrashDiagnostics() }) {
                                Text("Clear Crash Log", color = NotypeColors.Red)
                            }
                        }
                    }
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
