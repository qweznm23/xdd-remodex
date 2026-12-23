package com.remodex.mobile.ui.turn

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.remodex.mobile.R
import kotlinx.coroutines.delay

/**
 * Pure-Kotlin offline LaTeX math renderer for block (`$$...$$` / `\[...\]`) and inline (`$...$` / `\(...\)`)
 * formulas. Renders Greek letters, operators, fractions, roots, superscripts/subscripts with Compose SpanStyles
 * without requiring WebView or external network assets.
 */
internal object LatexMathRenderer {
    private val symbolMap = mapOf(
        // Greek lowercase
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
        "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "pi" to "π", "varpi" to "ϖ", "rho" to "ρ", "varrho" to "ϱ",
        "sigma" to "σ", "varsigma" to "ς", "tau" to "τ", "upsilon" to "υ",
        "phi" to "φ", "varphi" to "ϕ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        // Greek uppercase
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
        "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ",
        "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        // Operators & relations
        "pm" to "±", "mp" to "∓", "times" to "×", "div" to "÷", "cdot" to "·", "ast" to "∗",
        "star" to "⋆", "circ" to "∘", "bullet" to "•", "oplus" to "⊕", "otimes" to "⊗",
        "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "ne" to "≠", "neq" to "≠",
        "approx" to "≈", "equiv" to "≡", "sim" to "∼", "simeq" to "≃", "cong" to "≅",
        "propto" to "∝", "ll" to "≪", "gg" to "≫", "perp" to "⊥", "parallel" to "∥",
        // Calculus & logic & sets
        "infty" to "∞", "partial" to "∂", "nabla" to "∇", "sum" to "∑", "prod" to "∏",
        "coprod" to "∐", "int" to "∫", "iint" to "∬", "iiint" to "∭", "oint" to "∮",
        "forall" to "∀", "exists" to "∃", "nexists" to "∄", "neg" to "¬", "lnot" to "¬",
        "land" to "∧", "wedge" to "∧", "lor" to "∨", "vee" to "∨",
        "in" to "∈", "notin" to "∉", "ni" to "∋", "subset" to "⊂", "supset" to "⊃",
        "subseteq" to "⊆", "supseteq" to "⊇", "cup" to "∪", "cap" to "∩",
        "emptyset" to "∅", "varnothing" to "∅", "setminus" to "∖",
        "therefore" to "∴", "because" to "∵", "angle" to "∠", "degree" to "°",
        // Arrows & ellipsis
        "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "leftrightarrow" to "↔",
        "Rightarrow" to "⇒", "Leftarrow" to "⇐", "Leftrightarrow" to "⇔",
        "implies" to "⇒", "iff" to "⇔", "mapsto" to "↦", "uparrow" to "↑", "downarrow" to "↓",
        "dots" to "…", "ldots" to "…", "cdots" to "⋯", "vdots" to "⋮", "ddots" to "⋱",
        // Misc
        "quad" to "  ", "qquad" to "    ", "," to " ", ";" to " ", "!" to "", " " to " ",
        "{" to "{", "}" to "}", "%" to "%", "$" to "$", "_" to "_", "&" to "&", "#" to "#",
        "\\" to "\n",
    )

    private val blackboardMap = mapOf(
        "R" to "ℝ", "N" to "ℕ", "Z" to "ℤ", "Q" to "ℚ", "C" to "ℂ", "P" to "ℙ", "E" to "𝔼",
    )

