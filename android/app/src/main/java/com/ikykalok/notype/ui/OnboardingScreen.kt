package com.ikykalok.notype.ui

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.ikykalok.notype.data.ProviderPreset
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
    val testResult by viewModel.connectionTestResult.collectAsState()
    val isTesting by viewModel.isTestingConnection.collectAsState()
    val dictationState by viewModel.dictationState.collectAsState()
    val recorderLevel by viewModel.recorderLevel.collectAsState()
    val fallbackLevel by viewModel.fallbackLevel.collectAsState()
    val settings by viewModel.settings.collectAsState()

    var selectedPreset by remember { mutableStateOf(ProviderPreset.GROQ) }
    var baseUrl by remember { mutableStateOf(ProviderPreset.GROQ.defaultBaseUrl) }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var testTranscript by remember { mutableStateOf("") }
    val statusMsg by viewModel.homeStatusMessage.collectAsState()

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
                Text("1. Connect your AI provider", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "There is no Notype server. Audio and text go straight from your phone to the provider you choose.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(ProviderPreset.GROQ, ProviderPreset.FREE_LLM_API, ProviderPreset.CUSTOM).forEach { preset ->
                        val active = selectedPreset == preset
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                .clickable {
                                    selectedPreset = preset
                                    baseUrl = preset.defaultBaseUrl
                                    viewModel.clearConnectionTestState()
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = preset.displayName,
                                color = if (active) Color.White else MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }

                Text(
                    text = selectedPreset.helperHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text(if (selectedPreset.requiresApiKey) "API Key" else "API Key (Optional)") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle key visibility"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (selectedPreset == ProviderPreset.FREE_LLM_API) {
                    Text(
                        text = "Tip: FreeLLMAPI is an LLM router — Notype will automatically use Android On-Device Speech for voice-to-text, or you can pair Groq Whisper in Settings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                OutlinedButton(
                    onClick = {
                        viewModel.testAndFetchModels(baseUrl, apiKey, selectedPreset.id, showAllModels = false)
                    },
                    enabled = !isTesting && baseUrl.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Test Connection")
                }

                if (testResult != null) {
                    Text(
                        text = testResult!!.message,
                        color = if (testResult!!.success) MaterialTheme.colorScheme.primary else NotypeColors.Red,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                }

                Button(
                    onClick = {
                        val isFreeLlm = selectedPreset == ProviderPreset.FREE_LLM_API
                        viewModel.saveProvider(
                            existingId = if (selectedPreset == ProviderPreset.CUSTOM) null else selectedPreset.id,
                            name = selectedPreset.displayName,
                            presetId = selectedPreset.id,
                            baseUrl = baseUrl,
                            apiKey = apiKey,
                            sttModel = selectedPreset.defaultSttModel,
                            llmModel = selectedPreset.defaultLlmModel,
                            fallbackLlmModel = selectedPreset.defaultFallbackModel,
                            supportsStt = selectedPreset.supportsStt,
                            requiresApiKey = selectedPreset.requiresApiKey,
                            activateAsStt = selectedPreset.supportsStt,
                            activateAsLlm = true
                        ) { saved ->
                            if (isFreeLlm || !saved.supportsStt) {
                                viewModel.updateSettings {
                                    it.copy(
                                        sttEngineMode = SttEngineMode.ANDROID_ON_DEVICE,
                                        activeLlmProviderId = saved.id
                                    )
                                }
                            }
                            step = 1
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save & Continue")
                }
            }

            1 -> {
                Text("2. Grant permissions", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Enable Microphone now. Overlay, Voice Keyboard, and Accessibility are optional depending on how you want to dictate across apps.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                PermissionCard(
                    icon = Icons.Default.Mic,
                    title = "Microphone (Required)",
                    subtitle = "Captures speech when you press or hold Notype.",
                    granted = systemStatus.hasMicPermission,
                    onClick = onRequestMicPermission
                )
                PermissionCard(
                    icon = Icons.Default.Notifications,
                    title = "Notifications (Recommended)",
                    subtitle = "Required by Android 13+ for the active floating mic indicator.",
                    granted = systemStatus.hasNotificationPermission,
                    onClick = onRequestNotificationPermission
                )
                PermissionCard(
                    icon = Icons.Default.TouchApp,
                    title = "Floating Overlay Mic",
                    subtitle = "Dictate in WhatsApp, Gmail, or any app without switching keyboards.",
                    granted = systemStatus.hasOverlayPermission,
                    onClick = onOpenOverlaySettings
                )
                PermissionCard(
                    icon = Icons.Default.Keyboard,
                    title = "Notype Voice Keyboard",
                    subtitle = "Enable as an input method for instant Hold-to-Talk & Edit Mode.",
                    granted = systemStatus.isImeEnabled,
                    onClick = onOpenImeSettings
                )
                PermissionCard(
                    icon = Icons.Default.TouchApp,
                    title = "Accessibility Context (Optional)",
                    subtitle = "Lets the floating mic read nearby context and insert into the original field.",
                    granted = systemStatus.isAccessibilityEnabled,
                    onClick = onOpenAccessibilitySettings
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
                        enabled = systemStatus.hasMicPermission,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Continue")
                    }
                }
            }

            2 -> {
                Text("3. Try it live", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Hold the button below, say a sentence with a few \"um\"s or a self-correction, and release.",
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
                    placeholder = { Text("Your cleaned text will land here...") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )

                if (!statusMsg.isNullOrBlank()) {
                    Text(statusMsg!!, style = MaterialTheme.typography.bodySmall, color = NotypeColors.Red)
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
                        .pointerInput(dictationState) {
                            detectTapGestures(
                                onPress = {
                                    if (dictationState == DictationUiState.IDLE) {
                                        viewModel.startDictation { out -> testTranscript = out }
                                        tryAwaitRelease()
                                        if (viewModel.dictationState.value == DictationUiState.RECORDING) {
                                            viewModel.stopDictation { out -> testTranscript = out }
                                        }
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
                            text = when (dictationState) {
                                DictationUiState.RECORDING -> "Listening — Release to Clean"
                                DictationUiState.PROCESSING -> "Cleaning..."
                                DictationUiState.IDLE -> "Hold to Test"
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
                    TextButton(onClick = { viewModel.completeOnboarding() }) {
                        Text("Skip for now")
                    }
                    Button(onClick = { viewModel.completeOnboarding() }) {
                        Text("Finish Setup")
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
