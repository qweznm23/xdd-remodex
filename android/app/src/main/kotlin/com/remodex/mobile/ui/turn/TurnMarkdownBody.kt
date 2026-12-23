package com.remodex.mobile.ui.turn

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexImageAttachment
import com.remodex.mobile.core.model.TurnTimelineCacheKey
import com.remodex.mobile.ui.theme.CodeFontFamily
import com.remodex.mobile.ui.theme.isAgentLightChrome
import java.net.URI
import kotlinx.coroutines.launch

// Latin-only resources keep Chinese on Android's normal fallback and avoid per-token spans.
private val AssistantProseFamily = FontFamily(
    Font(R.font.noto_serif_latin_regular),
    Font(R.font.noto_serif_latin_bold, FontWeight.Bold),
    Font(R.font.noto_serif_latin_italic, style = FontStyle.Italic),
    Font(R.font.noto_serif_latin_bold_italic, FontWeight.Bold, FontStyle.Italic),
)

internal val LocalActivityDetail = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Only a single, literal paragraph qualifies. All Markdown punctuation and links take the rich path. */
internal fun isPlainActivityParagraph(text: String): Boolean =
    text.isNotEmpty() && text.first().isLetterOrDigit() && text.last() != ' ' && !text.contains("  ") &&
        text.indices.all { index ->
            val c = text[index]
            c.isLetterOrDigit() || c in " ，。！？；：、（）,!?" || (c == '.' && index == text.lastIndex && text.first().isLetter())
        }

/**
 * Render prose and dedicated interactive blocks in their original order.
 */
