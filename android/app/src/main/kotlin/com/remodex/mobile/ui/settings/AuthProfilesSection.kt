package com.remodex.mobile.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.remodex.mobile.R
import com.remodex.mobile.ui.shared.DialogConfirmButton
import com.remodex.mobile.ui.theme.RemodexAlertDialog
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun ObserveAuthProfiles(state: AuthProfilesState, connected: Boolean) {
    LaunchedEffect(state, connected) { if (connected && state.busy == null) state.refresh() }
    LaunchedEffect(state, connected, state.pendingOperationId) { state.observeSwitchConnection(connected) }
    val currentlyConnected by rememberUpdatedState(connected)
    LaunchedEffect(state, state.pendingOperationId, state.restartStatus) {
        while (state.switching) {
            delay(3_000)
            state.checkSwitchDeadline()
            if (state.switching && currentlyConnected && state.busy == null) state.pollRestart()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, lifecycle, connected, state.verifyingIdentity, state.switching) {
        if (!connected || !state.verifyingIdentity || state.switching) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(15_000)
            while (state.verifyingIdentity && !state.switching) {
                if (state.busy == null) state.refresh()
                delay(60_000)
            }
        }
    }
    LaunchedEffect(state.failure) {
        state.failure?.let { android.util.Log.e("RemodexAuthProfiles", "operation=${state.failureOperation ?: "profile_management"}\n" + authProfileDiagnostic(it), it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AuthProfilesSection(state: AuthProfilesState, files: AuthFileActions, connected: Boolean,
    scope: kotlinx.coroutines.CoroutineScope, adding: Boolean, dismissAdd: () -> Unit,
    currentFiles: List<AuthProfile>, currentName: String, identity: String?, verification: String?,
    hasCurrent: Boolean, currentFile: AuthProfile?, openCurrent: (String) -> Unit, verifyCurrent: () -> Unit) {
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var now by remember { mutableStateOf(Instant.now()) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) { now = Instant.now(); delay(60_000) }
        }
    }
    LaunchedEffect(state.initialListSettled, state.profiles, detailId) {
        if (state.initialListSettled && state.profiles.none { it.id == detailId }) detailId = null
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val activeIds = currentFiles.map { it.id }.toSet()
        val rows = state.profiles.filterNot { it.id in activeIds }
        val currentWeekly = com.remodex.mobile.ui.turn.currentWeeklyQuota().takeIf { verification == null }
        val recoveryFirst = state.verifyingIdentity || state.failedSwitch != null
        val verify = verifyCurrent.takeIf { verification != null && !state.switching }
        if (recoveryFirst) AuthRestartSection(state, connected, scope, verify)
        if (connected && !state.initialListSettled && !state.verifyingIdentity) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        val showCurrent = hasCurrent || currentFiles.isNotEmpty()
        val count = rows.size + if (showCurrent) 1 else 0
        if (count > 0) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.account_count, count), Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.account_week_left), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface) {
                Column {
                    if (showCurrent) {
                        AccountOverview(currentName, identity, currentFile, currentWeekly, now,
                            current = true, verification = verification) { openCurrent("current") }
                        currentFiles.forEach { profile -> key(profile.id) {
                            AuthSwitchFeedback(state, profile.id, connected, scope)
                        } }
                    }
                    rows.forEachIndexed { index, profile -> key(profile.id) {
                        if (showCurrent || index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))
                        val result = state.quota[profile.id]
                        AccountOverview(profileTitle(profile), profile.accountIdentity(result?.email), profile,
                            result?.weekly, now, pending = state.switching && state.switchProfileId == profile.id,
                            querying = state.busy == "query:${profile.id}",
                            canQuery = connected && state.busy == null && !state.switching,
                            query = { scope.launch { state.query(profile) } }, open = { detailId = profile.id })
                        if (detailId != profile.id) AuthActionFeedback(state, "query:${profile.id}", connected, scope)
                        AuthSwitchFeedback(state, profile.id, connected, scope)
                    } }
                }
            }
        }
        AuthActionFeedback(state, "list", connected, scope)
        AuthActionFeedback(state, "sync", connected, scope)
        if (state.available == false) Text(stringResource(R.string.auth_profiles_unavailable))
        else if (state.available == true && currentFiles.isEmpty() && !hasCurrent && rows.isEmpty()) Text(stringResource(R.string.auth_profiles_empty))
        if (currentFiles.isEmpty() && !hasCurrent) TextButton(onClick = { openCurrent("current") }) {
            Text(stringResource(R.string.settings_current_account))
        }
        if (!recoveryFirst) AuthRestartSection(state, connected, scope, verify)
        rows.firstOrNull { it.id == detailId }?.let { profile -> key(profile.id) {
            val result = state.quota[profile.id]
            val enabled = connected && state.busy == null && !state.switching
            val canSwitch = enabled && (state.runtimeControl.isEmpty() || state.runtimeControl["action"]?.stringValue == "restart")
            var confirmSwitch by remember(profile.revision) { mutableStateOf(false) }
            AccountDetailSheet({ detailId = null }) {
                AccountDetailHeader(profileTitle(profile), profile.accountIdentity(result?.email), result?.plan) {
                    AuthProfileFileMenu(profile, AuthFileRole.Saved, state, files, enabled, scope, alias = profile)
                }
                // A reset confirmation belongs to one connected credential revision.
                key(profile.revision, connected) {
                    AccountDetailQuota(result?.weekly, result?.rows.orEmpty(), result?.details, now, enabled,
                        state.busy == "query:${profile.id}", query = { state.query(profile) },
                        reset = { id, ticket -> state.resetCard(profile, id, ticket) }, queryScope = scope)
                }
                AuthActionFeedback(state, "query:${profile.id}", connected, scope)
                AuthFileDetails(profile, AuthFileRole.Saved, state, files, connected, scope, now)
                Row(Modifier.fillMaxWidth().padding(top = 16.dp).height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.supportsManagement) AuthShareButton(profile, AuthFileRole.Saved, state, enabled,
                        Modifier.weight(1f).fillMaxHeight())
                    Button(onClick = { confirmSwitch = true }, enabled = canSwitch,
                        modifier = Modifier.weight(if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.25f) 1.2f else 1.55f).heightIn(min = 48.dp).fillMaxHeight(),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(stringResource(R.string.account_switch_here))
                    }
                }
                if (state.runtimeControl.isNotEmpty() && state.runtimeControl["action"]?.stringValue != "restart") {
                    Text(stringResource(R.string.auth_switch_no_restart), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (confirmSwitch) RemodexAlertDialog(onDismissRequest = { confirmSwitch = false },
                    title = { Text(stringResource(R.string.auth_library_switch, profileTitle(profile))) },
                    text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProfileAccountLine(profile, result?.email)
                        Text(stringResource(R.string.auth_profiles_switch_body))
                    } },
                    confirmButton = { DialogConfirmButton(enabled = canSwitch, onClick = {
                        confirmSwitch = false
                        detailId = null
                        scope.launch { state.switch(profile) }
                    }) { Text(stringResource(R.string.auth_profiles_switch_confirm)) } },
                    dismissButton = { TextButton(onClick = { confirmSwitch = false }) { Text(stringResource(R.string.auth_profiles_cancel)) } })
            }
        } }
        // During a restart the target may temporarily be absent from both lists.
        state.switchProfileId?.takeIf { id -> id !in activeIds && rows.none { it.id == id } &&
            (state.verifyingIdentity || state.management?.entries.orEmpty().none { it.active && it.profile.id == id }) }?.let {
            AuthSwitchFeedback(state, it, connected, scope)
        }
        if (state.supportsManagement) AuthManagementPanel(state, files, connected, now, adding, dismissAdd, scope)
        AuthActionFeedback(state, "removed", connected, scope)
    }
}

@Composable
internal fun RefreshTokenConfirmation(profile: AuthProfile, state: AuthProfilesState, enabled: Boolean,
    scope: kotlinx.coroutines.CoroutineScope, onRefreshed: suspend () -> Unit, dismiss: () -> Unit) {
    val name = if (profile.id == "current") stringResource(R.string.auth_manage_current_file) else profileTitle(profile)
    RemodexAlertDialog(onDismissRequest = { dismiss() },
        title = { Text(stringResource(R.string.auth_token_refresh)) },
        text = { Text(stringResource(R.string.auth_token_confirm, name, profile.accountIdentity().orEmpty()).trim()) },
        confirmButton = { DialogConfirmButton(enabled = enabled, onClick = {
            dismiss()
            scope.launch {
                state.refreshToken(profile)
                if (state.lastRefreshed?.id == profile.id && state.failure == null) onRefreshed()
            }
        }) { Text(stringResource(R.string.auth_token_refresh)) } },
        dismissButton = { TextButton(onClick = { dismiss() }) { Text(stringResource(R.string.auth_profiles_cancel)) } })
}
