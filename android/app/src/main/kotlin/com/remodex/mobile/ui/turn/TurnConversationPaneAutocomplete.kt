package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.config.FeatureFlags
import com.remodex.mobile.core.model.CodexMessage
import com.remodex.mobile.core.model.CodexMessageKind
import com.remodex.mobile.core.model.CodexFuzzyFileMatch
import com.remodex.mobile.core.model.CodexPluginMetadata
import com.remodex.mobile.core.model.CodexSkillMetadata
import com.remodex.mobile.core.model.CodexTurnMention
import com.remodex.mobile.core.model.CodexTurnSkillMention
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.services.CodexLookupService

internal data class SkillAutocompleteSuggestion(
    val id: String,
    val label: String,
    val path: String?,
    val description: String? = null,
    val marketplace: String? = null,
    val isPlugin: Boolean = false,
    val searchBlob: String = listOfNotNull(id, label, path, description, marketplace).joinToString(" ").lowercase(),
)

internal suspend fun loadSkillAutocompleteSuggestions(
    repository: CodexRepository,
    cwd: String?,
): List<SkillAutocompleteSuggestion> {
    val lookupService = CodexLookupService(repository)
    val cwds = listOfNotNull(cwd?.trim()?.takeIf(String::isNotEmpty))
    val structured: List<CodexSkillMetadata>? =
        if (cwds.isNotEmpty()) runCatching { lookupService.listSkills(cwds) }.getOrNull() else null
    val results: List<SkillAutocompleteSuggestion> =
        structured?.map {
            SkillAutocompleteSuggestion(
                id = it.id,
                label = it.displayName?.trim()?.takeIf { value -> value.isNotEmpty() } ?: it.name,
                path = it.mentionPath,
                description = it.description,
                marketplace = it.marketplace,
                isPlugin = it.isPlugin,
                searchBlob = it.searchBlob,
            )
        } ?: runCatching {
            val preferredParams =
                cwd?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    JSONValue.Obj(
                        mapOf(
                            "paths" to JSONValue.Arr(listOf(JSONValue.Str(it))),
                        ),
                    )
                }
            val response =
                runCatching { repository.sendRequest("skills/list", preferredParams) }
                    .recoverCatching { repository.sendRequest("skills/list", JSONValue.Obj(emptyMap())) }
                    .recoverCatching { repository.sendRequest("skills/list", null) }
                    .getOrNull()
                    ?: return@runCatching emptyList()
            decodeSkillAutocompleteSuggestions(response.result)
        }.getOrDefault(emptyList())
    return results
}

