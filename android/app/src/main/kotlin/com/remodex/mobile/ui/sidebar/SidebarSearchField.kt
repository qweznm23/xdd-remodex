package com.remodex.mobile.ui.sidebar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.composerToolColor

@Composable
fun SidebarSearch(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    SidebarSearchField(
        query = query,
        onQueryChange = onQueryChange,
        placeholderText = stringResource(R.string.sidebar_search_hint),
        modifier = modifier,
    )
}

@Composable
fun SidebarSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholderText: String? = null,
    modifier: Modifier = Modifier,
    focusOnOpen: Boolean = false,
    showCancel: Boolean = false,
    onFocusChanged: (Boolean) -> Unit = {},
    onCancel: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val requester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(focusOnOpen) {
        if (focusOnOpen) requester.requestFocus()
    }

    val hint = placeholderText ?: stringResource(R.string.sidebar_search_hint)
    val borderColor by animateColorAsState(
        targetValue = if (focused) {
            colors.onSurface.copy(alpha = 0.34f)
        } else {
            colors.outlineVariant.copy(alpha = 0.52f)
        },
        animationSpec = tween(160),
        label = "SidebarSearchBorder",
    )
    val iconTint by animateColorAsState(
        targetValue = if (focused || query.isNotEmpty()) {
            colors.onSurface.copy(alpha = 0.80f)
        } else {
            colors.onSurfaceVariant.copy(alpha = 0.72f)
        },
        animationSpec = tween(160),
        label = "SidebarSearchIconTint",
    )

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(13.dp),
            color = colors.composerToolColor(),
            contentColor = colors.onSurface,
            border = BorderStroke(if (focused) 1.dp else 0.75.dp, borderColor),
        ) {
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(requester)
                    .onFocusChanged { state ->
                        if (focused != state.isFocused) {
                            focused = state.isFocused
                            onFocusChanged(state.isFocused)
                        }
                    },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.onSurface),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { keyboard?.hide() },
                ),
                decorationBox = { innerTextField ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 38.dp)
                            .padding(start = 11.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            painter = painterResource(LucideR.drawable.lucide_ic_search),
                            contentDescription = null,
                            tint = iconTint,
                            modifier = Modifier.size(15.dp),
                        )
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (query.isEmpty()) {
                                Text(
                                    text = hint,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            innerTextField()
                        }
                        AnimatedVisibility(
                            visible = query.isNotEmpty(),
                            enter = fadeIn(tween(140)) + scaleIn(tween(140), initialScale = 0.8f),
                            exit = fadeOut(tween(110)) + scaleOut(tween(110), targetScale = 0.8f),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = stringResource(R.string.cd_clear_search),
                                    ) { onQueryChange("") },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .background(colors.onSurfaceVariant.copy(alpha = 0.18f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(LucideR.drawable.lucide_ic_x),
                                        contentDescription = stringResource(R.string.cd_clear_search),
                                        tint = colors.onSurfaceVariant,
                                        modifier = Modifier.size(10.dp),
                                    )
                                }
                            }
                        }
                    }
                },
            )
        }

        AnimatedVisibility(
            visible = showCancel && onCancel != null,
            enter = fadeIn(tween(150)) + expandHorizontally(tween(180), expandFrom = Alignment.Start),
            exit = fadeOut(tween(120)) + shrinkHorizontally(tween(150), shrinkTowards = Alignment.Start),
        ) {
            TextButton(
                onClick = {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    onCancel?.invoke()
                },
                modifier = Modifier.heightIn(min = 36.dp),
            ) {
                Text(
                    text = stringResource(android.R.string.cancel),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}
