package com.remodex.mobile.ui.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.formatTokenCount
import com.remodex.mobile.ui.theme.RemodexAlertDialog

@Composable
internal fun TurnTokenSummary(turnId: String, tokens: Long, sessionTokens: Long?, elapsed: String?) {
    var expanded by rememberSaveable(turnId) { mutableStateOf(false) }
    val short = stringResource(R.string.turn_tokens_short, formatTokenCount(tokens))
    val exact = stringResource(R.string.turn_tokens_exact, tokens)
    val description = listOfNotNull(elapsed, exact).joinToString(" · ")
    TextButton(
        onClick = { expanded = true },
        modifier = Modifier.semantics { contentDescription = description },
        contentPadding = PaddingValues(horizontal = 4.dp),
    ) {
        Text(listOfNotNull(elapsed, short).joinToString(" · "), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (expanded) {
        RemodexAlertDialog(
            onDismissRequest = { expanded = false },
            title = { Text(stringResource(R.string.turn_tokens_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(exact, style = MaterialTheme.typography.titleMedium)
                    sessionTokens?.let { Text(stringResource(R.string.session_info_total_tokens, it)) }
                    Text(stringResource(R.string.turn_tokens_scope), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = { expanded = false }) { Text(stringResource(R.string.turn_preview_close)) } },
        )
    }
}
