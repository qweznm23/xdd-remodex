package com.remodex.mobile.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun isAgentLightChrome(): Boolean =
    MaterialTheme.colorScheme.background.luminance() >= 0.43f

@Composable
internal fun RemodexComposerCapsuleChrome(
    modifier: Modifier = Modifier,
    elevated: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val chat = colors.conversationColors()
    val shape = RoundedCornerShape(25.dp)
    val shadowModifier = if (elevated) {
        modifier.dropShadow(
            shape,
            Shadow(
                radius = 6.dp,
                color = Color.Black.copy(alpha = if (isAgentLightChrome()) 0.10f else 0.25f),
                offset = DpOffset(0.dp, 2.dp),
            ),
        )
    } else {
        modifier
    }
    Surface(
        modifier = shadowModifier,
        shape = shape,
        color = chat.input,
        contentColor = colors.onSurface,
        border = BorderStroke(Dp.Hairline, if (elevated) chat.inputOutline else chat.inputOutline.copy(alpha = 0.7f)),
        content = content,
    )
}

@Composable
internal fun RemodexDockedComposerShell(
    hasDockedTray: Boolean,
    dockedTray: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    composerContent: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // Match official Antigravity (Lnlm): a single unified 25dp surface using the exact same
    // chat.input color as the composer, separated from the input area by a hairline divider
    // (no grey cap, no double-rounded corner seam).
    RemodexComposerCapsuleChrome(
        modifier = modifier,
        elevated = true,
    ) {
        androidx.compose.foundation.layout.Column {
            androidx.compose.animation.AnimatedVisibility(
                visible = hasDockedTray,
                enter = androidx.compose.animation.expandVertically(
                    androidx.compose.animation.core.tween(220),
                ) + androidx.compose.animation.fadeIn(
                    androidx.compose.animation.core.tween(180),
                ),
                exit = androidx.compose.animation.shrinkVertically(
                    androidx.compose.animation.core.tween(180),
                ) + androidx.compose.animation.fadeOut(
                    androidx.compose.animation.core.tween(140),
                ),
            ) {
                androidx.compose.foundation.layout.Column {
                    dockedTray()
                    androidx.compose.material3.HorizontalDivider(
                        thickness = Dp.Hairline,
                        color = colors.outlineVariant.copy(alpha = 0.55f),
                    )
                }
            }
            composerContent()
        }
    }
}
