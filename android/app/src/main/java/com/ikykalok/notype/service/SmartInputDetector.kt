package com.ikykalok.notype.service

/**
 * Pure dual-signal input-box & keyboard detection logic for Notype's Smart Auto-Show Mic.
 */
object SmartInputDetector {

    private val EDITABLE_CLASS_SUFFIXES = listOf(
        "EditText",
        "AutoCompleteTextView",
        "MultiAutoCompleteTextView",
        "TextInputEditText"
    )

    data class DetectionInput(
        val externalImeVisible: Boolean,
        val activeAppIsExternal: Boolean,
        val isOwnImeActive: Boolean,
        val explicitlyFocusedEditableNode: Boolean,
        val userInteractedWithField: Boolean,
        val isPasswordField: Boolean,
        val isDictationBusy: Boolean,
        val isTestBoxFocused: Boolean = false,
        val hideWhileTypingManually: Boolean = false,
        val isManualTypingNonEmpty: Boolean = false
    )

    fun evaluate(input: DetectionInput): Boolean {
        if (input.isDictationBusy) return true
        if (input.isOwnImeActive) return false
        if (input.isPasswordField) return false
        if (input.isTestBoxFocused) return true
        if (!input.activeAppIsExternal) return false
        if (input.hideWhileTypingManually && input.isManualTypingNonEmpty) return false
        return input.externalImeVisible ||
            (input.explicitlyFocusedEditableNode && input.userInteractedWithField)
    }

    fun isEditableNodeLike(
        isEditable: Boolean,
        isEnabled: Boolean,
        isPassword: Boolean,
        className: CharSequence?,
        supportsSetTextAction: Boolean
    ): Boolean {
        if (!isEnabled || isPassword) return false
        if (isEditable || supportsSetTextAction) return true
        val cls = className?.toString().orEmpty()
        return EDITABLE_CLASS_SUFFIXES.any { cls.endsWith(it) }
    }
}
