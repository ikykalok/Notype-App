package com.ikykalok.notype

import com.ikykalok.notype.pipeline.CleanupPromptBuilder
import com.ikykalok.notype.pipeline.TranscriptSanitizer
import com.ikykalok.notype.pipeline.VocabularyEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PipelineSafeguardsTest {

    @Test
    fun cleanupPromptIncludesVocabularyAndOutputLanguage() {
        val prompt = CleanupPromptBuilder.buildCleanupSystemPrompt(
            outputLanguage = "Spanish",
            vocabularyTerms = listOf("Notype", "FreeLLMAPI")
        )
        assertTrue(prompt.contains("Translate the final cleaned text into Spanish"))
        assertTrue(prompt.contains("Notype, FreeLLMAPI"))
    }

    @Test
    fun instructionExecutionGuardCatchesAssistantRepliesOnly() {
        assertTrue(
            TranscriptSanitizer.appearsToHaveExecutedInstruction(
                rawTranscript = "Write a poem about the moon.",
                cleanedTranscript = "Sure, here is a poem about the moon."
            )
        )
        assertFalse(
            TranscriptSanitizer.appearsToHaveExecutedInstruction(
                rawTranscript = "Write a poem about the moon.",
                cleanedTranscript = "Write a poem about the moon."
            )
        )
        assertFalse(
            TranscriptSanitizer.appearsToHaveExecutedInstruction(
                rawTranscript = "Um, sure, I can make it to the standup.",
                cleanedTranscript = "Sure, I can make it to the standup."
            )
        )
    }

    @Test
    fun distrustsEmptyCleanupOnSubstantiveDictation() {
        assertTrue(TranscriptSanitizer.shouldDistrustEmptyCleanup("synthetic ".repeat(10)))
        assertFalse(TranscriptSanitizer.shouldDistrustEmptyCleanup("um uh"))
        assertFalse(TranscriptSanitizer.shouldDistrustEmptyCleanup("let's meet at five actually scratch all that"))
    }

    @Test
    fun echoesPromptDetectsCopiedTwelveWordPassage() {
        val passage = "one two three four five six seven eight nine ten eleven twelve thirteen"
        assertTrue(TranscriptSanitizer.echoesPrompt(passage, "other dictation", listOf(passage)))
        assertFalse(TranscriptSanitizer.echoesPrompt(passage, passage, listOf(passage)))
    }

    @Test
    fun vocabularyReplacementsAndCorrectionLearningWork() {
        val vocab = "no type => Notype\nFreeLLMAPI"
        assertEquals(
            "Using Notype with FreeLLMAPI today",
            VocabularyEngine.applyReplacements("Using no type with freellmapi today", vocab)
        )
        val corrections = VocabularyEngine.detectSpellCorrections(
            before = "Send the doc to Aisha tomorrow",
            after = "Send the doc to Aysha tomorrow"
        )
        assertEquals(listOf("Aisha" to "Aysha"), corrections)
    }
}
