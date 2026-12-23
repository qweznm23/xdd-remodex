package com.remodex.mobile.ui.turn

import android.content.ClipData
import android.text.format.Formatter
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.toClipEntry
import com.remodex.mobile.ui.theme.isAgentLightChrome
import kotlinx.coroutines.launch
import com.mikepenz.markdown.model.ImageData
import com.mikepenz.markdown.model.ImageTransformer
import com.remodex.mobile.core.model.CodexImageAttachment
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.compose.LazyMarkdownSuccess
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.State
import com.remodex.mobile.R
import com.remodex.mobile.services.WorkspaceFileInfo
import com.remodex.mobile.services.recordFileTransferError
import com.remodex.mobile.ui.theme.RemodexDropdownMenu
import com.remodex.mobile.ui.theme.CodeFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun isMarkdownFile(name: String, mimeType: String? = null): Boolean =
    name.endsWith(".md", true) || name.endsWith(".markdown", true) ||
        when (mimeType?.substringBefore(';')?.trim()?.lowercase()) {
            "text/markdown", "text/x-markdown" -> true
            else -> false
        }

// Keep the original bytes/text for downloads and source view. Do not process chat directives.
internal suspend fun parseMarkdownPage(source: String): State {
    val text = source.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    val result = parseEphemeralMarkdown(text)
    if (result !is State.Success || "![" !in text || "]:" !in text) return result
    return resolveDocumentImages(result)?.let { parseEphemeralMarkdown(it) } ?: result
}

@Composable
internal fun MarkdownFileTitle(name: String, file: WorkspaceFileInfo?, modifier: Modifier = Modifier) {
    var expanded by remember(file) { mutableStateOf(false) }
    Box(modifier) {
        TextButton(
            onClick = { expanded = true },
            enabled = file != null,
            contentPadding = PaddingValues(horizontal = 8.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        ) {
            Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Outlined.KeyboardArrowDown, stringResource(R.string.file_markdown_details), Modifier.size(20.dp))
        }
        if (file != null) RemodexDropdownMenu(expanded, onDismissRequest = { expanded = false }, panelWidth = 292.dp) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.file_markdown_details), style = MaterialTheme.typography.titleSmall)
                SelectionContainer {
                    Text(file.path, style = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFontFamily))
                }
                Text(Formatter.formatFileSize(LocalContext.current, file.byteLength),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun MarkdownViewToggle(source: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(stringResource(if (source) R.string.file_markdown_preview else R.string.file_markdown_source))
    }
}

private class DocumentImages(private val references: MarkdownFileReferences?) : ImageTransformer {
    @Composable
    override fun transform(link: String): ImageData {
        val source = remember(references, link) { references?.image(link) }
        return if (source != null) ConversationMarkdownImages.transform(source)
        else ImageData(painter = rememberVectorPainter(Icons.Default.BrokenImage),
            contentDescription = stringResource(R.string.conversation_image_failed))
    }
}

