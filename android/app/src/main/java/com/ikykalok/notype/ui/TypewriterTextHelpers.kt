package com.ikykalok.notype.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * Pure cursor-preserving text editing and 50-step Undo/Redo helpers for Notype Typewriter.
 */
object TypewriterTextHelpers {

    fun insertAtCursorOrReplace(
        current: TextFieldValue,
        inserted: String,
        smartSpace: Boolean = false
    ): TextFieldValue {
        if (inserted.isEmpty()) return current
        val text = current.text
        val start = current.selection.min.coerceIn(0, text.length)
        val end = current.selection.max.coerceIn(start, text.length)
        val before = text.substring(0, start)
        val after = text.substring(end)

        val needsLeadSpace = smartSpace &&
            before.isNotEmpty() &&
            !before.endsWith(" ") &&
            !before.endsWith("\n") &&
            !inserted.startsWith(" ") &&
            !inserted.startsWith("\n")
        val prefix = if (needsLeadSpace) " " else ""
        val needsTrailSpace = smartSpace &&
            after.isNotEmpty() &&
            !after.startsWith(" ") &&
            !after.startsWith("\n") &&
            !inserted.endsWith(" ") &&
            !inserted.endsWith("\n")
        val suffix = if (needsTrailSpace) " " else ""

        val replacement = prefix + inserted + suffix
        val updated = before + replacement + after
        val newCursor = before.length + prefix.length + inserted.length
        return TextFieldValue(
            text = updated,
            selection = TextRange(newCursor)
        )
    }

    fun applyLinePrefixAtCursor(current: TextFieldValue, prefix: String): TextFieldValue {
        val text = current.text
        val start = current.selection.min.coerceIn(0, text.length)
        val end = current.selection.max.coerceIn(start, text.length)

        val lineStart = text.lastIndexOf('\n', (start - 1).coerceAtLeast(0)).let { idx ->
            if (start == 0 || idx < 0) 0 else idx + 1
        }
        val beforeLine = text.substring(0, lineStart)
        val rest = text.substring(lineStart)
        val updated = if (rest.startsWith(prefix)) {
            val removed = beforeLine + rest.removePrefix(prefix)
            val delta = -prefix.length
            val newStart = (start + delta).coerceAtLeast(lineStart)
            val newEnd = (end + delta).coerceAtLeast(newStart)
            return TextFieldValue(removed, TextRange(newStart, newEnd))
        } else {
            beforeLine + prefix + rest
        }
        val delta = prefix.length
        return TextFieldValue(
            text = updated,
            selection = TextRange(start + delta, end + delta)
        )
    }

    fun applyHeadingAtCursor(current: TextFieldValue): TextFieldValue =
        applyLinePrefixAtCursor(current, "# ")

    fun applyBulletAtCursor(current: TextFieldValue): TextFieldValue =
        applyLinePrefixAtCursor(current, "- ")

    fun applyChecklistAtCursor(current: TextFieldValue): TextFieldValue =
        applyLinePrefixAtCursor(current, "- [ ] ")

    fun insertTableAtCursor(current: TextFieldValue): TextFieldValue {
        val start = current.selection.min.coerceIn(0, current.text.length)
        val needsLeadNewline = start > 0 && current.text[start - 1] != '\n'
        val template = (if (needsLeadNewline) "\n" else "") +
            "| Column 1 | Column 2 | Column 3 |\n| --- | --- | --- |\n| Item | Value | Notes |\n"
        return insertAtCursorOrReplace(current, template, smartSpace = false)
    }
}

class TypewriterUndoStack(private val maxDepth: Int = 50) {
    private val undoStack = ArrayDeque<TextFieldValue>()
    private val redoStack = ArrayDeque<TextFieldValue>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun push(previous: TextFieldValue) {
        if (undoStack.lastOrNull()?.text == previous.text) return
        if (undoStack.size >= maxDepth) {
            undoStack.removeFirst()
        }
        undoStack.addLast(previous)
        redoStack.clear()
    }

    fun undo(current: TextFieldValue): TextFieldValue? {
        val prev = undoStack.removeLastOrNull() ?: return null
        if (redoStack.size >= maxDepth) redoStack.removeFirst()
        redoStack.addLast(current)
        return prev
    }

    fun redo(current: TextFieldValue): TextFieldValue? {
        val next = redoStack.removeLastOrNull() ?: return null
        if (undoStack.size >= maxDepth) undoStack.removeFirst()
        undoStack.addLast(current)
        return next
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }
}
