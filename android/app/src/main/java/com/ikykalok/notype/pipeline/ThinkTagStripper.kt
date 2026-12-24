package com.ikykalok.notype.pipeline

/**
 * Removes `<think>...</think>` reasoning blocks (including unclosed truncated tags)
 * emitted by reasoning models such as Qwen3 and DeepSeek-R1.
 * Ported from Sources/ModelConfiguration.swift & Windows/provider.py.
 */
object ThinkTagStripper {

    private val closedBlocksRegex = Regex(
        pattern = "^(?:\\s*<think>[\\s\\S]*?</think>)+",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val inlineClosedRegex = Regex(
        pattern = "<think>[\\s\\S]*?</think>",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val unclosedTailRegex = Regex(
        pattern = "<think>[\\s\\S]*$",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    fun strip(text: String): String {
        if (text.isEmpty()) return ""
        var cleaned = closedBlocksRegex.replace(text, "")
        cleaned = inlineClosedRegex.replace(cleaned, "")
        cleaned = unclosedTailRegex.replace(cleaned, "")
        return cleaned.trim()
    }
}
