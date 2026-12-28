package com.ikykalok.notype.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ikykalok.notype.AppContainer
import com.ikykalok.notype.MainActivity
import com.ikykalok.notype.NotypeApp
import com.ikykalok.notype.R
import com.ikykalok.notype.data.DictationMode
import com.ikykalok.notype.data.OverlayTriggerMode
import com.ikykalok.notype.data.OverlayVisibilityMode
import com.ikykalok.notype.data.ProviderProtocol
import com.ikykalok.notype.data.SttEngineMode
import com.ikykalok.notype.data.ThemePreference
import com.ikykalok.notype.network.WhisperFlowClient
import com.ikykalok.notype.pipeline.DictationContextSnapshot
import com.ikykalok.notype.ui.components.NotypeWaveformBars
import com.ikykalok.notype.ui.theme.NotypeAmber
import com.ikykalok.notype.ui.theme.NotypeColors
import com.ikykalok.notype.ui.theme.NotypeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Floating draggable mic pill + top notch-style live indicator pill.
 * Runs as a foreground microphone service (`foregroundServiceType="microphone"`) on Android 14+.
 * Integrates with opt-in NotypeAccessibilityService for context & Original-Field Insertion,
 * preserving transcripts in a Paste Again pill when direct insertion is unavailable.
 */
class FloatingOverlayService : Service() {

    private val lifecycleOwner = ServiceLifecycleOwner()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var container: AppContainer
    private lateinit var windowManager: WindowManager

    private var fabView: ComposeView? = null
    private var notchView: ComposeView? = null
    private var fabParams: WindowManager.LayoutParams? = null
    private var typingFocused by mutableStateOf(NotypeAccessibilityService.isTypingFocused)
    private var userDraggedPosition = false
    private var lastAnchoredPackage: String? = null
    private var isFabCurrentlyShown = false

    private enum class PillState { IDLE, RECORDING_HOLD, RECORDING_LOCKED, PROCESSING, RESULT_PASTE_AGAIN, ERROR }

