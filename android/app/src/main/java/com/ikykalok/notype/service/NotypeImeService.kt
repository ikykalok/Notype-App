package com.ikykalok.notype.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.ikykalok.notype.AppContainer
import com.ikykalok.notype.NotypeApp
import com.ikykalok.notype.data.DictationMode
import com.ikykalok.notype.data.EditPresetEntity
import com.ikykalok.notype.data.ProviderProtocol
import com.ikykalok.notype.data.SttEngineMode
import com.ikykalok.notype.data.ThemePreference
import com.ikykalok.notype.network.WhisperFlowClient
import com.ikykalok.notype.pipeline.DictationContextSnapshot
import com.ikykalok.notype.pipeline.VocabularyEngine
import com.ikykalok.notype.ui.components.NotypeWaveformBars
import com.ikykalok.notype.ui.theme.NotypeAmber
import com.ikykalok.notype.ui.theme.NotypeColors
import com.ikykalok.notype.ui.theme.NotypeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Notype Voice Keyboard (InputMethodService) built with Jetpack Compose.
 * Supports Hold-to-Talk, Tap-to-Toggle, Slide-to-Lock, Preserve Exact Wording chip,
 * contextual Edit Mode when text is selected, Paste Again, Undo, Backspace/Enter,
 * and 1-tap switching back to the user's primary keyboard.
 */
class NotypeImeService : InputMethodService() {

    private val lifecycleOwner = ServiceLifecycleOwner()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var container: AppContainer

    private enum class ImeState { IDLE, RECORDING_HOLD, RECORDING_LOCKED, PROCESSING }

    private var imeState by mutableStateOf(ImeState.IDLE)
    private var statusBanner by mutableStateOf<String?>(null)
    private var selectedTextPreview by mutableStateOf<String?>(null)
    private var lastCommittedLength by mutableStateOf(0)
    private var lastCommittedText by mutableStateOf<String?>(null)
    private var currentPackageName by mutableStateOf<String?>(null)
    private var speechFallbackJob: Job? = null
    private var streamingSession: WhisperFlowClient.StreamingSession? = null
    private var streamingJob: Job? = null
    private var liveStreamText by mutableStateOf("")
    private var holdDragOffsetY by mutableFloatStateOf(0f)

    override fun onCreate() {
        super.onCreate()
        container = (application as NotypeApp).container
        lifecycleOwner.onCreate()
    }

