package com.ikykalok.notype.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.roundToInt

/**
 * Opt-in local voice profile & learned-corrections tracker ported from Windows/voice_profile.py.
 * Stores word counts, speaking pace, busiest hour, and learned vocabulary corrections — never raw
 * sentences — inside Keystore-backed EncryptedSharedPreferences.
 */
class VoiceProfileRepository(
    private val keyStore: EncryptedKeyStore
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    private val _profile = MutableStateFlow(load())
    val profile: StateFlow<VoiceProfileData> = _profile.asStateFlow()

    fun recordDictation(rawText: String, cleanedText: String, durationSeconds: Double) {
        val tokens = extractWords(rawText)
        if (tokens.isEmpty()) return

        synchronized(lock) {
            val current = load()
            val today = LocalDate.now().toString()
            val since = current.sinceIso.ifBlank { today }
            val hour = LocalTime.now().hour.coerceIn(0, 23)

            val updatedHours = current.hourlyHistogram.toMutableList().apply {
                while (size < 24) add(0)
                this[hour] = this[hour] + 1
            }

            val wordCounts = current.topWords.toMutableMap()
            for (token in tokens) {
                val normalized = token.lowercase().replace('’', '\'')
                if (normalized.length <= 40 && normalized.any { it.isLetter() } && normalized !in COMMON_WORDS) {
                    wordCounts[normalized] = (wordCounts[normalized] ?: 0) + 1
                }
            }
            val trimmedWords = wordCounts.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(WORD_LIMIT)
                .associate { it.key to it.value }

            val nameCounts = current.detectedNames.toMutableMap()
            for ((name, count) in extractMidSentenceNames(cleanedText)) {
                nameCounts[name] = (nameCounts[name] ?: 0) + count
            }
            val trimmedNames = nameCounts.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(NAME_LIMIT)
                .associate { it.key to it.value }

            val updated = current.copy(
                sinceIso = since,
                spokenWords = current.spokenWords + tokens.size,
                dictations = current.dictations + 1,
                totalSeconds = current.totalSeconds + durationSeconds.coerceAtLeast(0.0),
                hourlyHistogram = updatedHours,
                topWords = trimmedWords,
                detectedNames = trimmedNames
            )
            save(updated)
            _profile.value = updated
        }
    }

    fun recordLearnedCorrections(pairs: List<Pair<String, String>>) {
        if (pairs.isEmpty()) return
        synchronized(lock) {
            val current = load()
            val today = LocalDate.now().toString()
            val newMeant = pairs.map { it.second }.toSet()
            val added = pairs.map { (heard, meant) ->
                LearnedCorrection(heard = heard, meant = meant, dateIso = today)
            }
            val merged = (added + current.learnedCorrections.filter { it.meant !in newMeant })
                .take(LEARNED_LIMIT)
            val updated = current.copy(
                sinceIso = current.sinceIso.ifBlank { today },
                learnedCorrections = merged
            )
            save(updated)
            _profile.value = updated
        }
    }

    fun clear() {
        synchronized(lock) {
            keyStore.putSecureString(STORAGE_KEY, null)
            _profile.value = VoiceProfileData(sinceIso = LocalDate.now().toString())
        }
    }

    fun speakingPaceWpm(data: VoiceProfileData = _profile.value): Int {
        return if (data.totalSeconds >= 1.0) {
            ((data.spokenWords * 60.0) / data.totalSeconds).roundToInt()
        } else {
            0
        }
    }

    fun busiestHour(data: VoiceProfileData = _profile.value): Int? {
        val maxVal = data.hourlyHistogram.maxOrNull() ?: 0
        if (maxVal <= 0) return null
        return data.hourlyHistogram.indexOfFirst { it == maxVal }.takeIf { it >= 0 }
    }

    private fun load(): VoiceProfileData {
        val raw = keyStore.getSecureString(STORAGE_KEY)
        val blank = VoiceProfileData(sinceIso = LocalDate.now().toString())
        if (raw.isNullOrBlank()) return blank
        return runCatching {
            val parsed = json.decodeFromString<VoiceProfileData>(raw)
            if (parsed.hourlyHistogram.size == 24) parsed
            else parsed.copy(hourlyHistogram = List(24) { idx -> parsed.hourlyHistogram.getOrElse(idx) { 0 } })
        }.getOrDefault(blank)
    }

    private fun save(data: VoiceProfileData) {
        keyStore.putSecureString(STORAGE_KEY, json.encodeToString(data))
    }

    companion object {
        private const val STORAGE_KEY = "voice_profile_json"
        private const val WORD_LIMIT = 2000
        private const val NAME_LIMIT = 300
        private const val LEARNED_LIMIT = 100

        private val COMMON_WORDS = setOf(
            "a", "about", "after", "again", "all", "also", "am", "an", "and", "any", "are", "as",
            "at", "back", "be", "because", "been", "before", "being", "but", "by", "can", "can't",
            "come", "could", "did", "didn't", "do", "does", "doesn't", "doing", "don't", "down",
            "each", "even", "every", "few", "for", "from", "get", "go", "going", "gonna", "good",
            "got", "had", "has", "have", "he", "her", "here", "him", "his", "how", "i", "i'd",
            "i'll", "i'm", "i've", "if", "in", "into", "is", "isn't", "it", "it's", "its", "just",
            "know", "let", "let's", "like", "make", "many", "me", "more", "most", "much", "my",
            "need", "no", "not", "now", "of", "off", "on", "one", "only", "or", "other", "our",
            "out", "over", "really", "right", "said", "say", "see", "she", "should", "so", "some",
            "something", "such", "take", "than", "that", "that's", "the", "their", "them", "then",
            "there", "there's", "these", "they", "they're", "thing", "things", "think", "this",
            "those", "through", "to", "too", "two", "up", "us", "very", "want", "was", "wasn't",
            "way", "we", "we'll", "we're", "we've", "well", "were", "what", "what's", "when",
            "where", "which", "while", "who", "why", "will", "with", "won't", "would", "yeah",
            "yes", "yet", "you", "you'll", "you're", "you've", "your", "um", "uh", "hmm", "okay", "ok"
        )

        private val DAYS_AND_MONTHS = setOf(
            "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
            "january", "february", "march", "april", "may", "june", "july", "august",
            "september", "october", "november", "december", "english"
        )

        private const val PUNCTUATION_TRIM = ".,;:!?\"'()[]{}<>“”‘’…*-–—"

        fun extractWords(text: String): List<String> {
            return text.split(Regex("\\s+"))
                .mapNotNull { token -> token.trim { it in PUNCTUATION_TRIM }.takeIf { it.isNotEmpty() } }
        }

        fun extractMidSentenceNames(text: String): Map<String, Int> {
            val found = mutableMapOf<String, Int>()
            val run = mutableListOf<String>()
            var startsSentence = true
            val tokens = text.split(Regex("\\s+")).filter { it.isNotEmpty() } + "."
            for (token in tokens) {
                val word = token.trim { it in PUNCTUATION_TRIM }
                val folded = word.lowercase().replace('’', '\'')
                val isNameCandidate = word.length > 1 &&
                    word[0].isUpperCase() &&
                    !startsSentence &&
                    folded !in COMMON_WORDS &&
                    folded !in DAYS_AND_MONTHS &&
                    !word.any { it == '@' || it == '/' || it == '\\' || it == '_' }

                val ended: Boolean
                if (isNameCandidate) {
                    run.add(word)
                    ended = token.lastOrNull()?.let {
                        it in charArrayOf(',', ';', ':', '.', '!', '?', ')')
                    } == true
                } else {
                    ended = true
                }
                if (ended && run.isNotEmpty()) {
                    val joined = run.take(4).joinToString(" ")
                    found[joined] = (found[joined] ?: 0) + 1
                    run.clear()
                }
                startsSentence = token.endsWith(".") || token.endsWith("!") ||
                    token.endsWith("?") || token.endsWith(":")
            }
            return found
        }
    }
}
