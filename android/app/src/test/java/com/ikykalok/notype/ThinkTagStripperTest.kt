package com.ikykalok.notype

import com.ikykalok.notype.pipeline.ThinkTagStripper
import org.junit.Assert.assertEquals
import org.junit.Test

class ThinkTagStripperTest {

    @Test
    fun stripsClosedThinkBlockAndTrims() {
        val input = "<think>\nLet me reason about punctuation.\n</think>\nHey, let's meet at 3 PM."
        assertEquals("Hey, let's meet at 3 PM.", ThinkTagStripper.strip(input))
    }

    @Test
    fun stripsMultipleConsecutiveThinkBlocks() {
        val input = "  <think>first</think> <think>second</think>\nCleaned output."
        assertEquals("Cleaned output.", ThinkTagStripper.strip(input))
    }

    @Test
    fun stripsUnclosedTruncatedThinkTag() {
        val input = "<think>Thinking forever until token limit..."
        assertEquals("", ThinkTagStripper.strip(input))
    }

    @Test
    fun preservesNormalTextWithoutThinkTags() {
        val input = "Write a PR description for the auth module."
        assertEquals(input, ThinkTagStripper.strip(input))
    }
}
