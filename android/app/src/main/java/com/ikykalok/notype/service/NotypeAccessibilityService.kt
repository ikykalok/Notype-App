package com.ikykalok.notype.service

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.animation.DecelerateInterpolator
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.ikykalok.notype.AppContainer
import com.ikykalok.notype.NotypeApp
import com.ikykalok.notype.data.DictationMode
import com.ikykalok.notype.data.OverlayVisibilityMode
import com.ikykalok.notype.data.SmartDictationMode
import com.ikykalok.notype.data.SttEngineMode
import com.ikykalok.notype.data.ThemePreference
import com.ikykalok.notype.pipeline.DictationContextSnapshot
import com.ikykalok.notype.pipeline.PerAppModeMemory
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
import kotlin.math.roundToInt

/**
 * Pure state machine for debounced typing-field detection.
 */
class TypingFocusDebouncer(
    private val debounceHideMs: Long = 250L
) {
    var isTypingVisible: Boolean = false
        private set
    private var unfocusedSinceMs: Long? = null

    fun evaluate(hasTypingSignal: Boolean, nowMs: Long, forceKeepVisible: Boolean = false): Boolean {
        if (forceKeepVisible || hasTypingSignal) {
            unfocusedSinceMs = null
            isTypingVisible = true
            return true
        }
        if (!isTypingVisible) return false
        val start = unfocusedSinceMs ?: nowMs.also { unfocusedSinceMs = it }
        if (nowMs - start >= debounceHideMs) {
            isTypingVisible = false
            unfocusedSinceMs = null
        }
        return isTypingVisible
    }

    fun hideImmediately(): Boolean {
        unfocusedSinceMs = null
        isTypingVisible = false
        return false
    }

    fun reset() {
        unfocusedSinceMs = null
        isTypingVisible = false
    }
}

data class TypingTargetInfo(
    val isVisible: Boolean,
    val bounds: Rect? = null,
    val packageName: String? = null
)

/**
 * Preserved for compatibility with v1.0.2 unit tests.
 */
object StrictInputFocusEvaluator {
    fun shouldShowMic(
        isEditable: Boolean,
        isEnabled: Boolean,
        isVisibleToUser: Boolean,
        isPassword: Boolean,
        isOwnApp: Boolean,
        hasExplicitUserActivation: Boolean,
        imeWindowActive: Boolean,
        isManualTypingNonEmpty: Boolean
    ): Boolean {
        if (isOwnApp) return false
        if (!isEditable || !isEnabled || !isVisibleToUser || isPassword) return false
        if (isManualTypingNonEmpty) return false
        return hasExplicitUserActivation || imeWindowActive
    }
}

/**
 * Accessibility Service powering:
 * 1. Native TYPE_ACCESSIBILITY_OVERLAY Smart Auto-Show Floating Mic (works on Android 8-16
 *    with zero Android 14+ background ForegroundService restrictions).
 * 2. Dual-signal IME + editable-node detection across WhatsApp, Telegram, Chrome, Gmail, Notes.
 * 3. In-process dictation + cursor-aware ACTION_SET_TEXT / ACTION_PASTE insertion + Paste Again / Undo chips.
 */
class NotypeAccessibilityService : AccessibilityService() {

    enum class InsertionOutcome {
        INSERTED,
        ORIGINAL_FIELD_UNAVAILABLE,
        NO_EDITABLE_FIELD
    }

    data class TargetFieldSnapshot(
        val node: AccessibilityNodeInfo?,
        val packageName: String?,
        val windowId: Int,
        val viewIdResourceName: String?,
        val originalText: String?,
        val selectionStart: Int,
        val selectionEnd: Int,
        val selectedText: String?
    )

    private enum class A11yPillState {
        IDLE, RECORDING_HOLD, RECORDING_LOCKED, PROCESSING, RESULT_PASTE_AGAIN, RESULT_UNDO, ERROR
    }

    private lateinit var container: AppContainer
    private val lifecycleOwner = ServiceLifecycleOwner()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private var a11yOverlayView: ComposeView? = null
    private var a11yOverlayParams: WindowManager.LayoutParams? = null
    private var isOverlayShown = false
    private var userDraggedY: Int? = null
    private var lastAnchoredPkg: String? = null

