package com.remodex.mobile.ui.turn

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes

/**
 * Pure-Kotlin syntax highlighter inspired by official Antigravity's SyntaxHighlighted / SyntaxPalette.
 * Uses `dev.snipme:highlights` for 18 programming languages, adds dedicated Atom One lexers for
 * JSON/YAML/XML/HTML/CSS/SQL/TOML/Properties/Markdown/Dockerfile/Makefile/Diff, and bounds work via LRU cache.
 */
internal object CodeSyntaxHighlighter {
    private const val MAX_HIGHLIGHT_CHARS = 32_000
    private const val MAX_CACHE_ENTRIES = 192

    private data class CacheKey(val code: String, val language: String, val dark: Boolean)

    private data class Palette(
        val keyword: Color,
        val string: Color,
        val number: Color,
        val comment: Color,
        val property: Color,
        val tag: Color,
        val typeOrHeading: Color,
        val punctuation: Color,
    )

    private val darkPalette = Palette(
        keyword = Color(0xFFC678DD),
        string = Color(0xFF98C379),
        number = Color(0xFFD19A66),
        comment = Color(0xFF7F848E),
        property = Color(0xFFE06C75),
        tag = Color(0xFFE06C75),
        typeOrHeading = Color(0xFF61AFEF),
        punctuation = Color(0xFF56B6C2),
    )

    private val lightPalette = Palette(
        keyword = Color(0xFFA626A4),
        string = Color(0xFF50A14F),
        number = Color(0xFF986801),
        comment = Color(0xFFA0A1A7),
        property = Color(0xFFE45649),
        tag = Color(0xFFE45649),
        typeOrHeading = Color(0xFF4078F2),
        punctuation = Color(0xFF0184BC),
    )

    private val cache = object : LinkedHashMap<CacheKey, AnnotatedString>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, AnnotatedString>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    fun detectLanguageFromPath(path: String?): String? {
        val raw = path?.trim()?.replace('\\', '/')?.substringAfterLast('/')?.lowercase().orEmpty()
        if (raw.isEmpty()) return null
        when (raw) {
            "dockerfile", "containerfile" -> return "dockerfile"
            "makefile", "gnumakefile" -> return "makefile"
            "build.gradle", "settings.gradle" -> return "groovy"
            "build.gradle.kts", "settings.gradle.kts" -> return "kotlin"
            ".gitignore", ".dockerignore", ".editorconfig", ".env" -> return "properties"
        }
        if (raw.startsWith("dockerfile.")) return "dockerfile"
        if (raw.startsWith(".env.")) return "properties"
        val ext = raw.substringAfterLast('.', "")
        if (ext.isEmpty() || ext == raw) return null
        return when (ext) {
            "kt", "kts" -> "kotlin"
            "java" -> "java"
            "js", "mjs", "cjs", "jsx" -> "javascript"
            "ts", "mts", "cts", "tsx" -> "typescript"
            "py", "pyi" -> "python"
            "sh", "bash", "zsh", "fish" -> "bash"
            "c", "h" -> "c"
            "cpp", "cc", "cxx", "hpp", "hh" -> "cpp"
            "cs" -> "csharp"
            "go" -> "go"
            "rs" -> "rust"
            "swift" -> "swift"
            "dart" -> "dart"
            "rb", "rake", "gemspec" -> "ruby"
            "php" -> "php"
            "pl", "pm" -> "perl"
            "json", "jsonc", "json5", "arb" -> "json"
            "yml", "yaml" -> "yaml"
            "xml", "svg", "plist", "xsd", "pom", "gradle" -> "xml"
            "html", "htm", "xhtml" -> "html"
            "css", "scss", "sass", "less" -> "css"
            "sql" -> "sql"
            "toml" -> "toml"
            "ini", "cfg", "conf", "properties", "pro", "env" -> "properties"
            "md", "markdown", "mdx" -> "markdown"
            "diff", "patch" -> "diff"
            "proto" -> "java"
            else -> null
        }
    }

