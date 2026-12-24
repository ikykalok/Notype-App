package com.ikykalok.notype.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.ikykalok.notype.data.SttEngineMode
import com.ikykalok.notype.ui.components.NotypeWaveformBars
import com.ikykalok.notype.ui.theme.NotypeAmber
import com.ikykalok.notype.ui.theme.NotypeColors

@Composable
fun OnboardingScreen(
    viewModel: MainViewModel,
    onRequestMicPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    var step by remember { mutableIntStateOf(0) }
    val systemStatus by viewModel.systemStatus.collectAsState()
    val autoDetectResult by viewModel.autoDetectResult.collectAsState()
    val isAutoDetecting by viewModel.isAutoDetecting.collectAsState()
    val dictationState by viewModel.dictationState.collectAsState()
    val recorderLevel by viewModel.recorderLevel.collectAsState()
    val fallbackLevel by viewModel.fallbackLevel.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val statusMsg by viewModel.homeStatusMessage.collectAsState()
    val clipboard = LocalClipboardManager.current

    var apiKey by remember { mutableStateOf("") }
    var customBaseUrl by remember { mutableStateOf("") }
    var showCustomUrl by remember { mutableStateOf(false) }
    var showKey by remember { mutableStateOf(false) }
    var testTranscript by remember { mutableStateOf("") }
    var liveTapLocked by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(20.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "Notype",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "Stop typing. Start talking.",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LinearProgressIndicator(
            progress = { (step + 1) / 3f },
            modifier = Modifier.fillMaxWidth().clip(CircleShape)
        )

        when (step) {
            0 -> {
                Text("1. Paste your API key (or go Offline)", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Paste any Groq, OpenAI, OpenRouter, Gemini, Anthropic, or FreeLLMAPI key — Notype auto-detects and verifies it instantly. Zero Notype servers.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = {
                        apiKey = it
                        viewModel.clearConnectionTestState()
                    },
                    label = { Text("API Key") },
                    placeholder = { Text("gsk_... or sk-... or AIza...") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row {
                            IconButton(onClick = {
                                clipboard.getText()?.text?.let { pasted ->
                                    apiKey = pasted.trim()
                                    viewModel.clearConnectionTestState()
                                }
                            }) {
                                Icon(Icons.Default.ContentPaste, contentDescription = "Paste API key")
                            }
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(
                                    imageVector = if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "Toggle key visibility"
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showCustomUrl = !showCustomUrl }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "Using FreeLLMAPI, Ollama, or custom URL?",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium
                    )
                    Icon(
                        imageVector = if (showCustomUrl) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                AnimatedVisibility(visible = showCustomUrl) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = customBaseUrl,
                            onValueChange = { customBaseUrl = it },
                            label = { Text("Custom / Local Server URL (Optional)") },
                            placeholder = { Text("http://127.0.0.1:31415/v1") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { customBaseUrl = "http://127.0.0.1:31415/v1" }) {
                                Text("FreeLLMAPI")
                            }
                            OutlinedButton(onClick = { customBaseUrl = "http://127.0.0.1:11434/v1" }) {
                                Text("Ollama")
                            }
                        }
                    }
                }

                if (autoDetectResult != null) {
                    Text(
                        text = autoDetectResult!!.message,
                        color = if (autoDetectResult!!.success) MaterialTheme.colorScheme.primary else NotypeColors.Red,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                }

                Button(
                    onClick = {
                        viewModel.autoDetectAndConnect(apiKey, customBaseUrl) { res ->
                            if (res.success) {
                                step = 1
                            }
                        }
                    },
                    enabled = !isAutoDetecting && (apiKey.isNotBlank() || customBaseUrl.isNotBlank()),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isAutoDetecting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text("Verifying...")
                    } else {
                        Text("Connect & Start")
                    }
                }

                TextButton(
                    onClick = { step = 1 },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text("Use Offline / Skip for now")
                }
            }

            1 -> {
                Text("2. Grant permissions", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Microphone is required. Enable Smart Floating Mic + Accessibility so the mic appears automatically whenever you tap a text box (like WhatsApp).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                PermissionCard(
                    icon = Icons.Default.Mic,
                    title = "Microphone (Required)",
                    subtitle = "Captures speech when you tap or hold Notype.",
                    granted = systemStatus.hasMicPermission,
                    onClick = onRequestMicPermission
                )
                PermissionCard(
                    icon = Icons.Default.Notifications,
                    title = "Notifications (Recommended)",
                    subtitle = "Required by Android 13+ for the floating mic pill.",
                    granted = systemStatus.hasNotificationPermission,
                    onClick = onRequestNotificationPermission
                )
                PermissionCard(
                    icon = Icons.Default.TouchApp,
                    title = "Smart Floating Mic (Display over apps)",
                    subtitle = "Appears automatically when typing in WhatsApp, Gmail, or Chrome.",
                    granted = systemStatus.hasOverlayPermission,
                    onClick = onOpenOverlaySettings
                )
                PermissionCard(
                    icon = Icons.Default.TouchApp,
                    title = "Accessibility Typing Detection",
                    subtitle = "Auto-shows the mic on text fields and types directly into apps.",
                    granted = systemStatus.isAccessibilityEnabled,
                    onClick = onOpenAccessibilitySettings
                )
                PermissionCard(
                    icon = Icons.Default.Keyboard,
                    title = "Notype Voice Keyboard (Optional)",
                    subtitle = "Use Notype directly as a compact voice keyboard.",
                    granted = systemStatus.isImeEnabled,
                    onClick = onOpenImeSettings
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(onClick = { step = 0 }, modifier = Modifier.weight(1f)) {
                        Text("Back")
                    }
                    Button(
                        onClick = { step = 2 },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Continue")
                    }
                }
            }

            2 -> {
                Text("3. Try it live", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Hold to speak (or tap once to start and tap again to stop). Your words appear right below.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val activeLevel = if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) {
                    fallbackLevel
                } else {
                    recorderLevel
                }

                OutlinedTextField(
                    value = testTranscript,
                    onValueChange = { testTranscript = it },
                    label = { Text("Live dictation output") },
                    placeholder = { Text("Your text will appear here...") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )

                if (!statusMsg.isNullOrBlank()) {
                    Text(
                        statusMsg!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (statusMsg!!.contains("On-Device", ignoreCase = true)) MaterialTheme.colorScheme.primary else NotypeColors.Red
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(
                            when (dictationState) {
                                DictationUiState.RECORDING -> NotypeColors.Red
                                DictationUiState.PROCESSING -> NotypeAmber
                                DictationUiState.IDLE -> MaterialTheme.colorScheme.primary
                            }
                        )
                        .pointerInput(systemStatus.hasMicPermission, dictationState) {
                            detectTapGestures(
                                onPress = {
                                    if (!systemStatus.hasMicPermission) {
                                        onRequestMicPermission()
                                        return@detectTapGestures
                                    }
                                    if (dictationState == DictationUiState.IDLE) {
                                        val pressedAt = System.currentTimeMillis()
                                        liveTapLocked = false
                                        viewModel.startDictation(useLiveTestFallback = true) { out ->
                                            testTranscript = out
                                        }
                                        tryAwaitRelease()
                                        val heldMs = System.currentTimeMillis() - pressedAt
                                        if (heldMs < 350L) {
                                            liveTapLocked = true
                                        } else {
                                            liveTapLocked = false
                                            viewModel.stopDictation { out -> testTranscript = out }
                                        }
                                    } else if (dictationState == DictationUiState.RECORDING) {
                                        liveTapLocked = false
                                        viewModel.stopDictation { out -> testTranscript = out }
                                    }
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        NotypeWaveformBars(
                            state = when (dictationState) {
                                DictationUiState.RECORDING -> NotypeWaveformBars.State.RECORDING
                                DictationUiState.PROCESSING -> NotypeWaveformBars.State.PROCESSING
                                DictationUiState.IDLE -> NotypeWaveformBars.State.READY
                            },
                            level = activeLevel,
                            barColor = Color.White,
                            maxBarHeight = 22.dp
                        )
                        Text(
                            text = when {
                                dictationState == DictationUiState.RECORDING && liveTapLocked -> "Listening — Tap to Stop"
                                dictationState == DictationUiState.RECORDING -> "Listening — Release to Finish"
                                dictationState == DictationUiState.PROCESSING -> "Transcribing..."
                                !systemStatus.hasMicPermission -> "Tap to Grant Mic Permission"
                                else -> "Hold or Tap to Test"
                            },
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(onClick = { testTranscript = "" }) {
                        Text("Clear")
                    }
                    Button(onClick = { viewModel.completeOnboarding() }) {
                        Text("Start Using Notype")
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                contentDescription = if (granted) "Granted" else "Not granted",
                tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
