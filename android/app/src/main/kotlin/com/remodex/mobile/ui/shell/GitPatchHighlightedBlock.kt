package com.remodex.mobile.ui.shell

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.CodeFontFamily
import com.remodex.mobile.ui.theme.RemodexGitDiffAdditionBgDark
import com.remodex.mobile.ui.theme.RemodexGitDiffAdditionBgLight
import com.remodex.mobile.ui.theme.RemodexGitDiffDeletionBgDark
import com.remodex.mobile.ui.theme.RemodexGitDiffDeletionBgLight
import com.remodex.mobile.ui.theme.RemodexGitDiffMetaBgDark
import com.remodex.mobile.ui.theme.RemodexGitDiffMetaBgLight
import com.remodex.mobile.ui.theme.isAgentLightChrome
import com.remodex.mobile.ui.turn.CodeSyntaxHighlighter

internal enum class GitPatchLineKind {
    Meta,
    Addition,
    Deletion,
    Context,
}

internal data class DedentedPatchLine(
    val text: String,
    val kind: GitPatchLineKind,
    val dedentedSpaces: Int = 0,
)

private val GitPatchHunkHeaderRegex = Regex("""@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@""")

/** Classify unified-diff / git patch lines for row highlighting. */
internal fun gitPatchLineKind(line: String): GitPatchLineKind {
    if (line.startsWith("diff --git") ||
        line.startsWith("index ") ||
        line.startsWith("---") ||
        line.startsWith("+++") ||
        line.startsWith("@@") ||
        line.startsWith("new file mode") ||
        line.startsWith("deleted file mode") ||
        line.startsWith("similarity index ") ||
        line.startsWith("rename from ") ||
        line.startsWith("rename to ") ||
        line.startsWith("Binary files ")
    ) {
        return GitPatchLineKind.Meta
    }
    if (line.startsWith("+")) return GitPatchLineKind.Addition
    if (line.startsWith("-")) return GitPatchLineKind.Deletion
    if (line.startsWith("\\")) return GitPatchLineKind.Meta
    return GitPatchLineKind.Context
}

/**
 * Strips common leading indentation per hunk for narrow mobile screens, matching official
 * Antigravity's `(dedented -N sp)` display convention. Tabs are expanded to 4 spaces for measurement.
 */
internal fun dedentGitPatchLines(rawLines: List<String>): List<DedentedPatchLine> {
    if (rawLines.isEmpty()) return emptyList()
    val result = ArrayList<DedentedPatchLine>(rawLines.size)
    var index = 0
    while (index < rawLines.size) {
        val line = rawLines[index]
        val kind = gitPatchLineKind(line)
        if (!line.startsWith("@@")) {
            result += DedentedPatchLine(text = line, kind = kind)
            index++
            continue
        }
        val hunkStart = index
        var hunkEnd = index + 1
        while (hunkEnd < rawLines.size) {
            val nextLine = rawLines[hunkEnd]
            if (nextLine.startsWith("@@") || nextLine.startsWith("diff --git")) break
            hunkEnd++
        }
        var minIndent = Int.MAX_VALUE
        for (i in (hunkStart + 1) until hunkEnd) {
            val l = rawLines[i]
            val k = gitPatchLineKind(l)
            if (k == GitPatchLineKind.Meta) continue
            val content = if (l.startsWith("+") || l.startsWith("-") || l.startsWith(" ")) l.drop(1) else l
            if (content.isBlank()) continue
            val expanded = expandLeadingTabs(content)
            val spaces = expanded.takeWhile { it == ' ' }.length
            if (spaces < minIndent) minIndent = spaces
            if (minIndent == 0) break
        }
        val strip = if (minIndent == Int.MAX_VALUE || minIndent < 4) 0 else minIndent
        result += DedentedPatchLine(text = rawLines[hunkStart], kind = GitPatchLineKind.Meta, dedentedSpaces = strip)
        for (i in (hunkStart + 1) until hunkEnd) {
            val l = rawLines[i]
            val k = gitPatchLineKind(l)
            if (strip == 0 || k == GitPatchLineKind.Meta) {
                result += DedentedPatchLine(text = l, kind = k)
            } else {
                val hasPrefix = l.startsWith("+") || l.startsWith("-") || l.startsWith(" ")
                val prefix = if (hasPrefix) l.substring(0, 1) else ""
                val content = if (hasPrefix) l.drop(1) else l
                val dedentedContent = if (content.isBlank()) "" else expandLeadingTabs(content).drop(strip)
                result += DedentedPatchLine(text = prefix + dedentedContent, kind = k)
            }
        }
        index = hunkEnd
    }
    return result
}

