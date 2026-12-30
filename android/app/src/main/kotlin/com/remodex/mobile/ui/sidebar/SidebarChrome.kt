package com.remodex.mobile.ui.sidebar

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.UnfoldLess
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.ui.LocalCodexRepository
import com.remodex.mobile.ui.theme.RemodexDropdownMenu
import com.remodex.mobile.ui.theme.composerToolColor
import com.remodex.mobile.ui.turn.ModelBrand
import com.remodex.mobile.ui.turn.QuotaBadgeDisplay
import com.remodex.mobile.ui.turn.ThreadUsageStatusBottomSheet
import com.remodex.mobile.ui.turn.UsageQuotaProvider
import com.remodex.mobile.ui.turn.currentFiveHourQuota
import com.remodex.mobile.ui.turn.currentWeeklyQuota
import com.remodex.mobile.ui.turn.resolveBrandForAgyGroup
import com.remodex.mobile.ui.turn.resolveWindowedQuotaDisplay

enum class SidebarListTab {
    Home, Projects,
}

/** Shared circular icon control used in sidebar header and turn toolbar. */
@Composable
fun RemodexCircleIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 40.dp,
    icon: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(size).semantics { this.contentDescription = contentDescription },
        content = icon,
    )
}

@Composable
fun SidebarBrandHeader(
    colors: SidebarColorPalette,
    navigation: @Composable () -> Unit,
    onMoreMenu: SidebarMoreMenuCallbacks,
    onOpenSettings: () -> Unit,
    onSearch: (() -> Unit)? = null,
    trailingQuickAction: (@Composable () -> Unit)? = null,
    drawerOpen: Boolean = true,
    modifier: Modifier = Modifier,
) {
    var moreExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(drawerOpen) {
        if (!drawerOpen && moreExpanded) moreExpanded = false
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(Modifier.weight(1f)) { navigation() }
        if (trailingQuickAction != null) {
            trailingQuickAction()
        }
        if (onSearch != null) {
            SidebarHeaderIconButton(
                icon = {
                    Icon(
                        painter = painterResource(LucideR.drawable.lucide_ic_search),
                        contentDescription = null,
                        modifier = Modifier.size(18.5.dp),
                        tint = colors.secondaryText,
                    )
                },
                contentDescription = stringResource(R.string.sidebar_search_hint),
                onClick = onSearch,
            )
        }
        SidebarHeaderIconButton(
            icon = {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(18.5.dp),
                    tint = colors.secondaryText,
                )
            },
            contentDescription = stringResource(R.string.nav_settings),
            onClick = onOpenSettings,
        )
        Box {
            SidebarHeaderIconButton(
                icon = {
                    Icon(
                        painter = painterResource(LucideR.drawable.lucide_ic_ellipsis),
                        contentDescription = null,
                        modifier = Modifier.size(18.5.dp),
                        tint = colors.secondaryText,
                    )
                },
                contentDescription = stringResource(R.string.sidebar_more_menu_cd),
                onClick = { moreExpanded = true },
            )
            RemodexDropdownMenu(
                expanded = moreExpanded,
                onDismissRequest = { moreExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.cd_refresh_thread_list)) },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(LucideR.drawable.lucide_ic_refresh_cw),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        moreExpanded = false
                        onMoreMenu.onRefreshThreads()
                    },
                )
                onMoreMenu.toggleGroups?.let { toggle ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (onMoreMenu.allCollapsed) R.string.drawer_expand else R.string.drawer_collapse,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (onMoreMenu.allCollapsed) Icons.Outlined.UnfoldMore else Icons.Outlined.UnfoldLess,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            moreExpanded = false
                            toggle()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.nav_archived_chats)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Archive,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        moreExpanded = false
                        onMoreMenu.onOpenArchivedChats()
                    },
                )
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                    modifier = Modifier.padding(vertical = 2.dp),
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.my_devices_title)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Devices,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        moreExpanded = false
                        onMoreMenu.onOpenConnections()
                    },
                )
            }
        }
    }
}

