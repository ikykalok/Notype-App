package com.ikykalok.notype.pipeline

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.Locale
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

@Serializable
data class AlignedWord(
    val word: String,
    val start: Double,
    val end: Double,
    val confidence: Double = 1.0,
    val speaker: String? = null
) {
    val lowConfidence: Boolean get() = confidence < 0.65
}

@Serializable
data class AlignedSegment(
    val start: Double,
    val end: Double,
    val text: String,
    val speaker: String? = null,
    val noSpeechProb: Double = 0.0,
    val words: List<AlignedWord> = emptyList()
)

/**
 * Canonical 99-language Whisper registry, EnglishTextNormalizer (with standalone '1' fix),
 * turbo translation guardrail, compression-ratio loop checks, IntervalTree speaker assignment,
 * and .srt/.vtt/.tsv/.ass pro subtitle exporters ported from openai/whisper and m-bain/whisperX.
 */
object WhisperTextNormalizers {

    val WHISPER_LANGUAGES: Map<String, String> = mapOf(
        "en" to "english", "zh" to "chinese", "de" to "german", "es" to "spanish", "ru" to "russian",
        "ko" to "korean", "fr" to "french", "ja" to "japanese", "pt" to "portuguese", "tr" to "turkish",
        "pl" to "polish", "ca" to "catalan", "nl" to "dutch", "ar" to "arabic", "sv" to "swedish",
        "it" to "italian", "id" to "indonesian", "hi" to "hindi", "fi" to "finnish", "vi" to "vietnamese",
        "he" to "hebrew", "uk" to "ukrainian", "el" to "greek", "ms" to "malay", "cs" to "czech",
        "ro" to "romanian", "da" to "danish", "hu" to "hungarian", "ta" to "tamil", "no" to "norwegian",
        "th" to "thai", "ur" to "urdu", "hr" to "croatian", "bg" to "bulgarian", "lt" to "lithuanian",
        "la" to "latin", "mi" to "maori", "ml" to "malayalam", "cy" to "welsh", "sk" to "slovak",
        "te" to "telugu", "fa" to "persian", "lv" to "latvian", "bn" to "bengali", "sr" to "serbian",
        "az" to "azerbaijani", "sl" to "slovenian", "kn" to "kannada", "et" to "estonian", "mk" to "macedonian",
        "br" to "breton", "eu" to "basque", "is" to "icelandic", "hy" to "armenian", "ne" to "nepali",
        "mn" to "mongolian", "bs" to "bosnian", "kk" to "kazakh", "sq" to "albanian", "sw" to "swahili",
        "gl" to "galician", "mr" to "marathi", "pa" to "punjabi", "si" to "sinhala", "km" to "khmer",
        "sn" to "shona", "yo" to "yoruba", "so" to "somali", "af" to "afrikaans", "oc" to "occitan",
        "ka" to "georgian", "be" to "belarusian", "tg" to "tajik", "sd" to "sindhi", "gu" to "gujarati",
        "am" to "amharic", "yi" to "yiddish", "lo" to "lao", "uz" to "uzbek", "fo" to "faroese",
        "ht" to "haitian creole", "ps" to "pashto", "tk" to "turkmen", "nn" to "nynorsk", "mt" to "maltese",
        "sa" to "sanskrit", "lb" to "luxembourgish", "my" to "myanmar", "bo" to "tibetan", "tl" to "tagalog",
        "mg" to "malagasy", "as" to "assamese", "tt" to "tatar", "haw" to "hawaiian", "ln" to "lingala",
        "ha" to "hausa", "ba" to "bashkir", "jw" to "javanese", "su" to "sundanese", "yue" to "cantonese"
    )

    private val extraDiacritics = mapOf(
        'œ' to "oe", 'ø' to "o", 'æ' to "ae", 'ß' to "ss", 'đ' to "d", 'ð' to "d", 'þ' to "th", 'ł' to "l"
    )