@Composable
fun TurnMarkdownBody(
    markdown: String,
    contentColor: Color,
    modifier: Modifier = Modifier,
    keyPrefix: String = TurnTimelineCacheKey.textKey("markdown-body", markdown),
    linkColor: Color = contentColor,
    fitProse: Boolean = false,
    assistantProse: Boolean = false,
) {
    val displayMarkdown = TurnMarkdownRenderCache.visibleProse(markdown)
    if (LocalActivityDetail.current && remember(displayMarkdown) { isPlainActivityParagraph(displayMarkdown) }) {
        val typography = MaterialTheme.typography.bodyMedium
        val style = if (assistantProse) typography.copy(
            fontFamily = com.remodex.mobile.ui.theme.LocalReplyFont.current ?: AssistantProseFamily,
        ) else typography
        Text(displayMarkdown, modifier = modifier, style = style, color = contentColor)
        return
    }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val isLiveStreaming = LocalEphemeralMarkdownStream.current
    val segments = remember(displayMarkdown, isLiveStreaming) {
        TurnMarkdownRenderCache.fenceSegments(displayMarkdown, allowUnclosedFence = isLiveStreaming)
    }
    val dispatchRepoDiff = LocalOpenRepoDiffForMarkdownLink.current
    val threadProjectRoot = LocalThreadGitProjectRoot.current
    var videoPreview by remember(keyPrefix, threadProjectRoot) { mutableStateOf<String?>(null) }
    videoPreview?.let { ConversationVideoPlayer(it, threadProjectRoot, onDismiss = { videoPreview = null }) }
    var interactivePreview by remember(keyPrefix, threadProjectRoot) { mutableStateOf<InteractivePageReference?>(null) }
    interactivePreview?.let { InteractivePageDialog(it, threadProjectRoot) { interactivePreview = null } }
    val defaultUriHandler = LocalUriHandler.current
    val openConversation = LocalOpenConversationLink.current
    val openLocalhost = LocalOpenLocalhostPreview.current
    val confirmExternalLink = LocalConfirmExternalLink.current
    val repoFileMarkdownUriHandler =
        remember(dispatchRepoDiff, defaultUriHandler, openConversation, openLocalhost, confirmExternalLink, threadProjectRoot, keyPrefix) {
            object : UriHandler {
                override fun openUri(uri: String) {
                    val trimmed = uri.trim()
                    if (trimmed.startsWith("conversation://", true) || trimmed.startsWith("codex://threads/", true)) {
                        openConversation(trimmed)
                        return
                    }
                    if (isLocalhostPreviewUrl(trimmed) && openLocalhost != null) {
                        openLocalhost(trimmed)
                        return
                    }
                    if (com.remodex.mobile.core.model.ConversationMediaType.isVideo(trimmed)) {
                        videoPreview = trimmed
                    } else if (RepoMarkdownFileLink.previewPath(trimmed) != null) {
                        dispatchRepoDiff(trimmed, threadProjectRoot)
                    } else if (MarkdownUrlPolicy.isAllowedLink(trimmed)) {
                        if (confirmExternalLink != null) {
                            confirmExternalLink(trimmed)
                        } else {
                            runCatching { defaultUriHandler.openUri(trimmed) }
                        }
                    }
                }
            }
        }

    Column(
        modifier = if (fitProse) modifier else modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        segments.forEachIndexed { index, segment ->
            when (segment) {
                is MarkdownFenceSegment.Text -> {
                    if (isLiveStreaming) {
                        val (settledBlocks, activeTail) = remember(segment.markdown) {
                            splitStableMarkdownPrefix(segment.markdown)
                        }
                        settledBlocks.forEachIndexed { blockIdx, blockText ->
                            CompositionLocalProvider(LocalEphemeralMarkdownStream provides false) {
                                MarkdownTextChunk(
                                    text = blockText,
                                    contentColor = contentColor,
                                    linkColor = linkColor,
                                    fitProse = fitProse,
                                    assistantProse = assistantProse,
                                    uriHandler = repoFileMarkdownUriHandler,
                                    expansionKey = "$keyPrefix-settled-$index-$blockIdx",
                                    onCopyCode = { copied ->
                                        scope.launch {
                                            clipboard.setClipEntry(ClipData.newPlainText("code", copied).toClipEntry())
                                        }
                                    },
                                )
                            }
                        }
                        if (activeTail.isNotBlank()) {
                            MarkdownTextChunk(
                                text = activeTail,
                                contentColor = contentColor,
                                linkColor = linkColor,
                                fitProse = fitProse,
                                assistantProse = assistantProse,
                                uriHandler = repoFileMarkdownUriHandler,
                                expansionKey = "$keyPrefix-live-$index",
                                onCopyCode = { copied ->
                                    scope.launch {
                                        clipboard.setClipEntry(ClipData.newPlainText("code", copied).toClipEntry())
                                    }
                                },
                            )
                        }
                    } else {
                        MarkdownTextChunk(
                            text = segment.markdown,
                            contentColor = contentColor,
                            linkColor = linkColor,
                            fitProse = fitProse,
                            assistantProse = assistantProse,
                            uriHandler = repoFileMarkdownUriHandler,
                            expansionKey = "$keyPrefix-inline-code-$index",
                            onCopyCode = { copied ->
                                scope.launch {
                                    clipboard.setClipEntry(ClipData.newPlainText("code", copied).toClipEntry())
                                }
                            },
                        )
                    }
                }
                is MarkdownFenceSegment.Alert -> {
                    GitHubAlertCard(
                        kind = segment.kind,
                        bodyMarkdown = segment.bodyMarkdown,
                        keyPrefix = "$keyPrefix-alert-$index",
                        linkColor = linkColor,
                        assistantProse = assistantProse,
                    )
                }
                is MarkdownFenceSegment.Details -> {
                    MarkdownDetailsCard(
                        summary = segment.summary,
                        bodyMarkdown = segment.bodyMarkdown,
                        expansionKey = "$keyPrefix-details-$index",
                        contentColor = contentColor,
                        linkColor = linkColor,
                        assistantProse = assistantProse,
                    )
                }
                is MarkdownFenceSegment.Carousel -> {
                    val attachments = remember(segment.imageLinks) {
                        segment.imageLinks.mapIndexed { slideIdx, link ->
                            CodexImageAttachment(
                                id = "carousel-$slideIdx-$link",
                                thumbnailBase64JPEG = "",
                                sourceURL = link,
                            )
                        }
                    }
                    ConversationImageAlbum(attachments)
                }
                is MarkdownFenceSegment.Interactive -> {
                    InteractivePageCard(segment.reference) { interactivePreview = segment.reference }
                }
                is MarkdownFenceSegment.Plugin -> {
                    PluginCard(segment.reference) { name ->
                        scope.launch { clipboard.setClipEntry(ClipData.newPlainText("plugin", name).toClipEntry()) }
                    }
                }
                is MarkdownFenceSegment.MathBlock -> {
                    MathFormulaBlockCard(
                        latex = segment.latex,
                        onCopy = { formula ->
                            scope.launch {
                                clipboard.setClipEntry(ClipData.newPlainText("latex", formula).toClipEntry())
                            }
                        },
                    )
                }
                is MarkdownFenceSegment.Code -> {
                    CodeBlockCard(
                        raw = segment.code,
                        language = segment.language,
                        expansionKey = "$keyPrefix-code-$index",
                        isStreaming = segment.isStreaming,
                        onCopy = { text ->
                            scope.launch {
                                clipboard.setClipEntry(ClipData.newPlainText("code", text).toClipEntry())
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownTextChunk(
    text: String,
    contentColor: Color,
    linkColor: Color,
    fitProse: Boolean,
    assistantProse: Boolean,
    uriHandler: UriHandler,
    expansionKey: String,
    onCopyCode: (String) -> Unit,
) {
    val preparedText = remember(text) { LatexMathRenderer.preprocessInlineMathInMarkdown(text) }
    val state = rememberCachedMarkdown(preparedText)
    val typography = MaterialTheme.typography
    val replyFont = com.remodex.mobile.ui.theme.LocalReplyFont.current ?: AssistantProseFamily
    val bodyStyle = if (assistantProse) typography.bodyMedium.copy(fontFamily = replyFont) else typography.bodyMedium
    val titleStyle = if (assistantProse) typography.titleMedium.copy(fontFamily = replyFont) else typography.titleMedium
    val isDark = !isAgentLightChrome()
    val inlineCodeBg = if (isDark) {
        MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)
    }
    CompositionLocalProvider(LocalUriHandler provides uriHandler) {
        Markdown(
            state = state,
            error = { Text(preparedText, style = bodyStyle, color = contentColor) },
            imageTransformer = ConversationMarkdownImages,
            modifier = if (fitProse) Modifier else Modifier.fillMaxWidth(),
            colors = markdownColor(
                text = contentColor,
                inlineCodeBackground = inlineCodeBg,
                codeBackground = MaterialTheme.colorScheme.surfaceContainerLow,
                dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            ),
            typography =
                markdownTypography(
                    h1 =
                        titleStyle.copy(
                            fontSize = 17.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    h2 =
                        titleStyle.copy(
                            fontSize = 16.sp,
                            lineHeight = 21.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    h3 =
                        bodyStyle.copy(
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    h4 = bodyStyle.copy(fontWeight = FontWeight.SemiBold),
                    h5 = bodyStyle.copy(fontWeight = FontWeight.Medium),
                    h6 = bodyStyle.copy(fontWeight = FontWeight.Medium),
                    text = bodyStyle,
                    paragraph = bodyStyle,
                    ordered = bodyStyle,
                    bullet = bodyStyle,
                    list = bodyStyle,
                    table = bodyStyle,
                    code = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFontFamily),
                    inlineCode = bodyStyle.copy(fontFamily = CodeFontFamily),
                    quote = bodyStyle,
                    textLink =
                        TextLinkStyles(
                            style =
                                bodyStyle
                                    .copy(
                                        color = linkColor,
                                        fontWeight = FontWeight.SemiBold,
                                        textDecoration = TextDecoration.Underline,
                                    )
                                    .toSpanStyle(),
                        ),
                ),
            components =
                markdownComponents(
                    paragraph = { model -> ConversationImageParagraph(model) },
                    image = { model -> MarkdownImageAlbumCard(model) },
                    table = { model -> ConversationMarkdownTable(model) },
                    codeFence = { model ->
                        val parsed = remember(model.node, model.content) {
                            extractFencedCodeFromSlice(
                                model.content.substring(
                                    model.node.startOffset.coerceIn(0, model.content.length),
                                    model.node.endOffset.coerceIn(0, model.content.length),
                                ),
                            )
                        }
                        CodeBlockCard(
                            raw = parsed.second,
                            language = parsed.first,
                            expansionKey = "$expansionKey-fence-${model.node.startOffset}",
                            onCopy = onCopyCode,
                        )
                    },
                    codeBlock = { model ->
                        CodeBlockCard(
                            raw = remember(model.node, model.content) {
                                val block = model.content.substring(model.node.startOffset, model.node.endOffset)
                                block.lineSequence().joinToString("\n") { line ->
                                    if (line.startsWith("\t")) line.drop(1) else line.removePrefix("    ")
                                }.trimEnd('\n', '\r')
                            },
                            language = null,
                            expansionKey = "$expansionKey-block-${model.node.startOffset}",
                            onCopy = onCopyCode,
                        )
                    },
                ),
        )
    }
}

@Composable
private fun GitHubAlertCard(
    kind: MarkdownAlertKind,
    bodyMarkdown: String,
    keyPrefix: String,
    linkColor: Color,
    assistantProse: Boolean,
) {
    val isDark = !isAgentLightChrome()
    val (accent, icon, labelRes) = when (kind) {
        MarkdownAlertKind.Note -> Triple(
            if (isDark) Color(0xFF64B5F6) else Color(0xFF1565C0),
            Icons.Outlined.Info,
            R.string.markdown_alert_note,
        )
        MarkdownAlertKind.Tip -> Triple(
            if (isDark) Color(0xFF81C784) else Color(0xFF2E7D32),
            Icons.Outlined.Lightbulb,
            R.string.markdown_alert_tip,
        )
        MarkdownAlertKind.Important -> Triple(
            if (isDark) Color(0xFFBA68C8) else Color(0xFF6A1B9A),
            Icons.Outlined.Campaign,
            R.string.markdown_alert_important,
        )
        MarkdownAlertKind.Warning -> Triple(
            if (isDark) Color(0xFFFFB74D) else Color(0xFFEF6C00),
            Icons.Outlined.WarningAmber,
            R.string.markdown_alert_warning,
        )
        MarkdownAlertKind.Caution -> Triple(
            MaterialTheme.colorScheme.error,
            Icons.Outlined.ErrorOutline,
            R.string.markdown_alert_caution,
        )
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = if (isDark) 0.12f else 0.08f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.30f)),
    ) {
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(accent),
            )
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                    )
                }
                TurnMarkdownBody(
                    markdown = bodyMarkdown,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    keyPrefix = "$keyPrefix-body",
                    linkColor = linkColor,
                    assistantProse = assistantProse,
                )
            }
        }
    }
}

@Composable
private fun MarkdownDetailsCard(
    summary: String?,
    bodyMarkdown: String,
    expansionKey: String,
    contentColor: Color,
    linkColor: Color,
    assistantProse: Boolean,
) {
    var expanded by rememberSaveable(expansionKey) { mutableStateOf(false) }
    val title = summary?.takeIf { it.isNotBlank() } ?: stringResource(R.string.markdown_details_default_summary)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            AnimatedVisibility(visible = expanded && bodyMarkdown.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                ) {
                    TurnMarkdownBody(
                        markdown = bodyMarkdown,
                        contentColor = contentColor,
                        keyPrefix = "$expansionKey-body",
                        linkColor = linkColor,
                        assistantProse = assistantProse,
                    )
                }
            }
        }
    }
}

