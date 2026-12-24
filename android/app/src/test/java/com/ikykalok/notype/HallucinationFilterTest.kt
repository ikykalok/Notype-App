package com.ikykalok.notype

import com.ikykalok.notype.pipeline.HallucinationFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HallucinationFilterTest {

    @Test
    fun suppressesStockHallucinationWithSilentSegments() {
        val json = """{"text":"  THANK YOU FOR WATCHING!!!  ","segments":[{"no_speech_prob":0.9}]}"""
        assertEquals("", HallucinationFilter.parseTranscriptionResponse(json))
    }

    @Test
    fun preservesStockPhraseWhenSpeechProbabilityLowOrMissing() {
        val lowProb = """{"text":"Thank you.","segments":[{"no_speech_prob":0.099}]}"""
        assertEquals("Thank you.", HallucinationFilter.parseTranscriptionResponse(lowProb))

        val missingSegments = """{"text":"Thank you."}"""
        assertEquals("Thank you.", HallucinationFilter.parseTranscriptionResponse(missingSegments))

        val booleanTrap = """{"text":"Thank you.","segments":[{"no_speech_prob":true}]}"""
        assertEquals("Thank you.", HallucinationFilter.parseTranscriptionResponse(booleanTrap))
    }

    @Test
    fun matchesMultilingualSubtitleCreditsWithOptionalYear() {
        assertTrue(HallucinationFilter.isSubtitleCredit("Subtitles by the Amara.org community"))
        assertTrue(HallucinationFilter.isSubtitleCredit("Untertitel im Auftrag des ZDF, 2017"))
        assertTrue(HallucinationFilter.isSubtitleCredit("Sous-titres réalisés par la communauté d'Amara.org"))
        assertTrue(HallucinationFilter.isSubtitleCredit("Субтитры сделал DimaTorzok"))
        assertTrue(HallucinationFilter.isSubtitleCredit("字幕由Amara.org社区提供"))
        assertTrue(HallucinationFilter.isSubtitleCredit("ترجمة نانسي قنقر"))

        assertFalse(HallucinationFilter.isSubtitleCredit("Please check subtitles for this video"))
        assertFalse(HallucinationFilter.isSubtitleCredit("Untertitel im Auftrag des ZDF 3017"))
    }

    @Test
    fun suppressesSubtitleCreditWhenAllSegmentsSilent() {
        val json = """{"text":"Untertitel im Auftrag des ZDF, 2021","segments":[{"no_speech_prob":0.6}]}"""
        assertEquals("", HallucinationFilter.parseTranscriptionResponse(json))
    }
}