    fun highlight(code: String, language: String?, isDark: Boolean): AnnotatedString {
        if (code.isEmpty() || code.length > MAX_HIGHLIGHT_CHARS) {
            return AnnotatedString(code)
        }
        val normalizedLang = language?.trim()?.lowercase().orEmpty()
        val key = CacheKey(code, normalizedLang, isDark)
        synchronized(cache) {
            cache[key]?.let { return it }
        }
        val palette = if (isDark) darkPalette else lightPalette
        val result = when (normalizedLang) {
            "diff", "patch" -> highlightDiff(code, isDark)
            "json", "jsonc", "json5" -> highlightJson(code, palette)
            "yaml", "yml" -> highlightYaml(code, palette)
            "toml", "ini", "properties", "conf", "cfg", "env", "dotenv" -> highlightIniOrProperties(code, palette)
            "xml", "html", "htm", "svg", "xhtml" -> highlightMarkup(code, palette)
            "css", "scss", "sass", "less" -> highlightCss(code, palette)
            "sql", "sqlite", "postgres", "postgresql", "mysql" -> highlightSql(code, palette)
            "md", "markdown", "mdx" -> highlightMarkdownSource(code, palette)
            "dockerfile", "docker", "makefile", "make" -> highlightBuildFile(code, palette)
            else -> highlightWithLibrary(code, normalizedLang, isDark)
        }
        synchronized(cache) {
            cache[key] = result
        }
        return result
    }

    internal fun resolveSyntaxLanguage(normalized: String): SyntaxLanguage = when (normalized) {
        "kt", "kts", "kotlin" -> SyntaxLanguage.KOTLIN
        "java", "groovy", "proto", "protobuf" -> SyntaxLanguage.JAVA
        "js", "jsx", "mjs", "cjs", "javascript" -> SyntaxLanguage.JAVASCRIPT
        "ts", "tsx", "mts", "cts", "typescript" -> SyntaxLanguage.TYPESCRIPT
        "py", "py3", "python" -> SyntaxLanguage.PYTHON
        "sh", "bash", "zsh", "shell", "fish", "console" -> SyntaxLanguage.SHELL
        "c", "h" -> SyntaxLanguage.C
        "cpp", "cc", "cxx", "hpp", "c++" -> SyntaxLanguage.CPP
        "cs", "csharp", "c#" -> SyntaxLanguage.CSHARP
        "go", "golang" -> SyntaxLanguage.GO
        "rs", "rust" -> SyntaxLanguage.RUST
        "swift" -> SyntaxLanguage.SWIFT
        "dart" -> SyntaxLanguage.DART
        "rb", "ruby" -> SyntaxLanguage.RUBY
        "php" -> SyntaxLanguage.PHP
        "pl", "perl" -> SyntaxLanguage.PERL
        "coffee", "coffeescript" -> SyntaxLanguage.COFFEESCRIPT
        else -> SyntaxLanguage.DEFAULT
    }

    private fun highlightWithLibrary(code: String, normalizedLang: String, isDark: Boolean): AnnotatedString {
        val syntaxLanguage = resolveSyntaxLanguage(normalizedLang)
        return runCatching {
            runHighlights(code, syntaxLanguage, isDark)
        }.getOrElse { AnnotatedString(code) }
    }

    private fun runHighlights(code: String, syntaxLanguage: SyntaxLanguage, isDark: Boolean): AnnotatedString {
        val theme = if (isDark) SyntaxThemes.atom(darkMode = true) else SyntaxThemes.atom(darkMode = false)
        val highlights = Highlights.Builder()
            .code(code)
            .theme(theme)
            .language(syntaxLanguage)
            .build()
        val spans = highlights.getHighlights()
        if (spans.isEmpty()) return AnnotatedString(code)
        return buildAnnotatedString {
            append(code)
            for (span in spans) {
                val start = span.location.start.coerceIn(0, code.length)
                val end = span.location.end.coerceIn(start, code.length)
                if (start >= end) continue
                when (span) {
                    is ColorHighlight -> addStyle(
                        SpanStyle(color = Color(((span.rgb and 0x00FFFFFF).toLong()) or 0xFF000000L)),
                        start,
                        end,
                    )
                    is BoldHighlight -> addStyle(
                        SpanStyle(fontWeight = FontWeight.SemiBold),
                        start,
                        end,
                    )
                }
            }
        }
    }

    private val jsonTokenRegex = Regex(
        """(//[^\n]*|/\*[\s\S]*?\*/)|("(?:\\.|[^"\\])*")(\s*:)?|\b(true|false|null)\b|(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)""",
    )

    private fun highlightJson(code: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        for (m in jsonTokenRegex.findAll(code)) {
            val g = m.groups
            when {
                g[1] != null -> addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
                g[2] != null && g[3] != null -> addStyle(SpanStyle(color = p.property), g[2]!!.range.first, g[2]!!.range.last + 1)
                g[2] != null -> addStyle(SpanStyle(color = p.string), g[2]!!.range.first, g[2]!!.range.last + 1)
                g[4] != null -> addStyle(SpanStyle(color = p.keyword, fontWeight = FontWeight.Medium), m.range.first, m.range.last + 1)
                g[5] != null -> addStyle(SpanStyle(color = p.number), m.range.first, m.range.last + 1)
            }
        }
    }

