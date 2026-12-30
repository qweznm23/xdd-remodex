package com.remodex.mobile.ui.draft

import android.content.Context
import com.remodex.mobile.core.model.CodexModelOption
import com.remodex.mobile.core.model.CodexServiceTier
import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.GitRepoSyncResult
import java.time.Instant

enum class NewChatWorkspaceOrigin {
    ExplicitRoute,
    ActiveThread,
    LastUsed,
    RecentThread,
    None,
}

data class NewChatResolvedDefaults(
    val projectPath: String?,
    val workspaceOrigin: NewChatWorkspaceOrigin,
    val modelId: String?,
    val reasoningEffort: String?,
    val serviceTier: CodexServiceTier?,
)

data class NewChatLastUsedSnapshot(
    val projectPath: String?,
    val explicitlyChoseNoProject: Boolean = false,
    val modelId: String? = null,
    val reasoningEffort: String? = null,
    val serviceTier: String? = null,
)

internal class NewChatLastUsedStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun read(deviceId: String?): NewChatLastUsedSnapshot? {
        val scope = scopeKey(deviceId)
        if (!prefs.contains("${scope}_has_record")) return null
        val path = prefs.getString("${scope}_path", null)?.trim()?.takeIf { it.isNotEmpty() }
        val choseNoProject = prefs.getBoolean("${scope}_no_project", false)
        val modelId = prefs.getString("${scope}_model", null)?.trim()?.takeIf { it.isNotEmpty() }
        val effort = prefs.getString("${scope}_effort", null)?.trim()?.takeIf { it.isNotEmpty() }
        val tier = prefs.getString("${scope}_tier", null)?.trim()?.takeIf { it.isNotEmpty() }
        return NewChatLastUsedSnapshot(
            projectPath = path,
            explicitlyChoseNoProject = choseNoProject,
            modelId = modelId,
            reasoningEffort = effort,
            serviceTier = tier,
        )
    }

    fun write(
        deviceId: String?,
        projectPath: String?,
        modelId: String?,
        reasoningEffort: String?,
        serviceTier: CodexServiceTier?,
    ) {
        val scope = scopeKey(deviceId)
        val normalizedPath = CodexThread.normalizeProjectPath(projectPath)
        prefs.edit()
            .putBoolean("${scope}_has_record", true)
            .putString("${scope}_path", normalizedPath)
            .putBoolean("${scope}_no_project", normalizedPath == null)
            .putString("${scope}_model", modelId)
            .putString("${scope}_effort", reasoningEffort)
            .putString("${scope}_tier", serviceTier?.name)
            .apply()
    }

    private fun scopeKey(deviceId: String?): String =
        deviceId?.trim()?.takeIf { it.isNotEmpty() } ?: "__default__"

    companion object {
        private const val PREFS_NAME = "remodex_new_chat_last_used"
    }
}

object NewChatDraftLogic {
    fun gitActionsEnabled(
        projectPath: String?,
        isConnected: Boolean,
    ): Boolean = !projectPath.isNullOrBlank() && isConnected

