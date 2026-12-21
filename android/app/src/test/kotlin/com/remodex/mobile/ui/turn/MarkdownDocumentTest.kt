package com.remodex.mobile.ui.turn

import com.mikepenz.markdown.model.State
import kotlinx.coroutines.test.runTest
import org.intellij.markdown.MarkdownElementTypes
import kotlin.test.*

class MarkdownDocumentTest {
    private val doc = MarkdownFileReferences("/work/docs/api/说明.md", "/work", "/src")

    @Test fun antigravityPageUsesTheExistingInteractiveCardAndBoundParent() {
        val path = "/home/user/.gemini/antigravity/brain/thread/gt-sport-mode-preview.html"
        val tag = """<agent-embed src="file://$path"></agent-embed>"""
        val text = "运动模式\n\n$tag\n\n交互文件：[打开](file://$path)"
        val parts = TurnMarkdownRenderCache.fenceSegments(TurnMarkdownRenderCache.visibleProse(text))
        assertEquals(3, parts.size)
        val page = assertIs<MarkdownFenceSegment.Interactive>(parts[1]).reference
        assertEquals(InteractivePageReference(path, "gt-sport-mode-preview"), page)
        assertEquals(path.substringBeforeLast('/'), RepoMarkdownFileLink.previewWorkspaceCwd(page.path))
        assertContains(assertIs<MarkdownFenceSegment.Text>(parts.last()).markdown, "file://$path")
        assertEquals("/tmp/示例 +.htm", InteractivePageReference.parse("<agent-embed src='file:///tmp/示例%20+.htm' />")?.path)
        for (input in listOf("`$tag`", "~~~html\n$tag\n~~~", tag.substringBefore("</"), "Example $tag")) {
            assertTrue(MarkdownFenceSegmentParser.parse(input).none { it is MarkdownFenceSegment.Interactive })
        }
        for (value in listOf("file://host/a.html", "https://host/a.html", "file:///tmp/%2e%2e/a.html",
            "/tmp/a.png", "data:text/html,a", "content://provider/a.html", "file:///tmp/a%00.html")) {
            assertNull(InteractivePageReference.parse("""<agent-embed src="$value"></agent-embed>"""))
        }
    }

    @Test fun resolvesReferencesFromReportedFilePathAndRetainsTheBoundScope() {
        assertEquals("/work/docs/guide.md", doc.file("../guide.md#intro")?.path)
        assertEquals("/work/docs/api/test.html", doc.file("test.html?version=2#top")?.path)
        assertEquals("/src/main/Foo.kt", doc.file("file:///src/main/Foo.kt#L23-L28")?.path)
        assertEquals("/src", doc.file("file:///src/main/Foo.kt#L23")?.cwd)
        assertEquals("/work", doc.file("file:///another/secret.txt")?.cwd)
        for (target in listOf("content://app/data","intent:share","javascript:evil()","//host/pic.png",
            "file://host/file.md", "#heading", "%00.txt", "https://example.com", "broken%xx", "%2f%2fhost/a.png")) {
            assertNull(doc.file(target), target)
        }
    }

    @Test fun documentImageUsesPairedFileLoaderAndNeverAdoptsAnOutsideDirectory() {
        for ((link, expected) in listOf(
            "image.png" to "./docs/api/image.png", "../images/图%201+A.png?raw=true" to "./docs/images/图 1+A.png",
            "file:///work/shot.png" to "./shot.png", "/work/docs/api/scratch/a.jpg" to "./docs/api/scratch/a.jpg",
        )) {
            val image = assertIs<ConversationImageSource.Workspace>(conversationImageSource(assertNotNull(doc.image(link))))
            assertEquals(expected, image.path)
            assertEquals("/work", image.previewCwd(doc.cwd))
        }
        val outside = assertIs<ConversationImageSource.Workspace>(conversationImageSource(assertNotNull(doc.image("/other/shot.png"))))
        assertEquals("/work", outside.previewCwd(doc.cwd))
        assertEquals("https://example.com/shot.png", doc.image("https://example.com/shot.png"))
        assertNull(doc.image("content://provider/shot.png"))
        assertNull(doc.image("http://localhost/private.png"))
    }

    @Test fun onlyCompleteImageCarouselsBecomeGalleriesInOriginalOrder() = runTest {
        val fence = "````carousel\n![一](/work/screens/a.png)\n<!-- slide -->\n![二](./screens/b.png)\n````"
        val state = assertIs<State.Success>(parseMarkdownPage("标题\n\n$fence\n\n正文"))
        val node = state.node.children.single { it.type == MarkdownElementTypes.CODE_FENCE }
        val block = state.content.substring(node.startOffset, node.endOffset)
        assertEquals(listOf("/work/screens/a.png", "./screens/b.png"), markdownCarousel(block))
        assertNull(markdownCarousel(fence.replace("carousel","kotlin")))
        assertNull(markdownCarousel(fence.replace("<!-- slide -->", "a paragraph")))
        assertNull(markdownCarousel(fence.dropLast(1)))
    }

    @Test fun referenceStyleImagesUseDocumentDefinitionsWithoutRewritingCodeOrTextLinks() = runTest {
        val sample = "![图][PIC]\n\n![pic][]\n\n![pic]\n\n`![图][pic]`\n\n[查看][pic]\n\n[pic]: ./b.png"
        val page = assertIs<State.Success>(parseMarkdownPage(sample))
        assertTrue(page.content.startsWith("![图](<./b.png>)\n\n![pic](<./b.png>)\n\n![pic](<./b.png>)"))
        assertContains(page.content, "`![图][pic]`\n\n[查看][pic]")
        val missing = "![图][missing]\n\n[pic]: ./b.png"
        assertEquals(missing, assertIs<State.Success>(parseMarkdownPage(missing)).content)
    }
}
