package com.remodex.mobile.ui.draft

import com.remodex.mobile.core.model.CodexModelOption
import com.remodex.mobile.core.model.CodexReasoningEffortOption
import com.remodex.mobile.core.model.CodexServiceTier
import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.GitChangedFile
import com.remodex.mobile.core.model.GitRepoSyncResult
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NewChatDraftLogicTest {
    @Test
    fun gitActionsEnabled_onlyWhenProjectSelectedAndConnected() {
        assertFalse(NewChatDraftLogic.gitActionsEnabled(projectPath = null, isConnected = true))
        assertFalse(NewChatDraftLogic.gitActionsEnabled(projectPath = "/repo", isConnected = false))
        assertTrue(NewChatDraftLogic.gitActionsEnabled(projectPath = "/repo", isConnected = true))
    }

    @Test
    fun resolveReasoningEffortOnModelSwitch_preservesSupportedEffortOrFallsBackToModelDefault() {
        val models = listOf(
            CodexModelOption(
                id = "gpt-5.4",
                model = "gpt-5.4",
                displayName = "GPT-5.4",
                description = "",
                isDefault = true,
                supportedReasoningEfforts = listOf(
                    CodexReasoningEffortOption("low", ""),
                    CodexReasoningEffortOption("medium", ""),
                    CodexReasoningEffortOption("high", ""),
                    CodexReasoningEffortOption("xhigh", ""),
                ),
                defaultReasoningEffort = "medium",
            ),
            CodexModelOption(
                id = "o4-mini",
                model = "o4-mini",
                displayName = "o4-mini",
                description = "",
                isDefault = false,
                supportedReasoningEfforts = listOf(
                    CodexReasoningEffortOption("low", ""),
                    CodexReasoningEffortOption("high", ""),
                ),
                defaultReasoningEffort = "high",
            ),
        )
        // Supported effort is preserved across model switches.
        assertEquals("high", NewChatDraftLogic.resolveReasoningEffortOnModelSwitch("o4-mini", "high", models))
        // Unsupported effort falls back to the target model's default effort instead of wiping to null/Auto.
        assertEquals("high", NewChatDraftLogic.resolveReasoningEffortOnModelSwitch("o4-mini", "xhigh", models))
        // Switching to Antigravity clears Codex-only effort override.
        assertEquals(null, NewChatDraftLogic.resolveReasoningEffortOnModelSwitch("antigravity/gemini-4-neon-high", "high", models))
    }

    @Test
    fun gitStatusSummary_describesBranchChangesAndSyncState() {
        val status =
            GitRepoSyncResult(
                repoRoot = "/repo",
                currentBranch = "main",
                trackingBranch = "origin/main",
                isDirty = true,
                aheadCount = 1,
                behindCount = 2,
                localOnlyCommitCount = 0,
                state = "diverged",
                canPush = true,
                isPublishedToRemote = true,
                files =
                    listOf(
                        GitChangedFile(path = "a.kt", status = "modified"),
                        GitChangedFile(path = "b.kt", status = "added"),
                    ),
                repoDiffTotals = null,
            )

        assertEquals("main - 2 changed files - 1 ahead, 2 behind", NewChatDraftLogic.gitStatusSummary(status))
    }

    @Test
    fun gitStatusSummary_reportsNonRepository() {
        val status =
            GitRepoSyncResult(
                repoRoot = null,
                currentBranch = null,
                trackingBranch = null,
                isDirty = false,
                aheadCount = 0,
                behindCount = 0,
                localOnlyCommitCount = 0,
                state = "not_repo",
                canPush = false,
                isPublishedToRemote = false,
                files = emptyList(),
                repoDiffTotals = null,
                isRepo = false,
            )

        assertEquals("No Git repository found.", NewChatDraftLogic.gitStatusSummary(status))
    }

    @Test
    fun resolveInitialDefaults_prefersExplicitThenActiveSessionThenLastUsedThenRecent() {
        val tOlder = CodexThread(
            id = "codex-1",
            cwd = "/data/projects/older",
            model = "gpt-5.3-codex",
            reasoningEffort = "medium",
            updatedAt = Instant.parse("2026-12-28T10:00:00Z"),
        )
        val tActiveAgy = CodexThread(
            id = "antigravity:desktop:abc",
            cwd = "/data/projects/xdd/xdd-remodex",
            model = "antigravity/gemini-4-neon-high",
            updatedAt = Instant.parse("2026-12-29T01:00:00Z"),
        )
        val tNewest = CodexThread(
            id = "codex-2",
            cwd = "/data/codex-runtime/horon",
            model = "gpt-5.4",
            reasoningEffort = "xhigh",
            updatedAt = Instant.parse("2026-12-29T03:00:00Z"),
        )
        val threads = listOf(tOlder, tActiveAgy, tNewest)

        // 1. Explicit route workspace always wins.
        val explicit = NewChatDraftLogic.resolveInitialDefaults(
            preferredProjectPath = "/data/projects/explicit",
            activeThreadId = tActiveAgy.id,
            threads = threads,
            repoSelectedModelId = "gpt-5.4",
            repoSelectedEffort = "high",
            repoSelectedTier = CodexServiceTier.fast,
            lastUsed = NewChatLastUsedSnapshot("/data/projects/last"),
        )
        assertEquals("/data/projects/explicit", explicit.projectPath)
        assertEquals(NewChatWorkspaceOrigin.ExplicitRoute, explicit.workspaceOrigin)

        // 2. Currently open active session wins over lastUsed and newer background threads,
        //    and aligns model provider with the active AGY session when repoSelectedModelId was stale Codex!
        val fromActive = NewChatDraftLogic.resolveInitialDefaults(
            preferredProjectPath = null,
            activeThreadId = tActiveAgy.id,
            threads = threads,
            repoSelectedModelId = "gpt-5.4",
            repoSelectedEffort = "high",
            repoSelectedTier = CodexServiceTier.fast,
            lastUsed = NewChatLastUsedSnapshot("/data/projects/last"),
        )
        assertEquals("/data/projects/xdd/xdd-remodex", fromActive.projectPath)
        assertEquals(NewChatWorkspaceOrigin.ActiveThread, fromActive.workspaceOrigin)
        assertEquals("antigravity/gemini-4-neon-high", fromActive.modelId)
        assertEquals(null, fromActive.reasoningEffort)
        assertEquals(null, fromActive.serviceTier)

        // 3. When no active project thread is open, falls back to last-used New Chat snapshot.
        val fromLastUsed = NewChatDraftLogic.resolveInitialDefaults(
            preferredProjectPath = null,
            activeThreadId = null,
            threads = threads,
            repoSelectedModelId = null,
            repoSelectedEffort = null,
            repoSelectedTier = null,
            lastUsed = NewChatLastUsedSnapshot(
                projectPath = "/data/projects/last-used",
                modelId = "gpt-5.4",
                reasoningEffort = "xhigh",
                serviceTier = "fast",
            ),
        )
        assertEquals("/data/projects/last-used", fromLastUsed.projectPath)
        assertEquals(NewChatWorkspaceOrigin.LastUsed, fromLastUsed.workspaceOrigin)
        assertEquals("gpt-5.4", fromLastUsed.modelId)
        assertEquals("xhigh", fromLastUsed.reasoningEffort)
        assertEquals(CodexServiceTier.fast, fromLastUsed.serviceTier)

        // 4. When neither active thread nor lastUsed exists, picks the most recently updated project thread.
        val fromRecent = NewChatDraftLogic.resolveInitialDefaults(
            preferredProjectPath = null,
            activeThreadId = null,
            threads = threads,
            repoSelectedModelId = null,
            repoSelectedEffort = null,
            repoSelectedTier = null,
            lastUsed = null,
        )
        assertEquals("/data/codex-runtime/horon", fromRecent.projectPath)
        assertEquals(NewChatWorkspaceOrigin.RecentThread, fromRecent.workspaceOrigin)
        assertEquals("gpt-5.4", fromRecent.modelId)

        // 5. Respects explicit previous "No project" choice when there is no active project thread.
        val explicitNoProject = NewChatDraftLogic.resolveInitialDefaults(
            preferredProjectPath = null,
            activeThreadId = null,
            threads = threads,
            repoSelectedModelId = "gpt-5.4",
            repoSelectedEffort = "high",
            repoSelectedTier = null,
            lastUsed = NewChatLastUsedSnapshot(projectPath = null, explicitlyChoseNoProject = true),
        )
        assertEquals(null, explicitNoProject.projectPath)
        assertEquals(NewChatWorkspaceOrigin.None, explicitNoProject.workspaceOrigin)
    }
}
