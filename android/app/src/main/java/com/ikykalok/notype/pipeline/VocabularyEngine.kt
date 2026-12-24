package com.ikykalok.notype.pipeline

/**
 * Custom Vocabulary engine ported from Windows/dictionary.py:
 * - Supports `heard => replacement` entries and plain term lines
 * - Whole-word case-insensitive replacement for distinctive terms (mixed-case/digits)
 * - Whisper prompt hint builder bounded to 600 chars
 * - Correction diff matcher for opt-in "Learn from corrections"
 */
object VocabularyEngine {

    private const val ARROW = "=>"
    private const val HINT_LIMIT = 600

    data class Entry(
        val heard: String,
        val term: String
    )

    fun parseEntries(rawVocabulary: String): List<Entry> {
        return rawVocabulary.lineSequence()
            .flatMap { line ->
                // Support newline, comma, or semicolon separated plain items if no arrow is present
                if (line.contains(ARROW)) sequenceOf(line)
                else line.split(',', ';').asSequence()
            }
            .mapNotNull { segment ->
                val idx = segment.indexOf(ARROW)
                if (idx >= 0) {
                    val heard = segment.substring(0, idx).trim()
                    val term = segment.substring(idx + ARROW.length).trim()
                    if (term.isNotEmpty()) Entry(heard, term) else null
                } else {
                    val term = segment.trim()
                    if (term.isNotEmpty()) Entry("", term) else null
                }
            }
            .toList()
    }

    fun uniqueTerms(rawVocabulary: String): List<String> {
        val seen = HashSet<String>()
        return parseEntries(rawVocabulary).mapNotNull { entry ->
            if (seen.add(entry.term.lowercase())) entry.term else null
        }
    }

    fun isDistinctive(term: String): Boolean {
        if (term.length <= 1) return false
        return term.drop(1).any { it.isUpperCase() || it.isDigit() }
    }

    fun applyReplacements(text: String, rawVocabulary: String): String {
        var result = text
        for ((heard, term) in parseEntries(rawVocabulary)) {
            if (heard.isNotEmpty()) {
                val pattern = Regex("(?<!\\w)${Regex.escape(heard)}(?!\\w)")
                result = pattern.replace(result) { term }
            }
            if (isDistinctive(term)) {
                val pattern = Regex("(?<!\\w)${Regex.escape(term)}(?!\\w)", RegexOption.IGNORE_CASE)
                result = pattern.replace(result) { term }
            }
        }
        return result
    }

    fun whisperSpellingHint(rawVocabulary: String): String {
        val terms = uniqueTerms(rawVocabulary)
        val chosen = ArrayDeque<String>()
        var length = 0
        for (term in terms.asReversed()) {
            val clean = term.split(Regex("\\s+")).joinToString(" ")
            length += clean.length + 2
            if (length > HINT_LIMIT) break
            chosen.addFirst(clean)
        }
        return chosen.joinToString(", ")
    }

    /**
     * Detects small spelling corrections between an inserted transcript and the user's
     * edited version of it (for opt-in "Learn from corrections").
     */
    fun detectSpellCorrections(before: String, after: String): List<Pair<String, String>> {
        val oldWords = extractTokens(before)
        val newWords = extractTokens(after)
        if (oldWords.isEmpty() || newWords.isEmpty()) return emptyList()
        if (kotlin.math.abs(oldWords.size - newWords.size) > 2) return emptyList()

        val found = mutableListOf<Pair<String, String>>()
        val minLen = minOf(oldWords.size, newWords.size)
        var changedCount = 0
        for (i in 0 until minLen) {
            val heard = oldWords[i]
            val meant = newWords[i]
            if (heard == meant) continue
            changedCount++
            val name = isDistinctive(meant) || meant.firstOrNull()?.isUpperCase() == true
            val sameIgnoreCase = heard.equals(meant, ignoreCase = true)
            val similarity = similarityRatio(
                heard.lowercase().replace(" ", ""),
                meant.lowercase().replace(" ", "")
            )
            val minSim = if (!name || heard.firstOrNull()?.isUpperCase() == true) 0.7 else 0.5
            if (meant.length in 3..60 &&
                meant.any { it.isLetter() } &&
                (!sameIgnoreCase || isDistinctive(meant)) &&
                similarity >= minSim
            ) {
                found.add(heard to meant)
            }
        }
        if (changedCount > maxOf(3, (oldWords.size * 0.3).toInt())) return emptyList()
        return found
    }

    fun appendLearnedTerms(existingVocabulary: String, learnedTerms: List<String>): String {
        val known = uniqueTerms(existingVocabulary).map { it.lowercase() }.toMutableSet()
        val toAdd = learnedTerms.filter { it.isNotBlank() && known.add(it.lowercase()) }
        if (toAdd.isEmpty()) return existingVocabulary
        val base = existingVocabulary.trimEnd()
        return if (base.isEmpty()) toAdd.joinToString("\n")
        else "$base\n${toAdd.joinToString("\n")}"
    }

    private fun extractTokens(text: String): List<String> {
        val trimChars = ".,;:!?\"'()[]{}<>“”‘’…*-–—"
        return text.split(Regex("\\s+")).mapNotNull { t ->
            t.trim { it in trimChars }.takeIf { it.isNotEmpty() }
        }
    }

    private fun similarityRatio(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = maxOf(a.length, b.length)
        if (maxLen == 0) return 1.0
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
                prev = temp
            }
        }
        return 1.0 - (dp[b.length].toDouble() / maxLen)
    }
}