    fun normalizeBasic(input: String, removeDiacritics: Boolean = false): String {
        var s = input.lowercase(Locale.ROOT)
        s = s.replace(Regex("[<\\[][^>\\]]*[>\\]]"), "")
        s = s.replace(Regex("\\(([^)]+?)\\)"), "")
        s = if (removeDiacritics) {
            buildString {
                for (c in Normalizer.normalize(s, Normalizer.Form.NFKD)) {
                    val mapped = extraDiacritics[c]
                    when {
                        mapped != null -> append(mapped)
                        Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit
                        Character.getType(c) in listOf(
                            Character.MATH_SYMBOL.toInt(),
                            Character.CURRENCY_SYMBOL.toInt(),
                            Character.MODIFIER_SYMBOL.toInt(),
                            Character.OTHER_SYMBOL.toInt()
                        ) || !Character.isLetterOrDigit(c) && !Character.isWhitespace(c) -> append(' ')
                        else -> append(c)
                    }
                }
            }
        } else {
            Normalizer.normalize(s, Normalizer.Form.NFKC)
                .map { c -> if (Character.isLetterOrDigit(c) || Character.isWhitespace(c)) c else ' ' }
                .joinToString("")
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private val englishWordNumbers = mapOf(
        "zero" to 0, "o" to 0, "oh" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
        "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90
    )

    private val englishMultipliers = mapOf(
        "hundred" to 100L, "thousand" to 1_000L, "million" to 1_000_000L, "billion" to 1_000_000_000L
    )

    fun normalizeEnglish(input: String): String {
        var s = input.lowercase(Locale.ROOT)
        s = s.replace(Regex("[<\\[][^>\\]]*[>\\]]"), "")
        s = s.replace(Regex("\\(([^)]+?)\\)"), "")
        s = s.replace(Regex("\\b(hmm|mm|mhm|mmm|uh|um)\\b"), "")
        s = s.replace(Regex("\\bwon't\\b"), "will not")
            .replace(Regex("\\bcan't\\b"), "can not")
            .replace(Regex("\\blet's\\b"), "let us")
            .replace(Regex("n't\\b"), " not")
            .replace(Regex("'re\\b"), " are")
            .replace(Regex("'s\\b"), " is")
            .replace(Regex("'d\\b"), " would")
            .replace(Regex("'ll\\b"), " will")
            .replace(Regex("'ve\\b"), " have")
            .replace(Regex("'m\\b"), " am")
        s = s.replace(Regex("(\\d),(\\d)"), "$1$2")
        s = s.replace(Regex("\\.([^0-9]|$)"), " $1")

        // Keep numeric punctuation ($, %, ., €) while converting symbols/diacritics
        s = buildString {
            for (c in Normalizer.normalize(s, Normalizer.Form.NFKD)) {
                if (c in setOf('.', '%', '$', '¢', '€', '£') || Character.isLetterOrDigit(c) || Character.isWhitespace(c)) {
                    append(c)
                } else if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) {
                    append(' ')
                }
            }
        }

        val outTokens = mutableListOf<String>()
        var acc: Long? = null
        for (tok in s.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val wVal = englishWordNumbers[tok]
            val mVal = englishMultipliers[tok]
            when {
                wVal != null -> acc = (acc ?: 0L) + wVal
                mVal != null && acc != null -> acc *= mVal
                else -> {
                    if (acc != null) {
                        outTokens += acc.toString()
                        acc = null
                    }
                    outTokens += tok
                }
            }
        }
        if (acc != null) outTokens += acc.toString()

        s = outTokens.joinToString(" ")
        // Standalone "1" -> "one" (matching upstream fix preserving "$1", "1%", "1.5", "3.1")
        s = s.replace(Regex("(?<!\\S)1(s?)(?!\\S)"), "one$1")
        s = s.replace(Regex("[.$¢€£]([^0-9])"), " $1")
        s = s.replace(Regex("([^0-9])%"), "$1 ")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    fun isTurboModel(modelName: String): Boolean = modelName.trim().lowercase(Locale.ROOT).contains("turbo")

    enum class TranslationStrategy {
        NONE, STT_TRANSLATE, TRANSCRIBE_THEN_LLM_TRANSLATE, WARN_TURBO_REQUIRES_LLM_OR_MULTILINGUAL
    }

    fun resolveTranslationStrategy(
        sttModel: String,
        targetLanguage: String,
        llmAvailable: Boolean
    ): TranslationStrategy {
        val target = targetLanguage.trim().lowercase(Locale.ROOT)
        if (target.isEmpty()) return TranslationStrategy.NONE
        if (isTurboModel(sttModel)) {
            return if (llmAvailable) TranslationStrategy.TRANSCRIBE_THEN_LLM_TRANSLATE
            else TranslationStrategy.WARN_TURBO_REQUIRES_LLM_OR_MULTILINGUAL
        }
        if (llmAvailable) return TranslationStrategy.TRANSCRIBE_THEN_LLM_TRANSLATE
        return if (target == "en" || target == "english") TranslationStrategy.STT_TRANSLATE
        else TranslationStrategy.TRANSCRIBE_THEN_LLM_TRANSLATE
    }

    fun gzipCompressionRatio(text: String): Double {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return 0.0
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return bytes.size.toDouble() / max(1, out.size())
    }

    fun shouldSuppressHallucination(
        text: String,
        compressionRatio: Double? = null,
        avgLogprob: Double? = null,
        noSpeechProb: Double? = null
    ): Pair<Boolean, String> {
        val clean = text.trim()
        if (clean.isEmpty()) return true to "empty"
        val ratio = compressionRatio ?: gzipCompressionRatio(clean)
        if (ratio > 2.4 && clean.length >= 24) {
            return true to String.format(Locale.US, "compression_ratio=%.2f", ratio)
        }
        if (noSpeechProb != null && noSpeechProb > 0.6 && (avgLogprob == null || avgLogprob < -1.0)) {
            return true to String.format(Locale.US, "no_speech=%.2f", noSpeechProb)
        }
        return false to ""
    }

    /** Binary-search interval overlap assignment ported from whisperX assign_word_speakers. */
    fun assignWordSpeakers(
        diarizeSegments: List<Triple<Double, Double, String>>,
        segments: List<AlignedSegment>,
        fillNearest: Boolean = true
    ): List<AlignedSegment> {
        if (segments.isEmpty() || diarizeSegments.isEmpty()) return segments
        val sorted = diarizeSegments.sortedBy { it.first }
        val starts = sorted.map { it.first }
        val ends = sorted.map { it.second }
        val speakers = sorted.map { it.third }

        fun pickSpeaker(s: Double, e: Double): String? {
            var lo = 0
            var hi = starts.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (starts[mid] < e) lo = mid + 1 else hi = mid
            }
            val totals = mutableMapOf<String, Double>()
            for (idx in 0 until lo) {
                if (ends[idx] > s) {
                    val overlap = kotlin.math.min(ends[idx], e) - max(starts[idx], s)
                    if (overlap > 0.0) {
                        totals[speakers[idx]] = (totals[speakers[idx]] ?: 0.0) + overlap
                    }
                }
            }
            if (totals.isNotEmpty()) {
                return totals.maxBy { it.value }.key
            }
            if (!fillNearest) return null
            val midPt = (s + e) * 0.5
            var bestIdx = 0
            var bestDist = Double.MAX_VALUE
            for (idx in starts.indices) {
                val dist = abs(((starts[idx] + ends[idx]) * 0.5) - midPt)
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = idx
                }
            }
            return speakers[bestIdx]
        }

        return segments.map { seg ->
            val segSpk = pickSpeaker(seg.start, seg.end) ?: seg.speaker
            val newWords = seg.words.map { w ->
                w.copy(speaker = pickSpeaker(w.start, w.end) ?: segSpk)
            }
            seg.copy(speaker = segSpk, words = newWords)
        }
    }

