package com.remodex.mobile.ui.turn

import com.mikepenz.markdown.model.State
import kotlinx.coroutines.test.runTest
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import kotlin.test.*

class MarkdownFilePreviewTest {
    @Test fun recognizesBridgePlainTextAndArchiveNames() {
        assertTrue(isMarkdownFile("README.MD", "text/plain"))
        assertTrue(isMarkdownFile("笔记.MarkDown", "application/octet-stream"))
        assertTrue(isMarkdownFile("docs/说明.md"))
        assertTrue(isMarkdownFile("no-extension", "Text/Markdown; charset=utf-8"))
        assertTrue(isMarkdownFile("no-extension", "text/x-markdown"))
        assertFalse(isMarkdownFile("report.md.txt", "text/plain"))
        assertFalse(isMarkdownFile("README.mdx"))
        assertFalse(isMarkdownFile("md"))
    }

    @Test fun rendersBomAndWindowsNewlinesWithoutChatRewritingOrCaching() = runTest {
        val body = "# 项目说明\n\n- **文件**\n\n|列|值|\n|---|---|\n|A|B|\n\n```sh\necho ok\n```\n"
        val parsed = assertIs<State.Success>(parseMarkdownPage("\uFEFF" + body.replace("\n", "\r\n")))
        assertEquals(body, parsed.content)
        val blocks = parsed.node.children.map { it.type }
        assertTrue(MarkdownElementTypes.ATX_1 in blocks)
        assertTrue(MarkdownElementTypes.UNORDERED_LIST in blocks)
        assertTrue(GFMElementTypes.TABLE in blocks)
        assertTrue(MarkdownElementTypes.CODE_FENCE in blocks)
        assertNull(timelineMarkdownCache.peek(body))
    }
}
