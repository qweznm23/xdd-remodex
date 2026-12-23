package com.remodex.mobile.ui.turn

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.conversationColors

internal fun showJumpToLatest(ready: Boolean, following: Boolean, canScrollForward: Boolean): Boolean =
    ready && !following && canScrollForward

@Composable
internal fun JumpToLatestButton(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(180)) +
            scaleIn(tween(200), initialScale = 0.85f) +
            slideInVertically(tween(200)) { it / 3 },
        exit = fadeOut(tween(150)) +
            scaleOut(tween(160), targetScale = 0.85f) +
            slideOutVertically(tween(160)) { it / 3 },
    ) {
        IconButton(onClick = onClick, modifier = Modifier.size(44.dp)) {
            Surface(
                modifier = Modifier.size(36.dp),
                shape = CircleShape,
                color = colors.conversationColors().dialog,
                contentColor = colors.onSurfaceVariant,
                border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.65f)),
                shadowElevation = 2.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(LucideR.drawable.lucide_ic_arrow_down),
                        contentDescription = stringResource(R.string.scroll_latest_message),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
