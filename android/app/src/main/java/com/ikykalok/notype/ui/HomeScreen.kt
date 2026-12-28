package com.ikykalok.notype.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ikykalok.notype.data.DictationMode
import com.ikykalok.notype.data.SmartDictationMode
import com.ikykalok.notype.data.SttEngineMode
import com.ikykalok.notype.service.NotypeAccessibilityService
import com.ikykalok.notype.ui.components.NotypeWaveformBars
import com.ikykalok.notype.ui.theme.NotypeAmber
import com.ikykalok.notype.ui.theme.NotypeColors

@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    onRequestMicPermission: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onShowImePicker: () -> Unit,
    onOpenProviders: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val status by viewModel.systemStatus.collectAsState()
    val dictationState by viewModel.dictationState.collectAsState()
    val recorderLevel by viewModel.recorderLevel.collectAsState()
    val fallbackLevel by viewModel.fallbackLevel.collectAsState()
    val lastTranscript by viewModel.lastTranscript.collectAsState()
    val statusMessage by viewModel.homeStatusMessage.collectAsState()
    val homeMode by viewModel.homeMode.collectAsState()
    val liveStreamingText by viewModel.liveStreamingText.collectAsState()
    val assistantResponse by viewModel.assistantResponse.collectAsState()
    val speedStats by viewModel.speedStats.collectAsState()

    var tapLocked by remember { mutableStateOf(false) }
    var testAutoShowText by remember { mutableStateOf("") }

    val sttLabel = when (settings.sttEngineMode) {
        SttEngineMode.ANDROID_ON_DEVICE -> "On-Device Speech"
        SttEngineMode.OFFLINE_WHISPER_CPP -> "Offline (${settings.offlineModelId})"
        SttEngineMode.API_PROVIDER -> providers.firstOrNull { it.id == settings.activeSttProviderId }?.name ?: "Groq"
    }
    val llmProvider = providers.firstOrNull {
        it.id == if (settings.splitProvidersEnabled) settings.activeLlmProviderId else settings.activeSttProviderId
    }
    val llmLabel = if (settings.sttEngineMode == SttEngineMode.OFFLINE_WHISPER_CPP && !settings.offlineHybridLlm) {
        "Pure Offline"
    } else {
        llmProvider?.let { "${it.name} · ${it.llmModel.ifBlank { "default" }}" } ?: "No LLM"
    }
    val activeLevel = if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) fallbackLevel else recorderLevel

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header + Active STT/LLM pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Notype", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
                Text("Voice to clean text, anywhere.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .clickable(onClick = onOpenProviders)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = "$sttLabel → $llmLabel",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Main Hold-to-Talk & Tap-to-Toggle Pad
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(24.dp))
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                NotypeWaveformBars(
                    state = when (dictationState) {
                        DictationUiState.RECORDING -> NotypeWaveformBars.State.RECORDING
                        DictationUiState.PROCESSING -> NotypeWaveformBars.State.PROCESSING
                        DictationUiState.IDLE -> NotypeWaveformBars.State.READY
                    },
                    level = activeLevel,
                    maxBarHeight = 36.dp,
                    barWidth = 5.dp,
                    barSpacing = 5.dp
                )

                // 8 Smart Dictation Modes (horizontal scrollable pills)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SmartDictationMode.entries.forEach { mode ->
                        val active = settings.activeSmartMode == mode
                        val label = if (mode == SmartDictationMode.TRANSLATE && settings.outputLanguage.isNotBlank()) {
                            "→${settings.outputLanguage}"
                        } else {
                            mode.shortBadge
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    if (active) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                .clickable { viewModel.setSmartMode(mode) }
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) Color.White else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                if (speedStats.totalDictations > 0) {
                    Text(
                        text = "${speedStats.totalWords} words · ~${speedStats.estimatedMinutesSaved} min saved this week",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (dictationState == DictationUiState.RECORDING && liveStreamingText.isNotBlank()) {
                    Text(
                        text = liveStreamingText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Text(
                    text = when {
                        dictationState == DictationUiState.RECORDING && tapLocked -> "Listening — tap Stop when done"
                        dictationState == DictationUiState.RECORDING -> "Listening — release to clean"
                        dictationState == DictationUiState.PROCESSING -> "Transcribing & cleaning..."
                        !status.hasMicPermission -> "Microphone permission required"
                        else -> "Ready to dictate"
                    },
                    style = MaterialTheme.typography.titleMedium
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Hold-to-Talk Pad
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(64.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                when (dictationState) {
                                    DictationUiState.RECORDING -> NotypeColors.Red
                                    DictationUiState.PROCESSING -> NotypeAmber
                                    DictationUiState.IDLE -> MaterialTheme.colorScheme.primary
                                }
                            )
                            .pointerInput(status.hasMicPermission, dictationState) {
                                detectTapGestures(
                                    onPress = {
                                        if (!status.hasMicPermission) {
                                            onRequestMicPermission()
                                            return@detectTapGestures
                                        }
                                        if (dictationState == DictationUiState.IDLE) {
                                            tapLocked = false
                                            viewModel.startDictation(useLiveTestFallback = true)
                                            tryAwaitRelease()
                                            if (!tapLocked) {
                                                viewModel.stopDictation()
                                            }
                                        }
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Mic, contentDescription = null, tint = Color.White)
                            Text("Hold to Talk", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    // Tap-to-Toggle Button
                    OutlinedButton(
                        onClick = {
                            if (!status.hasMicPermission) {
                                onRequestMicPermission()
                            } else if (dictationState == DictationUiState.IDLE) {
                                tapLocked = true
                                viewModel.startDictation()
                            } else if (dictationState == DictationUiState.RECORDING) {
                                tapLocked = false
                                viewModel.stopDictation()
                            }
                        },
                        enabled = dictationState != DictationUiState.PROCESSING,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.height(64.dp)
                    ) {
                        Icon(
                            imageVector = if (dictationState == DictationUiState.RECORDING) Icons.Default.Stop else Icons.Default.Mic,
                            contentDescription = "Tap to toggle"
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (dictationState == DictationUiState.RECORDING) "Stop" else "Tap")
                    }
                }

                if (!statusMessage.isNullOrBlank()) {
                    Text(
                        text = statusMessage!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // Voice Assistant Response Card
        if (!assistantResponse.isNullOrBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Voice Assistant", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { viewModel.copyText(assistantResponse!!) }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(17.dp))
                            }
                            IconButton(
                                onClick = {
                                    viewModel.sendTextToTypewriter("Assistant Answer", assistantResponse!!, "Assistant")
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Description, contentDescription = "Send to Typewriter", modifier = Modifier.size(17.dp))
                            }
                            IconButton(onClick = { viewModel.clearAssistantResponse() }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Dismiss", modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                    Text(assistantResponse!!, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        // Latest Transcript Card
        if (lastTranscript.isNotBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Last Dictation", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        IconButton(onClick = { viewModel.copyText(lastTranscript) }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(18.dp))
                        }
                    }
                    Text(lastTranscript, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        // Quick System Controls
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("System-Wide Dictation", style = MaterialTheme.typography.titleMedium)

                QuickToggleRow(
                    title = "Smart Floating Mic",
                    subtitle = when {
                        !status.hasOverlayPermission -> "Tap to grant Display Over Other Apps permission"
                        settings.overlayVisibilityMode == com.ikykalok.notype.data.OverlayVisibilityMode.AUTO_ON_TEXT_FOCUS ->
                            "Auto-shows only when you tap a text box (WhatsApp, Gmail, Chrome)"
                        else -> "Always visible floating mic & top notch indicator"
                    },
                    checked = status.isOverlayRunning,
                    onCheckedChange = { enable ->
                        if (!status.hasMicPermission) {
                            onRequestMicPermission()
                        } else if (!status.hasOverlayPermission) {
                            onOpenOverlaySettings()
                        } else {
                            viewModel.toggleFloatingOverlay(enable)
                        }
                    }
                )

                QuickToggleRow(
                    title = "Preserve Exact Wording",
                    subtitle = "Skip AI cleanup and output your words verbatim",
                    checked = settings.preserveExactWording,
                    onCheckedChange = { enabled ->
                        viewModel.updateSettings { it.copy(preserveExactWording = enabled) }
                    }
                )

                QuickToggleRow(
                    title = "Context-Aware Cleanup",
                    subtitle = "Use nearby app text as spelling reference",
                    checked = settings.contextAwareCleanup,
                    onCheckedChange = { enabled ->
                        viewModel.updateSettings { it.copy(contextAwareCleanup = enabled) }
                    }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = if (status.isImeEnabled) onShowImePicker else onOpenImeSettings,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Keyboard, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (status.isImeEnabled) "Switch to Voice Keyboard" else "Enable Voice Keyboard")
                    }
                    if (!status.hasOverlayPermission) {
                        OutlinedButton(onClick = onOpenOverlaySettings) {
                            Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Overlay")
                        }
                    }
                }

                // Live Smart Auto-Show Mic Status Strip & 2-Second Test Box
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (status.isAccessibilityEnabled) "Accessibility: Active" else "Accessibility: Off",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (status.isAccessibilityEnabled) MaterialTheme.colorScheme.primary else NotypeColors.Red
                    )
                    Text("·", style = MaterialTheme.typography.labelSmall)
                    Text(
                        text = if (status.hasMicPermission) "Mic: Granted" else "Mic: Needed",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (status.hasMicPermission) MaterialTheme.colorScheme.primary else NotypeColors.Red
                    )
                    if (!status.isBatteryOptimizationIgnored) {
                        Text("·", style = MaterialTheme.typography.labelSmall)
                        Text(
                            text = "Battery Restricted",
                            style = MaterialTheme.typography.labelSmall,
                            color = NotypeAmber
                        )
                    }
                }

                OutlinedTextField(
                    value = testAutoShowText,
                    onValueChange = { testAutoShowText = it },
                    placeholder = { Text("Tap here to test Auto-Show Mic") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focusState ->
                            NotypeAccessibilityService.setTestBoxFocused(focusState.isFocused)
                        }
                )
            }
        }
    }
}

@Composable
private fun QuickToggleRow(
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
