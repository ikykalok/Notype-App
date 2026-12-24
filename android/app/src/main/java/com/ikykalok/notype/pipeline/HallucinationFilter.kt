package com.ikykalok.notype.pipeline

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.text.Normalizer

/**
 * Multilingual Whisper hallucination and subtitle-credit filter ported directly
 * from linux/src/provider.rs, Sources/TranscriptTextCore.swift, and Windows/transcript.py.
 */
object HallucinationFilter {

    private val json = Json { ignoreUnknownKeys = true }

    private const val NO_SPEECH_THRESHOLD = 0.1

    private val stockHallucinations: Set<String> = setOf(
        "thank you",
        "thank you for watching",
        "thank you very much",
        "thank you so much",
        "thanks for watching",
        "please subscribe",
        "like and subscribe",
        "subtitles by",
        "subtitles by the amara org community",
        "you"
    )

    private val knownCredits: List<String> = listOf(
        // English
        "Subtitles by the Amara.org community",
        "Subtitles made by the community of Amara.org",
        "Subtitles created by the Amara.org community",
        // German
        "Untertitel im Auftrag des ZDF",
        "Untertitel im Auftrag des ZDF für funk",
        "Untertitelung im Auftrag des ZDF",
        "Untertitelung im Auftrag des ZDF für funk",
        "Untertitelung des ZDF",
        "Untertitelung des ZDF für funk",
        "Untertitel der Amara.org-Community",
        "Untertitelung aufgrund der Amara.org-Community",
        // French
        "Sous-titres réalisés par la communauté d'Amara.org",
        "Sous-titres réalisés para la communauté d'Amara.org",
        "Sous-titrage Société Radio-Canada",
        "Sous-titrage ST' 501",
        // Spanish
        "Subtítulos realizados por la comunidad de Amara.org",
        "Subtítulos por la comunidad de Amara.org",
        "Subtitulado por la comunidad de Amara.org",
        // Italian
        "Sottotitoli creati dalla comunità Amara.org",
        "Sottotitoli e revisione a cura di QTSS",
        "Sottotitoli a cura di QTSS",
        // Portuguese
        "Legendas pela comunidade Amara.org",
        "Legendas pela comunidade de Amara.org",
        // Dutch
        "Ondertitels ingediend door de Amara.org gemeenschap",
        "Ondertiteld door de Amara.org gemeenschap",
        "Ondertiteling door de Amara.org gemeenschap",
        // Polish
        "Napisy stworzone przez społeczność Amara.org",
        "Napisy wykonane przez społeczność Amara.org",
        // Norwegian / Danish
        "Undertekster av Ai-Media",
        "Undertekster af Ai-Media",
        // Turkish
        "Altyazı M.K.",
        // Russian
        "Субтитры сделал DimaTorzok",
        "Субтитры создавал DimaTorzok",
        "Субтитры подготовлены сообществом Amara.org",
        "Редактор субтитров А.Синецкая Корректор А.Егорова",
        // Chinese
        "字幕by索兰娅",
        "字幕由Amara.org社区提供",
        "字幕志愿者 杨茜茜",
        // Arabic
        "ترجمة نانسي قنقر"
    )

    private val normalizedCredits: Set<String> = knownCredits.map(::normalize).toSet()
    private val normalizedStock: Set<String> = stockHallucinations.map(::normalize).toSet()

    fun parseTranscriptionResponse(rawResponse: String): String {
        val trimmed = rawResponse.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Empty transcription response")
        }

        val parsed = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
        if (parsed is JsonObject) {
            val textPrimitive = parsed["text"] as? JsonPrimitive
            if (textPrimitive != null && textPrimitive.isString) {
                val text = textPrimitive.content
                if (isHallucination(text, parsed)) {
                    return ""
                }
                return safeControlText(text)
            }
        }

        // Plain-text fallback
        return safeControlText(
            rawResponse.lines().joinToString(" ").trim()
        )
    }

    fun isHallucination(text: String, payload: JsonObject): Boolean {
        val norm = normalize(text)
        if (norm !in normalizedStock && !isSubtitleCredit(text)) {
            return false
        }
        return allSegmentsSilent(payload)
    }

    fun isSubtitleCredit(text: String): Boolean {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return false
        if (normalized in normalizedCredits) return true

        val lastSpace = normalized.lastIndexOf(' ')
        if (lastSpace <= 0) return false
        val tail = normalized.substring(lastSpace + 1)
        val isYear = tail.length == 4 &&
            tail.all { it in '0'..'9' } &&
            (tail.startsWith("19") || tail.startsWith("20"))
        if (!isYear) return false

        val prefix = normalized.substring(0, lastSpace)
        return prefix in normalizedCredits
    }

    fun allSegmentsSilent(payload: JsonObject): Boolean {
        val segments = payload["segments"] as? JsonArray ?: return false
        if (segments.isEmpty()) return false
        return segments.all { elem ->
            val obj = elem as? JsonObject ?: return@all false
            val probPrim = obj["no_speech_prob"] as? JsonPrimitive ?: return@all false
            if (probPrim.isString) return@all false
            val raw = probPrim.contentOrNull ?: return@all false
            if (raw.equals("true", ignoreCase = true) || raw.equals("false", ignoreCase = true)) {
                return@all false
            }
            val value = probPrim.doubleOrNull ?: return@all false
            value in NO_SPEECH_THRESHOLD..1.0
        }
    }

    fun normalize(text: String): String {
        val nfkd = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFKD)
        val sb = StringBuilder(nfkd.length)
        var pendingSpace = false
        for (ch in nfkd) {
            val type = Character.getType(ch)
            if (type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt()
            ) {
                continue
            }
            if (Character.isLetterOrDigit(ch)) {
                if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                pendingSpace = false
                sb.append(ch)
            } else {
                pendingSpace = true
            }
        }
        return sb.toString()
    }

    private fun safeControlText(text: String): String {
        return text.replace(Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]"), "").trim()
    }
}