    private val yamlKeyRegex = Regex("""^(\s*(?:-\s+)?)([A-Za-z0-9_.-]+)(\s*:)""")
    private val yamlValueRegex = Regex("""("(?:\\.|[^"\\])*"|'(?:''|[^'])*')|\b(true|false|null|yes|no)\b|(?<=[\s:\[,])(-?\d+(?:\.\d+)?)\b""", RegexOption.IGNORE_CASE)

    private fun highlightYaml(code: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        var cursor = 0
        for (line in code.split('\n')) {
            val lineEnd = (cursor + line.length).coerceAtMost(code.length)
            val commentIdx = findUnquotedHash(line)
            val codePartEnd = if (commentIdx >= 0) cursor + commentIdx else lineEnd
            if (commentIdx >= 0) {
                addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), cursor + commentIdx, lineEnd)
            }
            val activeSlice = line.substring(0, (codePartEnd - cursor).coerceAtLeast(0))
            val keyMatch = yamlKeyRegex.find(activeSlice)
            val valueStartInLine = if (keyMatch != null) {
                val keyGroup = keyMatch.groups[2]!!
                addStyle(SpanStyle(color = p.property), cursor + keyGroup.range.first, cursor + keyGroup.range.last + 1)
                keyMatch.range.last + 1
            } else 0
            if (valueStartInLine < activeSlice.length) {
                val tail = activeSlice.substring(valueStartInLine)
                for (m in yamlValueRegex.findAll(tail)) {
                    val s = cursor + valueStartInLine + m.range.first
                    val e = cursor + valueStartInLine + m.range.last + 1
                    when {
                        m.groups[1] != null -> addStyle(SpanStyle(color = p.string), s, e)
                        m.groups[2] != null -> addStyle(SpanStyle(color = p.keyword, fontWeight = FontWeight.Medium), s, e)
                        m.groups[3] != null -> addStyle(SpanStyle(color = p.number), s, e)
                    }
                }
            }
            cursor = lineEnd + 1
        }
    }

    private val iniSectionRegex = Regex("""^\s*\[[^\]]+\]\s*$""")
    private val iniKeyValRegex = Regex("""^(\s*)([A-Za-z0-9_.-]+)(\s*[=:])(.*)$""")

    private fun highlightIniOrProperties(code: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        var cursor = 0
        for (line in code.split('\n')) {
            val lineEnd = (cursor + line.length).coerceAtMost(code.length)
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("#") || trimmed.startsWith(";") || trimmed.startsWith("//") ->
                    addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), cursor, lineEnd)
                iniSectionRegex.matches(line) ->
                    addStyle(SpanStyle(color = p.keyword, fontWeight = FontWeight.SemiBold), cursor, lineEnd)
                else -> {
                    val m = iniKeyValRegex.find(line)
                    if (m != null) {
                        val key = m.groups[2]!!
                        val valGroup = m.groups[4]!!
                        addStyle(SpanStyle(color = p.property), cursor + key.range.first, cursor + key.range.last + 1)
                        val valStr = valGroup.value
                        val valTrim = valStr.trim()
                        val valStart = cursor + valGroup.range.first
                        val valEnd = cursor + valGroup.range.last + 1
                        when {
                            valTrim.startsWith("\"") || valTrim.startsWith("'") ->
                                addStyle(SpanStyle(color = p.string), valStart, valEnd)
                            valTrim.equals("true", true) || valTrim.equals("false", true) ->
                                addStyle(SpanStyle(color = p.keyword, fontWeight = FontWeight.Medium), valStart, valEnd)
                            valTrim.toDoubleOrNull() != null ->
                                addStyle(SpanStyle(color = p.number), valStart, valEnd)
                            valTrim.isNotEmpty() ->
                                addStyle(SpanStyle(color = p.string), valStart, valEnd)
                        }
                    }
                }
            }
            cursor = lineEnd + 1
        }
    }

    private val markupCommentRegex = Regex("""<!--[\s\S]*?-->""")
    private val markupTagRegex = Regex("""<(/?)([A-Za-z][A-Za-z0-9:._-]*)([^>]*?)(\s*/?)>""")
    private val markupAttrRegex = Regex("""([A-Za-z_:][A-Za-z0-9:._-]*)(\s*=\s*)("[^"]*"|'[^']*'|[^\s"'>]+)""")

    private fun highlightMarkup(code: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        val commentRanges = mutableListOf<IntRange>()
        for (c in markupCommentRegex.findAll(code)) {
            commentRanges += c.range
            addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), c.range.first, c.range.last + 1)
        }
        for (tag in markupTagRegex.findAll(code)) {
            if (commentRanges.any { tag.range.first in it }) continue
            val name = tag.groups[2]!!
            addStyle(SpanStyle(color = p.tag, fontWeight = FontWeight.Medium), name.range.first, name.range.last + 1)
            val attrs = tag.groups[3]!!
            if (attrs.value.isNotBlank()) {
                val base = attrs.range.first
                for (a in markupAttrRegex.findAll(attrs.value)) {
                    val attrName = a.groups[1]!!
                    val attrVal = a.groups[3]!!
                    addStyle(SpanStyle(color = p.number), base + attrName.range.first, base + attrName.range.last + 1)
                    addStyle(SpanStyle(color = p.string), base + attrVal.range.first, base + attrVal.range.last + 1)
                }
            }
        }
    }

    private val cssCommentRegex = Regex("""/\*[\s\S]*?\*/""")
    private val cssRuleRegex = Regex("""(@[a-z-]+)|("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*')|(#[0-9a-fA-F]{3,8}\b)|(\b\d+(?:\.\d+)?(?:px|dp|sp|em|rem|%|vh|vw|s|ms|deg)?\b)|([a-z-]+(?=\s*:))""", RegexOption.IGNORE_CASE)

    private fun highlightCss(code: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        val comments = mutableListOf<IntRange>()
        for (c in cssCommentRegex.findAll(code)) {
            comments += c.range
            addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), c.range.first, c.range.last + 1)
        }
        for (m in cssRuleRegex.findAll(code)) {
            if (comments.any { m.range.first in it }) continue
            val g = m.groups
            when {
                g[1] != null -> addStyle(SpanStyle(color = p.keyword, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
                g[2] != null -> addStyle(SpanStyle(color = p.string), m.range.first, m.range.last + 1)
                g[3] != null -> addStyle(SpanStyle(color = p.punctuation), m.range.first, m.range.last + 1)
                g[4] != null -> addStyle(SpanStyle(color = p.number), m.range.first, m.range.last + 1)
                g[5] != null -> addStyle(SpanStyle(color = p.property), m.range.first, m.range.last + 1)
            }
        }
    }

    private val sqlRegex = Regex(
        """(--[^\n]*|/\*[\s\S]*?\*/)|('(?:''|[^'])*'|"(?:""|[^"])*")|\b(SELECT|FROM|WHERE|INSERT|INTO|VALUES|UPDATE|SET|DELETE|CREATE|ALTER|DROP|TABLE|INDEX|VIEW|JOIN|INNER|LEFT|RIGHT|OUTER|ON|GROUP|BY|ORDER|ASC|DESC|HAVING|LIMIT|OFFSET|DISTINCT|AS|AND|OR|NOT|IN|IS|NULL|LIKE|BETWEEN|CASE|WHEN|THEN|ELSE|END|UNION|ALL|PRIMARY|KEY|FOREIGN|REFERENCES|DEFAULT|UNIQUE|CHECK|CONSTRAINT|BEGIN|COMMIT|ROLLBACK|EXPLAIN|WITH|COUNT|SUM|AVG|MIN|MAX)\b|\b(\d+(?:\.\d+)?)\b""",
        RegexOption.IGNORE_CASE,
    )

    private fun highlightSql(code: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        for (m in sqlRegex.findAll(code)) {
            val g = m.groups
            when {
                g[1] != null -> addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), m.range.first, m.range.last + 1)
                g[2] != null -> addStyle(SpanStyle(color = p.string), m.range.first, m.range.last + 1)
                g[3] != null -> addStyle(SpanStyle(color = p.keyword, fontWeight = FontWeight.SemiBold), m.range.first, m.range.last + 1)
                g[4] != null -> addStyle(SpanStyle(color = p.number), m.range.first, m.range.last + 1)
            }
        }
    }

    private val mdHeadingRegex = Regex("""^\s*#{1,6}\s+.*$""")
    private val mdFenceRegex = Regex("""^\s*(?:```|~~~).*$""")
    private val mdInlineCodeRegex = Regex("""`[^`\n]+`""")
    private val mdLinkRegex = Regex("""\[[^\]]+\]\([^)]+\)""")
    private val mdBoldRegex = Regex("""\*\*[^*\n]+\*\*""")

    private fun highlightMarkdownSource(code: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        var cursor = 0
        for (line in code.split('\n')) {
            val lineEnd = (cursor + line.length).coerceAtMost(code.length)
            when {
                mdHeadingRegex.matches(line) ->
                    addStyle(SpanStyle(color = p.property, fontWeight = FontWeight.Bold), cursor, lineEnd)
                mdFenceRegex.matches(line) ->
                    addStyle(SpanStyle(color = p.punctuation, fontWeight = FontWeight.Medium), cursor, lineEnd)
                line.trimStart().startsWith(">") ->
                    addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), cursor, lineEnd)
                else -> {
                    for (m in mdInlineCodeRegex.findAll(line)) {
                        addStyle(SpanStyle(color = p.string), cursor + m.range.first, cursor + m.range.last + 1)
                    }
                    for (m in mdLinkRegex.findAll(line)) {
                        addStyle(SpanStyle(color = p.typeOrHeading), cursor + m.range.first, cursor + m.range.last + 1)
                    }
                    for (m in mdBoldRegex.findAll(line)) {
                        addStyle(SpanStyle(color = p.keyword, fontWeight = FontWeight.SemiBold), cursor + m.range.first, cursor + m.range.last + 1)
                    }
                }
            }
            cursor = lineEnd + 1
        }
    }

    private val dockerKeywordRegex = Regex("""^\s*(FROM|RUN|CMD|LABEL|EXPOSE|ENV|ADD|COPY|ENTRYPOINT|VOLUME|USER|WORKDIR|ARG|ONBUILD|STOPSIGNAL|HEALTHCHECK|SHELL)\b""", RegexOption.IGNORE_CASE)
    private val varExpansionRegex = Regex("""\$\{[^}]+\}|\$\([^)]+\)|\$[A-Za-z_][A-Za-z0-9_]*""")

    private fun highlightBuildFile(code: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        var cursor = 0
        for (line in code.split('\n')) {
            val lineEnd = (cursor + line.length).coerceAtMost(code.length)
            val trimmed = line.trimStart()
            if (trimmed.startsWith("#")) {
                addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), cursor, lineEnd)
            } else {
                dockerKeywordRegex.find(line)?.let { m ->
                    val kw = m.groups[1]!!
                    addStyle(SpanStyle(color = p.keyword, fontWeight = FontWeight.SemiBold), cursor + kw.range.first, cursor + kw.range.last + 1)
                }
                for (v in varExpansionRegex.findAll(line)) {
                    addStyle(SpanStyle(color = p.number), cursor + v.range.first, cursor + v.range.last + 1)
                }
            }
            cursor = lineEnd + 1
        }
    }

    private fun findUnquotedHash(line: String): Int {
        var inSingle = false
        var inDouble = false
        for (i in line.indices) {
            val c = line[i]
            if (c == '\'' && !inDouble) inSingle = !inSingle
            else if (c == '"' && !inSingle && (i == 0 || line[i - 1] != '\\')) inDouble = !inDouble
            else if (c == '#' && !inSingle && !inDouble && (i == 0 || line[i - 1].isWhitespace())) return i
        }
        return -1
    }

    private fun highlightDiff(code: String, isDark: Boolean): AnnotatedString {
        val addFg = if (isDark) Color(0xFF81C784) else Color(0xFF1B5E20)
        val addBg = if (isDark) Color(0x284CAF50) else Color(0x1F2E7D32)
        val delFg = if (isDark) Color(0xFFE57373) else Color(0xFFB71C1C)
        val delBg = if (isDark) Color(0x28F44336) else Color(0x1FC62828)
        val metaFg = if (isDark) Color(0xFF64B5F6) else Color(0xFF1565C0)
        return buildAnnotatedString {
            append(code)
            var cursor = 0
            for (line in code.split('\n')) {
                val end = (cursor + line.length).coerceAtMost(code.length)
                if (cursor < end) {
                    when {
                        line.startsWith("@@") || line.startsWith("diff --git") || line.startsWith("index ") ->
                            addStyle(SpanStyle(color = metaFg, fontWeight = FontWeight.Medium), cursor, end)
                        line.startsWith("+") && !line.startsWith("+++") ->
                            addStyle(SpanStyle(color = addFg, background = addBg), cursor, end)
                        line.startsWith("-") && !line.startsWith("---") ->
                            addStyle(SpanStyle(color = delFg, background = delBg), cursor, end)
                    }
                }
                cursor = end + 1
            }
        }
    }
}
