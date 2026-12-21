package com.remodex.mobile.ui.turn

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexThreadSyncState
import com.remodex.mobile.data.CodexRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal val LocalOpenConversationLink = staticCompositionLocalOf<(String) -> Unit> { {} }

private const val uuid = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
private val agyLink = Regex("conversation://($uuid)/?", RegexOption.IGNORE_CASE)
private val codexLink = Regex("codex://threads/($uuid)/?", RegexOption.IGNORE_CASE)

internal fun linkedThreadId(uri: String, source: String): String? {
    codexLink.matchEntire(uri)?.let { return it.groupValues[1].lowercase() }
    val id = agyLink.matchEntire(uri)?.groupValues?.get(1)?.lowercase() ?: return null
    val prefix = if (source.startsWith("antigravity:") && !source.startsWith("antigravity:desktop:"))
        "antigravity:" else "antigravity:desktop:"
    return prefix + id
}

internal enum class LinkResult { Opened, Missing, Disconnected, Stale }

internal suspend fun openLinkedThread(repository: CodexRepository, source: String, device: String?, target: String): LinkResult {
    fun stale() = repository.activeThreadId.value != source || repository.currentTrustedMacDeviceId.value != device
    fun listed() = repository.threads.value.any { it.id == target && it.syncState == CodexThreadSyncState.live }
    if (stale()) return LinkResult.Stale
    if (device == null || !repository.isSessionReady.value) return LinkResult.Disconnected
    if (!listed()) repository.refreshThreads()
    if (stale()) return LinkResult.Stale
    if (!repository.isSessionReady.value) return LinkResult.Disconnected
    if (!listed()) return LinkResult.Missing
    if (source != target) repository.setActiveThreadId(target)
    return LinkResult.Opened
}

@Composable
internal fun rememberConversationLinkHandler(repository: CodexRepository, source: String?, device: String?): (String) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(repository, source, device, context) {
        var job: Job? = null
        val open: (String) -> Unit = { uri ->
            job?.cancel()
            job = scope.launch {
                val target = source?.let { linkedThreadId(uri, it) }
                val message = try {
                    val result = if (source == null || target == null) LinkResult.Missing
                        else openLinkedThread(repository, source, device, target)
                    when (result) {
                        LinkResult.Opened, LinkResult.Stale -> null
                        LinkResult.Disconnected -> R.string.thread_link_disconnected
                        LinkResult.Missing -> R.string.thread_link_missing
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.e("RemodexLink", "operation=open_link stage=thread_selection", error)
                    R.string.thread_link_failed
                }
                if (message != null && repository.activeThreadId.value == source && repository.currentTrustedMacDeviceId.value == device) {
                    android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
        open
    }
}
