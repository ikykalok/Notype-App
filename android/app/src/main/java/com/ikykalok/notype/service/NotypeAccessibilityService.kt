package com.ikykalok.notype.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.ikykalok.notype.pipeline.DictationContextSnapshot

/**
 * Pure state machine for strict input-field-only, debounced typing-field detection.
 *
 * Rules:
 * - Never shows on app launch / window change alone without explicit tap/focus + active editable field.
 * - Never hides while dictation is actively recording, processing, or showing Paste Again.
 * - Hides when the user manually types non-empty text into the field (so the target app's Send button
 *   stays unobstructed), and reappears if the user clears the field back to empty.
 * - Debounces hide (default 250ms) when focus/keyboard drops to prevent flicker when tapping the mic.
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
 * Pure helper evaluating whether an external editable field should display the floating mic.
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
 * Opt-in Accessibility Service enabling:
 * 1. Nearby field text context & selected text detection for Floating Overlay / Edit Mode.
 * 2. Direct in-place text insertion and opt-in Original-Field Insertion (pinned to the node
 *    where dictation started; never pastes into the wrong app if focus changed).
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

    private val mainHandler = Handler(Looper.getMainLooper())
    private val focusDebouncer = TypingFocusDebouncer(debounceHideMs = 250L)
    private var pendingHideRunnable: Runnable? = null
    private var lastExplicitActivationMs: Long = 0L
    private var lastWindowPackage: String? = null
    private var manualTypingNonEmpty: Boolean = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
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
                val src = event.source
                val isEditableClick = src?.let { it.isEditable && it.isEnabled && !it.isPassword } == true
                if (isEditableClick && pkg != packageName) {
                    lastExplicitActivationMs = now
                    val text = src?.text?.toString().orEmpty()
                    val isHint = src?.isShowingHintTextCompat() == true && text == src.hintText?.toString()
                    manualTypingNonEmpty = !isHint && text.isNotBlank()
                }
                evaluateTypingFocus(explicitEvent = true)
            }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> {
                val src = event.source
                val isEditableFocus = src?.let { it.isEditable && it.isEnabled && !it.isPassword } == true
                if (isEditableFocus && pkg != packageName) {
                    // Only treat focus as explicit if IME is active or user recently tapped in this window
                    if (isImeWindowActive() || (now - lastExplicitActivationMs) < 1500L) {
                        lastExplicitActivationMs = now
                    }
                    val text = src?.text?.toString().orEmpty()
                    val isHint = src?.isShowingHintTextCompat() == true && text == src.hintText?.toString()
                    manualTypingNonEmpty = !isHint && text.isNotBlank()
                } else if (pkg != packageName) {
                    manualTypingNonEmpty = false
                }
                evaluateTypingFocus(explicitEvent = false)
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> {
                val src = event.source
                if (src != null && src.isEditable && pkg != packageName) {
                    val text = src.text?.toString().orEmpty()
                    val isHint = src.isShowingHintTextCompat() && text == src.hintText?.toString()
                    manualTypingNonEmpty = !isHint && text.isNotBlank()
                }
                evaluateTypingFocus(explicitEvent = false)
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (pkg != packageName && !isDictationBusy) {
                    val afterText = event.text?.joinToString("").orEmpty()
                    val src = event.source
                    val isHint = src?.isShowingHintTextCompat() == true && afterText == src.hintText?.toString()
                    manualTypingNonEmpty = !isHint && afterText.isNotBlank()
                    if (manualTypingNonEmpty) {
                        // Immediately step aside when user starts typing manually so Send button is clear
                        pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
                        pendingHideRunnable = null
                        focusDebouncer.hideImmediately()
                        publishTargetInfo(TypingTargetInfo(isVisible = false, packageName = pkg))
                        return
                    }
                }
                evaluateTypingFocus(explicitEvent = false)
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (pkg != null && pkg != lastWindowPackage && pkg != packageName) {
                    // App/screen switched: require a fresh explicit tap/IME activation in the new screen
                    lastWindowPackage = pkg
                    lastExplicitActivationMs = 0L
                    manualTypingNonEmpty = false
                }
                evaluateTypingFocus(explicitEvent = false)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> evaluateTypingFocus(explicitEvent = false)
        }
    }

    override fun onInterrupt() {
        // Nothing to tear down
    }

    override fun onDestroy() {
        pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingHideRunnable = null
        focusDebouncer.reset()
        publishTargetInfo(TypingTargetInfo(isVisible = false))
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun isImeWindowActive(): Boolean = runCatching {
        val activePkg = rootInActiveWindow?.packageName?.toString()
        if (activePkg == packageName) {
            false
        } else {
            windows.any { win -> win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && win.isActive }
        }
    }.getOrDefault(false)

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
        val focusedNode = findFocusedEditableNode()
        val focusedPkg = focusedNode?.packageName?.toString()
        val imeActive = isImeWindowActive()

        val nodeText = focusedNode?.text?.toString().orEmpty()
        val nodeIsHint = focusedNode?.isShowingHintTextCompat() == true &&
            nodeText == focusedNode.hintText?.toString()
        val isNonEmpty = focusedNode != null && !nodeIsHint && nodeText.isNotBlank()
        if (focusedNode != null) {
            manualTypingNonEmpty = isNonEmpty
        }

        val hasExplicit = explicitEvent || (now - lastExplicitActivationMs) < 1200L
        val hasSignal = focusedNode != null && StrictInputFocusEvaluator.shouldShowMic(
            isEditable = focusedNode.isEditable,
            isEnabled = focusedNode.isEnabled,
            isVisibleToUser = focusedNode.isVisibleToUser,
            isPassword = focusedNode.isPassword,
            isOwnApp = focusedPkg == packageName,
            hasExplicitUserActivation = hasExplicit,
            imeWindowActive = imeActive,
            isManualTypingNonEmpty = manualTypingNonEmpty
        )

        val forceKeep = isDictationBusy
        val visible = focusDebouncer.evaluate(hasSignal, now, forceKeepVisible = forceKeep)
        if (visible) {
            pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingHideRunnable = null
            val bounds = if (focusedNode != null) {
                Rect().also { focusedNode.getBoundsInScreen(it) }.takeIf { !it.isEmpty }
            } else {
                currentTargetInfo.bounds
            }
            publishTargetInfo(TypingTargetInfo(isVisible = true, bounds = bounds, packageName = focusedPkg ?: lastExternalPackage))
        } else {
            if (isTypingFocused && pendingHideRunnable == null) {
                val hideTask = Runnable {
                    pendingHideRunnable = null
                    val stillVisible = focusDebouncer.evaluate(false, System.currentTimeMillis(), forceKeepVisible = isDictationBusy)
                    if (!stillVisible) {
                        publishTargetInfo(TypingTargetInfo(isVisible = false, packageName = focusedPkg))
                    }
                }
                pendingHideRunnable = hideTask
                mainHandler.postDelayed(hideTask, 260L)
            } else if (!isTypingFocused) {
                publishTargetInfo(TypingTargetInfo(isVisible = false, packageName = focusedPkg))
            }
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
            if (!captured.isEditable || !captured.isFocused) {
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

        if (!targetNode.isEditable) {
            return if (useOriginalField) InsertionOutcome.ORIGINAL_FIELD_UNAVAILABLE
            else InsertionOutcome.NO_EDITABLE_FIELD
        }

        // Try direct replacement via ACTION_SET_TEXT when node exposes readable text & selection
        val existing = targetNode.text?.toString()
        val hintText = targetNode.hintText?.toString()
        val actualExisting = if (existing != null && existing == hintText && !targetNode.isShowingHintTextCompat()) {
            ""
        } else {
            existing.orEmpty()
        }

        val start = if (useOriginalField && snapshot != null && snapshot.selectionStart >= 0) {
            snapshot.selectionStart.coerceIn(0, actualExisting.length)
        } else {
            targetNode.textSelectionStart.coerceIn(0, actualExisting.length)
        }
        val end = if (useOriginalField && snapshot != null && snapshot.selectionEnd >= start) {
            snapshot.selectionEnd.coerceIn(start, actualExisting.length)
        } else {
            targetNode.textSelectionEnd.coerceIn(start, actualExisting.length)
        }

        val updated = StringBuilder(actualExisting).replace(start, end, textToInsert).toString()
        val setArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        }
        if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)) {
            val newCursor = start + textToInsert.length
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursor)
            }
            targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            return InsertionOutcome.INSERTED
        }

        // Fallback to ACTION_PASTE on the focused node if SET_TEXT was rejected (e.g. WebView)
        if (!useOriginalField || targetNode.isFocused) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Notype", textToInsert))
            if (targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                return InsertionOutcome.INSERTED
            }
        }

        return if (useOriginalField) InsertionOutcome.ORIGINAL_FIELD_UNAVAILABLE
        else InsertionOutcome.NO_EDITABLE_FIELD
    }

    private fun AccessibilityNodeInfo.isShowingHintTextCompat(): Boolean {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            isShowingHintText
        } else {
            false
        }
    }

    private fun findFocusedEditableNode(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow ?: return null
        val focusInput = active.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focusInput != null && focusInput.isEditable) return focusInput
        val focusAccessibility = active.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        if (focusAccessibility != null && focusAccessibility.isEditable) return focusAccessibility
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
        var onTypingFocusChanged: ((Boolean) -> Unit)? = null

        @Volatile
        var onTypingTargetChanged: ((TypingTargetInfo) -> Unit)? = null
    }
}