internal object MarkdownUrlPolicy {
    private val allowedLinkSchemes = setOf("http", "https", "mailto")

    fun isAllowedLink(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        val scheme = runCatching { URI(trimmed).scheme?.lowercase() }.getOrNull()
        return scheme != null && scheme in allowedLinkSchemes
    }
}

internal sealed interface MarkdownFenceSegment {
    data class Text(val markdown: String) : MarkdownFenceSegment

    data class Plugin(val reference: PluginReference) : MarkdownFenceSegment

    data class Interactive(val reference: InteractivePageReference) : MarkdownFenceSegment

    data class Alert(
        val kind: MarkdownAlertKind,
        val bodyMarkdown: String,
    ) : MarkdownFenceSegment

    data class Details(
        val summary: String?,
        val bodyMarkdown: String,
    ) : MarkdownFenceSegment

    data class Carousel(
        val imageLinks: List<String>,
    ) : MarkdownFenceSegment

    data class MathBlock(
        val latex: String,
    ) : MarkdownFenceSegment

    data class Code(
        val code: String,
        val language: String?,
        val isStreaming: Boolean = false,
    ) : MarkdownFenceSegment
}

internal object MarkdownFenceSegmentParser {
    fun parse(markdown: String, allowUnclosedFence: Boolean = false): List<MarkdownFenceSegment> {
        if (markdown.isBlank()) return emptyList()

        val lines = markdown.split('\n')
        val segments = mutableListOf<MarkdownFenceSegment>()
        val textBuffer = mutableListOf<String>()
        val codeBuffer = mutableListOf<String>()
        var activeFence: MarkdownFence? = null

        fun flushText() {
            val text = textBuffer.joinToString("\n").trimEnd()
            if (text.isNotBlank()) {
                segments += MarkdownFenceSegment.Text(text)
            }
            textBuffer.clear()
        }

        fun flushCode(fence: MarkdownFence, isStreaming: Boolean = false) {
            val code = codeBuffer.joinToString("\n")
            if (!isStreaming && fence.language.equals("carousel", ignoreCase = true)) {
                val rawFence = buildString {
                    append(fence.openingLine).append('\n')
                    append(code).append('\n')
                    append(fence.markerChar.toString().repeat(fence.markerLength))
                }
                val carouselLinks = markdownCarousel(rawFence)
                if (carouselLinks != null) {
                    segments += MarkdownFenceSegment.Carousel(carouselLinks)
                    codeBuffer.clear()
                    return
                }
            }
            if (code.isNotBlank() || isStreaming) {
                segments += MarkdownFenceSegment.Code(code = code, language = fence.language, isStreaming = isStreaming)
            }
            codeBuffer.clear()
        }

        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trimStart()
            val leadingSpaces = line.length - trimmed.length
            val fence = activeFence
            if (fence == null) {
                val opening = if (leadingSpaces < 4 && !line.startsWith('\t')) parseOpeningFence(trimmed) else null
                if (opening == null) {
                    if (leadingSpaces < 4 && !line.startsWith('\t')) {
                        val alert = tryExtractGitHubAlert(lines, index)
                        if (alert != null) {
                            flushText()
                            segments += alert.first
                            index = alert.second
                            continue
                        }
                        val details = tryExtractDetailsBlock(lines, index)
                        if (details != null) {
                            flushText()
                            segments += details.first
                            index = details.second
                            continue
                        }
                        val mathBlock = tryExtractMathBlock(lines, index)
                        if (mathBlock != null) {
                            flushText()
                            segments += mathBlock.first
                            index = mathBlock.second
                            continue
                        }
                    }
                    val block = if (trimmed.startsWith("<plugin-card", ignoreCase = true)) {
                        if (line.startsWith("    ") || line.startsWith('\t')) null
                        else PluginReference.parse(trimmed)?.let { MarkdownFenceSegment.Plugin(it) }
                    } else {
                        InteractivePageReference.parse(line)?.let { MarkdownFenceSegment.Interactive(it) }
                    }
                    if (block != null) {
                        flushText()
                        segments += block
                    } else textBuffer += line
                } else {
                    flushText()
                    activeFence = opening
                }
            } else if (leadingSpaces < 4 && !line.startsWith('\t') && isClosingFence(trimmed, fence)) {
                flushCode(fence, isStreaming = false)
                activeFence = null
            } else {
                codeBuffer += line
            }
            index++
        }

