package com.remodex.mobile.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
    val chat = colors.conversationColors()
    val outerShape = RoundedCornerShape(25.dp)
    val outerBg by androidx.compose.animation.animateColorAsState(
        targetValue = if (hasDockedTray) colors.composerToolColor() else chat.input,
        animationSpec = androidx.compose.animation.core.tween(200),
        label = "dockedComposerShellBg",
    )
    val outerBorderWidth = if (hasDockedTray) 0.75.dp else Dp.Hairline
    val innerBorderAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (hasDockedTray) 0.65f else 0f,
        animationSpec = androidx.compose.animation.core.tween(180),
        label = "dockedComposerInnerBorder",
    )
    Surface(
        modifier = modifier.dropShadow(
            outerShape,
            Shadow(
                radius = 6.dp,
                color = Color.Black.copy(alpha = if (isAgentLightChrome()) 0.10f else 0.25f),
                offset = DpOffset(0.dp, 2.dp),
            ),
        ),
        shape = outerShape,
        color = outerBg,
        contentColor = colors.onSurface,
        border = BorderStroke(outerBorderWidth, chat.inputOutline),
    ) {
        androidx.compose.foundation.layout.Column {
            dockedTray()
            Surface(
                shape = outerShape,
                color = chat.input,
                contentColor = colors.onSurface,
                border = if (innerBorderAlpha > 0.01f) {
                    BorderStroke(Dp.Hairline, chat.inputOutline.copy(alpha = innerBorderAlpha))
                } else {
                    null
                },
                content = composerContent,
            )
        }
    }
}