data class SidebarMoreMenuCallbacks(
    val onOpenArchivedChats: () -> Unit,
    val onRefreshThreads: () -> Unit,
    val onOpenConnections: () -> Unit,
    val toggleGroups: (() -> Unit)?,
    val allCollapsed: Boolean,
)

@Composable
private fun SidebarHeaderIconButton(
    icon: @Composable () -> Unit,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RemodexCircleIconButton(
        onClick = onClick,
        contentDescription = contentDescription,
        size = 36.dp,
        modifier = modifier,
        icon = icon,
    )
}

@Composable
fun SidebarListTabRow(
    selected: SidebarListTab,
    onSelected: (SidebarListTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val trackColor = colors.composerToolColor()
    val thumbColor = if (isDark) colors.surfaceContainerHigh else colors.surface
    val thumbBorderColor = if (isDark) {
        colors.outlineVariant.copy(alpha = 0.72f)
    } else {
        colors.outlineVariant.copy(alpha = 0.55f)
    }
    // Keep animation state un-delegated so only the draw pass invalidates during transitions (zero recomposition/ghosting).
    val thumbFractionState = animateFloatAsState(
        targetValue = if (selected == SidebarListTab.Projects) 1f else 0f,
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "SidebarTabThumb",
    )

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = trackColor,
        contentColor = colors.onSurface,
        border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.48f)),
    ) {
        Row(
            modifier = Modifier
                .padding(3.dp)
                .selectableGroup()
                .drawBehind {
                    val fraction = thumbFractionState.value
                    val halfWidth = size.width / 2f
                    val cornerRadius = CornerRadius(9.dp.toPx(), 9.dp.toPx())
                    val offsetFraction = if (layoutDirection == LayoutDirection.Rtl) 1f - fraction else fraction
                    val topLeft = Offset(x = offsetFraction * halfWidth, y = 0f)
                    val pillSize = Size(width = halfWidth, height = size.height)
                    drawRoundRect(
                        color = thumbColor,
                        topLeft = topLeft,
                        size = pillSize,
                        cornerRadius = cornerRadius,
                    )
                    drawRoundRect(
                        color = thumbBorderColor,
                        topLeft = topLeft,
                        size = pillSize,
                        cornerRadius = cornerRadius,
                        style = Stroke(width = 0.75.dp.toPx()),
                    )
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SidebarListTab.entries.forEach { tab ->
                val isSelected = selected == tab
                val interactionSource = remember(tab) { MutableInteractionSource() }
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.85f),
                    animationSpec = tween(durationMillis = 140),
                    label = "SidebarTabText_${tab.name}",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 32.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .selectable(
                            selected = isSelected,
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = { onSelected(tab) },
                            role = Role.Tab,
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(
                            if (tab == SidebarListTab.Home) R.string.sidebar_tab_chats else R.string.sidebar_tab_projects,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun SidebarFloatingActionBar(
    chatEnabled: Boolean,
    onChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onChat,
        enabled = chatEnabled,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.onSurface,
            contentColor = colors.surface,
            disabledContainerColor = colors.composerToolColor(),
            disabledContentColor = colors.onSurfaceVariant.copy(alpha = 0.45f),
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            disabledElevation = 0.dp,
        ),
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp),
    ) {
        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.sidebar_new_chat),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private data class SidebarQuotaEntry(
    val id: String,
    val label: String,
    val display: QuotaBadgeDisplay,
    val provider: UsageQuotaProvider,
)

@Composable
internal fun SidebarQuotaFooterBar(modifier: Modifier = Modifier) {
    val repository = LocalCodexRepository.current
    val activeThreadId by repository.activeThreadId.collectAsStateWithLifecycle()
    val agySnapshot by repository.antigravityAccount.collectAsStateWithLifecycle()
    val codexWeekly = currentWeeklyQuota()
    val codexFiveHour = currentFiveHourQuota()

    val codexDisplay = remember(codexWeekly, codexFiveHour) {
        resolveWindowedQuotaDisplay(
            weeklyPercent = codexWeekly?.remainingPercent,
            fiveHourPercent = codexFiveHour?.remainingPercent,
            brand = ModelBrand.OpenAi,
        )
    }
    val entries = remember(codexDisplay, agySnapshot) {
        buildList {
            if (codexDisplay.percent != null) {
                add(
                    SidebarQuotaEntry(
                        id = "codex",
                        label = "Codex",
                        display = codexDisplay,
                        provider = UsageQuotaProvider.Codex,
                    ),
                )
            }
            val agyActive = agySnapshot?.takeIf { it.enabled }
            agyActive?.groups?.forEach { group ->
                val weeklyPct = group.weeklyBucket?.takeUnless { it.disabled }?.remainingPercent
                    ?: group.takeIf { it.fiveHourBucket == null }?.bindingBucket?.remainingPercent
                val fiveHourPct = group.fiveHourBucket?.takeUnless { it.disabled }?.remainingPercent
                val groupDisplay = resolveWindowedQuotaDisplay(
                    weeklyPercent = weeklyPct,
                    fiveHourPercent = fiveHourPct,
                    brand = resolveBrandForAgyGroup(group, modelId = null),
                )
                add(
                    SidebarQuotaEntry(
                        id = "agy:${group.name}",
                        label = group.shortLabel,
                        display = groupDisplay,
                        provider = UsageQuotaProvider.Antigravity,
                    ),
                )
            }
        }
    }
    if (entries.isEmpty()) return

    var usageSheetProvider by remember { mutableStateOf<UsageQuotaProvider?>(null) }
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val amberAlert = if (isDark) Color(0xFFFFB74D) else Color(0xFFD97706)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(13.dp),
        color = colors.composerToolColor(),
        contentColor = colors.onSurface,
        border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.50f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            entries.forEachIndexed { index, entry ->
                if (index > 0) {
                    VerticalDivider(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(vertical = 7.dp),
                        thickness = 0.75.dp,
                        color = colors.outlineVariant.copy(alpha = 0.48f),
                    )
                }
                val display = entry.display
                val pct = display.percent
                val secondaryWeekly = display.secondaryWeeklyPercent
                val numberColor = when {
                    display.isExhausted -> colors.error
                    display.isLow -> amberAlert
                    else -> colors.onSurface
                }
                val barColor = when {
                    display.isExhausted -> colors.error
                    display.isLow -> amberAlert
                    else -> colors.primary
                }
                val cdText = if (secondaryWeekly != null && pct != null) {
                    "${entry.label} 5h $pct% · $secondaryWeekly%"
                } else {
                    "${entry.label} ${pct?.let { "$it%" } ?: "—"}"
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(role = Role.Button) { usageSheetProvider = entry.provider }
                        .semantics { contentDescription = cdText }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        when (display.brand) {
                            ModelBrand.Gemini -> Icon(
                                painter = painterResource(R.drawable.ic_model_gemini),
                                contentDescription = null,
                                tint = Color.Unspecified,
                                modifier = Modifier.size(12.5.dp),
                            )
                            ModelBrand.Claude -> Icon(
                                painter = painterResource(R.drawable.ic_model_claude),
                                contentDescription = null,
                                tint = Color.Unspecified,
                                modifier = Modifier.size(12.5.dp),
                            )
                            ModelBrand.OpenAi -> Icon(
                                painter = painterResource(R.drawable.ic_model_openai),
                                contentDescription = null,
                                tint = colors.onSurface.copy(alpha = 0.85f),
                                modifier = Modifier.size(11.5.dp),
                            )
                        }
                        if (secondaryWeekly != null && pct != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "$pct%",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = numberColor,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Text(
                                    text = "· $secondaryWeekly%",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Text(
                                text = pct?.let { "$it%" } ?: "—",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = numberColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .clip(CircleShape)
                            .background(colors.outlineVariant.copy(alpha = 0.50f)),
                    ) {
                        if (pct != null && pct > 0) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth((pct / 100f).coerceIn(0f, 1f))
                                    .clip(CircleShape)
                                    .background(barColor),
                            )
                        }
                    }
                }
            }
        }
    }

    usageSheetProvider?.let { provider ->
        ThreadUsageStatusBottomSheet(
            visible = true,
            onDismiss = { usageSheetProvider = null },
            threadId = activeThreadId.orEmpty(),
            repository = repository,
            initialProvider = provider,
        )
    }
}
