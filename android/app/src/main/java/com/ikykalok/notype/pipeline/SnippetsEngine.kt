package com.ikykalok.notype.pipeline

import com.ikykalok.notype.data.VoiceSnippetEntity
import java.text.Normalizer
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Voice Snippets expansion engine ported from openwhispr-main/src/utils/snippets.ts:
 * - Case-insensitive Unicode word-boundary matching with Turkish İ/ı folding
 * - Longest-first trigger precedence ("investor ask" wins over "ask")
 * - Template variables: {{date}}, {{date_iso}}, {{date_long}}, {{time}},
 *   {{datetime}}, {{weekday}}, {{timezone}}, {{clipboard}}
 */
object SnippetsEngine {

    private val variableRegex = Regex("\\{\\{([A-Za-z][A-Za-z0-9_]*)\\}\\}")

    fun foldCapitalIDot(value: String): String = value.replace('İ', 'i')

    fun expand(
        text: String,
        snippets: List<VoiceSnippetEntity>,
        now: ZonedDateTime = ZonedDateTime.now(),
        clipboard: String? = null
    ): String {
        if (text.isEmpty() || snippets.isEmpty()) return text

        val replacements = LinkedHashMap<String, String>()
        for (snippet in snippets) {
            val folded = foldCapitalIDot(Normalizer.normalize(snippet.trigger.trim(), Normalizer.Form.NFC))
            val key = folded.lowercase(Locale.ROOT)
            if (key.isEmpty()) continue
            replacements[key] = snippet.replacement
            val dotless = folded.replace('I', 'ı').lowercase(Locale.ROOT)
            if (!replacements.containsKey(dotless)) {
                replacements[dotless] = snippet.replacement
            }
        }
        if (replacements.isEmpty()) return text

        val patternParts = replacements.keys
            .sortedByDescending { it.length }
            .map { key ->
                buildString {
                    for (ch in key) {
                        when (ch) {
                            'i' -> append("[iİ]")
                            'ı' -> append("[ıI]")
                            else -> append(Regex.escape(ch.toString()))
                        }
                    }
                }
            }

        val matcher = Regex(
            "(?<!\\w)(?:${patternParts.joinToString("|")})(?!\\w)",
            setOf(RegexOption.IGNORE_CASE)
        )

        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC)
        return matcher.replace(normalized) { match ->
            val rawMatch = foldCapitalIDot(match.value)
            val rep = replacements[rawMatch.lowercase(Locale.ROOT)]
                ?: replacements[rawMatch.replace('I', 'ı').lowercase(Locale.ROOT)]
                ?: return@replace match.value
            resolveVariables(rep, now, clipboard)
        }
    }

    fun resolveVariables(
        template: String,
        now: ZonedDateTime = ZonedDateTime.now(),
        clipboard: String? = null
    ): String {
        if (!template.contains("{{")) return template
        val values = buildMap<String, String> {
            put("date", now.format(DateTimeFormatter.ISO_LOCAL_DATE))
            put("date_iso", now.format(DateTimeFormatter.ISO_LOCAL_DATE))
            put("date_long", now.format(DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH)))
            put("time", now.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)))
            put("datetime", now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ENGLISH)))
            put("weekday", now.format(DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH)))
            put("timezone", now.format(DateTimeFormatter.ofPattern("zzz", Locale.ENGLISH)))
            if (clipboard != null) put("clipboard", clipboard)
        }
        return variableRegex.replace(template) { m ->
            val name = m.groupValues[1]
            values[name] ?: m.value
        }
    }
}
