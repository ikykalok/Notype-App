package com.ikykalok.notype

import com.ikykalok.notype.data.RunLogEntity
import com.ikykalok.notype.data.SmartDictationMode
import com.ikykalok.notype.pipeline.CleanupPromptBuilder
import com.ikykalok.notype.pipeline.LocalSpeedStats
import com.ikykalok.notype.pipeline.PerAppModeMemory
import com.ikykalok.notype.pipeline.SpokenCommandProcessor
import com.ikykalok.notype.pipeline.TurboLocalPolisher
import com.ikykalok.notype.service.SmartInputDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V103UpgradeTest {

    @Test
    fun smartInputDetector_handlesRealDeviceStatesCorrectly() {
        assertFalse(
            SmartInputDetector.evaluate(
                SmartInputDetector.DetectionInput(
                    externalImeVisible = false,
                    activeAppIsExternal = true,
                    isOwnImeActive = false,
                    explicitlyFocusedEditableNode = false,
                    userInteractedWithField = false,
                    isPasswordField = false,
                    isDictationBusy = false
                )
            )
        )

        assertTrue(
            SmartInputDetector.evaluate(
                SmartInputDetector.DetectionInput(
                    externalImeVisible = true,
                    activeAppIsExternal = true,
                    isOwnImeActive = false,
                    explicitlyFocusedEditableNode = false,
                    userInteractedWithField = false,
                    isPasswordField = false,
                    isDictationBusy = false
                )
            )
        )

        assertTrue(
            SmartInputDetector.evaluate(
                SmartInputDetector.DetectionInput(
                    externalImeVisible = false,
                    activeAppIsExternal = true,
                    isOwnImeActive = false,
                    explicitlyFocusedEditableNode = true,
                    userInteractedWithField = true,
                    isPasswordField = false,
                    isDictationBusy = false
                )
            )
        )

        assertFalse(
            SmartInputDetector.evaluate(
                SmartInputDetector.DetectionInput(
                    externalImeVisible = true,
                    activeAppIsExternal = true,
                    isOwnImeActive = true,
                    explicitlyFocusedEditableNode = true,
                    userInteractedWithField = true,
                    isPasswordField = false,
                    isDictationBusy = false
                )
            )
        )

        assertFalse(
            SmartInputDetector.evaluate(
                SmartInputDetector.DetectionInput(
                    externalImeVisible = true,
                    activeAppIsExternal = true,
                    isOwnImeActive = false,
                    explicitlyFocusedEditableNode = true,
                    userInteractedWithField = true,
                    isPasswordField = true,
                    isDictationBusy = false
                )
            )
        )

        assertTrue(
            SmartInputDetector.evaluate(
                SmartInputDetector.DetectionInput(
                    externalImeVisible = false,
                    activeAppIsExternal = false,
                    isOwnImeActive = false,
                    explicitlyFocusedEditableNode = false,
                    userInteractedWithField = false,
                    isPasswordField = false,
                    isDictationBusy = true
                )
            )
        )

        assertTrue(
            SmartInputDetector.evaluate(
                SmartInputDetector.DetectionInput(
                    externalImeVisible = false,
                    activeAppIsExternal = false,
                    isOwnImeActive = false,
                    explicitlyFocusedEditableNode = false,
                    userInteractedWithField = false,
                    isPasswordField = false,
                    isDictationBusy = false,
                    isTestBoxFocused = true
                )
            )
        )
    }

    @Test
    fun smartInputDetector_catchesWrapperAndEditTextNodes() {
        assertTrue(
            SmartInputDetector.isEditableNodeLike(
                isEditable = false,
                isEnabled = true,
                isPassword = false,
                className = "android.widget.EditText",
                supportsSetTextAction = false
            )
        )
        assertTrue(
            SmartInputDetector.isEditableNodeLike(
                isEditable = false,
                isEnabled = true,
                isPassword = false,
                className = "android.view.View",
                supportsSetTextAction = true
            )
        )
        assertFalse(
            SmartInputDetector.isEditableNodeLike(
                isEditable = true,
                isEnabled = true,
                isPassword = true,
                className = "android.widget.EditText",
                supportsSetTextAction = true
            )
        )
    }

    @Test
    fun smartDictationModes_promptsAndTurboPolishWork() {
        assertEquals(8, SmartDictationMode.entries.size)
        assertTrue(SmartDictationMode.TURBO.skipsLlm)
        assertFalse(SmartDictationMode.CLEAN.skipsLlm)

        val chatPrompt = CleanupPromptBuilder.buildSmartModeSystemPrompt(SmartDictationMode.CHAT_HINGLISH)
        assertTrue(chatPrompt.contains("CHAT / HINGLISH"))
        val codePrompt = CleanupPromptBuilder.buildSmartModeSystemPrompt(SmartDictationMode.CODE)
        assertTrue(codePrompt.contains("CODE & PROMPT"))
        val proPrompt = CleanupPromptBuilder.buildSmartModeSystemPrompt(SmartDictationMode.PROFESSIONAL)
        assertTrue(proPrompt.contains("PROFESSIONAL / EMAIL"))
        val bulletsPrompt = CleanupPromptBuilder.buildSmartModeSystemPrompt(SmartDictationMode.BULLETS)
        assertTrue(bulletsPrompt.contains("BULLETS & NOTES"))

        assertEquals("Hello world, this works!", TurboLocalPolisher.polish("  hello   world ,  this works ! "))
    }

    @Test
    fun perAppModeMemory_andSpokenCommands_andSpeedStatsWork() {
        assertEquals(
            SmartDictationMode.CHAT_HINGLISH,
            PerAppModeMemory.resolveMode("com.whatsapp", true, "{}", SmartDictationMode.CLEAN)
        )
        val recorded = PerAppModeMemory.recordMode("{}", "com.whatsapp", SmartDictationMode.CODE)
        assertEquals(
            SmartDictationMode.CODE,
            PerAppModeMemory.resolveMode("com.whatsapp", true, recorded, SmartDictationMode.CLEAN)
        )

        val cmdLines = SpokenCommandProcessor.apply("Hello new line world new paragraph next", true)
        assertFalse(cmdLines.undoLastDictation)
        assertEquals("Hello\nworld\n\nnext", cmdLines.text)

        val cmdUndo = SpokenCommandProcessor.apply("scratch that", true)
        assertTrue(cmdUndo.undoLastDictation)

        val logs = listOf(
            RunLogEntity(
                id = "1",
                timestampMillis = System.currentTimeMillis(),
                targetPackage = "com.whatsapp",
                targetAppName = "WhatsApp",
                mode = "dictation",
                rawTranscript = "hello world test",
                cleanedTranscript = (1..96).joinToString(" ") { "word" },
                selectedText = null,
                contextSummary = "",
                providerName = "Groq",
                sttModel = "whisper-large-v3-turbo",
                llmModel = "llama-3.1-8b-instant",
                statusMessage = "Ready",
                audioFilePath = null,
                customVocabularySnapshot = ""
            )
        )
        val stats = LocalSpeedStats.fromRunLogs(logs)
        assertEquals(1, stats.totalDictations)
        assertEquals(96, stats.totalWords)
        assertEquals(2, stats.estimatedMinutesSaved)
    }
}