    private var pillState by mutableStateOf(A11yPillState.IDLE)
    private var pillMessage by mutableStateOf("")
    private var activeMode by mutableStateOf(SmartDictationMode.CLEAN)
    private var showModePicker by mutableStateOf(false)
    private var pendingTranscript by mutableStateOf<String?>(null)
    private var lastInsertedText by mutableStateOf<String?>(null)
    private var capturedSnapshot: TargetFieldSnapshot? = null
    private var capturedContext: DictationContextSnapshot = DictationContextSnapshot()
    private var autoDismissJob: Job? = null
    private var fallbackJob: Job? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val focusDebouncer = TypingFocusDebouncer(debounceHideMs = 250L)
    private var pendingHideRunnable: Runnable? = null
    private var lastExplicitActivationMs: Long = 0L
    private var lastWindowPackage: String? = null
    private var manualTypingNonEmpty: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        container = (application as NotypeApp).container
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        lifecycleOwner.onCreate()
        lifecycleOwner.onStart()
        attachA11yOverlayIfNeeded()
        focusDebouncer.reset()
        publishTargetInfo(TypingTargetInfo(isVisible = false))
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()
        if (!pkg.isNullOrBlank() && pkg != packageName) {
            lastExternalPackage = pkg
        }
        val now = System.currentTimeMillis()
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val editable = resolveEditableNearEventSource(event.source)
                if (editable != null && pkg != packageName) {
                    lastExplicitActivationMs = now
                    manualTypingNonEmpty = isNodeNonEmpty(editable)
                } else if (pkg != packageName) {
                    // Wrapper layout tap right before keyboard opens
                    lastExplicitActivationMs = now
                }
                evaluateTypingFocus(explicitEvent = true)
            }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                val editable = resolveEditableNearEventSource(event.source)
                if (editable != null && pkg != packageName) {
                    lastExplicitActivationMs = now
                    manualTypingNonEmpty = isNodeNonEmpty(editable)
                } else if (pkg != packageName) {
                    manualTypingNonEmpty = false
                }
                evaluateTypingFocus(explicitEvent = false)
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> {
                val editable = resolveEditableNearEventSource(event.source)
                if (editable != null && pkg != packageName) {
                    manualTypingNonEmpty = isNodeNonEmpty(editable)
                }
                evaluateTypingFocus(explicitEvent = false)
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (pkg != packageName && !isDictationBusy) {
                    val afterText = event.text?.joinToString("").orEmpty()
                    val src = event.source
                    val isHint = src?.isShowingHintTextCompat() == true && afterText == src.hintText?.toString()
                    manualTypingNonEmpty = !isHint && afterText.isNotBlank()
                    val hideOnType = ::container.isInitialized && container.settingsRepository.current.hideMicWhileTypingManually
                    if (hideOnType && manualTypingNonEmpty) {
                        pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
                        pendingHideRunnable = null
                        focusDebouncer.hideImmediately()
                        publishTargetInfo(TypingTargetInfo(isVisible = false, packageName = pkg))
                        updateA11yOverlayVisibility(false, null, null)
                        return
                    }
                }
                evaluateTypingFocus(explicitEvent = false)
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (pkg != null && pkg != lastWindowPackage && pkg != packageName) {
                    lastWindowPackage = pkg
                    lastExplicitActivationMs = 0L
                    manualTypingNonEmpty = false
                }
                evaluateTypingFocus(explicitEvent = false)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> evaluateTypingFocus(explicitEvent = false)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingHideRunnable = null
        autoDismissJob?.cancel()
        fallbackJob?.cancel()
        if (::container.isInitialized) {
            container.audioRecorder.cancelAndDiscard()
            container.speechFallback.cancel()
        }
        removeA11yOverlay()
        serviceScope.cancel()
        lifecycleOwner.onPause()
        lifecycleOwner.onDestroy()
        focusDebouncer.reset()
        isDictationBusy = false
        publishTargetInfo(TypingTargetInfo(isVisible = false))
        if (instance === this) instance = null
        super.onDestroy()
    }

    private data class ImeWindowState(
        val visible: Boolean,
        val bounds: Rect? = null,
        val isOwnIme: Boolean = false
    )

    private fun inspectImeWindow(): ImeWindowState = runCatching {
        val ownImeIdPrefix = "$packageName/"
        val defaultIme = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        }.getOrDefault("")
        val isOwnImeSelected = defaultIme.startsWith(ownImeIdPrefix)

        var imeWinBounds: Rect? = null
        var imeWinVisible = false
        var ownImeVisible = false

        for (win in windows) {
            if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                val rect = Rect()
                win.getBoundsInScreen(rect)
                if (rect.height() > 100) {
                    val rootPkg = win.root?.packageName?.toString()
                    if (rootPkg == packageName || (rootPkg == null && isOwnImeSelected)) {
                        ownImeVisible = true
                    } else {
                        imeWinVisible = true
                        imeWinBounds = rect
                    }
                }
            }
        }
        ImeWindowState(visible = imeWinVisible, bounds = imeWinBounds, isOwnIme = ownImeVisible)
    }.getOrDefault(ImeWindowState(visible = false))

    private fun publishTargetInfo(info: TypingTargetInfo) {
        val prevVisible = isTypingFocused
        isTypingFocused = info.isVisible
        currentTargetInfo = info
        if (prevVisible != info.isVisible) {
            onTypingFocusChanged?.invoke(info.isVisible)
        }
        onTypingTargetChanged?.invoke(info)
    }

    private fun evaluateTypingFocus(explicitEvent: Boolean) {
        val now = System.currentTimeMillis()
        val imeState = inspectImeWindow()
        val focusedNode = findFocusedEditableNode()
        val focusedPkg = focusedNode?.packageName?.toString() ?: rootInActiveWindow?.packageName?.toString()
        val activeAppIsExternal = !focusedPkg.isNullOrBlank() &&
            focusedPkg != packageName &&
            focusedPkg != "com.android.systemui"

        if (focusedNode != null) {
            manualTypingNonEmpty = isNodeNonEmpty(focusedNode)
        }

        val settings = if (::container.isInitialized) container.settingsRepository.current else null
        val busy = pillState != A11yPillState.IDLE
        isDictationBusy = busy
        val hasExplicit = explicitEvent || (now - lastExplicitActivationMs) < 1500L

        val hasSignal = SmartInputDetector.evaluate(
            SmartInputDetector.DetectionInput(
                externalImeVisible = imeState.visible,
                activeAppIsExternal = activeAppIsExternal,
                isOwnImeActive = imeState.isOwnIme,
                explicitlyFocusedEditableNode = focusedNode != null,
                userInteractedWithField = hasExplicit,
                isPasswordField = focusedNode?.isPassword == true,
                isDictationBusy = busy,
                isTestBoxFocused = isTestBoxFocused,
                hideWhileTypingManually = settings?.hideMicWhileTypingManually == true,
                isManualTypingNonEmpty = manualTypingNonEmpty
            )
        )

        val visible = focusDebouncer.evaluate(hasSignal, now, forceKeepVisible = busy)
        if (visible) {
            pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingHideRunnable = null
            val inputRect = focusedNode?.let { Rect().also { r -> it.getBoundsInScreen(r) }.takeIf { r -> !r.isEmpty } }
                ?: currentTargetInfo.bounds
            val pkgForMode = if (isTestBoxFocused) packageName else (focusedPkg ?: lastExternalPackage)
            if (settings != null && pkgForMode != null && pillState == A11yPillState.IDLE) {
                activeMode = PerAppModeMemory.resolveMode(
                    packageName = pkgForMode,
                    perAppAutoModeEnabled = settings.perAppAutoModeEnabled,
                    perAppMapJson = settings.perAppModeMapJson,
                    fallbackMode = settings.activeSmartMode
                )
            }
            publishTargetInfo(TypingTargetInfo(isVisible = true, bounds = inputRect, packageName = pkgForMode))
            updateA11yOverlayVisibility(true, inputRect, imeState.bounds, pkgForMode)
        } else {
            if (isTypingFocused && pendingHideRunnable == null) {
                val hideTask = Runnable {
                    pendingHideRunnable = null
                    val stillVisible = focusDebouncer.evaluate(false, System.currentTimeMillis(), forceKeepVisible = isDictationBusy)
                    if (!stillVisible) {
                        publishTargetInfo(TypingTargetInfo(isVisible = false, packageName = focusedPkg))
                        updateA11yOverlayVisibility(false, null, null, focusedPkg)
                    }
                }
                pendingHideRunnable = hideTask
                mainHandler.postDelayed(hideTask, 250L)
            } else if (!isTypingFocused) {
                publishTargetInfo(TypingTargetInfo(isVisible = false, packageName = focusedPkg))
                updateA11yOverlayVisibility(false, null, null, focusedPkg)
            }
        }
    }

    private fun attachA11yOverlayIfNeeded() {
        if (a11yOverlayView != null) return
        val dm = resources.displayMetrics
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - (170 * dm.density).roundToInt()).coerceAtLeast(24)
            y = (dm.heightPixels * 0.52f).roundToInt()
        }
        a11yOverlayParams = params

        val view = ComposeView(this).apply {
            lifecycleOwner.attachToView(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val settings by container.settingsRepository.settings.collectAsState()
                val audioLevel by container.audioRecorder.audioLevel.collectAsState()
                val fallbackLevel by container.speechFallback.audioLevel.collectAsState()
                val level = if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) fallbackLevel else audioLevel
                val dark = when (settings.themePreference) {
                    ThemePreference.DARK -> true
                    ThemePreference.LIGHT -> false
                    ThemePreference.SYSTEM -> isSystemInDarkTheme()
                }
                NotypeTheme(darkTheme = dark) {
                    A11yFloatingMicPill(
                        state = pillState,
                        mode = activeMode,
                        message = pillMessage,
                        level = level,
                        showModePicker = showModePicker,
                        onToggleModePicker = { showModePicker = !showModePicker },
                        onSelectMode = { chosen ->
                            activeMode = chosen
                            showModePicker = false
                            val pkg = currentTargetInfo.packageName ?: lastExternalPackage
                            container.settingsRepository.update { s ->
                                s.copy(
                                    activeSmartMode = chosen,
                                    perAppModeMapJson = PerAppModeMemory.recordMode(s.perAppModeMapJson, pkg, chosen)
                                )
                            }
                        },
                        onDragBy = { dy ->
                            val nextY = (params.y + dy.roundToInt()).coerceIn(
                                (64 * dm.density).roundToInt(),
                                (dm.heightPixels - (120 * dm.density).roundToInt()).coerceAtLeast(160)
                            )
                            params.y = nextY
                            userDraggedY = nextY
                            if (this.isAttachedToWindow) {
                                runCatching { windowManager.updateViewLayout(this, params) }
                            }
                        },
                        onTap = { handlePillTap() },
                        onStartHold = {
                            if (pillState == A11yPillState.IDLE ||
                                pillState == A11yPillState.RESULT_PASTE_AGAIN ||
                                pillState == A11yPillState.RESULT_UNDO ||
                                pillState == A11yPillState.ERROR
                            ) {
                                startInProcessRecording(locked = false)
                            }
                        },
                        onReleaseHold = {
                            if (pillState == A11yPillState.RECORDING_HOLD) {
                                stopInProcessRecording()
                            }
                        },
                        onPasteAgain = { performPasteAgain() },
                        onUndoLast = { performUndoLast() },
                        onDismiss = { dismissPill() }
                    )
                }
            }
        }
        view.visibility = android.view.View.GONE
        view.alpha = 0f
        view.scaleX = 0.85f
        view.scaleY = 0.85f
        a11yOverlayView = view
        runCatching { windowManager.addView(view, params) }.onFailure {
            a11yOverlayView = null
        }
    }

    private fun removeA11yOverlay() {
        a11yOverlayView?.let { v ->
            if (v.isAttachedToWindow) runCatching { windowManager.removeView(v) }
        }
        a11yOverlayView = null
    }

    private fun updateA11yOverlayVisibility(
        shouldShow: Boolean,
        inputBounds: Rect?,
        imeBounds: Rect?,
        pkg: String? = null
    ) {
        val view = a11yOverlayView ?: return
        val params = a11yOverlayParams ?: return
        val settings = if (::container.isInitialized) container.settingsRepository.current else null
        if (settings?.overlayVisibilityMode == OverlayVisibilityMode.ALWAYS_VISIBLE && FloatingOverlayService.isRunning) {
            // Avoid double floating button when user explicitly turned on Always-Visible FloatingOverlayService
            if (isOverlayShown) {
                isOverlayShown = false
                view.visibility = android.view.View.GONE
            }
            return
        }

        if (pkg != null && pkg != lastAnchoredPkg) {
            lastAnchoredPkg = pkg
            userDraggedY = null
        }

        if (shouldShow && pillState == A11yPillState.IDLE) {
            val dm = resources.displayMetrics
            val density = dm.density
            val pillWidthPx = (144 * density).roundToInt()
            val pillHeightPx = (48 * density).roundToInt()
            val marginPx = (12 * density).roundToInt()
            val targetX = (dm.widthPixels - pillWidthPx - marginPx).coerceAtLeast(marginPx)
            val maxYAboveIme = imeBounds?.let { it.top - pillHeightPx - (10 * density).roundToInt() }
                ?: (dm.heightPixels - pillHeightPx - (96 * density).roundToInt())
            val anchorAboveInput = inputBounds?.let { it.top - pillHeightPx - (8 * density).roundToInt() }
            val computedY = (userDraggedY ?: anchorAboveInput ?: maxYAboveIme)
                .coerceIn((72 * density).roundToInt(), maxYAboveIme.coerceAtLeast((80 * density).roundToInt()))
            if (params.x != targetX || params.y != computedY) {
                params.x = targetX
                params.y = computedY
                if (view.isAttachedToWindow) {
                    runCatching { windowManager.updateViewLayout(view, params) }
                }
            }
        }

        if (shouldShow == isOverlayShown) return
        isOverlayShown = shouldShow
        view.animate().cancel()
        if (shouldShow) {
            view.visibility = android.view.View.VISIBLE
            view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(150L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction(null)
                .start()
        } else {
            showModePicker = false
            view.animate()
                .alpha(0f)
                .scaleX(0.85f)
                .scaleY(0.85f)
                .setDuration(140L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    if (!isOverlayShown) {
                        view.visibility = android.view.View.GONE
                    }
                }
                .start()
        }
    }

    private fun handlePillTap() {
        when (pillState) {
            A11yPillState.IDLE,
            A11yPillState.RESULT_PASTE_AGAIN,
            A11yPillState.RESULT_UNDO,
            A11yPillState.ERROR -> startInProcessRecording(locked = true)
            A11yPillState.RECORDING_HOLD,
            A11yPillState.RECORDING_LOCKED -> stopInProcessRecording()
            A11yPillState.PROCESSING -> Unit
        }
    }

    private fun startInProcessRecording(locked: Boolean) {
        if (!::container.isInitialized) return
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            pillState = A11yPillState.ERROR
            pillMessage = "Grant Mic in Notype"
            schedulePillDismiss(2500L)
            return
        }

        autoDismissJob?.cancel()
        showModePicker = false
        pendingTranscript = null
        capturedSnapshot = captureTargetFieldSnapshot()
        capturedContext = captureContextSnapshot()
        isDictationBusy = true

        // Pre-warm TLS/HTTP2 host immediately as user starts speaking
        container.dictationCoordinator.prewarmActiveHost()

        val settings = container.settingsRepository.current
        if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) {
            pillState = A11yPillState.RECORDING_LOCKED
            pillMessage = "Listening..."
            val startedMs = System.currentTimeMillis()
            fallbackJob = serviceScope.launch {
                try {
                    val spoken = container.speechFallback.listenOnce(settings.transcriptionLanguage)
                    pillState = A11yPillState.PROCESSING
                    pillMessage = "Cleaning..."
                    val res = container.dictationCoordinator.processDirectTranscript(
                        rawTranscript = spoken,
                        durationSeconds = (System.currentTimeMillis() - startedMs) / 1000.0,
                        snapshot = capturedContext,
                        smartModeOverride = activeMode
                    )
                    handleDictationCompleted(res.finalText, res.undoLastDictation)
                } catch (e: Exception) {
                    pillState = A11yPillState.ERROR
                    pillMessage = e.message ?: "Speech failed"
                    schedulePillDismiss(2500L)
                }
            }
            return
        }

        val startRes = container.audioRecorder.start(autoEndpoint = settings.autoEndpointEnabled)
        if (startRes.isFailure) {
            pillState = A11yPillState.ERROR
            pillMessage = startRes.exceptionOrNull()?.message ?: "Mic busy"
            schedulePillDismiss(2500L)
            return
        }
        container.audioRecorder.onSilenceEndpointReached = {
            serviceScope.launch {
                if (pillState == A11yPillState.RECORDING_LOCKED) {
                    stopInProcessRecording()
                }
            }
        }
        pillState = if (locked) A11yPillState.RECORDING_LOCKED else A11yPillState.RECORDING_HOLD
        pillMessage = "Listening..."
    }

    private fun stopInProcessRecording() {
        if (!::container.isInitialized) return
        val settings = container.settingsRepository.current
        if (settings.sttEngineMode == SttEngineMode.ANDROID_ON_DEVICE) {
            container.speechFallback.stopListening()
            return
        }

        pillState = A11yPillState.PROCESSING
        pillMessage = "Transcribing..."
        container.audioRecorder.onSilenceEndpointReached = null
        serviceScope.launch {
            val recorded = container.audioRecorder.stop(trimVadSilence = settings.vadTrimSilence)
            if (recorded == null) {
                pillState = A11yPillState.ERROR
                pillMessage = "Didn't catch that"
                schedulePillDismiss(1800L)
                return@launch
            }
            try {
                val res = container.dictationCoordinator.processAudioFile(
                    audioFile = recorded.file,
                    durationSeconds = recorded.durationSeconds,
                    snapshot = capturedContext,
                    smartModeOverride = activeMode
                )
                handleDictationCompleted(res.finalText, res.undoLastDictation)
            } catch (e: Exception) {
                pillState = A11yPillState.ERROR
                pillMessage = e.message ?: "Failed"
                schedulePillDismiss(2600L)
            }
        }
    }

    private fun handleDictationCompleted(finalText: String, undoLast: Boolean) {
        if (undoLast) {
            performUndoLast()
            return
        }
        if (finalText.isBlank()) {
            pillState = A11yPillState.ERROR
            pillMessage = "Nothing heard"
            schedulePillDismiss(1800L)
            return
        }
        pendingTranscript = finalText
        val settings = container.settingsRepository.current
        val outcome = insertText(
            textToInsert = finalText,
            useOriginalField = settings.originalFieldInsertionEnabled,
            snapshot = capturedSnapshot
        )
        if (outcome == InsertionOutcome.INSERTED) {
            lastInsertedText = finalText
            pillState = A11yPillState.RESULT_UNDO
            pillMessage = "Done!"
            schedulePillDismiss(3000L)
        } else {
            if (settings.copyToClipboardFallback) {
                container.copyToClipboard(finalText)
            }
            pillState = A11yPillState.RESULT_PASTE_AGAIN
            pillMessage = "Paste Again"
            schedulePillDismiss(6000L)
        }
    }

    private fun performPasteAgain() {
        val text = pendingTranscript ?: return
        val outcome = insertText(text, useOriginalField = false, snapshot = null)
        if (outcome == InsertionOutcome.INSERTED) {
            lastInsertedText = text
            pillState = A11yPillState.RESULT_UNDO
            pillMessage = "Inserted"
            schedulePillDismiss(2500L)
        } else {
            container.copyToClipboard(text)
            pillMessage = "Copied"
            schedulePillDismiss(1800L)
        }
    }

    private fun performUndoLast() {
        val inserted = lastInsertedText
        val node = findFocusedEditableNode()
        if (node != null && !inserted.isNullOrEmpty()) {
            val current = node.text?.toString().orEmpty()
            val idx = current.lastIndexOf(inserted)
            if (idx >= 0) {
                val updated = current.removeRange(idx, idx + inserted.length)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
        }
        lastInsertedText = null
        dismissPill()
    }

    private fun dismissPill() {
        autoDismissJob?.cancel()
        if (pillState != A11yPillState.RECORDING_HOLD &&
            pillState != A11yPillState.RECORDING_LOCKED &&
            pillState != A11yPillState.PROCESSING
        ) {
            pillState = A11yPillState.IDLE
            pillMessage = ""
            isDictationBusy = false
            evaluateTypingFocus(explicitEvent = false)
        }
    }

    private fun schedulePillDismiss(delayMs: Long) {
        autoDismissJob?.cancel()
        autoDismissJob = serviceScope.launch {
            delay(delayMs)
            dismissPill()
        }
    }

    fun captureContextSnapshot(): DictationContextSnapshot {
        val focused = findFocusedEditableNode()
        val pkg = focused?.packageName?.toString() ?: lastExternalPackage
        val appLabel = pkg?.let { resolveAppLabel(it) }
        val text = focused?.text?.toString().orEmpty()
        val selStart = focused?.textSelectionStart ?: -1
        val selEnd = focused?.textSelectionEnd ?: -1
        val selected = if (selStart >= 0 && selEnd > selStart && selEnd <= text.length) {
            text.substring(selStart, selEnd)
        } else {
            null
        }
        val nearby = collectNearbyText(focused, text)
        return DictationContextSnapshot(
            targetPackage = pkg,
            targetAppName = appLabel,
            nearbyText = nearby,
            selectedText = selected
        )
    }

    fun captureTargetFieldSnapshot(): TargetFieldSnapshot {
        val focused = findFocusedEditableNode()
        val text = focused?.text?.toString()
        val start = focused?.textSelectionStart ?: -1
        val end = focused?.textSelectionEnd ?: -1
        val selected = if (text != null && start >= 0 && end > start && end <= text.length) {
            text.substring(start, end)
        } else {
            null
        }
        return TargetFieldSnapshot(
            node = focused,
            packageName = focused?.packageName?.toString() ?: lastExternalPackage,
            windowId = focused?.windowId ?: -1,
            viewIdResourceName = focused?.viewIdResourceName,
            originalText = text,
            selectionStart = start,
            selectionEnd = end,
            selectedText = selected
        )
    }

    fun insertText(
        textToInsert: String,
        useOriginalField: Boolean,
        snapshot: TargetFieldSnapshot?
    ): InsertionOutcome {
        if (textToInsert.isEmpty()) return InsertionOutcome.INSERTED

        val targetNode = if (useOriginalField) {
            val captured = snapshot?.node
            if (captured == null || !captured.refresh()) {
                return InsertionOutcome.ORIGINAL_FIELD_UNAVAILABLE
            }
            if (!isNodeEditable(captured) || !captured.isFocused) {
                return InsertionOutcome.ORIGINAL_FIELD_UNAVAILABLE
            }
            val currentText = captured.text?.toString()
            if (snapshot.originalText != null && currentText != snapshot.originalText) {
                return InsertionOutcome.ORIGINAL_FIELD_UNAVAILABLE
            }
            captured
        } else {
            findFocusedEditableNode() ?: return InsertionOutcome.NO_EDITABLE_FIELD
        }

        if (!isNodeEditable(targetNode)) {
            return if (useOriginalField) InsertionOutcome.ORIGINAL_FIELD_UNAVAILABLE
            else InsertionOutcome.NO_EDITABLE_FIELD
        }

        val existing = targetNode.text?.toString()
        val hintText = targetNode.hintText?.toString()
        val actualExisting = if (existing != null && existing == hintText && !targetNode.isShowingHintTextCompat()) {
            ""
        } else {
            existing.orEmpty()
        }

        val rawStart = if (useOriginalField && snapshot != null && snapshot.selectionStart >= 0) {
            snapshot.selectionStart
        } else {
            targetNode.textSelectionStart
        }
        val rawEnd = if (useOriginalField && snapshot != null && snapshot.selectionEnd >= 0) {
            snapshot.selectionEnd
        } else {
            targetNode.textSelectionEnd
        }
        val start = if (rawStart >= 0) rawStart.coerceIn(0, actualExisting.length) else actualExisting.length
        val end = if (rawEnd >= start) rawEnd.coerceIn(start, actualExisting.length) else start

        val smartPrefix = if (start > 0 && actualExisting[start - 1].let { !it.isWhitespace() } &&
            !textToInsert.first().isWhitespace()
        ) " " else ""
        val spliced = smartPrefix + textToInsert

        val updated = StringBuilder(actualExisting).replace(start, end, spliced).toString()
        val setArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        }
        if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)) {
            val newCursor = start + spliced.length
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursor)
            }
            targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            return InsertionOutcome.INSERTED
        }

        // Fallback to Clipboard + ACTION_PASTE with 300ms clipboard restoration
        if (!useOriginalField || targetNode.isFocused) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val prevClip = runCatching { cm.primaryClip }.getOrNull()
            cm.setPrimaryClip(ClipData.newPlainText("Notype", spliced))
            if (targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                if (prevClip != null) {
                    mainHandler.postDelayed({
                        runCatching { cm.setPrimaryClip(prevClip) }
                    }, 300L)
                }
                return InsertionOutcome.INSERTED
            }
        }

        return if (useOriginalField) InsertionOutcome.ORIGINAL_FIELD_UNAVAILABLE
        else InsertionOutcome.NO_EDITABLE_FIELD
    }

    private fun isNodeEditable(node: AccessibilityNodeInfo): Boolean {
        val supportsSetText = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        return SmartInputDetector.isEditableNodeLike(
            isEditable = node.isEditable,
            isEnabled = node.isEnabled,
            isPassword = node.isPassword,
            className = node.className,
            supportsSetTextAction = supportsSetText
        )
    }

    private fun isNodeNonEmpty(node: AccessibilityNodeInfo): Boolean {
        val text = node.text?.toString().orEmpty()
        val isHint = node.isShowingHintTextCompat() && text == node.hintText?.toString()
        return !isHint && text.isNotBlank()
    }

    private fun resolveEditableNearEventSource(source: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (source == null) return null
        if (isNodeEditable(source)) return source
        // Walk up to 3 parent levels (handles WhatsApp/Instagram wrapper layouts)
        var parent = source.parent
        var depth = 0
        while (parent != null && depth < 3) {
            if (isNodeEditable(parent)) return parent
            parent = parent.parent
            depth++
        }
        // Walk down 2 child levels
        fun findChildEditable(node: AccessibilityNodeInfo, level: Int): AccessibilityNodeInfo? {
            if (level > 2) return null
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                if (isNodeEditable(child)) return child
                findChildEditable(child, level + 1)?.let { return it }
            }
            return null
        }
        return findChildEditable(source, 0)
    }

    private fun AccessibilityNodeInfo.isShowingHintTextCompat(): Boolean {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            isShowingHintText
        } else {
            false
        }
    }

    private fun findFocusedEditableNode(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active != null) {
            active.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { isNodeEditable(it) }?.let { return it }
            active.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.takeIf { isNodeEditable(it) }?.let { return it }
        }
        // Scan interactive application windows (helps on split-screen / WebViews / Chrome)
        runCatching {
            for (win in windows) {
                if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = win.root ?: continue
                val rootPkg = root.packageName?.toString()
                if (rootPkg == packageName && !isTestBoxFocused) continue
                root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { isNodeEditable(it) }?.let { return it }
            }
        }
        return null
    }

    private fun collectNearbyText(focused: AccessibilityNodeInfo?, focusedText: String): String {
        val parts = mutableListOf<String>()
        val pkg = focused?.packageName?.toString() ?: lastExternalPackage
        if (!pkg.isNullOrBlank()) {
            parts.add("App: ${resolveAppLabel(pkg)}")
        }
        if (focusedText.isNotBlank()) {
            parts.add("Field: ${focusedText.takeLast(240)}")
        }
        return parts.joinToString("\n")
    }

    private fun resolveAppLabel(pkg: String): String {
        return runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }

    @Composable
    private fun A11yFloatingMicPill(
        state: A11yPillState,
        mode: SmartDictationMode,
        message: String,
        level: Float,
        showModePicker: Boolean,
        onToggleModePicker: () -> Unit,
        onSelectMode: (SmartDictationMode) -> Unit,
        onDragBy: (Float) -> Unit,
        onTap: () -> Unit,
        onStartHold: () -> Unit,
        onReleaseHold: () -> Unit,
        onPasteAgain: () -> Unit,
        onUndoLast: () -> Unit,
        onDismiss: () -> Unit
    ) {
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (showModePicker) {
                Column(
                    modifier = Modifier
                        .shadow(8.dp, RoundedCornerShape(16.dp))
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                        .padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SmartDictationMode.entries.forEach { m ->
                        val active = m == mode
                        Text(
                            text = m.shortBadge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) Color.White else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) NotypeColors.DeepGreen else Color.Transparent)
                                .clickable { onSelectMode(m) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .shadow(8.dp, CircleShape)
                    .clip(CircleShape)
                    .background(
                        when (state) {
                            A11yPillState.RECORDING_HOLD, A11yPillState.RECORDING_LOCKED -> NotypeColors.Red
                            A11yPillState.PROCESSING -> NotypeAmber
                            A11yPillState.ERROR -> Color(0xFF443B38)
                            else -> NotypeColors.DeepGreen
                        }
                    )
                    .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            onDragBy(dragAmount.y)
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                if (state == A11yPillState.IDLE) {
                    Text(
                        text = mode.shortBadge,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.16f))
                            .clickable(onClick = onToggleModePicker)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .pointerInput(state) {
                            detectTapGestures(
                                onTap = { onTap() },
                                onLongPress = { onStartHold() },
                                onPress = {
                                    tryAwaitRelease()
                                    onReleaseHold()
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (state == A11yPillState.RECORDING_HOLD ||
                            state == A11yPillState.RECORDING_LOCKED ||
                            state == A11yPillState.PROCESSING
                        ) {
                            NotypeWaveformBars(
                                state = if (state == A11yPillState.PROCESSING) {
                                    NotypeWaveformBars.State.PROCESSING
                                } else {
                                    NotypeWaveformBars.State.RECORDING
                                },
                                level = level,
                                barColor = Color.White,
                                barWidth = 2.5.dp,
                                barSpacing = 2.dp,
                                maxBarHeight = 14.dp
                            )
                        }
                        Icon(
                            imageVector = when (state) {
                                A11yPillState.RECORDING_HOLD, A11yPillState.RECORDING_LOCKED -> Icons.Default.Stop
                                else -> Icons.Default.Mic
                            },
                            contentDescription = "Notype Mic",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        if (message.isNotBlank()) {
                            Text(
                                text = message,
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (state == A11yPillState.RESULT_PASTE_AGAIN) {
                    Icon(
                        imageVector = Icons.Default.ContentPaste,
                        contentDescription = "Paste Again",
                        tint = Color.White,
                        modifier = Modifier
                            .size(16.dp)
                            .clickable(onClick = onPasteAgain)
                    )
                } else if (state == A11yPillState.RESULT_UNDO) {
                    Text(
                        text = "Undo",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.22f))
                            .clickable(onClick = onUndoLast)
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }

                if (state != A11yPillState.IDLE && state != A11yPillState.PROCESSING) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier
                            .size(14.dp)
                            .clickable(onClick = onDismiss)
                    )
                }
            }
        }
    }

    companion object {
        @Volatile
        var instance: NotypeAccessibilityService? = null
            private set

        @Volatile
        var lastExternalPackage: String? = null
            private set

        @Volatile
        var isTypingFocused: Boolean = false
            private set

        @Volatile
        var currentTargetInfo: TypingTargetInfo = TypingTargetInfo(isVisible = false)
            private set

        @Volatile
        var isDictationBusy: Boolean = false

        @Volatile
        var isTestBoxFocused: Boolean = false
            private set

        fun setTestBoxFocused(focused: Boolean) {
            isTestBoxFocused = focused
            instance?.evaluateTypingFocus(explicitEvent = focused)
        }

        @Volatile
        var onTypingFocusChanged: ((Boolean) -> Unit)? = null

        @Volatile
        var onTypingTargetChanged: ((TypingTargetInfo) -> Unit)? = null
    }
}