        val danglingFence = activeFence
        if (danglingFence != null) {
            if (allowUnclosedFence) {
                flushCode(danglingFence, isStreaming = true)
            } else {
                textBuffer += danglingFence.openingLine
                textBuffer += codeBuffer
                codeBuffer.clear()
            }
        }
        flushText()

        return segments.ifEmpty { listOf(MarkdownFenceSegment.Text(markdown)) }
    }

    /** Keep the closing fence when the chat's prose line limit falls inside a complete block. */
    fun closingFenceAtLimit(text: String, limit: Int): Int? {
        var fence: MarkdownFence? = null
        var offset = 0
        for ((index, line) in text.lineSequence().withIndex()) {
            val current = fence
            if (current == null) {
                fence = parseOpeningFence(line.trimStart())
            } else if (isClosingFence(line.trimStart(), current)) {
                if (index >= limit) return offset + line.length
                fence = null
            }
            if (index + 1 >= limit && fence == null) return null
            offset += line.length
            if (text.startsWith("\r\n", offset)) offset += 2 else offset++
        }
        return null
    }

    private data class MarkdownFence(
        val markerChar: Char,
        val markerLength: Int,
        val language: String?,
        val openingLine: String,
    )

    private fun parseOpeningFence(trimmedLine: String): MarkdownFence? {
        val markerChar =
            when {
                trimmedLine.startsWith("```") -> '`'
                trimmedLine.startsWith("~~~") -> '~'
                else -> return null
            }
        val markerLength = trimmedLine.takeWhile { it == markerChar }.length
        if (markerLength < 3) return null
        val trailing = trimmedLine.drop(markerLength).trim()
        if (markerChar in trailing) return null
        val language =
            trailing
                .substringBefore(' ')
                .trim()
                .takeIf { it.isNotEmpty() }
        return MarkdownFence(
            markerChar = markerChar,
            markerLength = markerLength,
            language = language,
            openingLine = trimmedLine,
        )
    }

    private fun isClosingFence(
        trimmedLine: String,
        fence: MarkdownFence,
    ): Boolean {
        if (!trimmedLine.startsWith(fence.markerChar.toString().repeat(fence.markerLength))) return false
        val markerRun = trimmedLine.takeWhile { it == fence.markerChar }
        return markerRun.length >= fence.markerLength && trimmedLine.drop(markerRun.length).isBlank()
    }
}