    private var pillState by mutableStateOf(PillState.IDLE)
    private var pillModeLabel by mutableStateOf("Dictate")
    private var pillMessage by mutableStateOf("")
    private var pendingTranscript by mutableStateOf<String?>(null)
    private var capturedSnapshot: NotypeAccessibilityService.TargetFieldSnapshot? = null
    private var capturedContext: DictationContextSnapshot = DictationContextSnapshot()
    private var autoDismissJob: Job? = null
    private var streamingSession: WhisperFlowClient.StreamingSession? = null
    private var streamingJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        container = (application as NotypeApp).container
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        lifecycleOwner.onCreate()
        lifecycleOwner.onStart()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasMicPermission() || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }

        isRunning = true
        container.appScope.launch {
            container.settingsRepository.update { it.copy(floatingOverlayEnabled = true) }
        }
        if (!attachOverlayViewsIfNeeded()) {
            stopSelf()
            return START_NOT_STICKY
        }
        NotypeAccessibilityService.onTypingTargetChanged = { info ->
            serviceScope.launch {
                typingFocused = info.isVisible
                if (info.packageName != null && info.packageName != lastAnchoredPackage) {
                    lastAnchoredPackage = info.packageName
                    userDraggedPosition = false
                }
                if (info.isVisible && info.bounds != null && !userDraggedPosition && pillState == PillState.IDLE) {
                    anchorFabNearInput(info.bounds)
                }
                updateFabVisibility()
            }
        }
        val initialTarget = NotypeAccessibilityService.currentTargetInfo
        typingFocused = initialTarget.isVisible
        if (initialTarget.isVisible && initialTarget.bounds != null) {
            anchorFabNearInput(initialTarget.bounds)
        }
        updateFabVisibility()

        when (intent?.action) {
            ACTION_TOGGLE_RECORDING -> toggleRecording()
            ACTION_STOP_SERVICE -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        NotypeAccessibilityService.onTypingFocusChanged = null
        NotypeAccessibilityService.onTypingTargetChanged = null
        NotypeAccessibilityService.isDictationBusy = false
        container.settingsRepository.update { it.copy(floatingOverlayEnabled = false) }
        streamingSession?.cancel()
        streamingSession = null
        streamingJob?.cancel()
        streamingJob = null
        container.audioRecorder.onPcmChunk = null
        container.audioRecorder.onSilenceEndpointReached = null
        container.audioRecorder.cancelAndDiscard()
        container.speechFallback.cancel()
        autoDismissJob?.cancel()
        removeOverlayViews()
        serviceScope.cancel()
        lifecycleOwner.onPause()
        lifecycleOwner.onDestroy()
        super.onDestroy()
    }

    private fun attachOverlayViewsIfNeeded(): Boolean {
        if (fabView != null) return true

        val dm = resources.displayMetrics
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - 180).coerceAtLeast(32)
            y = (dm.heightPixels * 0.56f).toInt().coerceAtLeast(220)
        }
        fabParams = params

        val fab = ComposeView(this).apply {
            lifecycleOwner.attachToView(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                OverlayThemeWrapper {
                    val settings by container.settingsRepository.settings.collectAsState()
                    val audioLevel by container.audioRecorder.audioLevel.collectAsState()
                    val fallbackLevel by container.speechFallback.audioLevel.collectAsState()
                    val level = if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) fallbackLevel else audioLevel

                    FloatingMicPill(
                        state = pillState,
                        level = level,
                        triggerMode = settings.overlayTriggerMode,
                        onDragBy = { dx, dy ->
                            userDraggedPosition = true
                            params.x += dx.roundToInt()
                            params.y += dy.roundToInt()
                            runCatching { windowManager.updateViewLayout(this, params) }
                        },
                        onStartHold = {
                            if (pillState == PillState.IDLE || pillState == PillState.RESULT_PASTE_AGAIN || pillState == PillState.ERROR) {
                                startRecording(locked = false)
                            }
                        },
                        onReleaseHold = {
                            if (pillState == PillState.RECORDING_HOLD) {
                                stopAndProcess()
                            }
                        },
                        onTap = { toggleRecording() }
                    )
                }
            }
        }
        fab.visibility = android.view.View.GONE
        fab.alpha = 0f
        fab.scaleX = 0.85f
        fab.scaleY = 0.85f
        fabView = fab
        val fabAttached = runCatching { windowManager.addView(fab, params) }.isSuccess
        if (!fabAttached) {
            fabView = null
            return false
        }

        val notchParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 44
        }

        val notch = ComposeView(this).apply {
            lifecycleOwner.attachToView(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                OverlayThemeWrapper {
                    val settings by container.settingsRepository.settings.collectAsState()
                    val audioLevel by container.audioRecorder.audioLevel.collectAsState()
                    val fallbackLevel by container.speechFallback.audioLevel.collectAsState()
                    val level = if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) fallbackLevel else audioLevel

                    if (settings.showNotchIndicator && pillState != PillState.IDLE) {
                        NotchStatusPill(
                            state = pillState,
                            modeLabel = pillModeLabel,
                            message = pillMessage,
                            level = level,
                            onPasteAgain = {
                                val text = pendingTranscript ?: return@NotchStatusPill
                                val a11y = NotypeAccessibilityService.instance
                                val outcome = a11y?.insertText(text, useOriginalField = false, snapshot = null)
                                if (outcome == NotypeAccessibilityService.InsertionOutcome.INSERTED) {
                                    dismissNotch()
                                } else {
                                    container.copyToClipboard(text)
                                    pillMessage = "Copied to clipboard"
                                    scheduleNotchDismiss(2200L)
                                }
                            },
                            onCopy = {
                                pendingTranscript?.let { container.copyToClipboard(it) }
                                pillMessage = "Copied"
                                scheduleNotchDismiss(1800L)
                            },
                            onDismiss = { dismissNotch() }
                        )
                    }
                }
            }
        }
        notchView = notch
        runCatching { windowManager.addView(notch, notchParams) }.onFailure {
            notchView = null
        }
        return true
    }

    private fun removeOverlayViews() {
        fabView?.let { v ->
            if (v.isAttachedToWindow) runCatching { windowManager.removeView(v) }
        }
        notchView?.let { v ->
            if (v.isAttachedToWindow) runCatching { windowManager.removeView(v) }
        }
        fabView = null
        notchView = null
    }

    private fun toggleRecording() {
        when (pillState) {
            PillState.IDLE, PillState.RESULT_PASTE_AGAIN, PillState.ERROR -> startRecording(locked = true)
            PillState.RECORDING_HOLD, PillState.RECORDING_LOCKED -> stopAndProcess()
            PillState.PROCESSING -> Unit
        }
    }

    private fun startRecording(locked: Boolean) {
        if (!hasMicPermission()) {
            pillState = PillState.ERROR
            pillMessage = "Microphone permission needed"
            scheduleNotchDismiss(2500L)
            return
        }
        autoDismissJob?.cancel()
        pendingTranscript = null

        val a11y = NotypeAccessibilityService.instance
        capturedSnapshot = a11y?.captureTargetFieldSnapshot()
        capturedContext = a11y?.captureContextSnapshot() ?: DictationContextSnapshot()

        val settings = container.settingsRepository.current
        pillModeLabel = when {
            capturedContext.selectedText != null -> "Edit"
            settings.translationMode -> "Translate"
            settings.preserveExactWording -> "Literal"
            else -> "Dictate"
        }
        pillMessage = if (locked) "Listening (tap to stop)" else "Listening..."

        if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) {
            pillState = if (locked) PillState.RECORDING_LOCKED else PillState.RECORDING_HOLD
            val startedAt = System.currentTimeMillis()
            serviceScope.launch {
                try {
                    val spoken = container.speechFallback.listenOnce(settings.transcriptionLanguage)
                    pillState = PillState.PROCESSING
                    pillMessage = if (pillModeLabel == "Edit") "Rewriting..." else "Cleaning..."
                    val elapsed = (System.currentTimeMillis() - startedAt) / 1000.0
                    val mode = when {
                        capturedContext.selectedText != null -> DictationMode.EDIT_AUTO
                        settings.translationMode -> DictationMode.TRANSLATE
                        else -> DictationMode.DICTATE
                    }
                    val result = container.dictationCoordinator.processDirectTranscript(
                        rawTranscript = spoken,
                        durationSeconds = elapsed,
                        snapshot = capturedContext,
                        modeOverride = mode
                    )
                    deliverResult(result.finalText, result.warning, isAssistantPanel = false)
                } catch (e: Exception) {
                    pillState = PillState.ERROR
                    pillMessage = e.message ?: "Speech error"
                    scheduleNotchDismiss(3000L)
                }
            }
            return
        }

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
            pillState = PillState.ERROR
            pillMessage = startRes.exceptionOrNull()?.message ?: "Microphone unavailable"
            scheduleNotchDismiss(2500L)
            return
        }
        pillState = if (locked) PillState.RECORDING_LOCKED else PillState.RECORDING_HOLD

        val sttProviderId = settings.activeSttProviderId
        serviceScope.launch {
            val sttProvider = withContext(Dispatchers.IO) {
                container.providerRepository.getProvider(sttProviderId)
            }
            if (sttProvider?.protocol == ProviderProtocol.WHISPERFLOW_WS.name &&
                (pillState == PillState.RECORDING_HOLD || pillState == PillState.RECORDING_LOCKED)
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
                    session.liveText.collect { live ->
                        if (live.isNotBlank() && (pillState == PillState.RECORDING_HOLD || pillState == PillState.RECORDING_LOCKED)) {
                            pillMessage = live
                        }
                    }
                }
                container.audioRecorder.onPcmChunk = { bytes -> session.sendPcm16k(bytes) }
            }
        }
    }

    private fun stopAndProcess() {
        val settings = container.settingsRepository.current
        if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) {
            pillState = PillState.PROCESSING
            pillMessage = "Processing..."
            container.speechFallback.stopListening()
            return
        }
        if (pillState != PillState.RECORDING_HOLD && pillState != PillState.RECORDING_LOCKED) return
        pillState = PillState.PROCESSING
        pillMessage = if (pillModeLabel == "Edit") "Rewriting..." else "Transcribing..."

        container.audioRecorder.onPcmChunk = null
        container.audioRecorder.onSilenceEndpointReached = null
        val activeStream = streamingSession
        streamingSession = null

        serviceScope.launch {
            val recorded = container.audioRecorder.stop(trimVadSilence = settings.vadTrimSilence)
            val mode = when {
                capturedContext.selectedText != null -> DictationMode.EDIT_AUTO
                settings.translationMode -> DictationMode.TRANSLATE
                else -> DictationMode.DICTATE
            }
            if (activeStream != null) {
                try {
                    val streamedRaw = activeStream.stopAndAwaitFinal()
                    streamingJob?.cancel()
                    streamingJob = null
                    val durationSec = recorded?.durationSeconds ?: 1.0
                    if (streamedRaw.isNotBlank()) {
                        val result = container.dictationCoordinator.processDirectTranscript(
                            rawTranscript = streamedRaw,
                            durationSeconds = durationSec,
                            snapshot = capturedContext,
                            modeOverride = mode
                        )
                        deliverResult(result.finalText, result.warning, mode == DictationMode.ASSISTANT)
                        return@launch
                    }
                } catch (_: Exception) {
                    activeStream.cancel()
                    streamingJob?.cancel()
                }
            }
            if (recorded == null) {
                pillState = PillState.IDLE
                return@launch
            }
            try {
                val result = container.dictationCoordinator.processAudioFile(
                    audioFile = recorded.file,
                    durationSeconds = recorded.durationSeconds,
                    snapshot = snapshotOrContext(),
                    modeOverride = mode
                )
                deliverResult(result.finalText, result.warning, mode == DictationMode.ASSISTANT)
            } catch (e: Exception) {
                pillState = PillState.ERROR
                pillMessage = e.message ?: "Dictation failed"
                scheduleNotchDismiss(3500L)
            }
        }
    }

    private fun snapshotOrContext(): DictationContextSnapshot = capturedContext

    private fun deliverResult(finalText: String, warning: String?, isAssistantPanel: Boolean = false) {
        if (finalText.isBlank()) {
            pillState = PillState.ERROR
            pillMessage = warning ?: "Nothing to transcribe"
            scheduleNotchDismiss(2200L)
            return
        }
        container.updateLastTranscript(finalText)
        pendingTranscript = finalText
        if (isAssistantPanel && capturedContext.selectedText == null) {
            pillState = PillState.RESULT_PASTE_AGAIN
            pillMessage = finalText.replace("\n", " ")
            scheduleNotchDismiss(12000L)
            return
        }
        val settings = container.settingsRepository.current
        val a11y = NotypeAccessibilityService.instance
        val outcome = a11y?.insertText(
            textToInsert = finalText,
            useOriginalField = settings.originalFieldInsertionEnabled,
            snapshot = capturedSnapshot
        )

        when (outcome) {
            NotypeAccessibilityService.InsertionOutcome.INSERTED -> {
                pillState = PillState.RESULT_PASTE_AGAIN
                pillMessage = warning ?: "Inserted"
                scheduleNotchDismiss(2000L)
            }
            NotypeAccessibilityService.InsertionOutcome.ORIGINAL_FIELD_UNAVAILABLE -> {
                if (settings.copyToClipboardFallback) {
                    container.copyToClipboard(finalText)
                }
                pillState = PillState.RESULT_PASTE_AGAIN
                pillMessage = "Original field changed — tap Paste Again"
                scheduleNotchDismiss(8000L)
            }
            else -> {
                if (settings.copyToClipboardFallback) {
                    container.copyToClipboard(finalText)
                }
                pillState = PillState.RESULT_PASTE_AGAIN
                pillMessage = "Ready — copied (tap Paste Again)"
                scheduleNotchDismiss(6500L)
            }
        }
    }

    private fun anchorFabNearInput(bounds: android.graphics.Rect) {
        val fab = fabView ?: return
        val params = fabParams ?: return
        val dm = resources.displayMetrics
        val density = dm.density
        val pillWidthPx = (64 * density).roundToInt()
        val pillHeightPx = (48 * density).roundToInt()
        val marginPx = (10 * density).roundToInt()
        val sendClearancePx = (68 * density).roundToInt()

        // Position near the trailing edge just above the input box (or aligned beside it),
        // keeping the target app's native Send/Attach buttons unobstructed.
        val targetX = (bounds.right - pillWidthPx - sendClearancePx)
            .coerceIn(marginPx, (dm.widthPixels - pillWidthPx - marginPx).coerceAtLeast(marginPx))
        val aboveInputY = bounds.top - pillHeightPx - marginPx
        val targetY = if (aboveInputY >= (72 * density)) {
            aboveInputY
        } else {
            (bounds.centerY() - pillHeightPx / 2)
        }.coerceIn((64 * density).roundToInt(), (dm.heightPixels - pillHeightPx - (96 * density)).roundToInt())

        if (params.x != targetX || params.y != targetY) {
            params.x = targetX
            params.y = targetY
            if (fab.isAttachedToWindow) {
                runCatching { windowManager.updateViewLayout(fab, params) }
            }
        }
    }

    private fun updateFabVisibility() {
        val fab = fabView ?: return
        val settings = container.settingsRepository.current
        val a11yActive = NotypeAccessibilityService.instance != null
        val busy = pillState != PillState.IDLE
        NotypeAccessibilityService.isDictationBusy = busy
        val shouldShow = settings.overlayVisibilityMode == OverlayVisibilityMode.ALWAYS_VISIBLE ||
            !a11yActive ||
            typingFocused ||
            busy

        if (shouldShow == isFabCurrentlyShown) return
        isFabCurrentlyShown = shouldShow
        fab.animate().cancel()
        if (shouldShow) {
            fab.visibility = android.view.View.VISIBLE
            fab.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(160L)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction(null)
                .start()
        } else {
            fab.animate()
                .alpha(0f)
                .scaleX(0.85f)
                .scaleY(0.85f)
                .setDuration(140L)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction {
                    if (!isFabCurrentlyShown) {
                        fab.visibility = android.view.View.GONE
                    }
                }
                .start()
        }
    }

    private fun dismissNotch() {
        autoDismissJob?.cancel()
        if (pillState != PillState.RECORDING_HOLD && pillState != PillState.RECORDING_LOCKED && pillState != PillState.PROCESSING) {
            pillState = PillState.IDLE
            pillMessage = ""
            updateFabVisibility()
        }
    }

    private fun scheduleNotchDismiss(delayMs: Long) {
        autoDismissJob?.cancel()
        autoDismissJob = serviceScope.launch {
            delay(delayMs)
            dismissNotch()
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingOverlayService::class.java).apply { action = ACTION_STOP_SERVICE },
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, NotypeApp.OVERLAY_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic_tile)
            .setContentTitle("Notype floating mic active")
            .setContentText("Tap or hold the floating pill in any app to dictate.")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Turn Off", stopIntent)
            .build()
    }

    @Composable
    private fun OverlayThemeWrapper(content: @Composable () -> Unit) {
        val settings by container.settingsRepository.settings.collectAsState()
        val dark = when (settings.themePreference) {
            ThemePreference.DARK -> true
            ThemePreference.LIGHT -> false
            ThemePreference.SYSTEM -> isSystemInDarkTheme()
        }
        NotypeTheme(darkTheme = dark, content = content)
    }

    @Composable
    private fun FloatingMicPill(
        state: PillState,
        level: Float,
        triggerMode: OverlayTriggerMode,
        onDragBy: (Float, Float) -> Unit,
        onStartHold: () -> Unit,
        onReleaseHold: () -> Unit,
        onTap: () -> Unit
    ) {
        val isRec = state == PillState.RECORDING_HOLD || state == PillState.RECORDING_LOCKED
        val isProc = state == PillState.PROCESSING
        val bgColor = when {
            isRec -> NotypeColors.Red
            isProc -> NotypeAmber
            else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.92f)
        }

        Box(
            modifier = Modifier
                .shadow(8.dp, CircleShape)
                .clip(CircleShape)
                .background(bgColor)
                .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDragBy(dragAmount.x, dragAmount.y)
                    }
                }
                .pointerInput(triggerMode, state) {
                    detectTapGestures(
                        onTap = {
                            if (triggerMode != OverlayTriggerMode.HOLD_ONLY || isRec) {
                                onTap()
                            }
                        },
                        onPress = {
                            if (triggerMode != OverlayTriggerMode.TAP_ONLY && !isRec && !isProc) {
                                val startTime = System.currentTimeMillis()
                                onStartHold()
                                tryAwaitRelease()
                                val heldMs = System.currentTimeMillis() - startTime
                                if (heldMs >= 350L || triggerMode == OverlayTriggerMode.HOLD_ONLY) {
                                    onReleaseHold()
                                }
                            }
                        }
                    )
                }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (isRec) Icons.Default.Stop else Icons.Default.Mic,
                    contentDescription = "Notype Mic",
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                )
                if (isRec || isProc) {
                    NotypeWaveformBars(
                        state = if (isRec) NotypeWaveformBars.State.RECORDING else NotypeWaveformBars.State.PROCESSING,
                        level = level,
                        barColor = Color.White,
                        barWidth = 3.dp,
                        barSpacing = 2.5.dp,
                        maxBarHeight = 18.dp
                    )
                }
            }
        }
    }

    @Composable
    private fun NotchStatusPill(
        state: PillState,
        modeLabel: String,
        message: String,
        level: Float,
        onPasteAgain: () -> Unit,
        onCopy: () -> Unit,
        onDismiss: () -> Unit
    ) {
        val waveState = when (state) {
            PillState.RECORDING_HOLD, PillState.RECORDING_LOCKED -> NotypeWaveformBars.State.RECORDING
            PillState.PROCESSING -> NotypeWaveformBars.State.PROCESSING
            else -> NotypeWaveformBars.State.READY
        }

        Surface(
            color = Color(0xFF1A1917),
            shape = RoundedCornerShape(24.dp),
            shadowElevation = 10.dp,
            modifier = Modifier
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(24.dp))
                .padding(horizontal = 4.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                NotypeWaveformBars(
                    state = waveState,
                    level = level,
                    barColor = when (state) {
                        PillState.RECORDING_HOLD, PillState.RECORDING_LOCKED -> NotypeColors.Red
                        PillState.PROCESSING -> NotypeAmber
                        else -> NotypeColors.Cream
                    },
                    barWidth = 3.dp,
                    barSpacing = 2.5.dp,
                    maxBarHeight = 18.dp
                )

                Text(
                    text = modeLabel.uppercase(),
                    color = NotypeAmber,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = message,
                    color = NotypeColors.Cream,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )

                if (state == PillState.RESULT_PASTE_AGAIN) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(NotypeColors.DeepGreen)
                            .clickable(onClick = onPasteAgain)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                        Text("Paste", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy",
                        tint = NotypeColors.Cream.copy(alpha = 0.8f),
                        modifier = Modifier
                            .size(18.dp)
                            .clickable(onClick = onCopy)
                    )
                }

                if (state == PillState.RESULT_PASTE_AGAIN || state == PillState.ERROR) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss",
                        tint = NotypeColors.Cream.copy(alpha = 0.7f),
                        modifier = Modifier
                            .size(16.dp)
                            .clickable(onClick = onDismiss)
                    )
                }
            }
        }
    }

    companion object {
        private const val NOTIFICATION_ID = 4102
        const val ACTION_TOGGLE_RECORDING = "com.ikykalok.notype.ACTION_TOGGLE_RECORDING"
        const val ACTION_STOP_SERVICE = "com.ikykalok.notype.ACTION_STOP_OVERLAY"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context, toggleRecording: Boolean = false) {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMic || !Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingOverlayService::class.java).apply {
                if (toggleRecording) action = ACTION_TOGGLE_RECORDING
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }
    }
}
