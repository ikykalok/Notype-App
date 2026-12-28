package com.ikykalok.notype

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.ikykalok.notype.audio.VoiceActivityDetector
import com.ikykalok.notype.data.ProviderPreset
import com.ikykalok.notype.network.ApiAutoDetector
import com.ikykalok.notype.service.StrictInputFocusEvaluator
import com.ikykalok.notype.service.TypingFocusDebouncer
import com.ikykalok.notype.ui.TypewriterTextHelpers
import com.ikykalok.notype.ui.TypewriterUndoStack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V102UpgradeTest {

    @Test
    fun strictInputFocusEvaluator_neverShowsOnAppLaunchOrManualTypingOrPassword() {
        assertFalse(
            StrictInputFocusEvaluator.shouldShowMic(
                isEditable = true,
                isEnabled = true,
                isVisibleToUser = true,
                isPassword = false,
                isOwnApp = false,
                hasExplicitUserActivation = false,
                imeWindowActive = false,
                isManualTypingNonEmpty = false
            )
        )
        assertFalse(
            StrictInputFocusEvaluator.shouldShowMic(
                isEditable = true,
                isEnabled = true,
                isVisibleToUser = true,
                isPassword = true,
                isOwnApp = false,
                hasExplicitUserActivation = true,
                imeWindowActive = true,
                isManualTypingNonEmpty = false
            )
        )
        assertFalse(
            StrictInputFocusEvaluator.shouldShowMic(
                isEditable = true,
                isEnabled = true,
                isVisibleToUser = true,
                isPassword = false,
                isOwnApp = false,
                hasExplicitUserActivation = true,
                imeWindowActive = true,
                isManualTypingNonEmpty = true
            )
        )
        assertTrue(
            StrictInputFocusEvaluator.shouldShowMic(
                isEditable = true,
                isEnabled = true,
                isVisibleToUser = true,
                isPassword = false,
                isOwnApp = false,
                hasExplicitUserActivation = true,
                imeWindowActive = false,
                isManualTypingNonEmpty = false
            )
        )
    }

    @Test
    fun typingFocusDebouncer_respectsForceKeepAndImmediateHide() {
        val debouncer = TypingFocusDebouncer(debounceHideMs = 250L)
        assertTrue(debouncer.evaluate(hasTypingSignal = true, nowMs = 1000L))
        assertTrue(debouncer.evaluate(hasTypingSignal = false, nowMs = 2000L, forceKeepVisible = true))
        assertTrue(debouncer.evaluate(hasTypingSignal = false, nowMs = 2100L, forceKeepVisible = false))
        assertFalse(debouncer.evaluate(hasTypingSignal = false, nowMs = 2360L, forceKeepVisible = false))
        assertTrue(debouncer.evaluate(hasTypingSignal = true, nowMs = 3000L))
        assertFalse(debouncer.hideImmediately())
    }

    @Test
    fun typewriterTextHelpers_insertsAtCursorAndTogglesFormatting() {
        val initial = TextFieldValue("Hello world", TextRange(5))
        val inserted = TypewriterTextHelpers.insertAtCursorOrReplace(initial, "there", smartSpace = true)
        assertEquals("Hello there world", inserted.text)
        assertEquals(TextRange(11), inserted.selection)

        val headed = TypewriterTextHelpers.applyHeadingAtCursor(TextFieldValue("Title", TextRange(5)))
        assertEquals("# Title", headed.text)
        val unheaded = TypewriterTextHelpers.applyHeadingAtCursor(headed)
        assertEquals("Title", unheaded.text)

        val checked = TypewriterTextHelpers.applyChecklistAtCursor(TextFieldValue("Buy milk", TextRange(8)))
        assertEquals("- [ ] Buy milk", checked.text)

        val tabled = TypewriterTextHelpers.insertTableAtCursor(TextFieldValue("Notes", TextRange(5)))
        assertTrue(tabled.text.contains("| Column 1 | Column 2 | Column 3 |"))
    }

    @Test
    fun typewriterUndoStack_supports50StepUndoAndRedo() {
        val stack = TypewriterUndoStack(maxDepth = 50)
        val v0 = TextFieldValue("a", TextRange(1))
        val v1 = TextFieldValue("ab", TextRange(2))
        val v2 = TextFieldValue("abc", TextRange(3))
        stack.push(v0)
        stack.push(v1)
        assertTrue(stack.canUndo)
        assertFalse(stack.canRedo)

        val undone1 = stack.undo(v2)
        assertEquals("ab", undone1?.text)
        assertTrue(stack.canRedo)

        val redone1 = stack.redo(undone1!!)
        assertEquals("abc", redone1?.text)
        assertNull(stack.redo(redone1!!))
    }

    @Test
    fun voiceActivityDetector_normalizesQuietPcmWithoutClipping() {
        val quiet = ShortArray(160) { idx -> if (idx % 2 == 0) 1000 else -1000 }
        val normalized = VoiceActivityDetector.normalizePeakWithSoftLimiter(quiet)
        val maxAbs = normalized.maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue("Expected quiet audio to be boosted, got $maxAbs", maxAbs > 5000)
        assertTrue("Expected no int16 overflow, got $maxAbs", maxAbs <= Short.MAX_VALUE.toInt())
    }

    @Test
    fun apiAutoDetector_prefersFastGroqCleanupAndFreeLlmApiAutoFast() {
        val (_, groqLlm, groqFb) = ApiAutoDetector.pickBestModels(
            preset = ProviderPreset.GROQ,
            rawModels = listOf("whisper-large-v3-turbo", "llama-3.3-70b-versatile", "llama-3.1-8b-instant"),
            isFreeLlmApi = false
        )
        assertEquals("llama-3.1-8b-instant", groqLlm)
        assertEquals("llama-3.3-70b-versatile", groqFb)

        val (_, freeLlm, _) = ApiAutoDetector.pickBestModels(
            preset = ProviderPreset.FREE_LLM_API,
            rawModels = listOf("fusion", "auto:fast", "auto:smart"),
            isFreeLlmApi = true
        )
        assertEquals("auto:fast", freeLlm)
    }
}
