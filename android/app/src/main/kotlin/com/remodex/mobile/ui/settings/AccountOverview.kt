package com.remodex.mobile.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexRateLimitWindow
import com.remodex.mobile.ui.shared.RemainingQuotaBar
import com.remodex.mobile.ui.turn.weeklyQuotaLabel
import java.time.Instant

internal fun accountSubtitle(title: String, identity: String?) =
    identity?.removePrefix("$title · ")?.removeSuffix(" · $title")?.takeUnless { it.isBlank() || it == title }

@Composable
internal fun AccountOverview(
    title: String, identity: String?, file: AuthProfile?, weekly: CodexRateLimitWindow?, now: Instant,
    current: Boolean = false, verification: String? = null, pending: Boolean = false,
    querying: Boolean = false, canQuery: Boolean = false, query: (() -> Unit)? = null, open: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val valid = weekly?.takeIf { it.resetsAt?.isAfter(now) != false && verification == null }
    val queryLabel = stringResource(R.string.account_update_quota)
    Row(Modifier.fillMaxWidth().clickable(enabled = !pending, role = Role.Button, onClick = open)
        .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (current && verification == null) Row(Modifier.align(Alignment.CenterVertically),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(LucideR.drawable.lucide_ic_check), null, Modifier.size(15.dp), tint = colors.primary)
                    Text(stringResource(R.string.account_active), color = colors.primary, style = MaterialTheme.typography.labelMedium)
                }
            }
            accountSubtitle(title, identity)?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (verification != null) Text(verification, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            if (file?.expires?.isAfter(now) == false) Text(stringResource(R.string.account_access_expired),
                style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
        when {
            pending || querying -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            valid != null -> Column(Modifier.width(52.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.75f))
                .then(if (query != null) Modifier.clickable(enabled = canQuery, onClickLabel = queryLabel,
                    role = Role.Button, onClick = query) else Modifier).heightIn(min = 48.dp),
                horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
                val label = weeklyQuotaLabel(valid)
                Text("${valid.remainingPercent}%", Modifier.semantics { contentDescription = label },
                    style = MaterialTheme.typography.titleMedium)
                RemainingQuotaBar(valid.remainingPercent, Modifier.padding(top = 6.dp))
            }
            query != null -> TextButton(onClick = query, enabled = canQuery) {
                Text(stringResource(R.string.account_check_quota))
            }
            else -> Text("—", color = colors.onSurfaceVariant)
        }
        Icon(painterResource(LucideR.drawable.lucide_ic_chevron_right), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
    }
}
