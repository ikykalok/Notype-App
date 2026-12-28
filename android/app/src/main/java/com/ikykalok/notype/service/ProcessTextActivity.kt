package com.ikykalok.notype.service

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ikykalok.notype.AppContainer
import com.ikykalok.notype.NotypeApp
import com.ikykalok.notype.data.DictationMode
import com.ikykalok.notype.data.EditPresetEntity
import com.ikykalok.notype.data.SttEngineMode
import com.ikykalok.notype.data.ThemePreference
import com.ikykalok.notype.pipeline.DictationContextSnapshot
import com.ikykalok.notype.ui.components.NotypeWaveformBars
import com.ikykalok.notype.ui.theme.NotypeAmber
import com.ikykalok.notype.ui.theme.NotypeColors
import com.ikykalok.notype.ui.theme.NotypeTheme
import kotlinx.coroutines.launch

/**
 * Handles Android's native text-selection popup menu ("Notype Edit" via ACTION_PROCESS_TEXT).
 * Rewrites highlighted text in any app using 1-tap presets, typed instructions, or spoken commands,
 * with live preview, Keep Original, and direct replacement.
 */
class ProcessTextActivity : ComponentActivity() {

    private lateinit var container: AppContainer
    private var selectedText by mutableStateOf("")
    private var isReadOnly by mutableStateOf(false)
    private var rewrittenText by mutableStateOf<String?>(null)
    private var customInstruction by mutableStateOf("")
    private var isRecording by mutableStateOf(false)
    private var isProcessing by mutableStateOf(false)
    private var errorMessage by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = (application as NotypeApp).container