    fun exportSubtitles(
        segments: List<AlignedSegment>,
        format: String,
        maxLineWidth: Int = 42,
        maxLineCount: Int = 2,
        highlightWords: Boolean = false,
        includeSpeakers: Boolean = false
    ): String {
        return when (format.lowercase(Locale.ROOT).trimStart('.')) {
            "tsv" -> buildString {
                appendLine("start\tend\ttext")
                for (s in segments) {
                    val pref = if (includeSpeakers && !s.speaker.isNullOrBlank()) "[${s.speaker}] " else ""
                    appendLine("${(s.start * 1000).roundToLong()}\t${(s.end * 1000).roundToLong()}\t$pref${s.text.trim()}")
                }
            }
            "json" -> Json { prettyPrint = true }.encodeToString(segments)
            "txt" -> segments.filter { it.text.isNotBlank() }.joinToString("\n\n") { s ->
                val pref = if (includeSpeakers && !s.speaker.isNullOrBlank()) "[${s.speaker}] " else ""
                "$pref${s.text.trim()}"
            }
            else -> {
                val cues = buildCues(segments, maxLineWidth, maxLineCount, highlightWords, includeSpeakers)
                when (format.lowercase(Locale.ROOT).trimStart('.')) {
                    "vtt" -> buildString {
                        append("WEBVTT\n\n")
                        for ((s, e, t) in cues) {
                            append("${fmtTs(s, '.', alwaysHours = false)} --> ${fmtTs(e, '.', alwaysHours = false)}\n$t\n\n")
                        }
                    }
                    "ass" -> buildString {
                        append("[Script Info]\nScriptType: v4.00+\n\n")
                        append("[V4+ Styles]\nFormat: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n")
                        append("Style: Default,Arial,20,&H00FFFFFF,&H0000FFFF,&H00000000,&H64000000,1,2,1,2,10,10,10,1\n\n")
                        append("[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n")
                        for ((s, e, t) in cues) {
                            val assTxt = t.replace("<u>", "{\\u1}").replace("</u>", "{\\u0}").replace("\n", "\\N")
                            appendLine("Dialogue: 0,${fmtAss(s)},${fmtAss(e)},Default,,0,0,0,,$assTxt")
                        }
                    }
                    else -> buildString {
                        cues.forEachIndexed { idx, (s, e, t) ->
                            append("${idx + 1}\n${fmtTs(s, ',', alwaysHours = true)} --> ${fmtTs(e, ',', alwaysHours = true)}\n$t\n\n")
                        }
                    }
                }
            }
        }
    }

