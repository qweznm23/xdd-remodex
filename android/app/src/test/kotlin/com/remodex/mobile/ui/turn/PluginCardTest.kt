package com.remodex.mobile.ui.turn

import kotlin.test.*
import org.junit.Test

class PluginCardTest {
    private val gemini = """<plugin-card catalog-id="antigravity-plugins-official/plugin/gemini-api"></plugin-card>"""
    private val kling = """<plugin-card catalog-id="antigravity-plugins-partners/plugin/kling-ai"></plugin-card>"""

    private fun segments(text: String) =
        TurnMarkdownRenderCache.fenceSegments(TurnMarkdownRenderCache.visibleProse(text))

    @Test fun preservesBothCarPlayCardsAndTheirSurroundingParagraphs() {
        val result = segments("before\n\n$gemini\n\nmiddle\n\n$kling\n\nafter")
        assertEquals(5, result.size)
        assertEquals(listOf("before", "middle", "after"),
            result.filterIsInstance<MarkdownFenceSegment.Text>().map { it.markdown.trim() })
        val cards = result.filterIsInstance<MarkdownFenceSegment.Plugin>().map { it.reference }
        assertEquals(listOf("Gemini API", "Kling AI"), cards.map { it.name })
        assertEquals("antigravity-plugins-official/plugin/gemini-api", cards.first().catalogId)
        assertEquals("antigravity-plugins-partners/plugin/kling-ai", cards.last().catalogId)
    }

    @Test fun handlesPartialStreamingAndNeighboringInteractiveBlocks() {
        val partial = gemini.dropLast(1)
        assertEquals(listOf<MarkdownFenceSegment>(MarkdownFenceSegment.Text(partial)), segments(partial))
        assertIs<MarkdownFenceSegment.Plugin>(segments(gemini).single())
        val blocks = segments("  <plugin-card catalog-id='custom/plugin/new-cli' />\r\n<agent-embed src='/demo.html'/>")
        assertEquals("New CLI", assertIs<MarkdownFenceSegment.Plugin>(blocks.first()).reference.name)
        assertIs<MarkdownFenceSegment.Interactive>(blocks.last())
    }

    @Test fun ignoresCodeExamplesAndDoesNotAcceptPathsOrArbitraryActions() {
        for (example in listOf(
            "```html\n$gemini\n```", "~~~\n$gemini\n~~~", "`$gemini`", "    $gemini", "\t$gemini",
            "example $gemini", gemini.replace("gemini-api", "../file"),
            gemini.replace("catalog-id", "onclick='install' catalog-id"),
            gemini.replace("antigravity-plugins-official", "https://example.org"),
        )) {
            assertTrue(segments(example).none { it is MarkdownFenceSegment.Plugin }, example)
        }
    }
}