    /**
     * Resolves smart defaults for New Chat so opening a new conversation starts ready-to-go:
     * Workspace priority:
     *   1. Explicit route `preferredProjectPath` (e.g. "New chat in this project")
     *   2. Currently open/active conversation's project directory (`activeThread.normalizedProjectPath`)
     *   3. Last-used workspace from previous New Chat on this host (`lastUsed.projectPath`)
     *   4. Most recently active project conversation in `threads`
     *   5. `null` (Free / Quick Chat without project folder)
     *
     * Model & runtime priority:
     *   1. Repository's live selected model/effort/tier (synced with active session)
     *   2. Active thread's model / effort
     *   3. Last-used New Chat model / effort / tier
     *   4. Most recent thread's model
     */
    fun resolveInitialDefaults(
        preferredProjectPath: String?,
        activeThreadId: String?,
        threads: List<CodexThread>,
        repoSelectedModelId: String?,
        repoSelectedEffort: String?,
        repoSelectedTier: CodexServiceTier?,
        lastUsed: NewChatLastUsedSnapshot?,
    ): NewChatResolvedDefaults {
        val explicitPath = CodexThread.normalizeProjectPath(preferredProjectPath)
        val activeThread = activeThreadId?.let { id -> threads.firstOrNull { it.id == id } }
        val activeThreadPath = activeThread?.normalizedProjectPath
        val lastUsedPath = CodexThread.normalizeProjectPath(lastUsed?.projectPath)
        val mostRecentProjectThread = threads
            .filter { it.normalizedProjectPath != null }
            .maxWithOrNull(
                compareBy<CodexThread> { it.recencyAt ?: it.updatedAt ?: it.createdAt ?: Instant.EPOCH }
                    .thenBy { it.id },
            )
        val recentPath = mostRecentProjectThread?.normalizedProjectPath

        val (resolvedPath, origin) = when {
            explicitPath != null -> explicitPath to NewChatWorkspaceOrigin.ExplicitRoute
            activeThreadPath != null -> activeThreadPath to NewChatWorkspaceOrigin.ActiveThread
            lastUsed != null && lastUsedPath != null -> lastUsedPath to NewChatWorkspaceOrigin.LastUsed
            lastUsed != null && lastUsed.explicitlyChoseNoProject -> null to NewChatWorkspaceOrigin.None
            recentPath != null -> recentPath to NewChatWorkspaceOrigin.RecentThread
            else -> null to NewChatWorkspaceOrigin.None
        }

        val mostRecentAnyThread = threads.maxWithOrNull(
            compareBy<CodexThread> { it.recencyAt ?: it.updatedAt ?: it.createdAt ?: Instant.EPOCH }
                .thenBy { it.id },
        )
        val activeThreadAlignedModel = activeThread?.let { t ->
            val threadIsAgy = t.id.startsWith("antigravity:")
            val repoModel = repoSelectedModelId?.trim()?.takeIf { it.isNotEmpty() }
            when {
                repoModel != null && repoModel.startsWith("antigravity/") == threadIsAgy -> repoModel
                !t.model.isNullOrBlank() -> t.model
                else -> repoModel
            }
        }
        val resolvedModelId = activeThreadAlignedModel
            ?: repoSelectedModelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: lastUsed?.modelId
            ?: mostRecentAnyThread?.model?.trim()?.takeIf { it.isNotEmpty() }

        val resolvedIsAgy = resolvedModelId?.startsWith("antigravity/") == true
        val resolvedEffort = if (resolvedIsAgy) {
            null
        } else {
            repoSelectedEffort?.trim()?.takeIf { it.isNotEmpty() }
                ?: activeThread?.reasoningEffort?.trim()?.takeIf { it.isNotEmpty() }
                ?: lastUsed?.reasoningEffort
        }
        val resolvedTier = if (resolvedIsAgy) {
            null
        } else {
            repoSelectedTier
                ?: lastUsed?.serviceTier?.let { name -> CodexServiceTier.entries.firstOrNull { it.name == name } }
        }

        return NewChatResolvedDefaults(
            projectPath = resolvedPath,
            workspaceOrigin = origin,
            modelId = resolvedModelId,
            reasoningEffort = resolvedEffort,
            serviceTier = resolvedTier,
        )
    }

    /**
     * Preserve the user's chosen reasoning effort across Codex model switches whenever the target
     * model also supports that effort, falling back cleanly to the target model's default effort.
     */
    fun resolveReasoningEffortOnModelSwitch(
        targetModelId: String,
        currentEffort: String?,
        availableModels: List<CodexModelOption>,
    ): String? {
        if (targetModelId.startsWith("antigravity/")) return null
        val targetModel = availableModels.firstOrNull { it.id == targetModelId || it.model == targetModelId }
            ?: return currentEffort
        val supported = targetModel.supportedReasoningEfforts.map { it.reasoningEffort }
        if (supported.isEmpty()) return null
        if (currentEffort != null && currentEffort in supported) return currentEffort
        return targetModel.defaultReasoningEffort?.takeIf { it in supported } ?: currentEffort?.takeIf { it in supported }
    }

    fun gitStatusSummary(status: GitRepoSyncResult): String {
        if (!status.isRepo) return "No Git repository found."
        val branch = status.currentBranch?.takeIf { it.isNotBlank() } ?: "detached HEAD"
        val changes =
            when {
                !status.isDirty -> "clean"
                status.files.size == 1 -> "1 changed file"
                else -> "${status.files.size} changed files"
            }
        val sync =
            buildList {
                if (status.aheadCount > 0) add("${status.aheadCount} ahead")
                if (status.behindCount > 0) add("${status.behindCount} behind")
            }.joinToString(", ")
        return listOf(branch, changes, sync)
            .filter { it.isNotBlank() }
            .joinToString(" - ")
    }
}