    override fun onCreateInputView(): View {
        lifecycleOwner.onStart()
        window?.window?.decorView?.let { lifecycleOwner.attachToView(it) }

        return ComposeView(this).apply {
            lifecycleOwner.attachToView(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val settings by container.settingsRepository.settings.collectAsState()
                val darkTheme = when (settings.themePreference) {
                    ThemePreference.DARK -> true
                    ThemePreference.LIGHT -> false
                    ThemePreference.SYSTEM -> isSystemInDarkTheme()
                }
                NotypeTheme(darkTheme = darkTheme) {
                    val audioLevel by container.audioRecorder.audioLevel.collectAsState()
                    val fallbackLevel by container.speechFallback.audioLevel.collectAsState()
                    val lastTranscript by container.lastTranscript.collectAsState()
                    val editPresets by container.providerRepository.editPresets.collectAsState(initial = emptyList())

                    val activeLevel = if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) {
                        fallbackLevel
                    } else {
                        audioLevel
                    }

                    ImeKeyboardPanel(
                        imeState = imeState,
                        audioLevel = activeLevel,
                        preserveExact = settings.preserveExactWording,
                        selectedText = selectedTextPreview,
                        editPresets = editPresets,
                        lastTranscript = lastTranscript,
                        canUndo = lastCommittedLength > 0,
                        statusBanner = liveStreamText.takeIf { it.isNotBlank() && (imeState == ImeState.RECORDING_HOLD || imeState == ImeState.RECORDING_LOCKED) }
                            ?: statusBanner,
                        translationMode = settings.translationMode,
                        targetLanguage = settings.outputLanguage.ifBlank { "Lang" },
                        onToggleExact = {
                            container.settingsRepository.update { it.copy(preserveExactWording = !it.preserveExactWording) }
                        },
                        onToggleTranslate = {
                            container.settingsRepository.update { it.copy(translationMode = !it.translationMode) }
                        },
                        onStartHold = { startRecording(locked = false) },
                        onEndHold = {
                            if (imeState == ImeState.RECORDING_HOLD) {
                                stopAndProcess()
                            }
                        },
                        onSlideLock = {
                            if (imeState == ImeState.RECORDING_HOLD) {
                                imeState = ImeState.RECORDING_LOCKED
                                statusBanner = "Locked — tap Stop when done"
                                vibrateTick()
                            }
                        },
                        onTapToggleLock = {
                            when (imeState) {
                                ImeState.IDLE -> startRecording(locked = true)
                                ImeState.RECORDING_HOLD, ImeState.RECORDING_LOCKED -> stopAndProcess()
                                ImeState.PROCESSING -> Unit
                            }
                        },
                        onEditPresetClick = { preset -> runEditPreset(preset) },
                        onPasteAgain = {
                            if (lastTranscript.isNotBlank()) {
                                commitTextTracked(lastTranscript)
                            }
                        },
                        onUndo = { undoLastInsertion() },
                        onBackspace = { sendBackspace() },
                        onEnter = { sendEnter() },
                        onSwitchKeyboard = { switchToPreviousOrNextKeyboard() }
                    )
                }
            }
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        lifecycleOwner.onStart()
        currentPackageName = info?.packageName
        refreshSelectedText()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        refreshSelectedText()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        if (imeState == ImeState.RECORDING_HOLD || imeState == ImeState.RECORDING_LOCKED) {
            streamingSession?.cancel()
            streamingSession = null
            streamingJob?.cancel()
            streamingJob = null
            liveStreamText = ""
            container.audioRecorder.onPcmChunk = null
            container.audioRecorder.onSilenceEndpointReached = null
            container.audioRecorder.cancelAndDiscard()
            container.speechFallback.cancel()
            imeState = ImeState.IDLE
        }
        lifecycleOwner.onPause()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        lifecycleOwner.onDestroy()
        super.onDestroy()
    }

    private fun refreshSelectedText() {
        val sel = currentInputConnection?.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() }
        selectedTextPreview = sel
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun startRecording(locked: Boolean) {
        if (imeState != ImeState.IDLE) return
        if (!hasMicPermission()) {
            statusBanner = "Grant Microphone permission inside Notype app first"
            return
        }
        vibrateTick()
        statusBanner = null
        refreshSelectedText()

        val settings = container.settingsRepository.current
        val snapshot = captureImeContext()

        if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) {
            imeState = if (locked) ImeState.RECORDING_LOCKED else ImeState.RECORDING_HOLD
            val startedAt = System.currentTimeMillis()
            speechFallbackJob = serviceScope.launch {
                try {
                    val spoken = container.speechFallback.listenOnce(settings.transcriptionLanguage)
                    imeState = ImeState.PROCESSING
                    val elapsedSec = (System.currentTimeMillis() - startedAt) / 1000.0
                    val result = container.dictationCoordinator.processDirectTranscript(
                        rawTranscript = spoken,
                        durationSeconds = elapsedSec,
                        snapshot = snapshot,
                        modeOverride = if (selectedTextPreview != null) DictationMode.EDIT_AUTO else DictationMode.DICTATE
                    )
                    handlePipelineResult(result.finalText, result.warning, result.pressEnterAfterInsert)
                } catch (e: Exception) {
                    imeState = ImeState.IDLE
                    statusBanner = e.message ?: "Speech recognition failed"
                }
            }
            return
        }

