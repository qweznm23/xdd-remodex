package com.remodex.mobile.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val PersistedAttachmentJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}

/**
 * Lightweight persisted snapshot of an already-uploaded composer attachment (`ReadyImage` / `ReadyFile`).
 * Retains attachment order and stable slot [id] across thread switches, navigation, and process recreation.
 */
@Serializable
data class PersistedComposerAttachment(
    val id: String,
    val image: CodexImageAttachment? = null,
    val file: CodexFileAttachment? = null,
)

fun encodePersistedComposerAttachments(items: List<PersistedComposerAttachment>): String {
    val valid = items.filter { it.image != null || it.file != null }
    if (valid.isEmpty()) return ""
    return PersistedAttachmentJson.encodeToString(
        ListSerializer(PersistedComposerAttachment.serializer()),
        valid,
    )
}

fun decodePersistedComposerAttachments(raw: String?): List<PersistedComposerAttachment> {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
    return runCatching {
        PersistedAttachmentJson.decodeFromString(
            ListSerializer(PersistedComposerAttachment.serializer()),
            trimmed,
        ).filter { it.image != null || it.file != null }
    }.getOrDefault(emptyList())
}
