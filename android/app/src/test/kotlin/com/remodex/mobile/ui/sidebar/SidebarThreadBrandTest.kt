package com.remodex.mobile.ui.sidebar

import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.ui.turn.ModelBrand
import org.junit.Assert.assertEquals
import org.junit.Test

class SidebarThreadBrandTest {
    @Test
    fun `codex threads resolve to OpenAi brand`() {
        val thread = CodexThread(id = "thread-123", model = "gpt-5.4")
        assertEquals(ModelBrand.OpenAi, resolveSidebarThreadBrand(thread))
    }

    @Test
    fun `antigravity threads resolve Gemini or Claude from model or activeMetadata`() {
        val geminiThread = CodexThread(id = "antigravity:desktop:1", model = "antigravity/gemini-4-neon-high")
        assertEquals(ModelBrand.Gemini, resolveSidebarThreadBrand(geminiThread))

        val claudeThread = CodexThread(
            id = "antigravity:desktop:2",
            metadata = mapOf("model" to JSONValue.Str("antigravity/claude-4-sonnet")),
        )
        assertEquals(ModelBrand.Claude, resolveSidebarThreadBrand(claudeThread))

        val liveSwitchedToClaude = resolveSidebarThreadBrand(
            thread = geminiThread,
            activeMetadata = SidebarActiveChatMetadata(model = "antigravity/claude-4-opus"),
            selected = true,
        )
        assertEquals(ModelBrand.Claude, liveSwitchedToClaude)

        // Unselected row must not inherit another active session's metadata model.
        val unselectedStaysGemini = resolveSidebarThreadBrand(
            thread = geminiThread,
            activeMetadata = SidebarActiveChatMetadata(model = "antigravity/claude-4-opus"),
            selected = false,
        )
        assertEquals(ModelBrand.Gemini, unselectedStaysGemini)
    }
}