        selectedText = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        isReadOnly = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)

        if (selectedText.isBlank()) {
            finish()
            return
        }

        setContent {
            val settings by container.settingsRepository.settings.collectAsState()
            val darkTheme = when (settings.themePreference) {
                ThemePreference.DARK -> true
                ThemePreference.LIGHT -> false
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
            }
            NotypeTheme(darkTheme = darkTheme) {
                val presets by container.providerRepository.editPresets.collectAsState(initial = emptyList())
                val audioLevel by container.audioRecorder.audioLevel.collectAsState()
                val fallbackLevel by container.speechFallback.audioLevel.collectAsState()
                val level = if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) fallbackLevel else audioLevel

                ProcessTextSheet(
                    original = selectedText,
                    rewritten = rewrittenText,
                    isReadOnly = isReadOnly,
                    presets = presets,
                    customInstruction = customInstruction,
                    isRecording = isRecording,
                    isProcessing = isProcessing,
                    audioLevel = level,
                    errorMessage = errorMessage,
                    onInstructionChange = { customInstruction = it },
                    onRunPreset = { preset -> runInstruction(preset.instruction) },
                    onRunTyped = {
                        if (customInstruction.isNotBlank()) runInstruction(customInstruction)
                    },
                    onToggleVoiceCommand = { toggleVoiceEditCommand() },
                    onApplyReplacement = {
                        val finalOut = rewrittenText ?: return@ProcessTextSheet
                        if (isReadOnly) {
                            container.copyToClipboard(finalOut)
                            finish()
                        } else {
                            val resultIntent = Intent().apply {
                                putExtra(Intent.EXTRA_PROCESS_TEXT, finalOut)
                            }
                            setResult(Activity.RESULT_OK, resultIntent)
                            finish()
                        }
                    },
                    onCopy = {
                        rewrittenText?.let { container.copyToClipboard(it) }
                    },
                    onKeepOriginal = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        container.audioRecorder.cancelAndDiscard()
        container.speechFallback.cancel()
        super.onDestroy()
    }

    private fun runInstruction(instruction: String) {
        if (isProcessing || isRecording) return
        errorMessage = null
        isProcessing = true
        val scope = lifecycleScope
        scope.launch {
            try {
                val res = container.dictationCoordinator.runEditInstructionOnText(
                    selectedText = selectedText,
                    instruction = instruction,
                    snapshot = DictationContextSnapshot(selectedText = selectedText)
                )
                rewrittenText = res.finalText
                errorMessage = res.warning
            } catch (e: Exception) {
                errorMessage = e.message ?: "Edit failed."
            } finally {
                isProcessing = false
            }
        }
    }

    private fun toggleVoiceEditCommand() {
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            errorMessage = "Grant Microphone permission in Notype first."
            return
        }
        val settings = container.settingsRepository.current
        val scope = lifecycleScope

        if (isRecording) {
            if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) {
                container.speechFallback.stopListening()
                return
            }
            isRecording = false
            isProcessing = true
            scope.launch {
                val recorded = container.audioRecorder.stop()
                if (recorded == null) {
                    isProcessing = false
                    return@launch
                }
                try {
                    val res = container.dictationCoordinator.processAudioFile(
                        audioFile = recorded.file,
                        durationSeconds = recorded.durationSeconds,
                        snapshot = DictationContextSnapshot(selectedText = selectedText),
                        modeOverride = DictationMode.EDIT_MANUAL
                    )
                    rewrittenText = res.finalText
                    errorMessage = res.warning
                } catch (e: Exception) {
                    errorMessage = e.message ?: "Voice edit failed."
                } finally {
                    isProcessing = false
                }
            }
            return
        }

        errorMessage = null
        if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) {
            isRecording = true
            val started = System.currentTimeMillis()
            scope.launch {
                try {
                    val command = container.speechFallback.listenOnce(settings.transcriptionLanguage)
                    isRecording = false
                    isProcessing = true
                    val res = container.dictationCoordinator.processDirectTranscript(
                        rawTranscript = command,
                        durationSeconds = (System.currentTimeMillis() - started) / 1000.0,
                        snapshot = DictationContextSnapshot(selectedText = selectedText),
                        modeOverride = DictationMode.EDIT_MANUAL
                    )
                    rewrittenText = res.finalText
                    errorMessage = res.warning
                } catch (e: Exception) {
                    isRecording = false
                    errorMessage = e.message ?: "Voice edit failed."
                } finally {
                    isProcessing = false
                }
            }
        } else {
            val res = container.audioRecorder.start()
            if (res.isFailure) {
                errorMessage = res.exceptionOrNull()?.message ?: "Microphone unavailable."
            } else {
                isRecording = true
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ProcessTextSheet(
        original: String,
        rewritten: String?,
        isReadOnly: Boolean,
        presets: List<EditPresetEntity>,
        customInstruction: String,
        isRecording: Boolean,
        isProcessing: Boolean,
        audioLevel: Float,
        errorMessage: String?,
        onInstructionChange: (String) -> Unit,
        onRunPreset: (EditPresetEntity) -> Unit,
        onRunTyped: () -> Unit,
        onToggleVoiceCommand: () -> Unit,
        onApplyReplacement: () -> Unit,
        onCopy: () -> Unit,
        onKeepOriginal: () -> Unit
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.background,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("Notype Edit", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = onKeepOriginal) {
                        Icon(Icons.Default.Close, contentDescription = "Keep Original")
                    }
                }

                // Original selection box
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        text = original,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Voice command button
                Button(
                    onClick = onToggleVoiceCommand,
                    enabled = !isProcessing,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isRecording) {
                        NotypeWaveformBars(
                            state = NotypeWaveformBars.State.RECORDING,
                            level = audioLevel,
                            barColor = Color.White,
                            barWidth = 3.dp,
                            barSpacing = 2.5.dp,
                            maxBarHeight = 16.dp
                        )
                        Spacer(Modifier.size(8.dp))
                        Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Tap to Rewrite")
                    } else {
                        Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Speak Edit Instruction")
                    }
                }

                // Quick 1-tap chips
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    presets.forEach { preset ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surface)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                .clickable(enabled = !isProcessing && !isRecording) { onRunPreset(preset) }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(preset.label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                // Typed instruction composer with WhatsApp-style Mic <-> Send morph on focus
                var isComposerFocused by remember { mutableStateOf(false) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = customInstruction,
                        onValueChange = onInstructionChange,
                        placeholder = { Text("Or type instruction (e.g. translate to Hindi)") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { isComposerFocused = it.isFocused }
                    )
                    AnimatedVisibility(
                        visible = isComposerFocused || customInstruction.isNotBlank() || isRecording,
                        enter = fadeIn() + scaleIn(initialScale = 0.8f),
                        exit = fadeOut() + scaleOut(targetScale = 0.8f)
                    ) {
                        val isSend = customInstruction.isNotBlank() && !isRecording
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(if (isRecording) NotypeColors.Red else MaterialTheme.colorScheme.primary)
                                .clickable(enabled = !isProcessing) {
                                    if (isSend) onRunTyped() else onToggleVoiceCommand()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            AnimatedContent(
                                targetState = Pair(isSend, isRecording),
                                transitionSpec = {
                                    (fadeIn() + scaleIn(initialScale = 0.8f)) togetherWith
                                        (fadeOut() + scaleOut(targetScale = 0.8f))
                                },
                                label = "composerMicSend"
                            ) { (send, rec) ->
                                Icon(
                                    imageVector = when {
                                        rec -> Icons.Default.Stop
                                        send -> Icons.AutoMirrored.Filled.Send
                                        else -> Icons.Default.Mic
                                    },
                                    contentDescription = if (send) "Send" else "Voice",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                if (isProcessing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Rewriting...", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(errorMessage, color = NotypeColors.Red, style = MaterialTheme.typography.bodySmall)
                }

                if (rewritten != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
                            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                            .padding(12.dp)
                    ) {
                        Text(rewritten, style = MaterialTheme.typography.bodyLarge)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = onKeepOriginal, modifier = Modifier.weight(1f)) {
                            Text("Keep Original")
                        }
                        OutlinedButton(onClick = onCopy) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(18.dp))
                        }
                        Button(onClick = onApplyReplacement, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(if (isReadOnly) "Copy" else "Replace")
                        }
                    }
                }
            }
        }
    }
}
