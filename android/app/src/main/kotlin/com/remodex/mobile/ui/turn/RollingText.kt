package com.remodex.mobile.ui.turn

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset

private data class RollingLabel(val text: String, val position: Long)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RollingText(
    text: String,
    position: Long,
    style: TextStyle,
    color: Color,
    rollInOnEntry: Boolean = false,
) {
    val motion = MaterialTheme.motionScheme
    val label = RollingLabel(text, position)
    // Newly added high places start blank so a carry never prefixes the old value.
    val state = remember { MutableTransitionState(if (rollInOnEntry) RollingLabel("", position) else label) }
    state.targetState = label
    rememberTransition(state, label = "Rolling text").AnimatedContent(
        contentKey = { it.text },
        modifier = Modifier.clipToBounds(),
        transitionSpec = {
            val direction = if (targetState.position >= initialState.position) 1 else -1
            val slide = motion.fastSpatialSpec<IntOffset>()
            val fade = motion.fastEffectsSpec<Float>()
            ((slideInVertically(slide) { direction * it } + fadeIn(fade)) togetherWith
                (slideOutVertically(slide) { -direction * it } + fadeOut(fade))).using(null)
        },
    ) { item ->
        Text(item.text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = style, color = color)
    }
}
