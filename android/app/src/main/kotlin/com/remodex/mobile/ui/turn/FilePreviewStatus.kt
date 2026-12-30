package com.remodex.mobile.ui.turn

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R

/** Keep actions at the trailing edge even when the message needs the entire first line. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilePreviewStatus(
    message: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    action: @Composable () -> Unit,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            message,
            modifier = Modifier.align(Alignment.CenterVertically).padding(end = 12.dp)
                .then(if (isError) Modifier.heightIn(max = 130.dp).verticalScroll(rememberScrollState()) else Modifier),
            style = MaterialTheme.typography.bodyMedium,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        action()
    }
}

@Composable
internal fun FilePreviewError(
    message: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onRetry: () -> Unit,
) {
    FilePreviewStatus(message, modifier, isError = true) {
        FilledTonalButton(onClick = onRetry, enabled = enabled) {
            Text(stringResource(R.string.workspace_text_preview_retry))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilePageActions(
    canGoBack: Boolean,
    canGoForward: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) {
        TextButton(enabled = canGoBack, onClick = onPrevious) {
            Text(stringResource(R.string.file_preview_previous_page))
        }
        TextButton(enabled = canGoForward, onClick = onNext) {
            Text(stringResource(R.string.file_preview_next_page))
        }
    }
}