private fun expandLeadingTabs(text: String): String {
    var i = 0
    val sb = StringBuilder(text.length)
    while (i < text.length && (text[i] == ' ' || text[i] == '\t')) {
        if (text[i] == '\t') sb.append("    ") else sb.append(' ')
        i++
    }
    if (i < text.length) sb.append(text, i, text.length)
    return sb.toString()
}

@Composable
internal fun GitPatchHighlightedBlock(
    patch: String,
    modifier: Modifier = Modifier,
    verticalScrollEnabled: Boolean = true,
    filePath: String? = null,
) {
    val lines =
        remember(patch) {
            dedentGitPatchLines(patch.replace("\r\n", "\n").split('\n'))
        }
    /** Use dark washes only for app graphite theme; system night mode alone must not switch palette. */
    val useDarkDiffSurfaces = !isAgentLightChrome()
    val addBg =
        if (useDarkDiffSurfaces) RemodexGitDiffAdditionBgDark else RemodexGitDiffAdditionBgLight
    val delBg =
        if (useDarkDiffSurfaces) RemodexGitDiffDeletionBgDark else RemodexGitDiffDeletionBgLight
    val metaBg =
        if (useDarkDiffSurfaces) RemodexGitDiffMetaBgDark else RemodexGitDiffMetaBgLight
    val addMarkerColor = if (useDarkDiffSurfaces) Color(0xFF81C784) else Color(0xFF1B5E20)
    val delMarkerColor = if (useDarkDiffSurfaces) Color(0xFFE57373) else Color(0xFFB71C1C)
    val metaFg = if (useDarkDiffSurfaces) Color(0xFF90CAF9) else Color(0xFF1565C0)
    val fg = MaterialTheme.colorScheme.onSurface
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val linePadH = 6.dp
    val linePadV = 3.dp
    val lineNumberColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
    val gutterBg = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.12f)
    val defaultLang = remember(filePath) { CodeSyntaxHighlighter.detectLanguageFromPath(filePath) }

    CompositionLocalProvider(LocalOverscrollFactory provides null) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .then(
                    if (verticalScrollEnabled) {
                        Modifier.verticalScroll(vScroll)
                    } else {
                        Modifier
                    },
                ),
    ) {
        Row(
            modifier = Modifier.horizontalScroll(hScroll),
        ) {
            Column {
                var oldLineNumber: Int? = null
                var newLineNumber: Int? = null
                var activeLang: String? = defaultLang
                lines.forEach { entry ->
                    val line = entry.text
                    val kind = entry.kind
                    if (line.startsWith("diff --git ")) {
                        val bPath = line.substringAfter(" b/", "").trim()
                        CodeSyntaxHighlighter.detectLanguageFromPath(bPath)?.let { activeLang = it }
                    } else if (line.startsWith("+++ ")) {
                        val p = line.removePrefix("+++ ").removePrefix("b/").trim()
                        if (p != "/dev/null") {
                            CodeSyntaxHighlighter.detectLanguageFromPath(p)?.let { activeLang = it }
                        }
                    }
                    if (line.startsWith("@@")) {
                        GitPatchHunkHeaderRegex.find(line)?.let { match ->
                            oldLineNumber = match.groupValues.getOrNull(1)?.toIntOrNull()
                            newLineNumber = match.groupValues.getOrNull(2)?.toIntOrNull()
                        }
                    }
                    val displayLineNumber =
                        when (kind) {
                            GitPatchLineKind.Addition -> newLineNumber?.also { newLineNumber = it + 1 }
                            GitPatchLineKind.Deletion -> oldLineNumber?.also { oldLineNumber = it + 1 }
                            GitPatchLineKind.Context -> newLineNumber?.also {
                                newLineNumber = it + 1
                                oldLineNumber = oldLineNumber?.plus(1)
                            }
                            GitPatchLineKind.Meta -> null
                        }
                    val bg: Color? =
                        when (kind) {
                            GitPatchLineKind.Addition -> addBg
                            GitPatchLineKind.Deletion -> delBg
                            GitPatchLineKind.Meta -> metaBg
                            GitPatchLineKind.Context -> null
                        }
                    val dedentSuffix = if (entry.dedentedSpaces > 0) {
                        "  ${stringResource(R.string.markdown_diff_dedented, entry.dedentedSpaces)}"
                    } else {
                        ""
                    }
                    val lineLang = activeLang
                    val styledLine: AnnotatedString = remember(line, kind, dedentSuffix, lineLang, useDarkDiffSurfaces) {
                        buildPatchAnnotatedLine(
                            line = line,
                            kind = kind,
                            dedentSuffix = dedentSuffix,
                            language = lineLang,
                            isDark = useDarkDiffSurfaces,
                            addMarkerColor = addMarkerColor,
                            delMarkerColor = delMarkerColor,
                            metaColor = metaFg,
                        )
                    }
                    val rowMod =
                        Modifier
                            .then(
                                if (bg != null) {
                                    Modifier.background(bg)
                                } else {
                                    Modifier
                                },
                            )
                    Row(modifier = rowMod) {
                        Text(
                            text = displayLineNumber?.toString().orEmpty(),
                            modifier =
                                Modifier
                                    .width(44.dp)
                                    .background(gutterBg)
                                    .padding(horizontal = linePadH, vertical = linePadV),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = CodeFontFamily,
                            color = lineNumberColor,
                            textAlign = TextAlign.End,
                            softWrap = false,
                        )
                        Text(
                            text = styledLine,
                            modifier = Modifier.padding(horizontal = linePadH, vertical = linePadV),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = CodeFontFamily,
                            color = fg,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
    }
}

private fun buildPatchAnnotatedLine(
    line: String,
    kind: GitPatchLineKind,
    dedentSuffix: String,
    language: String?,
    isDark: Boolean,
    addMarkerColor: Color,
    delMarkerColor: Color,
    metaColor: Color,
): AnnotatedString {
    if (kind == GitPatchLineKind.Meta) {
        return buildAnnotatedString {
            append(line.ifEmpty { " " })
            if (dedentSuffix.isNotEmpty()) append(dedentSuffix)
            addStyle(SpanStyle(color = metaColor, fontWeight = FontWeight.Medium), 0, length)
        }
    }
    if (line.isEmpty()) return AnnotatedString(" ")
    val hasSign = line[0] == '+' || line[0] == '-' || line[0] == ' '
    val sign = if (hasSign) line.substring(0, 1) else ""
    val codeBody = if (hasSign) line.substring(1) else line
    val highlightedBody = if (codeBody.isNotBlank() && language != null) {
        CodeSyntaxHighlighter.highlight(codeBody, language, isDark)
    } else {
        AnnotatedString(codeBody)
    }
    return buildAnnotatedString {
        if (sign.isNotEmpty()) {
            val signColor = when (kind) {
                GitPatchLineKind.Addition -> addMarkerColor
                GitPatchLineKind.Deletion -> delMarkerColor
                else -> Color.Unspecified
            }
            val start = length
            append(sign)
            if (signColor != Color.Unspecified) {
                addStyle(SpanStyle(color = signColor, fontWeight = FontWeight.Bold), start, length)
            }
        }
        append(highlightedBody)
    }
}
