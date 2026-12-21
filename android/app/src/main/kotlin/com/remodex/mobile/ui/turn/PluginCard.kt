package com.remodex.mobile.ui.turn

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.RemodexAlertDialog

/** Chat markup identifies a catalog entry. It never supplies executable actions or URLs. */
internal data class PluginReference(val catalogId: String) {
    val name = catalogId.substringAfterLast('/').split('-', '_').joinToString(" ") { part ->
        when (part.lowercase()) {
            "api", "ai", "mcp", "cli" -> part.uppercase()
            else -> part.replaceFirstChar { it.uppercaseChar() }
        }
    }

    companion object {
        private val marker = Regex(
            """^<plugin-card\s+catalog-id\s*=\s*(['"])([a-z0-9][a-z0-9._-]{0,99}/plugin/[a-z0-9][a-z0-9._-]{0,99})\1\s*(?:/>|>\s*</plugin-card\s*>)\s*$""",
            RegexOption.IGNORE_CASE,
        )

        fun parse(line: String): PluginReference? {
            val id = marker.matchEntire(line)?.groupValues?.get(2) ?: return null
            return PluginReference(id)
        }
    }
}

@Composable
internal fun PluginCard(plugin: PluginReference, onCopyName: (String) -> Unit) {
    var showingDetails by remember(plugin) { mutableStateOf(false) }
    val subtitle = stringResource(when (plugin.catalogId.substringBefore('/')) {
        "antigravity-plugins-official" -> R.string.plugin_card_official
        "antigravity-plugins-partners" -> R.string.plugin_card_partners
        else -> R.string.plugin_card_generic
    })
    Card(
        onClick = { showingDetails = true },
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Outlined.Extension, null, Modifier.size(22.dp))
            Column(Modifier.weight(1f)) {
                Text(plugin.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp))
        }
    }
    if (showingDetails) {
        RemodexAlertDialog(
            onDismissRequest = { showingDetails = false },
            title = { Text(plugin.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.plugin_card_instructions, plugin.name))
                    SelectionContainer { Text(plugin.catalogId, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(onClick = { onCopyName(plugin.name); showingDetails = false }) {
                    Text(stringResource(R.string.plugin_card_copy))
                }
            },
            dismissButton = {
                TextButton(onClick = { showingDetails = false }) { Text(stringResource(R.string.turn_preview_close)) }
            },
        )
    }
}
