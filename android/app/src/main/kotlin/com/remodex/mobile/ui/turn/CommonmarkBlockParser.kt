package com.remodex.mobile.ui.turn

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.remodex.mobile.ui.theme.CodeFontFamily
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.parser.Parser

internal enum class MarkdownAlertKind {
    Note,
    Tip,
    Important,
    Warning,
    Caution,
}

internal data class ParsedCommonmarkTable(
    val headers: List<String>,
    val rows: List<List<String>>,
    val headerNodes: List<Node?> = emptyList(),
    val rowNodes: List<List<Node?>> = emptyList(),
) {
    val columnCount: Int get() = headers.size
    val rowCount: Int get() = rows.size
}

/**
 * Shared org.commonmark parser configured with GFM extensions, matching official Antigravity's
 * commonmark-backed AST pipeline.
 */
internal object CommonmarkSupport {
    private val extensions = listOf(
        TablesExtension.create(),
        StrikethroughExtension.create(),
        AutolinkExtension.create(),
        TaskListItemsExtension.create(),
    )

    val parser: Parser = Parser.builder()
        .extensions(extensions)
        .build()

    fun parseTable(rawTableMarkdown: String): ParsedCommonmarkTable? {
        if (rawTableMarkdown.isBlank()) return null
        val document = runCatching { parser.parse(rawTableMarkdown) }.getOrNull() ?: return null
        var found: TableBlock? = null
        document.accept(object : AbstractVisitor() {
            override fun visit(customBlock: org.commonmark.node.CustomBlock) {
                if (found == null && customBlock is TableBlock) {
                    found = customBlock
                } else {
                    super.visit(customBlock)
                }
            }
        })
        val table = found ?: return null
        val headers = mutableListOf<String>()
        val headerNodes = mutableListOf<Node?>()
        val rows = mutableListOf<List<String>>()
        val rowNodes = mutableListOf<List<Node?>>()
        var child = table.firstChild
        while (child != null) {
            when (child) {
                is TableHead -> {
                    var rowNode = child.firstChild
                    while (rowNode != null) {
                        if (rowNode is TableRow) {
                            val extracted = extractRowCellsWithNodes(rowNode)
                            headers += extracted.map { it.first }
                            headerNodes += extracted.map { it.second }
                            break
                        }
                        rowNode = rowNode.next
                    }
                }
                is TableBody -> {
                    var rowNode = child.firstChild
                    while (rowNode != null) {
                        if (rowNode is TableRow) {
                            val extracted = extractRowCellsWithNodes(rowNode)
                            rows += extracted.map { it.first }
                            rowNodes += extracted.map { it.second }
                        }
                        rowNode = rowNode.next
                    }
                }
            }
            child = child.next
        }
        if (headers.isEmpty()) return null
        val colCount = headers.size
        val normalizedRows = rows.map { row ->
            when {
                row.size == colCount -> row
                row.size > colCount -> row.take(colCount)
                else -> row + List(colCount - row.size) { "" }
            }
        }
        val normalizedRowNodes = rowNodes.map { row ->
            when {
                row.size == colCount -> row
                row.size > colCount -> row.take(colCount)
                else -> row + List(colCount - row.size) { null }
            }
        }
        return ParsedCommonmarkTable(
            headers = headers,
            rows = normalizedRows,
            headerNodes = headerNodes,
            rowNodes = normalizedRowNodes,
        )
    }

    private fun extractRowCellsWithNodes(row: TableRow): List<Pair<String, Node>> {
        val cells = mutableListOf<Pair<String, Node>>()
        var cell = row.firstChild
        while (cell != null) {
            if (cell is TableCell) {
                cells += flattenInlineText(cell).trim() to cell
            }
            cell = cell.next
        }
        return cells
    }