/**
 * Extracts `(language, codeBody)` from a raw fenced code slice (including indented list/blockquote fences
 * handed to mikepenz's `codeFence` component), stripping fence markers and common list/blockquote prefixes.
 */
internal fun extractFencedCodeFromSlice(rawSlice: String): Pair<String?, String> {
    val lines = rawSlice.replace("\r\n", "\n").split('\n')
    if (lines.isEmpty()) return null to ""
    val firstTrimmed = lines.first().trimStart().removePrefix(">").trimStart()
    val markerChar = when {
        firstTrimmed.startsWith("```") -> '`'
        firstTrimmed.startsWith("~~~") -> '~'
        else -> null
    }
    if (markerChar == null) return null to rawSlice.trimEnd('\n', '\r')
    val markerLen = firstTrimmed.takeWhile { it == markerChar }.length
    val info = firstTrimmed.drop(markerLen).trim().substringBefore(' ').trim().takeIf { it.isNotEmpty() }
    val rawIndent = lines.first().takeWhile { it == ' ' || it == '\t' || it == '>' }.length
    val bodyLines = lines.drop(1).let { tail ->
        val lastTrimmed = tail.lastOrNull()?.trimStart()?.removePrefix(">")?.trimStart().orEmpty()
        val lastRun = lastTrimmed.takeWhile { it == markerChar }.length
        if (lastRun >= markerLen && lastTrimmed.drop(lastRun).isBlank()) tail.dropLast(1) else tail
    }.map { line ->
        var cleaned = line
        var removed = 0
        while (removed < rawIndent && cleaned.isNotEmpty() && (cleaned[0] == ' ' || cleaned[0] == '\t' || cleaned[0] == '>')) {
            cleaned = cleaned.drop(1)
            removed++
        }
        cleaned
    }
    return info to bodyLines.joinToString("\n").trimEnd('\n', '\r')
}
