package com.remodex.mobile.ui.turn

import com.remodex.mobile.ui.agent.formatQuotedReply
import com.remodex.mobile.ui.shell.GitPatchLineKind
import com.remodex.mobile.ui.shell.dedentGitPatchLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CommonmarkRenderingTest {
    @Test
    fun parsesCommonmarkGfmTableAndComputesSmartColumnWidths() {
        val raw = """
            | Name | Status | Latency |
            | --- | --- | --- |
            | Relay | Online | 24ms |
            | Bridge | Connected | 12ms |
        """.trimIndent()
        val table = assertNotNull(CommonmarkSupport.parseTable(raw))
        assertEquals(listOf("Name", "Status", "Latency"), table.headers)
        assertEquals(2, table.rowCount)
        assertEquals(listOf("Relay", "Online", "24ms"), table.rows[0])

        val widths = computeSmartTableColumnWidths(table, viewportWidthDp = 360f)
        assertEquals(3, widths.size)
        assertTrue(widths.sumOf { it.value.toDouble() } >= 359.0)
    }

    @Test
    fun parsesGitHubAlertsAndDetailsAndChatCarousel() {
        val md = """
            Intro

            > [!WARNING]
            > Watch out for breaking changes.

            <details>
            <summary>Show logs</summary>
            Line 1
            </details>

            ````carousel
            ![a](/work/a.png)
            <!-- slide -->
            ![b](/work/b.png)
            ````
        """.trimIndent()

        val segments = MarkdownFenceSegmentParser.parse(md)
        val alert = assertIs<MarkdownFenceSegment.Alert>(segments.first { it is MarkdownFenceSegment.Alert })
        assertEquals(MarkdownAlertKind.Warning, alert.kind)
        assertEquals("Watch out for breaking changes.", alert.bodyMarkdown)

        val details = assertIs<MarkdownFenceSegment.Details>(segments.first { it is MarkdownFenceSegment.Details })
        assertEquals("Show logs", details.summary)
        assertEquals("Line 1", details.bodyMarkdown)

        val carousel = assertIs<MarkdownFenceSegment.Carousel>(segments.first { it is MarkdownFenceSegment.Carousel })
        assertEquals(listOf("/work/a.png", "/work/b.png"), carousel.imageLinks)
    }

    @Test
    fun streamingUnclosedFenceRendersAsStreamingCodeWithoutFlicker() {
        val live = "Before\n```kotlin\nfun hello() {\n    println(1)"
        val settledSegments = MarkdownFenceSegmentParser.parse(live, allowUnclosedFence = false)
        assertTrue(settledSegments.none { it is MarkdownFenceSegment.Code })

        val streamingSegments = MarkdownFenceSegmentParser.parse(live, allowUnclosedFence = true)
        val code = assertIs<MarkdownFenceSegment.Code>(streamingSegments.last())
        assertEquals("kotlin", code.language)
        assertTrue(code.isStreaming)
        assertTrue(code.code.contains("fun hello()"))
    }

    @Test
    fun splitsLongStreamingMarkdownIntoStablePrefixAndActiveTail() {
        val paragraph = "A".repeat(700)
        val md = "$paragraph\n\n$paragraph\n\nTail still streaming"
        val (settled, tail) = splitStableMarkdownPrefix(md)
        assertEquals(2, settled.size)
        assertEquals("Tail still streaming", tail)
    }

    @Test
    fun dedentsDeeplyIndentedGitPatchHunksAndPreservesShallowOnes() {
        val deepHunk = listOf(
            "@@ -10,3 +10,3 @@ fun demo()",
            "         val a = 1",
            "-        val b = 2",
            "+        val b = 3",
            "             val nested = 4",
        )
        val dedented = dedentGitPatchLines(deepHunk)
        assertEquals(8, dedented[0].dedentedSpaces)
        assertEquals("  val a = 1".replace("  ", " "), dedented[1].text)
        assertEquals("-val b = 2", dedented[2].text)
        assertEquals("+val b = 3", dedented[3].text)
        assertEquals("     val nested = 4", dedented[4].text)

        val shallowHunk = listOf(
            "@@ -1,2 +1,2 @@",
            "  val x = 1",
            "+  val y = 2",
        )
        val shallow = dedentGitPatchLines(shallowHunk)
        assertEquals(0, shallow[0].dedentedSpaces)
        assertEquals(GitPatchLineKind.Addition, shallow[2].kind)
    }

    @Test
    fun highlightsKotlinAndDiffAndFormatsQuotes() {
        val kt = CodeSyntaxHighlighter.highlight("fun main() { val x = \"ok\" }", "kotlin", isDark = true)
        assertTrue(kt.spanStyles.isNotEmpty())

        val diff = CodeSyntaxHighlighter.highlight("@@ -1 +1 @@\n-old\n+new", "diff", isDark = false)
        assertTrue(diff.spanStyles.size >= 3)

        assertEquals("> line 1\n> line 2\n\n", formatQuotedReply("line 1\nline 2"))
    }

    @Test
    fun extractsIndentedNestedFencedCodeBlocksWithLanguage() {
        val indented = """
              ```kotlin
              fun nested() = 42
              ```
        """.trimIndent()
        val (lang, body) = extractFencedCodeFromSlice(indented)
        assertEquals("kotlin", lang)
        assertEquals("fun nested() = 42", body)
    }

    @Test
    fun preservesCommonmarkInlineRichStylesInTableCells() {
        val raw = """
            | Key | Value |
            | --- | --- |
            | **Bold** | `code_id` and [Docs](https://example.com) |
        """.trimIndent()
        val table = assertNotNull(CommonmarkSupport.parseTable(raw))
        val styled = CommonmarkSupport.buildInlineAnnotatedString(
            node = table.rowNodes[0][1],
            fallbackText = table.rows[0][1],
            inlineCodeBackground = androidx.compose.ui.graphics.Color.LightGray,
            inlineCodeColor = androidx.compose.ui.graphics.Color.Black,
            linkColor = androidx.compose.ui.graphics.Color.Blue,
            onOpenUrl = {},
        )
        assertTrue(styled.text.contains("code_id"))
        assertTrue(!styled.text.contains("`"))
        assertTrue(styled.spanStyles.isNotEmpty())
    }

    @Test
    fun highlightsExtendedConfigMarkupSqlMarkdownAndDetectsFilePaths() {
        assertEquals("kotlin", CodeSyntaxHighlighter.detectLanguageFromPath("/src/Main.kt"))
        assertEquals("json", CodeSyntaxHighlighter.detectLanguageFromPath("package.json"))
        assertEquals("yaml", CodeSyntaxHighlighter.detectLanguageFromPath(".github/workflows/ci.yml"))
        assertEquals("dockerfile", CodeSyntaxHighlighter.detectLanguageFromPath("Dockerfile.prod"))
        assertEquals("sql", CodeSyntaxHighlighter.detectLanguageFromPath("migrations/001.sql"))

        assertTrue(CodeSyntaxHighlighter.highlight("""{"enabled": true, "count": 42}""", "json", isDark = true).spanStyles.size >= 3)
        assertTrue(CodeSyntaxHighlighter.highlight("name: remodex\nretries: 3\n# note", "yaml", isDark = false).spanStyles.size >= 3)
        assertTrue(CodeSyntaxHighlighter.highlight("<div class=\"card\">hi</div>", "html", isDark = true).spanStyles.size >= 3)
        assertTrue(CodeSyntaxHighlighter.highlight("SELECT id FROM users WHERE active = 1", "sql", isDark = false).spanStyles.size >= 3)
        assertTrue(CodeSyntaxHighlighter.highlight("# Title\nUse `code` with **bold**", "markdown", isDark = true).spanStyles.size >= 3)
    }

    @Test
    fun rendersBlockAndInlineLatexWhilePreservingCodeAndCurrency() {
        val blockMd = "Intro\n\n$$\nE = mc^2 + \\alpha_1\n$$\n\nOutro"
        val segments = MarkdownFenceSegmentParser.parse(blockMd)
        val math = assertIs<MarkdownFenceSegment.MathBlock>(segments.first { it is MarkdownFenceSegment.MathBlock })
        assertEquals("E = mc^2 + \\alpha_1", math.latex)
        val annotated = LatexMathRenderer.renderAnnotated(math.latex)
        assertTrue(annotated.text.contains("α"))
        assertTrue(annotated.spanStyles.isNotEmpty())

        val inline = LatexMathRenderer.preprocessInlineMathInMarkdown(
            "Price is $100 to $200, code `\$x^2\$`, math \$\\alpha + x^2 = \\beta_1\$",
        )
        assertTrue(inline.contains("$100"))
        assertTrue(inline.contains("`\$x^2\$`"))
        assertTrue(inline.contains("α + x² = β₁"))
    }

    @Test
    fun measuresStableMonospaceColumnWidthAcrossAsciiTabsAndCjk() {
        assertEquals(1, measureMaxMonospaceColumns(emptyList()))
        assertEquals(10, measureMaxMonospaceColumns(listOf("abc", "\t123456")))
        assertEquals(6, measureMaxMonospaceColumns(listOf("中文ab", "12345")))
    }

    @Test
    fun estimatesDiscreteSheetHeightTiersForCodeMarkdownTableAndFiles() {
        assertEquals(
            com.remodex.mobile.ui.theme.RemodexSheetHeightTier.Small,
            com.remodex.mobile.ui.theme.estimateCodeSheetTier(lineCount = 6, charCount = 240),
        )
        assertEquals(
            com.remodex.mobile.ui.theme.RemodexSheetHeightTier.Medium,
            com.remodex.mobile.ui.theme.estimateCodeSheetTier(lineCount = 18, charCount = 900),
        )
        assertEquals(
            com.remodex.mobile.ui.theme.RemodexSheetHeightTier.Large,
            com.remodex.mobile.ui.theme.estimateCodeSheetTier(lineCount = 80, charCount = 4200),
        )
        assertEquals(
            com.remodex.mobile.ui.theme.RemodexSheetHeightTier.Small,
            com.remodex.mobile.ui.theme.estimateTableSheetTier(rowCount = 3, columnCount = 5, isCardMode = false),
        )
        assertEquals(
            com.remodex.mobile.ui.theme.RemodexSheetHeightTier.Medium,
            com.remodex.mobile.ui.theme.estimateTableSheetTier(rowCount = 8, columnCount = 5, isCardMode = false),
        )
        assertEquals(
            com.remodex.mobile.ui.theme.RemodexSheetHeightTier.Large,
            com.remodex.mobile.ui.theme.estimateFilePreviewSheetTier(
                text = null,
                isMarkdown = false,
                byteLength = 9000L,
                previewKind = "text",
            ),
        )
        assertEquals(
            null,
            com.remodex.mobile.ui.theme.estimateFilePreviewSheetTier(
                text = null,
                isMarkdown = false,
                byteLength = 8_862_881L,
                previewKind = "none",
            ),
        )
        assertEquals(
            null,
            com.remodex.mobile.ui.theme.estimateFilePreviewSheetTier(
                text = null,
                isMarkdown = false,
                byteLength = 5_000_000L,
                previewKind = "archive",
                downloadOnly = true,
            ),
        )
        assertEquals(
            null,
            com.remodex.mobile.ui.theme.estimateFilePreviewSheetTier(
                text = null,
                isMarkdown = true,
                byteLength = null,
                previewKind = null,
                hasError = true,
            ),
        )
    }
}