    fun buildInlineAnnotatedString(
        node: Node?,
        fallbackText: String,
        inlineCodeBackground: Color,
        inlineCodeColor: Color,
        linkColor: Color,
        onOpenUrl: ((String) -> Unit)? = null,
    ): AnnotatedString {
        if (node == null) return AnnotatedString(fallbackText)
        val built = buildAnnotatedString {
            fun walk(current: Node) {
                when (current) {
                    is Text -> append(LatexMathRenderer.preprocessInlineMathInMarkdown(current.literal))
                    is Code -> {
                        val start = length
                        append(" ")
                        append(current.literal)
                        append(" ")
                        addStyle(
                            SpanStyle(
                                fontFamily = CodeFontFamily,
                                color = inlineCodeColor,
                                background = inlineCodeBackground,
                            ),
                            start,
                            length,
                        )
                    }
                    is StrongEmphasis -> {
                        val start = length
                        var c = current.firstChild
                        while (c != null) { walk(c); c = c.next }
                        addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), start, length)
                    }
                    is Emphasis -> {
                        val start = length
                        var c = current.firstChild
                        while (c != null) { walk(c); c = c.next }
                        addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
                    }
                    is Strikethrough -> {
                        val start = length
                        var c = current.firstChild
                        while (c != null) { walk(c); c = c.next }
                        addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), start, length)
                    }
                    is Link -> {
                        val url = current.destination.orEmpty().trim()
                        val start = length
                        var c = current.firstChild
                        while (c != null) { walk(c); c = c.next }
                        if (length > start && url.isNotEmpty()) {
                            val linkStyle = SpanStyle(
                                color = linkColor,
                                fontWeight = FontWeight.Medium,
                                textDecoration = TextDecoration.Underline,
                            )
                            if (onOpenUrl != null) {
                                addLink(
                                    LinkAnnotation.Clickable(
                                        tag = url,
                                        styles = TextLinkStyles(style = linkStyle),
                                        linkInteractionListener = { onOpenUrl(url) },
                                    ),
                                    start,
                                    length,
                                )
                            } else {
                                addStyle(linkStyle, start, length)
                            }
                        }
                    }
                    is SoftLineBreak -> append(' ')
                    is HardLineBreak -> append('\n')
                    else -> {
                        var c = current.firstChild
                        while (c != null) {
                            walk(c)
                            c = c.next
                        }
                    }
                }
            }
            walk(node)
        }
        return if (built.isEmpty()) AnnotatedString(fallbackText) else built
    }

    private fun flattenInlineText(node: Node): String {
        val sb = StringBuilder()
        fun walk(current: Node) {
            when (current) {
                is Text -> sb.append(current.literal)
                is Code -> sb.append(current.literal)
                is SoftLineBreak -> sb.append(' ')
                is HardLineBreak -> sb.append('\n')
                else -> {
                    var c = current.firstChild
                    while (c != null) {
                        walk(c)
                        c = c.next
                    }
                }
            }
        }
        walk(node)
        return sb.toString()
    }
}

private val GitHubAlertHeaderRegex = Regex("""^>\s*\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\s*$""", RegexOption.IGNORE_CASE)
private val DetailsOpenRegex = Regex("""^<details(?:\s+open)?\s*>$""", RegexOption.IGNORE_CASE)
private val DetailsCloseRegex = Regex("""^</details>\s*$""", RegexOption.IGNORE_CASE)
private val SummaryInlineRegex = Regex("""^<summary>(.*?)</summary>$""", RegexOption.IGNORE_CASE)

internal fun parseGitHubAlertHeader(line: String): MarkdownAlertKind? {
    val match = GitHubAlertHeaderRegex.matchEntire(line.trim()) ?: return null
    return when (match.groupValues[1].uppercase()) {
        "NOTE" -> MarkdownAlertKind.Note
        "TIP" -> MarkdownAlertKind.Tip
        "IMPORTANT" -> MarkdownAlertKind.Important
        "WARNING" -> MarkdownAlertKind.Warning
        "CAUTION" -> MarkdownAlertKind.Caution
        else -> null
    }
}