internal fun decodeSkillAutocompleteSuggestions(result: JSONValue?): List<SkillAutocompleteSuggestion> {
    val out = linkedMapOf<String, SkillAutocompleteSuggestion>()

    fun collect(value: JSONValue?) {
        when (value) {
            is JSONValue.Arr -> value.elements.forEach(::collect)
            is JSONValue.Obj -> {
                val map = value.map
                val name = map["name"]?.stringValue?.trim().orEmpty()
                if (name.isNotEmpty()) {
                    val path = map["path"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
                    val key = name.lowercase()
                    out.putIfAbsent(
                        key,
                        SkillAutocompleteSuggestion(
                            id = name,
                            label =
                                map["displayName"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
                                    ?: map["display_name"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
                                    ?: name,
                            path = path,
                            description = map["description"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() },
                            marketplace = map["marketplace"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() },
                            isPlugin =
                                map["kind"]?.stringValue.equals("plugin", ignoreCase = true) ||
                                    map["type"]?.stringValue.equals("plugin", ignoreCase = true) ||
                                    map["scope"]?.stringValue.equals("plugin", ignoreCase = true) ||
                                    path.orEmpty().startsWith("plugin://"),
                        ),
                    )
                }
                map["skills"]?.let(::collect)
                map["data"]?.let(::collect)
                map.values.forEach(::collect)
            }
            else -> Unit
        }
    }

    collect(result)
    return out.values.sortedBy { it.label.lowercase() }
}

private val fileCandidateTokenRegex = Regex("""(?:^|[\s(])([A-Za-z0-9._/\-]+(?:\:[0-9]+)?)""")

internal fun extractThreadFileAutocompleteCandidates(messages: List<CodexMessage>): List<String> {
    val out = linkedSetOf<String>()
    messages
        .filter { it.kind == CodexMessageKind.fileChange || it.kind == CodexMessageKind.commandExecution }
        .forEach { message ->
            fileCandidateTokenRegex.findAll(message.text).forEach { match ->
                val token = match.groupValues[1].trim()
                if (token.contains('/') || token.contains('.')) {
                    out += token
                }
            }
        }
    return out.toList()
}

internal data class SlashCommandSuggestion(
    val name: String,
    val description: String?,
    val source: String = "builtin",
)

internal data class AntigravityAutocompleteCatalog(
    val commands: List<SlashCommandSuggestion> = emptyList(),
    val skills: List<SkillAutocompleteSuggestion> = emptyList(),
)

internal fun decodeAntigravityAutocompleteCatalog(result: JSONValue?): AntigravityAutocompleteCatalog {
    val obj = result?.objectValue ?: return AntigravityAutocompleteCatalog()
    val commands = buildList {
        val seen = linkedSetOf<String>()
        obj["commands"]?.arrayValue.orEmpty().forEach { entry ->
            val m = entry.objectValue ?: return@forEach
            val name = m["name"]?.stringValue?.trim()?.removePrefix("/").orEmpty()
            if (name.isNotEmpty() && seen.add(name.lowercase())) {
                add(
                    SlashCommandSuggestion(
                        name = name,
                        description = m["description"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() },
                        source = m["source"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: "slash",
                    ),
                )
            }
        }
    }
    val skills = buildList {
        val seen = linkedSetOf<String>()
        fun addSkillObj(m: Map<String, JSONValue>, fallbackScope: String) {
            val name = m["name"]?.stringValue?.trim().orEmpty()
            if (name.isEmpty() || !seen.add(name.lowercase())) return
            val label = m["displayName"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: name
            val path = m["path"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
            val desc = m["description"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
            add(
                SkillAutocompleteSuggestion(
                    id = name,
                    label = label,
                    path = path,
                    description = desc,
                    marketplace = m["scope"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackScope,
                ),
            )
        }
        obj["skills"]?.arrayValue.orEmpty().forEach { it.objectValue?.let { m -> addSkillObj(m, "skill") } }
        obj["rules"]?.arrayValue.orEmpty().forEach { it.objectValue?.let { m -> addSkillObj(m, "rule") } }
    }
    return AntigravityAutocompleteCatalog(commands = commands, skills = skills)
}

internal fun decodeAntigravityFileSearchMatches(result: JSONValue?, defaultRoot: String): List<CodexFuzzyFileMatch> {
    val files = result?.objectValue?.get("files")?.arrayValue.orEmpty()
    return files.mapNotNull { entry ->
        val m = entry.objectValue ?: return@mapNotNull null
        val path = m["path"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val root = m["root"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: defaultRoot
        val fileName = m["fileName"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
            ?: path.substringAfterLast('/')
        CodexFuzzyFileMatch(
            root = root,
            path = path,
            fileName = fileName,
            score = 0.0,
            indices = null,
        )
    }
}

internal suspend fun loadAntigravityAutocompleteCatalog(
    repository: CodexRepository,
    threadId: String?,
    cwd: String?,
): AntigravityAutocompleteCatalog {
    val params = JSONValue.Obj(
        buildMap {
            threadId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("threadId", JSONValue.Str(it)) }
            cwd?.trim()?.takeIf { it.isNotEmpty() }?.let { put("cwd", JSONValue.Str(it)) }
        },
    )
    val response = repository.sendRequest("remodex/antigravity/autocomplete/list", params)
    if (response.error != null) return AntigravityAutocompleteCatalog()
    return decodeAntigravityAutocompleteCatalog(response.result)
}

internal suspend fun searchAntigravityFiles(
    repository: CodexRepository,
    threadId: String?,
    cwd: String,
    query: String,
    maxResults: Int = 30,
): List<CodexFuzzyFileMatch> {
    val params = JSONValue.Obj(
        buildMap {
            threadId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("threadId", JSONValue.Str(it)) }
            put("cwd", JSONValue.Str(cwd))
            put("query", JSONValue.Str(query))
            put("maxResults", JSONValue.NumLong(maxResults.toLong()))
        },
    )
    val response = repository.sendRequest("remodex/antigravity/files/search", params)
    if (response.error != null) return emptyList()
    return decodeAntigravityFileSearchMatches(response.result, defaultRoot = cwd)
}

internal fun buildComposerAutocompleteState(
    parse: TrailingComposerMentionParse?,
    skillSuggestions: List<SkillAutocompleteSuggestion>,
    pluginSuggestions: List<CodexPluginMetadata> = emptyList(),
    fileCandidates: List<String>,
    fileMatches: List<CodexFuzzyFileMatch> = emptyList(),
    isThreadRunning: Boolean,
    isPluginLoading: Boolean = false,
    goalsSupported: Boolean = true,
    extraSlashCommands: List<SlashCommandSuggestion> = emptyList(),
): TurnComposerAutocompleteState? {
    parse ?: return null
    val query = parse.payload.semanticValue.trim()
    return when (parse.payload.kind) {
        ComposerMentionKind.SlashCommand -> {
            val builtins =
                listOf(
                    SlashCommandSuggestion("review", "Review current changes", "builtin"),
                    SlashCommandSuggestion("review-base", "Review against default branch", "builtin"),
                    SlashCommandSuggestion("pet", "Show the companion pet", "builtin"),
                    SlashCommandSuggestion("compact", "Compact conversation context", "builtin"),
                    SlashCommandSuggestion("goal", "Manage the conversation goal", "builtin"),
                    SlashCommandSuggestion("feedback", "Report a bug or product feedback", "builtin"),
                    SlashCommandSuggestion("status", "Summarize runtime status", "builtin"),
                    SlashCommandSuggestion("subagents", "Delegate using subagents", "builtin"),
                    SlashCommandSuggestion("fork", "Fork current thread", "builtin"),
                ).filter { (cmd, _, _) ->
                    (cmd != "goal" || goalsSupported) && (FeatureFlags.gitIntegrationEnabled || !cmd.startsWith("review")) &&
                        !(isThreadRunning && (cmd in setOf("fork", "compact") || cmd.startsWith("review")))
                }
            val merged = linkedMapOf<String, SlashCommandSuggestion>()
            extraSlashCommands.forEach { merged.putIfAbsent(it.name.lowercase(), it) }
            builtins.forEach { merged.putIfAbsent(it.name.lowercase(), it) }
            val slashCommands =
                merged.values
                    .filter { item ->
                        query.isBlank() ||
                            item.name.startsWith(query, ignoreCase = true) ||
                            (item.source != "builtin" && item.name.contains(query, ignoreCase = true))
                    }
                    .sortedWith(
                        compareByDescending<SlashCommandSuggestion> {
                            query.isNotBlank() && it.name.startsWith(query, ignoreCase = true)
                        }.thenBy { it.source == "builtin" }.thenBy { it.name.lowercase() },
                    )
                    .take(8)
                    .map { item ->
                        val subtitle = when {
                            item.source == "workflow" && !item.description.isNullOrBlank() -> "Workflow · ${item.description}"
                            item.source == "workflow" -> "Workflow"
                            !item.description.isNullOrBlank() -> item.description
                            else -> item.source
                        }
                        TurnComposerAutocompleteItem(
                            id = "slash:${item.name}",
                            title = "/${item.name}",
                            subtitle = subtitle,
                            payload =
                                ComposerMentionChipPayload(
                                    kind = ComposerMentionKind.SlashCommand,
                                    displayLabel = item.name,
                                    semanticValue = item.name,
                                    rawSegment = "/${item.name}",
                                ),
                            replacementText = "/${item.name} ",
                        )
                    }
            if (slashCommands.isEmpty()) null else TurnComposerAutocompleteState("Commands", slashCommands)
        }
        ComposerMentionKind.Skill -> {
            val skills =
                skillSuggestions
                    .asSequence()
                    .filter {
                        query.isBlank() ||
                            it.label.contains(query, ignoreCase = true) ||
                            it.id.contains(query, ignoreCase = true) ||
                            it.searchBlob.contains(query, ignoreCase = true)
                    }
                    .take(6)
                    .map {
                        val kind = if (it.isPlugin) ComposerMentionKind.Plugin else ComposerMentionKind.Skill
                        val path = it.path?.trim()?.takeIf { value -> value.isNotEmpty() }
                        TurnComposerAutocompleteItem(
                            id = if (it.isPlugin) "plugin:${it.id}" else "skill:${it.id}",
                            title = if (it.isPlugin) it.label else "\$${it.label}",
                            subtitle = it.description ?: it.marketplace ?: path,
                            payload =
                                ComposerMentionChipPayload(
                                    kind = kind,
                                    displayLabel = it.label,
                                    semanticValue = if (it.isPlugin) path ?: "plugin://${it.id}" else it.id,
                                    rawSegment = "\$${it.id}",
                                    sourcePath = path,
                                ),
                            replacementText = "",
                        )
                    }.toList()
            if (skills.isEmpty()) null else TurnComposerAutocompleteState("Skills", skills)
        }
        ComposerMentionKind.Plugin -> {
            val plugins = pluginAutocompleteItems(pluginSuggestions, query)
            if (plugins.isEmpty() && !isPluginLoading) {
                null
            } else {
                TurnComposerAutocompleteState("Plugins", plugins, isLoading = isPluginLoading)
            }
        }
        ComposerMentionKind.File -> {
            val candidates =
                buildList {
                    addAll(
                        fileMatches.map { match ->
                            TurnComposerAutocompleteItem(
                                id = "fuzzy:${match.id}",
                                title = "@${match.path}",
                                subtitle = match.root,
                                payload =
                                    ComposerMentionChipPayload(
                                        kind = ComposerMentionKind.File,
                                        displayLabel = match.fileName,
                                        semanticValue = match.path,
                                        rawSegment = "@${match.path}",
                                    ),
                                replacementText = "",
                            )
                        },
                    )
                    addAll(
                        fileCandidates.map { path ->
                            TurnComposerAutocompleteItem(
                                id = "file:$path",
                                title = "@$path",
                                payload =
                                    ComposerMentionChipPayload(
                                        kind = ComposerMentionKind.File,
                                        displayLabel = path.substringAfterLast('/', path),
                                        semanticValue = path,
                                        rawSegment = "@$path",
                                    ),
                                replacementText = "",
                            )
                        },
                    )
                    if (isPluginAutocompleteQuery(query)) {
                        addAll(pluginAutocompleteItems(pluginSuggestions, query))
                    }
                }
            val files =
                candidates
                    .asSequence()
                    .filter {
                        query.isBlank() ||
                            it.title.contains(query, ignoreCase = true) ||
                            it.subtitle?.contains(query, ignoreCase = true) == true ||
                            it.payload.semanticValue.contains(query, ignoreCase = true) ||
                            (it.payload.displayLabel?.contains(query, ignoreCase = true) == true)
                    }
                    .distinctBy { it.payload.semanticValue.lowercase() }
                    .take(6)
                    .toList()
            if (files.isEmpty() && !isPluginLoading) {
                null
            } else {
                val title = if (files.all { it.payload.kind == ComposerMentionKind.Plugin }) "Plugins" else "Files"
                TurnComposerAutocompleteState(title, files, isLoading = isPluginLoading && isPluginAutocompleteQuery(query))
            }
        }
    }
}

internal fun isPluginAutocompleteQuery(query: String): Boolean {
    val trimmed = query.trim()
    return trimmed.isNotEmpty() &&
        !trimmed.contains('/') &&
        !trimmed.contains('\\') &&
        !trimmed.contains('.') &&
        !trimmed.contains(':') &&
        trimmed.all { !it.isWhitespace() && it != '@' && it != '(' && it != ')' }
}

private fun pluginAutocompleteItems(
    plugins: List<CodexPluginMetadata>,
    query: String,
): List<TurnComposerAutocompleteItem> =
    plugins
        .asSequence()
        .filter { it.matchesSearch(query) }
        .take(6)
        .map {
            TurnComposerAutocompleteItem(
                id = "plugin:${it.mentionPath}",
                title = it.displayTitle,
                subtitle = it.shortDescription ?: it.marketplaceName,
                payload =
                    ComposerMentionChipPayload(
                        kind = ComposerMentionKind.Plugin,
                        displayLabel = it.name,
                        semanticValue = it.mentionPath,
                        rawSegment = "@${it.name}",
                        sourcePath = it.mentionPath,
                    ),
                replacementText = "@${it.name}",
            )
        }.toList()

internal fun mergeMentionChipsIntoDraft(
    draft: String,
    chips: List<ComposerMentionChipPayload>,
): String {
    val tokenLines =
        chips
            .distinctBy { it.kind.name + ":" + it.semanticValue.lowercase() }
            .mapNotNull { chip ->
                when (chip.kind) {
                    ComposerMentionKind.File ->
                        chip.semanticValue.trim().takeIf { it.isNotEmpty() }?.let { "@$it" }
                    ComposerMentionKind.Skill ->
                        chip.semanticValue.trim().takeIf { it.isNotEmpty() }?.let { "\$$it" }
                    ComposerMentionKind.Plugin ->
                        chip.displayLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { "@$it" }
                    ComposerMentionKind.SlashCommand -> null
                }
            }
    val trimmedDraft = draft.trim()
    if (tokenLines.isEmpty()) return trimmedDraft
    return if (trimmedDraft.isEmpty()) {
        tokenLines.joinToString("\n")
    } else {
        tokenLines.joinToString("\n") + "\n\n" + trimmedDraft
    }
}

internal fun mentionChipsToSkillMentions(chips: List<ComposerMentionChipPayload>): List<CodexTurnSkillMention> =
    chips.asSequence()
        .filter { it.kind == ComposerMentionKind.Skill }
        .mapNotNull { chip ->
            val id = chip.semanticValue.trim()
            if (id.isEmpty()) return@mapNotNull null
            CodexTurnSkillMention(
                id = id,
                name = chip.displayLabel?.trim()?.takeIf { it.isNotEmpty() },
                path = chip.sourcePath?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
        .distinctBy { it.id.lowercase() + "|" + it.name.orEmpty().lowercase() + "|" + it.path.orEmpty().lowercase() }
        .toList()

internal fun mentionChipsToFileMentions(chips: List<ComposerMentionChipPayload>): List<CodexTurnMention> =
    chips.asSequence()
        .filter { it.kind == ComposerMentionKind.File || it.kind == ComposerMentionKind.Plugin }
        .mapNotNull { chip ->
            val path = chip.semanticValue.trim()
            if (path.isEmpty()) return@mapNotNull null
            CodexTurnMention(
                name = chip.displayLabel?.trim()?.takeIf { it.isNotEmpty() } ?: path.substringAfterLast('/', path),
                path = path,
            )
        }
        .distinctBy { it.name.lowercase() + "|" + it.path.lowercase() }
        .toList()

internal fun restoreMentionChips(
    skillMentions: List<CodexTurnSkillMention>,
    fileMentions: List<CodexTurnMention>,
): List<ComposerMentionChipPayload> =
    buildList {
        skillMentions.forEach { mention ->
            val id = mention.id.trim()
            if (id.isEmpty()) return@forEach
            add(
                ComposerMentionChipPayload(
                    kind = ComposerMentionKind.Skill,
                    displayLabel = mention.name?.trim()?.takeIf { it.isNotEmpty() } ?: skillIdToDisplayLabelLocal(id),
                    semanticValue = id,
                    rawSegment = "\$$id",
                ),
            )
        }
        fileMentions.forEach { mention ->
            val path = mention.path.trim()
            if (path.isEmpty()) return@forEach
            val isPlugin = path.startsWith("plugin://")
            add(
                ComposerMentionChipPayload(
                    kind = if (isPlugin) ComposerMentionKind.Plugin else ComposerMentionKind.File,
                    displayLabel = mention.name.trim().takeIf { it.isNotEmpty() } ?: path.substringAfterLast('/', path),
                    semanticValue = path,
                    rawSegment = if (isPlugin) "@${mention.name}" else "@$path",
                    sourcePath = if (isPlugin) path else null,
                ),
            )
        }
    }

private fun skillIdToDisplayLabelLocal(skillIdBody: String): String {
    val tail = skillIdBody.substringAfterLast('/').substringAfterLast('.')
    return tail.replace('-', ' ')
        .replace('_', ' ')
        .split(' ')
        .filter { it.isNotBlank() }
        .joinToString(" ") { word ->
            word.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecaseChar() else ch
            }.toString()
        }
}

internal fun stripMergedMentionPrefix(
    text: String,
    skillMentions: List<CodexTurnSkillMention>,
    fileMentions: List<CodexTurnMention>,
): String {
    val chips = restoreMentionChips(skillMentions, fileMentions)
    if (chips.isEmpty()) return text
    val prefix = mergeMentionChipsIntoDraft("", chips)
    if (text == prefix) return ""
    val separator = "$prefix\n\n"
    return when {
        text.startsWith(separator) -> text.removePrefix(separator)
        text.startsWith(prefix) -> text.removePrefix(prefix).trimStart()
        else -> text
    }
}