@Composable
internal fun MarkdownFilePreview(
    content: String,
    path: String,
    stage: String,
    source: Boolean,
    references: MarkdownFileReferences? = null,
    preparsedState: State? = null,
    onOpenFile: (WorkspaceTextFilePreviewRequest) -> Unit = {},
) {
    val context = LocalContext.current
    val asyncState by produceState<State>(preparsedState ?: State.Loading(), content, preparsedState) {
        if (preparsedState != null) {
            value = preparsedState
            return@produceState
        }
        val parsed = withContext(Dispatchers.Default) { parseMarkdownPage(content) }
        if (parsed is State.Error) {
            withContext(Dispatchers.IO) { recordFileTransferError(context, stage, path, 0, parsed.result) }
        }
        value = parsed
    }
    val state = preparsedState ?: asyncState
    val defaultHandler = LocalUriHandler.current
    val openLocalhost = LocalOpenLocalhostPreview.current
    val confirmExternalLink = LocalConfirmExternalLink.current
    val images = remember(references) { DocumentImages(references) }
    val openFile by rememberUpdatedState(onOpenFile)
    val links = remember(defaultHandler, openLocalhost, confirmExternalLink, context, path, references) {
        object : UriHandler {
            override fun openUri(uri: String) {
                val trimmed = uri.trim()
                if (isLocalhostPreviewUrl(trimmed) && openLocalhost != null) {
                    openLocalhost(trimmed)
                    return
                }
                if (!MarkdownUrlPolicy.isAllowedLink(trimmed)) {
                    references?.file(trimmed)?.let(openFile)
                    return
                }
                if (confirmExternalLink != null) {
                    confirmExternalLink(trimmed)
                    return
                }
                try {
                    defaultHandler.openUri(trimmed)
                } catch (error: IllegalArgumentException) {
                    recordFileTransferError(context, "markdown_open_link", path, 0, error)
                }
            }
        }
    }
    val styles = MaterialTheme.typography
    val code = styles.bodySmall.copy(fontFamily = CodeFontFamily)
    val sourceScroll = rememberScrollState()
    val savedViews = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val isDark = !isAgentLightChrome()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val highlightedSource = remember(content, isDark, source) {
        if (source || state is State.Error) {
            CodeSyntaxHighlighter.highlight(content, "markdown", isDark)
        } else null
    }
    when {
        source || state is State.Error -> Column(Modifier.fillMaxWidth().padding(12.dp)) {
            if (!source) Text(stringResource(R.string.file_markdown_fallback), color = MaterialTheme.colorScheme.error)
            SelectionContainer {
                Text(
                    text = highlightedSource ?: androidx.compose.ui.text.AnnotatedString(content),
                    modifier = Modifier.fillMaxWidth().verticalScroll(sourceScroll),
                    style = code,
                )
            }
        }
        state is State.Loading -> Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), Alignment.Center) { CircularProgressIndicator() }
        else -> savedViews.SaveableStateProvider("rendered") {
            CompositionLocalProvider(
                LocalUriHandler provides links,
                LocalThreadGitProjectRoot provides references?.cwd,
                LocalOverscrollFactory provides null,
            ) {
                SelectionContainer {
                    Markdown(
                        state = state,
                        imageTransformer = images,
                        modifier = Modifier.fillMaxWidth(),
                        colors = markdownColor(
                            text = MaterialTheme.colorScheme.onSurface,
                            inlineCodeBackground = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.8f),
                        ),
                        typography = markdownTypography(
                            h1 = styles.headlineSmall, h2 = styles.titleLarge, h3 = styles.titleMedium,
                            h4 = styles.titleSmall, h5 = styles.titleSmall, h6 = styles.titleSmall,
                            code = code, inlineCode = styles.bodyMedium.copy(fontFamily = CodeFontFamily),
                            textLink = TextLinkStyles(styles.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.primary,
                                textDecoration = TextDecoration.Underline,
                            ).toSpanStyle()),
                        ),
                        components = markdownComponents(
                            table = { ConversationMarkdownTable(it) },
                            codeFence = { model ->
                                val rawSlice = remember(model.node, model.content) {
                                    model.content.substring(
                                        model.node.startOffset.coerceIn(0, model.content.length),
                                        model.node.endOffset.coerceIn(0, model.content.length),
                                    )
                                }
                                val slides = remember(rawSlice, references) {
                                    markdownCarousel(rawSlice)?.map { link ->
                                        val src = references?.image(link) ?: return@remember null
                                        CodexImageAttachment(id = src, thumbnailBase64JPEG = "", sourceURL = src)
                                    }?.distinctBy { it.id }
                                }
                                if (slides != null) {
                                    ConversationImageAlbum(slides)
                                } else {
                                    val parsed = remember(rawSlice) { extractFencedCodeFromSlice(rawSlice) }
                                    CodeBlockCard(
                                        raw = parsed.second,
                                        language = parsed.first,
                                        expansionKey = "$path-$stage-fence-${model.node.startOffset}",
                                        onCopy = { copied ->
                                            scope.launch {
                                                clipboard.setClipEntry(ClipData.newPlainText("code", copied).toClipEntry())
                                            }
                                        },
                                    )
                                }
                            },
                            codeBlock = { model ->
                                val rawBlock = remember(model.node, model.content) {
                                    model.content.substring(
                                        model.node.startOffset.coerceIn(0, model.content.length),
                                        model.node.endOffset.coerceIn(0, model.content.length),
                                    ).lineSequence().joinToString("\n") { line ->
                                        if (line.startsWith("\t")) line.drop(1) else line.removePrefix("    ")
                                    }.trimEnd('\n', '\r')
                                }
                                CodeBlockCard(
                                    raw = rawBlock,
                                    language = null,
                                    expansionKey = "$path-$stage-block-${model.node.startOffset}",
                                    onCopy = { copied ->
                                        scope.launch {
                                            clipboard.setClipEntry(ClipData.newPlainText("code", copied).toClipEntry())
                                        }
                                    },
                                )
                            },
                        ),
                        success = { document, components, modifier ->
                            LazyMarkdownSuccess(document, components, modifier, PaddingValues(12.dp))
                        },
                    )
                }
            }
        }
    }
}