internal fun tryExtractDetailsBlock(lines: List<String>, startIndex: Int): Pair<MarkdownFenceSegment.Details, Int>? {
    if (!DetailsOpenRegex.matches(lines[startIndex].trim())) return null
    var closeIndex = -1
    var depth = 0
    for (i in startIndex until lines.size) {
        val trimmed = lines[i].trim()
        if (DetailsOpenRegex.matches(trimmed)) depth++
        else if (DetailsCloseRegex.matches(trimmed)) {
            depth--
            if (depth == 0) {
                closeIndex = i
                break
            }
        }
    }
    if (closeIndex <= startIndex) return null
    val innerLines = lines.subList(startIndex + 1, closeIndex)
    var summary: String? = null
    val bodyLines = mutableListOf<String>()
    var inSummary = false
    val summaryBuf = StringBuilder()
    for (rawLine in innerLines) {
        val trimmed = rawLine.trim()
        if (summary == null && !inSummary) {
            val inline = SummaryInlineRegex.matchEntire(trimmed)
            if (inline != null) {
                summary = inline.groupValues[1].trim()
                continue
            }
            if (trimmed.startsWith("<summary>", ignoreCase = true)) {
                inSummary = true
                summaryBuf.append(trimmed.drop(9))
                continue
            }
        } else if (inSummary) {
            val endIdx = trimmed.indexOf("</summary>", ignoreCase = true)
            if (endIdx >= 0) {
                if (summaryBuf.isNotEmpty()) summaryBuf.append(' ')
                summaryBuf.append(trimmed.substring(0, endIdx))
                summary = summaryBuf.toString().trim()
                inSummary = false
                continue
            } else {
                if (summaryBuf.isNotEmpty()) summaryBuf.append(' ')
                summaryBuf.append(trimmed)
                continue
            }
        }
        bodyLines += rawLine
    }
    val body = bodyLines.joinToString("\n").trim()
    if (body.isBlank() && summary.isNullOrBlank()) return null
    return MarkdownFenceSegment.Details(
        summary = summary?.takeIf { it.isNotBlank() },
        bodyMarkdown = body,
    ) to (closeIndex + 1)
}

internal fun tryExtractGitHubAlert(lines: List<String>, startIndex: Int): Pair<MarkdownFenceSegment.Alert, Int>? {
    val kind = parseGitHubAlertHeader(lines[startIndex]) ?: return null
    val bodyLines = mutableListOf<String>()
    var idx = startIndex + 1
    while (idx < lines.size) {
        val trimmed = lines[idx].trimStart()
        if (!trimmed.startsWith(">")) break
        val stripped = trimmed.removePrefix(">").removePrefix(" ")
        bodyLines += stripped
        idx++
    }
    val body = bodyLines.joinToString("\n").trim()
    if (body.isBlank()) return null
    return MarkdownFenceSegment.Alert(kind = kind, bodyMarkdown = body) to idx
}

/**
 * Splits a long live-streaming Markdown text into:
 * - settled prefix blocks (separated by blank lines) that hit [timelineMarkdownCache] without re-parsing
 * - an active tail block that alone runs [parseEphemeralMarkdown].
 *
 * Avoids splitting inside unclosed fences or lists/tables where blank lines aren't safe boundaries.
 */
internal fun splitStableMarkdownPrefix(markdown: String, minLength: Int = 1200): Pair<List<String>, String> {
    if (markdown.length < minLength) return emptyList<String>() to markdown
    val boundary = markdown.lastIndexOf("\n\n")
    if (boundary <= 0 || boundary >= markdown.length - 2) return emptyList<String>() to markdown
    val settledPart = markdown.substring(0, boundary)
    val tailPart = markdown.substring(boundary + 2)
    // Do not split if the settled part contains a reference-link definition or looks like an open table/block.
    if ("\n[" in settledPart && "]:" in settledPart) return emptyList<String>() to markdown
    val chunks = settledPart.split("\n\n").filter { it.isNotBlank() }
    return if (chunks.isEmpty()) emptyList<String>() to markdown else chunks to tailPart
}