    private val superscriptUnicode = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ',
    )

    private val subscriptUnicode = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
        'n' to 'ₙ', 'm' to 'ₘ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ',
        's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ',
    )

    private val inlineDollarRegex = Regex("""(?<!\\)\$(?!\s)([^$\n]+?)(?<!\s)(?<!\\)\$""")
    private val inlineParenRegex = Regex("""\\\((.+?)\\\)""")

    fun renderAnnotated(latex: String): AnnotatedString {
        val cleaned = latex.trim()
        if (cleaned.isEmpty()) return AnnotatedString("")
        return buildAnnotatedString {
            appendLatex(cleaned, baseStyle = null)
        }
    }

    fun renderUnicodePlain(latex: String): String {
        val cleaned = latex.trim()
        if (cleaned.isEmpty()) return ""
        val sb = StringBuilder(cleaned.length)
        var i = 0
        while (i < cleaned.length) {
            val ch = cleaned[i]
            when {
                ch == '\\' -> {
                    val (cmd, nextIdx) = readCommand(cleaned, i)
                    i = nextIdx
                    when (cmd) {
                        "frac", "dfrac", "tfrac" -> {
                            val (num, idx1) = readGroup(cleaned, i)
                            val (den, idx2) = readGroup(cleaned, idx1)
                            i = idx2
                            val n = renderUnicodePlain(num)
                            val d = renderUnicodePlain(den)
                            sb.append(if (n.length > 1 && ' ' in n) "($n)" else n)
                            sb.append('/')
                            sb.append(if (d.length > 1 && ' ' in d) "($d)" else d)
                        }
                        "sqrt" -> {
                            val (arg, idx1) = readGroup(cleaned, i)
                            i = idx1
                            val rendered = renderUnicodePlain(arg)
                            sb.append('√')
                            sb.append(if (rendered.length > 1) "($rendered)" else rendered)
                        }
                        "text", "mathrm", "operatorname", "mathbf", "mathit", "mathsf", "mathtt" -> {
                            val (arg, idx1) = readGroup(cleaned, i)
                            i = idx1
                            sb.append(renderUnicodePlain(arg))
                        }
                        "mathbb" -> {
                            val (arg, idx1) = readGroup(cleaned, i)
                            i = idx1
                            sb.append(blackboardMap[arg.trim()] ?: arg.trim())
                        }
                        "left", "right", "big", "Big", "bigg", "Bigg" -> Unit
                        else -> sb.append(symbolMap[cmd] ?: cmd)
                    }
                }
                ch == '^' || ch == '_' -> {
                    val isSup = ch == '^'
                    val (arg, nextIdx) = readGroup(cleaned, i + 1)
                    i = nextIdx
                    val rendered = renderUnicodePlain(arg)
                    val table = if (isSup) superscriptUnicode else subscriptUnicode
                    if (rendered.isNotEmpty() && rendered.all { it in table }) {
                        rendered.forEach { sb.append(table.getValue(it)) }
                    } else {
                        sb.append(if (isSup) '^' else '_')
                        sb.append(if (rendered.length > 1) "($rendered)" else rendered)
                    }
                }
                ch == '{' || ch == '}' -> i++
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return sb.toString().replace(Regex(" {2,}"), " ").trim()
    }

    /**
     * Converts inline LaTeX math (`$...$` and `\(...\)`) inside prose Markdown to clean Unicode
     * math typography while strictly preserving inline code spans and monetary amounts (`$100`).
     */
    fun preprocessInlineMathInMarkdown(markdown: String): String {
        if ('$' !in markdown && "\\(" !in markdown) return markdown
        val out = StringBuilder(markdown.length)
        var i = 0
        while (i < markdown.length) {
            if (markdown[i] == '`') {
                val ticks = markdown.drop(i).takeWhile { it == '`' }.length
                val close = markdown.indexOf("`".repeat(ticks), i + ticks)
                if (close >= 0) {
                    out.append(markdown, i, close + ticks)
                    i = close + ticks
                    continue
                }
            }
            val nextTick = markdown.indexOf('`', i).let { if (it < 0) markdown.length else it }
            val chunk = markdown.substring(i, nextTick)
            var replaced = inlineParenRegex.replace(chunk) { m ->
                val raw = m.groupValues[1]
                if (looksLikeMath(raw)) renderUnicodePlain(raw) else m.value
            }
            replaced = inlineDollarRegex.replace(replaced) { m ->
                val raw = m.groupValues[1]
                if (looksLikeMath(raw)) renderUnicodePlain(raw) else m.value
            }
            out.append(replaced)
            i = nextTick
        }
        return out.toString()
    }

    private fun looksLikeMath(expr: String): Boolean {
        val trimmed = expr.trim()
        if (trimmed.isEmpty() || trimmed.length > 160) return false
        // Reject obvious currency ranges like "$100 to $200" or "$50.00"
        if (trimmed.all { it.isDigit() || it == '.' || it == ',' }) return false
        if (trimmed.first().isDigit() && " " in trimmed && !trimmed.contains('\\') && !trimmed.contains('^') && !trimmed.contains('_') && !trimmed.contains('=')) {
            return false
        }
        return trimmed.contains('\\') ||
            trimmed.contains('^') ||
            trimmed.contains('_') ||
            trimmed.contains('=') ||
            trimmed.contains('+') ||
            trimmed.contains('-') ||
            trimmed.contains('/') ||
            trimmed.contains('<') ||
            trimmed.contains('>') ||
            (trimmed.length in 1..3 && trimmed.all { it.isLetter() })
    }

    private fun AnnotatedString.Builder.appendLatex(source: String, baseStyle: SpanStyle?) {
        var i = 0
        while (i < source.length) {
            val ch = source[i]
            when {
                ch == '\\' -> {
                    val (cmd, nextIdx) = readCommand(source, i)
                    i = nextIdx
                    when (cmd) {
                        "frac", "dfrac", "tfrac" -> {
                            val (num, idx1) = readGroup(source, i)
                            val (den, idx2) = readGroup(source, idx1)
                            i = idx2
                            append("(")
                            appendLatex(num, baseStyle)
                            append(") / (")
                            appendLatex(den, baseStyle)
                            append(")")
                        }
                        "sqrt" -> {
                            val (arg, idx1) = readGroup(source, i)
                            i = idx1
                            append("√(")
                            appendLatex(arg, baseStyle)
                            append(")")
                        }
                        "mathbf", "boldsymbol" -> {
                            val (arg, idx1) = readGroup(source, i)
                            i = idx1
                            val style = (baseStyle ?: SpanStyle()).merge(SpanStyle(fontWeight = FontWeight.Bold))
                            val start = length
                            appendLatex(arg, style)
                            addStyle(style, start, length)
                        }
                        "text", "mathrm", "operatorname" -> {
                            val (arg, idx1) = readGroup(source, i)
                            i = idx1
                            val style = (baseStyle ?: SpanStyle()).merge(SpanStyle(fontStyle = FontStyle.Normal))
                            val start = length
                            append(arg)
                            addStyle(style, start, length)
                        }
                        "mathbb" -> {
                            val (arg, idx1) = readGroup(source, i)
                            i = idx1
                            append(blackboardMap[arg.trim()] ?: arg.trim())
                        }
                        "left", "right", "big", "Big", "bigg", "Bigg" -> Unit
                        else -> append(symbolMap[cmd] ?: cmd)
                    }
                }
                ch == '^' || ch == '_' -> {
                    val isSup = ch == '^'
                    val (arg, nextIdx) = readGroup(source, i + 1)
                    i = nextIdx
                    val shiftStyle = SpanStyle(
                        baselineShift = if (isSup) BaselineShift.Superscript else BaselineShift.Subscript,
                        fontSize = 11.sp,
                    )
                    val merged = baseStyle?.merge(shiftStyle) ?: shiftStyle
                    val start = length
                    appendLatex(arg, merged)
                    addStyle(merged, start, length)
                }
                ch == '{' || ch == '}' -> i++
                else -> {
                    append(ch)
                    i++
                }
            }
        }
    }

    private fun readCommand(source: String, slashIndex: Int): Pair<String, Int> {
        val start = slashIndex + 1
        if (start >= source.length) return "" to source.length
        if (!source[start].isLetter()) {
            return source[start].toString() to (start + 1)
        }
        var end = start
        while (end < source.length && source[end].isLetter()) end++
        return source.substring(start, end) to end
    }

    private fun readGroup(source: String, startIndex: Int): Pair<String, Int> {
        var i = startIndex
        while (i < source.length && source[i] == ' ') i++
        if (i >= source.length) return "" to source.length
        if (source[i] != '{') {
            if (source[i] == '\\') {
                val (cmd, nextIdx) = readCommand(source, i)
                return "\\$cmd" to nextIdx
            }
            return source[i].toString() to (i + 1)
        }
        var depth = 0
        val contentStart = i + 1
        while (i < source.length) {
            if (source[i] == '{' && (i == 0 || source[i - 1] != '\\')) depth++
            else if (source[i] == '}' && (i == 0 || source[i - 1] != '\\')) {
                depth--
                if (depth == 0) {
                    return source.substring(contentStart, i) to (i + 1)
                }
            }
            i++
        }
        return source.substring(contentStart) to source.length
    }
}

internal fun tryExtractMathBlock(lines: List<String>, startIndex: Int): Pair<MarkdownFenceSegment.MathBlock, Int>? {
    val first = lines[startIndex].trim()
    // Single-line $$ ... $$
    if (first.startsWith("$$") && first.endsWith("$$") && first.length > 4) {
        val formula = first.removePrefix("$$").removeSuffix("$$").trim()
        if (formula.isNotEmpty()) {
            return MarkdownFenceSegment.MathBlock(formula) to (startIndex + 1)
        }
    }
    // Single-line \[ ... \]
    if (first.startsWith("\\[") && first.endsWith("\\]") && first.length > 4) {
        val formula = first.removePrefix("\\[").removeSuffix("\\]").trim()
        if (formula.isNotEmpty()) {
            return MarkdownFenceSegment.MathBlock(formula) to (startIndex + 1)
        }
    }
    val closingMarker = when (first) {
        "$$" -> "$$"
        "\\[" -> "\\]"
        else -> return null
    }
    val body = mutableListOf<String>()
    var idx = startIndex + 1
    while (idx < lines.size) {
        if (lines[idx].trim() == closingMarker) {
            val formula = body.joinToString("\n").trim()
            if (formula.isEmpty()) return null
            return MarkdownFenceSegment.MathBlock(formula) to (idx + 1)
        }
        body += lines[idx]
        idx++
    }
    return null
}

@Composable
internal fun MathFormulaBlockCard(
    latex: String,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rendered = remember(latex) { LatexMathRenderer.renderAnnotated(latex) }
    var copied by remember(latex) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = rendered,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = FontFamily.Serif,
                        fontStyle = FontStyle.Italic,
                        lineHeight = 26.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    softWrap = false,
                )
            }
            IconButton(
                onClick = {
                    onCopy(latex)
                    copied = true
                },
                modifier = Modifier.size(34.dp),
            ) {
                if (copied) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = stringResource(R.string.markdown_code_copied),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = stringResource(R.string.turn_markdown_copy_code),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