        liveStreamText = ""
        streamingSession?.cancel()
        streamingSession = null
        streamingJob?.cancel()
        streamingJob = null
        container.audioRecorder.onPcmChunk = null
        container.audioRecorder.onSilenceEndpointReached = null

        if (locked && settings.autoEndpointEnabled) {
            container.audioRecorder.onSilenceEndpointReached = {
                serviceScope.launch { stopAndProcess() }
            }
        }

        val startRes = container.audioRecorder.start(autoEndpoint = locked && settings.autoEndpointEnabled)
        if (startRes.isFailure) {
            streamingSession?.cancel()
            streamingSession = null
            streamingJob?.cancel()
            container.audioRecorder.onPcmChunk = null
            container.audioRecorder.onSilenceEndpointReached = null
            statusBanner = startRes.exceptionOrNull()?.message ?: "Microphone unavailable"
            return
        }
        imeState = if (locked) ImeState.RECORDING_LOCKED else ImeState.RECORDING_HOLD

        val sttProviderId = settings.activeSttProviderId
        serviceScope.launch {
            val sttProvider = withContext(Dispatchers.IO) {
                container.providerRepository.getProvider(sttProviderId)
            }
            if (sttProvider?.protocol == ProviderProtocol.WHISPERFLOW_WS.name &&
                (imeState == ImeState.RECORDING_HOLD || imeState == ImeState.RECORDING_LOCKED)
            ) {
                val apiKey = withContext(Dispatchers.IO) { container.keyStore.getApiKey(sttProvider.id) }
                val session = container.whisperFlowClient.startSession(
                    rawUrl = sttProvider.baseUrl,
                    apiKey = apiKey,
                    model = sttProvider.sttModel,
                    language = settings.transcriptionLanguage,
                    prompt = settings.customVocabulary
                )
                streamingSession = session
                streamingJob = serviceScope.launch {
                    session.liveText.collect { text -> liveStreamText = text }
                }
                container.audioRecorder.onPcmChunk = { bytes -> session.sendPcm16k(bytes) }
            }
        }
    }

    private fun stopAndProcess() {
        val settings = container.settingsRepository.current
        if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) {
            imeState = ImeState.PROCESSING
            container.speechFallback.stopListening()
            return
        }

        if (imeState != ImeState.RECORDING_HOLD && imeState != ImeState.RECORDING_LOCKED) return
        imeState = ImeState.PROCESSING
        vibrateTick()

        container.audioRecorder.onPcmChunk = null
        container.audioRecorder.onSilenceEndpointReached = null
        val activeStream = streamingSession
        streamingSession = null

        val snapshot = captureImeContext()
        serviceScope.launch {
            val recorded = container.audioRecorder.stop(trimVadSilence = settings.vadTrimSilence)
            if (activeStream != null) {
                try {
                    val streamedRaw = activeStream.stopAndAwaitFinal()
                    streamingJob?.cancel()
                    streamingJob = null
                    liveStreamText = ""
                    val durationSec = recorded?.durationSeconds ?: 1.0
                    val mode = when {
                        snapshot.selectedText != null -> DictationMode.EDIT_AUTO
                        settings.translationMode -> DictationMode.TRANSLATE
                        else -> DictationMode.DICTATE
                    }
                    if (streamedRaw.isNotBlank()) {
                        val result = container.dictationCoordinator.processDirectTranscript(
                            rawTranscript = streamedRaw,
                            durationSeconds = durationSec,
                            snapshot = snapshot,
                            modeOverride = mode
                        )
                        handlePipelineResult(result.finalText, result.warning, result.pressEnterAfterInsert)
                        return@launch
                    }
                } catch (_: Exception) {
                    activeStream.cancel()
                    streamingJob?.cancel()
                    liveStreamText = ""
                }
            }
            if (recorded == null) {
                imeState = ImeState.IDLE
                statusBanner = "No speech captured"
                return@launch
            }
            try {
                val mode = when {
                    snapshot.selectedText != null -> DictationMode.EDIT_AUTO
                    settings.translationMode -> DictationMode.TRANSLATE
                    else -> DictationMode.DICTATE
                }
                val result = container.dictationCoordinator.processAudioFile(
                    audioFile = recorded.file,
                    durationSeconds = recorded.durationSeconds,
                    snapshot = snapshot,
                    modeOverride = mode
                )
                handlePipelineResult(result.finalText, result.warning, result.pressEnterAfterInsert)
            } catch (e: Exception) {
                imeState = ImeState.IDLE
                statusBanner = e.message ?: "Dictation failed"
            }
        }
    }

    private fun runEditPreset(preset: EditPresetEntity) {
        val selected = selectedTextPreview ?: return
        if (imeState == ImeState.PROCESSING) return
        imeState = ImeState.PROCESSING
        vibrateTick()
        val snapshot = captureImeContext().copy(selectedText = selected)
        serviceScope.launch {
            try {
                val result = container.dictationCoordinator.runEditInstructionOnText(
                    selectedText = selected,
                    instruction = preset.instruction,
                    snapshot = snapshot
                )
                handlePipelineResult(result.finalText, result.warning, pressEnter = false)
            } catch (e: Exception) {
                imeState = ImeState.IDLE
                statusBanner = e.message ?: "Edit failed"
            }
        }
    }

    private fun handlePipelineResult(finalText: String, warning: String?, pressEnter: Boolean) {
        imeState = ImeState.IDLE
        if (finalText.isNotBlank()) {
            commitTextTracked(finalText)
            container.updateLastTranscript(finalText)
            if (pressEnter) sendEnter()
            statusBanner = warning
        } else {
            statusBanner = warning ?: "Nothing to insert"
        }
    }

    private fun commitTextTracked(text: String) {
        val ic = currentInputConnection ?: return
        ic.commitText(text, 1)
        lastCommittedText = text
        lastCommittedLength = text.length
        refreshSelectedText()
    }

    private fun undoLastInsertion() {
        val ic = currentInputConnection ?: return
        val len = lastCommittedLength
        if (len <= 0) return
        val before = ic.getTextBeforeCursor(len, 0)?.toString().orEmpty()
        if (before == lastCommittedText) {
            ic.deleteSurroundingText(len, 0)
        } else {
            statusBanner = "Cursor moved — Undo skipped"
        }
        lastCommittedLength = 0
        lastCommittedText = null
    }

    private fun sendBackspace() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
        // Check opt-in correction learning if user just fixed the last word
        maybeLearnCorrectionFromInputConnection()
    }

    private fun maybeLearnCorrectionFromInputConnection() {
        val settings = container.settingsRepository.current
        if (!settings.learnFromCorrectionsEnabled) return
        val previous = lastCommittedText ?: return
        val ic = currentInputConnection ?: return
        val currentTail = ic.getTextBeforeCursor(previous.length + 12, 0)?.toString() ?: return
        val pairs = VocabularyEngine.detectSpellCorrections(previous, currentTail.takeLast(previous.length + 4))
        if (pairs.isNotEmpty()) {
            val newTerms = pairs.map { it.second }
            container.settingsRepository.update {
                it.copy(customVocabulary = VocabularyEngine.appendLearnedTerms(it.customVocabulary, newTerms))
            }
            if (settings.voiceProfileEnabled) {
                container.voiceProfileRepository.recordLearnedCorrections(pairs)
            }
        }
    }

    private fun sendEnter() {
        val ic = currentInputConnection ?: return
        val editorInfo = currentInputEditorInfo
        val actionId = editorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        if (actionId != EditorInfo.IME_ACTION_NONE && actionId != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(actionId)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    private fun switchToPreviousOrNextKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switchToPreviousInputMethod() || switchToNextInputMethod(false)
        } else {
            @Suppress("DEPRECATION")
            imm.switchToLastInputMethod(window?.window?.attributes?.token)
        }
        if (!switched) {
            imm.showInputMethodPicker()
        }
    }

    private fun captureImeContext(): DictationContextSnapshot {
        val ic = currentInputConnection
        val before = ic?.getTextBeforeCursor(200, 0)?.toString().orEmpty()
        val after = ic?.getTextAfterCursor(100, 0)?.toString().orEmpty()
        val selected = ic?.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() }
        val pkg = currentPackageName
        val appName = pkg?.let {
            runCatching {
                val info = packageManager.getApplicationInfo(it, 0)
                packageManager.getApplicationLabel(info).toString()
            }.getOrNull()
        }
        val nearby = buildString {
            if (!appName.isNullOrBlank()) append("App: $appName\n")
            if (before.isNotBlank() || after.isNotBlank()) {
                append("Surrounding text: ${before.takeLast(140)}|${after.take(60)}")
            }
        }
        return DictationContextSnapshot(
            targetPackage = pkg,
            targetAppName = appName,
            nearbyText = nearby,
            selectedText = selected
        )
    }

    private fun vibrateTick() {
        if (!container.settingsRepository.current.hapticsEnabled) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    @Composable
    private fun ImeKeyboardPanel(
        imeState: ImeState,
        audioLevel: Float,
        preserveExact: Boolean,
        selectedText: String?,
        editPresets: List<EditPresetEntity>,
        lastTranscript: String,
        canUndo: Boolean,
        statusBanner: String?,
        translationMode: Boolean,
        targetLanguage: String,
        onToggleExact: () -> Unit,
        onToggleTranslate: () -> Unit,
        onStartHold: () -> Unit,
        onEndHold: () -> Unit,
        onSlideLock: () -> Unit,
        onTapToggleLock: () -> Unit,
        onEditPresetClick: (EditPresetEntity) -> Unit,
        onPasteAgain: () -> Unit,
        onUndo: () -> Unit,
        onBackspace: () -> Unit,
        onEnter: () -> Unit,
        onSwitchKeyboard: () -> Unit
    ) {
        val isRecording = imeState == ImeState.RECORDING_HOLD || imeState == ImeState.RECORDING_LOCKED
        val isProcessing = imeState == ImeState.PROCESSING
        val waveState = when {
            isRecording -> NotypeWaveformBars.State.RECORDING
            isProcessing -> NotypeWaveformBars.State.PROCESSING
            else -> NotypeWaveformBars.State.READY
        }

        Surface(
            color = MaterialTheme.colorScheme.background,
            tonalElevation = 2.dp,
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Top action & status bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        NotypeWaveformBars(
                            state = waveState,
                            level = audioLevel,
                            barWidth = 3.5.dp,
                            barSpacing = 3.dp,
                            maxBarHeight = 20.dp
                        )
                        Text(
                            text = when {
                                imeState == ImeState.RECORDING_LOCKED -> "Listening (Locked)"
                                imeState == ImeState.RECORDING_HOLD -> "Listening — slide up to lock"
                                isProcessing -> "Cleaning..."
                                selectedText != null -> "Edit Mode"
                                else -> "Notype"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ImeChip(
                            label = if (translationMode) "→$targetLanguage" else "→Lang",
                            active = translationMode,
                            onClick = onToggleTranslate
                        )
                        ImeChip(
                            label = if (preserveExact) "Literal" else "Clean",
                            active = preserveExact,
                            onClick = onToggleExact
                        )
                        if (lastTranscript.isNotBlank()) {
                            ImeChip(
                                label = "Paste",
                                icon = Icons.Default.ContentPaste,
                                active = false,
                                onClick = onPasteAgain
                            )
                        }
                        if (canUndo) {
                            ImeChip(
                                label = "Undo",
                                icon = Icons.AutoMirrored.Filled.Undo,
                                active = false,
                                onClick = onUndo
                            )
                        }
                    }
                }

                // 8 Smart Dictation Modes quick strip
                val imeSettings by container.settingsRepository.settings.collectAsState()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    com.ikykalok.notype.data.SmartDictationMode.entries.forEach { mode ->
                        ImeChip(
                            label = mode.shortBadge,
                            active = imeSettings.activeSmartMode == mode,
                            onClick = {
                                container.settingsRepository.update {
                                    it.copy(
                                        activeSmartMode = mode,
                                        translationMode = (mode == com.ikykalok.notype.data.SmartDictationMode.TRANSLATE)
                                    )
                                }
                            }
                        )
                    }
                }

                // Contextual Edit Mode strip when text is selected
                AnimatedVisibility(visible = selectedText != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoFixHigh,
                                contentDescription = null,
                                tint = NotypeAmber,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Selected: \"${selectedText.orEmpty().replace("\n", " ")}\"",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            editPresets.forEach { preset ->
                                ImeChip(
                                    label = preset.label,
                                    active = false,
                                    onClick = { onEditPresetClick(preset) }
                                )
                            }
                        }
                    }
                }

                if (!statusBanner.isNullOrBlank()) {
                    Text(
                        text = statusBanner,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Main voice controls row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Globe / switch keyboard button
                    IconButton(
                        onClick = onSwitchKeyboard,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                    ) {
                        Icon(
                            imageVector = Icons.Default.Language,
                            contentDescription = "Switch keyboard",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Large Hold-to-Talk + Slide-to-Lock button
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(
                                when {
                                    isRecording -> NotypeColors.Red
                                    isProcessing -> NotypeAmber
                                    else -> MaterialTheme.colorScheme.primary
                                }
                            )
                            .pointerInput(imeState) {
                                detectTapGestures(
                                    onPress = {
                                        if (imeState == ImeState.IDLE) {
                                            holdDragOffsetY = 0f
                                            onStartHold()
                                            val released = tryAwaitRelease()
                                            if (released && imeState == ImeState.RECORDING_HOLD) {
                                                onEndHold()
                                            }
                                        } else if (isRecording) {
                                            onTapToggleLock()
                                        }
                                    }
                                )
                            }
                            .pointerInput(imeState) {
                                detectDragGesturesAfterLongPress(
                                    onDrag = { _, dragAmount ->
                                        holdDragOffsetY += dragAmount.y
                                        if (holdDragOffsetY < -48f && imeState == ImeState.RECORDING_HOLD) {
                                            onSlideLock()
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
                            Icon(
                                imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = when {
                                    imeState == ImeState.RECORDING_LOCKED -> "Tap to Stop"
                                    imeState == ImeState.RECORDING_HOLD -> "Release to Send"
                                    isProcessing -> "Processing..."
                                    selectedText != null -> "Hold to Speak Edit"
                                    else -> "Hold to Talk"
                                },
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp
                            )
                        }
                    }

                    // Tap-to-Toggle Lock button
                    IconButton(
                        onClick = onTapToggleLock,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (imeState == ImeState.RECORDING_LOCKED) NotypeColors.Red.copy(alpha = 0.16f)
                                else MaterialTheme.colorScheme.surface
                            )
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                    ) {
                        Icon(
                            imageVector = if (imeState == ImeState.RECORDING_LOCKED) Icons.Default.Lock else Icons.Default.LockOpen,
                            contentDescription = "Hands-free lock",
                            tint = if (imeState == ImeState.RECORDING_LOCKED) NotypeColors.Red else MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Backspace
                    IconButton(
                        onClick = onBackspace,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Backspace,
                            contentDescription = "Backspace",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Enter / Return
                    IconButton(
                        onClick = onEnter,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardReturn,
                            contentDescription = "Enter",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun ImeChip(
        label: String,
        icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
        active: Boolean,
        onClick: () -> Unit
    ) {
        val bg = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface
        val fg = if (active) Color.White else MaterialTheme.colorScheme.onSurface
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(bg)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(13.dp))
            }
            Text(text = label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}