    private fun buildCues(
        segments: List<AlignedSegment>,
        maxLineWidth: Int,
        maxLineCount: Int,
        highlightWords: Boolean,
        includeSpeakers: Boolean
    ): List<Triple<Double, Double, String>> {
        val cues = mutableListOf<Triple<Double, Double, String>>()
        for (seg in segments) {
            val words = seg.words.ifEmpty { monotonicWords(seg) }
            val pref = if (includeSpeakers && !seg.speaker.isNullOrBlank()) "[${seg.speaker}] " else ""
            if (words.isEmpty()) {
                cues += Triple(seg.start, seg.end, "$pref${seg.text.trim()}")
                continue
            }
            val maxChars = maxLineWidth * maxLineCount
            val blocks = mutableListOf<MutableList<AlignedWord>>()
            var cur = mutableListOf<AlignedWord>()
            var curLen = 0
            for (w in words) {
                if (cur.isNotEmpty() && curLen + 1 + w.word.length > maxChars) {
                    blocks += cur
                    cur = mutableListOf(w)
                    curLen = w.word.length
                } else {
                    curLen += (if (cur.isEmpty()) 0 else 1) + w.word.length
                    cur += w
                }
            }
            if (cur.isNotEmpty()) blocks += cur

            for (block in blocks) {
                if (highlightWords) {
                    for (hi in block.indices) {
                        val txt = block.mapIndexed { idx, w -> if (idx == hi) "<u>${w.word}</u>" else w.word }.joinToString(" ")
                        cues += Triple(block[hi].start, max(block[hi].end, block[hi].start + 0.05), "$pref$txt")
                    }
                } else {
                    val lines = mutableListOf<String>()
                    var line = ""
                    for (w in block) {
                        val cand = if (line.isEmpty()) w.word else "$line ${w.word}"
                        if (line.isNotEmpty() && cand.length > maxLineWidth) {
                            lines += line
                            line = w.word
                        } else {
                            line = cand
                        }
                    }
                    if (line.isNotEmpty()) lines += line
                    cues += Triple(block.first().start, block.last().end, "$pref${lines.joinToString("\n")}")
                }
            }
        }
        return cues
    }

    private fun monotonicWords(seg: AlignedSegment): List<AlignedWord> {
        val tokens = seg.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val totalChars = tokens.sumOf { it.replace(Regex("\\W"), "").length.coerceAtLeast(1) }
        val dur = max(0.05, seg.end - seg.start)
        var t = seg.start
        return tokens.map { tok ->
            val w = tok.replace(Regex("\\W"), "").length.coerceAtLeast(1)
            val dt = dur * (w.toDouble() / totalChars)
            val item = AlignedWord(tok, t, minOf(seg.end, t + dt), 1.0, seg.speaker)
            t += dt
            item
        }
    }

    private fun fmtTs(seconds: Double, sep: Char, alwaysHours: Boolean): String {
        val msTotal = max(0L, (seconds * 1000.0).roundToLong())
        val h = msTotal / 3_600_000L
        val m = (msTotal % 3_600_000L) / 60_000L
        val s = (msTotal % 60_000L) / 1000L
        val ms = msTotal % 1000L
        return if (alwaysHours || h > 0) String.format(Locale.US, "%02d:%02d:%02d%c%03d", h, m, s, sep, ms)
        else String.format(Locale.US, "%02d:%02d%c%03d", m, s, sep, ms)
    }

    private fun fmtAss(seconds: Double): String {
        val cs = max(0L, (seconds * 100.0).roundToLong())
        val h = cs / 360_000L
        val m = (cs % 360_000L) / 6_000L
        val s = (cs % 6_000L) / 100L
        val c = cs % 100L
        return String.format(Locale.US, "%d:%02d:%02d.%02d", h, m, s, c)
    }
}
