package com.ikykalok.notype.pipeline

/**
 * Deterministic post-LLM safeguards ported from Sources/TranscriptTextCore.swift & Windows/transcript.py:
 * - Prompt-echo guard (12-word sliding window)
 * - Empty cleanup distrust for substantive dictations (>= 60 alnum chars unless taken back)
 * - Instruction-execution guard (prevents LLM from answering "write an email..." instead of cleaning it)
 * - Mode-specific quote & EMPTY sentinel sanitization
 */
object TranscriptSanitizer {

    const val MIN_ALNUM_TO_DISTRUST_EMPTY = 60

    private val assistantPreambleRegex = Regex(
        "^\\s*(?:sure|certainly|absolutely|here(?:'s| is)|i(?:'d| would) be happy to|i can)\\b",
        RegexOption.IGNORE_CASE
    )

    private val takenBackRegex = Regex(
        "\\b(?:scratch|delete|strike|forget|never ?mind)(?: all)? (?:that|this|it)\\W*$",
        RegexOption.IGNORE_CASE
    )

    private val correctedRegex = Regex(
        "\\b(?:scratch|delete|strike|forget|never ?mind) (?:all )?(?:that|this|it)\\b|\\bstart (?:over|again)\\b" +
            "|\\bno,? (?:wait|actually|sorry)\\b|\\bwait,? no\\b|\\bactually,? no\\b|\\bmake that\\b|\\bor rather\\b",
        RegexOption.IGNORE_CASE
    )

    private val instructionMarkers = setOf(
        "ask", "answer", "compose", "create", "draft", "email", "generate", "make",
        "message", "prompt", "reply", "respond", "response", "summarize", "tell",
        "translate", "write", "claude", "chatgpt", "ai", "llm"
    )

    private val stopWords = setOf(
        "a", "an", "and", "are", "as", "at", "be", "but", "by", "can", "could",
        "for", "from", "had", "has", "have", "he", "her", "him", "his", "i", "if",
        "in", "into", "is", "it", "its", "just", "me", "my", "of", "on", "or", "our",
        "please", "she", "so", "that", "the", "their", "them", "then", "there", "this",
        "to", "um", "uh", "was", "we", "were", "what", "when", "where", "who", "with",
        "would", "you", "your"
    )

    fun sanitizeCleanup(
        value: String,
        exactTranslation: Boolean = false,
        editMode: Boolean = false
    ): String {
        var result = value.replace(Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]"), "").trim()
        if (result.isEmpty()) return ""
        if (!editMode && result.length > 1 && result.startsWith("\"") && result.endsWith("\"")) {
            result = result.substring(1, result.length - 1).trim()
        }
        if (!exactTranslation && !editMode && result == "EMPTY") {
            return ""
        }
        return result
    }

    fun shouldDistrustEmptyCleanup(rawTranscript: String): Boolean {
        if (takenBackRegex.containsMatchIn(rawTranscript)) return false
        return rawTranscript.count { it.isLetterOrDigit() } >= MIN_ALNUM_TO_DISTRUST_EMPTY
    }

    fun echoesPrompt(output: String, rawTranscript: String, promptParts: List<String>): Boolean {
        fun passages(text: String): Set<String> {
            val tokens = text.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val width = 12
            if (tokens.size < width) return emptySet()
            return (0..(tokens.size - width)).map { i ->
                tokens.subList(i, i + width).joinToString(" ")
            }.toSet()
        }
        val unspoken = passages(output) - passages(rawTranscript)
        if (unspoken.isEmpty()) return false
        return promptParts.any { part ->
            part.isNotBlank() && passages(part).any { it in unspoken }
        }
    }

    fun appearsToHaveExecutedInstruction(
        rawTranscript: String,
        cleanedTranscript: String,
        outputLanguage: String = ""
    ): Boolean {
        if (outputLanguage.trim().isNotEmpty()) return false
        val rawTokens = significantTokens(rawTranscript)
        val cleanedTokens = significantTokens(cleanedTranscript)
        if (rawTokens.isEmpty() || cleanedTokens.isEmpty()) return false

        val rawMarkers = rawTokens.intersect(instructionMarkers)
        if (rawMarkers.isEmpty()) return false

        val preservedMarkers = rawMarkers.intersect(cleanedTokens)
        val overlap = rawTokens.intersect(cleanedTokens)
        val overlapRatio = overlap.size.toDouble() / rawTokens.size.coerceAtLeast(1)

        val cleanedHasPreamble = assistantPreambleRegex.containsMatchIn(cleanedTranscript)
        val rawWords = rawTranscript.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val rawHasSamePreamble = (0 until minOf(4, rawWords.size)).any { index ->
            assistantPreambleRegex.containsMatchIn(rawWords.subList(index, rawWords.size).joinToString(" "))
        }

        if (cleanedHasPreamble && !rawHasSamePreamble) return true
        return !correctedRegex.containsMatchIn(rawTranscript) &&
            preservedMarkers.isEmpty() &&
            overlapRatio < 0.35
    }

    private fun significantTokens(text: String): Set<String> {
        return text.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length > 1 && it !in stopWords }
            .toSet()
    }
}
