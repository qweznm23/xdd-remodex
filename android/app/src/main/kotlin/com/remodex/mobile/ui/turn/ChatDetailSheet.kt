package com.remodex.mobile.ui.turn

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.RemodexModalBottomSheet
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.RemodexSheetHeightTier
import com.remodex.mobile.ui.theme.RemodexSheetScaffold

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatDetailSheet(
    title: String,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    detent: RemodexSheetDetent = RemodexSheetDetent.Compact,
    heightTier: RemodexSheetHeightTier? = null,
    maxHeightFractionOverride: Float? = null,
    showHeaderDivider: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expandedToLarge by rememberSaveable(title, heightTier) { mutableStateOf(false) }
    val effectiveTier = if (heightTier != null && expandedToLarge) RemodexSheetHeightTier.Large else heightTier
    val canToggleExpand = heightTier != null && heightTier != RemodexSheetHeightTier.Large
    RemodexModalBottomSheet(
        onDismissRequest = onDismiss,
        detent = if (effectiveTier != null) RemodexSheetDetent.Compact else detent,
        sheetGesturesEnabled = true,
    ) {
        RemodexSheetScaffold(
            title = title,
            subtitle = subtitle,
            headerLeading = leading,
            headerActions = if (action != null || canToggleExpand) {
                {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        action?.invoke()
                        if (canToggleExpand) {
                            IconButton(onClick = { expandedToLarge = !expandedToLarge }) {
                                Icon(
                                    imageVector = if (expandedToLarge) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                                    contentDescription = stringResource(R.string.turn_markdown_expand_code),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                null
            },
            showHeaderDivider = showHeaderDivider,
            maxHeightFraction = maxHeightFractionOverride ?: detent.maxHeightFraction,
            fixedHeightFraction = effectiveTier?.heightFraction,
            footer = footer,
            content = content,
        )
    }
}
