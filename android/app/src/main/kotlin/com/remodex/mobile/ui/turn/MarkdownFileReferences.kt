package com.remodex.mobile.ui.turn

import com.mikepenz.markdown.model.State
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.Paths

/** These paths describe files on the paired host. Never open them through Android's file provider. */
internal class MarkdownFileReferences(document: String, val cwd: String?, private val projectRoot: String? = null) {
    private val parent = Paths.get(document).parent
    private val scope = cwd?.takeIf { it.startsWith('/') }?.let { Paths.get(it).normalize() }
    private val project = projectRoot?.takeIf { it.startsWith('/') }?.let { Paths.get(it).normalize() }

    fun file(raw: String): WorkspaceTextFilePreviewRequest? {
        val value = raw.trim().removeSurrounding("<", ">")
        val uri = try { URI(value.replace(" ", "%20")) } catch (_: URISyntaxException) { return null }
        if (uri.rawAuthority != null || uri.scheme?.lowercase() !in listOf(null, "file", "sandbox")) return null
        val path = uri.path?.takeIf { it.isNotBlank() && !it.startsWith("//") } ?: return null
        if (path.any { it.code < 32 || it == '\\' } || (uri.scheme != null && !path.startsWith('/'))) return null
        val target = parent?.resolve(path)?.normalize()?.takeIf { it.isAbsolute && it.fileName != null } ?: return null
        // A generated report can cite project sources. Never adopt the target's
        // parent as a new root: the bridge checks containment after realpath.
        val bound = when {
            scope != null && target.startsWith(scope) -> scope
            project != null && target.startsWith(project) -> project
            else -> scope ?: return null
        }
        return WorkspaceTextFilePreviewRequest(target.toString(), bound.toString(), projectRoot = projectRoot)
    }

    fun image(raw: String): String? {
        val link = raw.trim().removeSurrounding("<", ">")
        if (link.startsWith("data:image/", true)) return link
        if (link.startsWith("https://", true) || link.startsWith("http://", true)) {
            return link.takeIf { InteractivePagePolicy.allowedResource(it) }
        }
        val target = file(link) ?: return null
        // Send a relative reference to the existing image loader so it keeps
        // this document's bound cwd for thumbnails, the gallery and downloads.
        val relative = scope?.relativize(Paths.get(target.path))?.toString() ?: return null
        if (relative.isBlank()) return null
        return URI(null, null, "./$relative", null).rawPath.replace("+", "%2B")
    }
}

private val carouselOpening = Regex("""(`{3,}|~{3,})\s*carousel""", RegexOption.IGNORE_CASE)
private val slideImage = Regex("""!\[(?:\\.|[^\]\\])*\]\((.+)\)""")

/** Called only for a parsed fence. Preserve incomplete or mixed-content examples as source. */
internal fun markdownCarousel(block: String): List<String>? {
    val lines = block.trim().lines()
    val fence = carouselOpening.matchEntire(lines.first())?.groupValues?.get(1) ?: return null
    if (lines.size < 3 || lines.last().length < fence.length || lines.last().any { it != fence.first() }) return null
    val links = mutableListOf<String>()
    for (i in 1 until lines.lastIndex) {
        val line = lines[i].trim()
        if (line.isEmpty() || line == "<!-- slide -->") continue
        links += slideImage.matchEntire(line)?.groupValues?.get(1) ?: return null
    }
    return links.takeIf { it.isNotEmpty() }
}

/** The renderer looks for LINK_DESTINATION inside IMAGE, even for ![alt][id].
 * Use its own definition lookup and change only parsed image references, never code samples. */
internal fun resolveDocumentImages(document: State.Success): String? {
    val text = document.content
    val output = StringBuilder()
    var cursor = 0
    // Bound expansion when many references share one large data URI.
    var remaining = 512 * 1024
    fun visit(node: ASTNode) {
        if (node.type != MarkdownElementTypes.IMAGE) {
            node.children.forEach(::visit)
            return
        }
        val reference = node.children.firstOrNull {
            it.type == MarkdownElementTypes.FULL_REFERENCE_LINK || it.type == MarkdownElementTypes.SHORT_REFERENCE_LINK
        } ?: return
        val label = reference.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL } ?: return
        val raw = document.referenceLinkHandler.find(text.substring(label.startOffset, label.endOffset))
        if (raw.isBlank() || raw.length > remaining) return
        val destination = raw.removeSurrounding("<", ">")
        if (destination.any { it == '<' || it == '>' || it == '\\' || it.code < 32 }) return
        val alt = reference.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT } ?: label
        output.append(text, cursor, reference.startOffset)
            .append(text, alt.startOffset, alt.endOffset).append("(<").append(destination).append(">)")
        cursor = reference.endOffset
        remaining -= raw.length
    }
    visit(document.node)
    return if (cursor == 0) null else output.append(text, cursor, text.length).toString()
}
