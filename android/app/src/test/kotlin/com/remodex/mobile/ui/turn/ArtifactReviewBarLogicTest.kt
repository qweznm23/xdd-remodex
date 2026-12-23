package com.remodex.mobile.ui.turn

import org.junit.Assert.assertEquals
import org.junit.Test

class ArtifactReviewBarLogicTest {
    @Test
    fun `formatBatchReviewMessage returns empty string when no non-blank comments exist`() {
        assertEquals("", formatBatchReviewMessage("docs/plan.md", emptyList()))
        assertEquals("", formatBatchReviewMessage("docs/plan.md", listOf(ArtifactReviewComment(comment = "   "))))
    }

    @Test
    fun `formatBatchReviewMessage formats numbered review list with optional locations`() {
        val output = formatBatchReviewMessage(
            filePath = "android/MainShell.kt",
            comments = listOf(
                ArtifactReviewComment(location = "Line 42", comment = "Extract sheet state"),
                ArtifactReviewComment(location = "  ", comment = "Check error banner reset"),
            ),
        )
        val expected = """
            Review comments for `android/MainShell.kt`:

            1. **[Line 42]** Extract sheet state
            2. Check error banner reset
        """.trimIndent()
        assertEquals(expected, output)
    }
}
