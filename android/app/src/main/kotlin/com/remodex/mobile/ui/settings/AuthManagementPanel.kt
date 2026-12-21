package com.remodex.mobile.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.services.FileTransferFailure
import com.remodex.mobile.services.saveWorkspaceFile
import com.remodex.mobile.ui.shared.DialogConfirmButton
import com.remodex.mobile.ui.theme.RemodexAlertDialog
import com.remodex.mobile.ui.theme.RemodexDropdownMenu
import com.remodex.mobile.ui.turn.formatUsageCalendarTime
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AuthFileActions(val chooseImport: (String, String, String?) -> Unit, val chooseExport: (AuthProfile) -> Unit, val edit: (AuthProfile) -> Unit)

@Composable
internal fun rememberAuthFileActions(state: AuthProfilesState): AuthFileActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editor by remember { mutableStateOf<AuthEditorTarget?>(null) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    var exportRevision by rememberSaveable { mutableStateOf<String?>(null) }
    editor?.let { target ->
        key(target) { AuthCredentialEditor(target, state) { editor = null } }
    }
    val chooseExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val id = exportId; val revision = exportRevision
        exportId = null; exportRevision = null
        if (uri != null) {
            if (id == null || revision == null) state.reportFileFailure(FileTransferFailure("auth_export_selection", "selection_lost", "Choose the authorization file again"), id?.let { "export:$it" } ?: "file_selection")
            else scope.launch {
                var saverOwnsCleanup = false
                try {
                    state.exportFile(AuthProfile(id, revision, "")) { transfer, info, cwd ->
                        saverOwnsCleanup = true
                        saveWorkspaceFile(context, transfer, info, cwd, uri) {}
                    }
                    if (!saverOwnsCleanup) state.failure?.let { removeEmptyAuthExport(context, uri, it) }
                } catch (cancelled: CancellationException) {
                    if (!saverOwnsCleanup) removeEmptyAuthExport(context, uri, cancelled)
                    throw cancelled
                }
            }
        }
    }
    return AuthFileActions(chooseImport = { id, revision, name ->
        editor = AuthEditorTarget(id, revision, name)
    }, chooseExport = { profile ->
        exportId = profile.id; exportRevision = profile.revision
        try { chooseExport.launch(if (profile.id == "current") "auth-current.json" else "auth-${profile.id}.json") }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            exportId = null; exportRevision = null
            state.reportFileFailure(FileTransferFailure("auth_export_picker", "picker_launch_failed",
                "Cannot choose export destination", error), "export:${profile.id}")
        }
    }, edit = { profile -> editor = AuthEditorTarget(profile.id, profile.revision, null, profile) })
}

private suspend fun removeEmptyAuthExport(context: android.content.Context, uri: android.net.Uri, failure: Exception) {
    withContext(NonCancellable + Dispatchers.IO) {
        try {
            if (!android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri)) {
                throw FileTransferFailure("auth_export_cleanup", "delete_failed", "Cannot remove the unwritten export destination")
            }
        } catch (cleanup: Exception) {
            failure.addSuppressed(cleanup)
            android.util.Log.e("RemodexAuthProfiles", "operation=export stage=cleanup; primary failure retained", failure)
        }
    }
}

internal enum class AuthFileRole { Current, Linked, Saved }

internal fun AuthFileRole.canRefresh(state: AuthProfilesState) = state.supportsTokenRefresh && when (this) {
    AuthFileRole.Current -> state.currentProfile != null && !state.verifyingIdentity
    AuthFileRole.Linked -> false
    AuthFileRole.Saved -> true
}

@Composable
internal fun AuthFileDetails(profile: AuthProfile, role: AuthFileRole, state: AuthProfilesState,
    files: AuthFileActions, connected: Boolean, scope: kotlinx.coroutines.CoroutineScope, now: Instant) {
    val locale = LocalConfiguration.current.locales[0]
    fun date(value: Instant?) = value?.let { formatUsageCalendarTime(it, now, locale = locale) } ?: "—"
    val linked = role == AuthFileRole.Linked
    val heading = when (role) {
        AuthFileRole.Current -> stringResource(R.string.auth_manage_current_file)
        AuthFileRole.Linked -> stringResource(R.string.auth_linked_copy, profileTitle(profile))
        AuthFileRole.Saved -> stringResource(R.string.auth_saved_file)
    }
    val expiry = profile.expires?.let {
        if (it.isAfter(now)) {
            val zone = java.time.ZoneId.systemDefault()
            val skeleton = if (it.atZone(zone).year == now.atZone(zone).year) "MMMd" else "yMMMd"
            val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton)
            val day = java.time.format.DateTimeFormatter.ofPattern(pattern, locale).format(it.atZone(zone))
            stringResource(R.string.account_expiry_short, day)
        } else stringResource(R.string.account_access_expired)
    }
    var expanded by rememberSaveable(profile.id) { mutableStateOf(false) }
    AccountDetailSection(heading, expanded, { expanded = !expanded },
        icon = if (linked) LucideR.drawable.lucide_ic_copy else LucideR.drawable.lucide_ic_file_text,
        value = expiry) {
        if (linked && state.supportsManagement) {
            val enabled = connected && state.busy == null && !state.switching
            Row(verticalAlignment = Alignment.CenterVertically) {
                AuthShareButton(profile, role, state, enabled)
                AuthProfileFileMenu(profile, role, state, files, enabled, scope,
                    alias = profile.takeIf { state.currentLibraryProfiles.size > 1 })
            }
        }
        Text(stringResource(R.string.auth_profiles_expiry, date(profile.expires)), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.auth_profiles_refreshed, date(profile.refreshed)), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.auth_profiles_issued, date(profile.issued)), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.auth_profiles_modified, date(profile.modified)), style = MaterialTheme.typography.bodySmall)
        SelectionContainer { Text(profile.path, style = MaterialTheme.typography.bodySmall) }
        Text(stringResource(R.string.auth_profiles_refresh_token_note), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    // Keep failures and their recovery actions visible even with the file collapsed.
    if (role != AuthFileRole.Current) AuthMaintenanceFailure(state.management?.entries?.firstOrNull { it.profile.id == profile.id })
    AuthActionFeedback(state, "refreshToken:${profile.id}", connected, scope)
    AuthActionFeedback(state, "file:${profile.id}", connected, scope)
}

@Composable
internal fun AuthShareButton(profile: AuthProfile, role: AuthFileRole, state: AuthProfilesState, enabled: Boolean,
    modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val shareScope = rememberCoroutineScope()
    var share by remember(profile.id, profile.revision, state.authEditorHost) { mutableStateOf(false) }
    FilledTonalButton(enabled = enabled, onClick = { share = true }, modifier = modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        Icon(painterResource(LucideR.drawable.lucide_ic_share_2), null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.account_share))
    }
    if (share) {
        val host = remember { state.authEditorHost }
        val file = when (role) {
            AuthFileRole.Current -> stringResource(R.string.auth_manage_current_file)
            AuthFileRole.Linked -> stringResource(R.string.auth_linked_copy, profileTitle(profile))
            AuthFileRole.Saved -> profileTitle(profile)
        }
        val account = profile.email?.takeIf { it.isNotBlank() } ?: profile.accountName
        val label = listOfNotNull(file, account?.takeIf { it.isNotBlank() }).distinct().joinToString(" · ")
        RemodexAlertDialog(
            onDismissRequest = { share = false },
            title = { Text(stringResource(R.string.auth_manage_share)) },
            text = { Text(stringResource(R.string.auth_share_warning, label)) },
            confirmButton = {
                DialogConfirmButton(enabled = enabled, onClick = {
                    share = false
                    shareScope.launch {
                        state.shareFile(profile, host) { bytes -> AuthShareProvider.openChooser(context, bytes) }
                    }
                }) { Text(stringResource(R.string.auth_share_choose)) }
            },
            dismissButton = { TextButton(onClick = { share = false }) { Text(stringResource(R.string.auth_profiles_cancel)) } },
        )
    }
}

@Composable
internal fun AuthProfileFileMenu(profile: AuthProfile, role: AuthFileRole, state: AuthProfilesState,
    files: AuthFileActions, enabled: Boolean, scope: kotlinx.coroutines.CoroutineScope,
    alias: AuthProfile?, allowRefresh: Boolean = true, onRefreshed: suspend () -> Unit = {}) {
    val renameTarget = alias?.takeIf { state.management?.nextProfileId != null }
    val refreshable = allowRefresh && role.canRefresh(state)
    if (!state.supportsManagement && !refreshable && renameTarget == null) return
    var open by remember(profile.id, profile.revision) { mutableStateOf(false) }
    var removing by remember(profile.id, profile.revision) { mutableStateOf(false) }
    var renaming by remember(renameTarget?.id, renameTarget?.revision) { mutableStateOf(false) }
    var refreshing by remember(profile.id, profile.revision) { mutableStateOf(false) }
    val aliasTitle = if (renameTarget?.displayName.isNullOrBlank()) R.string.account_set_alias else R.string.account_edit_alias
    Box {
        IconButton(onClick = { open = true }, enabled = enabled) {
            Icon(painterResource(LucideR.drawable.lucide_ic_ellipsis), stringResource(R.string.auth_manage_file))
        }
        RemodexDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (renameTarget != null) DropdownMenuItem(text = { Text(stringResource(aliasTitle)) },
                enabled = enabled, onClick = { open = false; renaming = true })
            if (refreshable) DropdownMenuItem(text = { Text(stringResource(R.string.auth_token_refresh)) },
                enabled = enabled, onClick = { open = false; refreshing = true })
            if (state.supportsManagement) {
                if (role == AuthFileRole.Saved && state.supportsValidatedImport && state.management?.nextProfileId != null) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.auth_editor_title)) },
                        enabled = enabled, onClick = { open = false; files.edit(profile) })
                }
                DropdownMenuItem(text = { Text(stringResource(R.string.auth_manage_check)) }, enabled = enabled, onClick = {
                    open = false; scope.launch { state.checkFile(profile) }
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.auth_manage_export)) }, enabled = enabled, onClick = {
                    open = false; files.chooseExport(profile)
                })
                if (role == AuthFileRole.Saved && state.management?.nextProfileId != null) {
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(R.string.auth_library_remove), color = MaterialTheme.colorScheme.error) },
                        enabled = enabled, onClick = { open = false; removing = true })
                }
            }
        }
    }
    if (renaming && renameTarget != null) ProfileNameDialog(aliasTitle, renameTarget.displayName.orEmpty(),
        R.string.auth_library_save, { renaming = false }) {
        renaming = false
        scope.launch { state.rename(renameTarget, it) }
    }
    if (refreshing && refreshable) RefreshTokenConfirmation(profile, state, enabled, scope, onRefreshed) { refreshing = false }
    if (removing) {
        RemodexAlertDialog(onDismissRequest = { removing = false }, title = { Text(stringResource(R.string.auth_library_remove)) },
            text = { Text(stringResource(R.string.auth_library_remove_confirm, profileTitle(profile))) },
            confirmButton = { DialogConfirmButton(enabled = enabled, destructive = true, onClick = {
                removing = false; scope.launch { state.remove(profile) }
            }) { Text(stringResource(R.string.auth_library_remove)) } },
            dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.auth_profiles_cancel)) } })
    }
}

@Composable
internal fun profileTitle(profile: AuthProfile) = profile.displayName?.takeIf { it.isNotBlank() }
    ?: profile.accountName?.takeIf { it.isNotBlank() }
    ?: profile.email?.takeIf { it.isNotBlank() }
    ?: stringResource(R.string.account_unnamed)

@Composable
internal fun ProfileAccountLine(profile: AuthProfile, queriedEmail: String? = null) {
    val identity = profile.accountIdentity(queriedEmail)
    Text(if (identity != null) stringResource(R.string.auth_profile_account_line, identity)
        else stringResource(R.string.auth_library_unknown),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ProfileNameDialog(title: Int, initial: String, confirm: Int, dismiss: () -> Unit, submit: (String) -> Unit) {
    var name by rememberSaveable(initial) { mutableStateOf(initial) }
    RemodexAlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(title)) },
        text = { OutlinedTextField(value = name, onValueChange = { if (it.codePointCount(0, it.length) <= 80) name = it },
            singleLine = true, label = { Text(stringResource(R.string.auth_library_name)) }) },
        confirmButton = { TextButton(onClick = { submit(name.trim()) }) { Text(stringResource(confirm)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.auth_profiles_cancel)) } })
}

@Composable
internal fun AuthManagementPanel(state: AuthProfilesState, files: AuthFileActions, connected: Boolean, now: Instant, importing: Boolean, dismissImport: () -> Unit, scope: kotlinx.coroutines.CoroutineScope) {
    val status = state.management
    val enabled = connected && state.busy == null && !state.switching

    var selected by rememberSaveable(importing) { mutableStateOf<String?>(null) }
    var showActiveFailure by rememberSaveable { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    fun date(value: Instant?) = value?.let { formatUsageCalendarTime(it, now, locale = locale) } ?: "—"
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AuthActionFeedback(state, "add", enabled, scope)
            var showMaintenance by rememberSaveable { mutableStateOf(false) }
            Surface(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
                Column {
                    AuthRefreshHistoryEntry()
                    ListItem(modifier = Modifier.clickable(role = Role.Button) { showMaintenance = !showMaintenance },
                        headlineContent = { Text(stringResource(R.string.auth_manage_title), style = MaterialTheme.typography.titleSmall) },
                        trailingContent = { Icon(if (showMaintenance) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null) })
                    if (showMaintenance) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.auth_manage_schedule), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.auth_manage_last_check, date(status?.lastCheck)), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.auth_manage_last_run, date(status?.lastRun)), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.auth_manage_next_check, date(status?.nextCheck)), style = MaterialTheme.typography.bodySmall)
                        if (status?.lastCheck == null || status.lastCheck.plusSeconds(180).isBefore(now)) {
                            Text(stringResource(R.string.auth_manage_stale), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(stringResource(R.string.auth_manage_active_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(when (status?.activeState) {
                            "healthy" -> R.string.auth_manage_active_healthy
                            "refreshed" -> R.string.auth_manage_active_refreshed
                            "version_conflict" -> R.string.auth_manage_active_conflict
                            "already_attempted_today" -> R.string.auth_manage_active_attempted
                            "failed" -> if (status?.activeRefreshRevoked == true) R.string.auth_manage_token_revoked else R.string.auth_manage_active_failed
                            else -> R.string.auth_manage_active_unknown
                        }), style = MaterialTheme.typography.bodySmall)
                        val activeReason = if (status?.activeRefreshRevoked == true) stringResource(R.string.auth_manage_token_revoked_reauth)
                            else status?.activeReason
                        activeReason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        status?.activeDiagnostic?.let { diagnostic ->
                            TextButton(onClick = { showActiveFailure = !showActiveFailure }) { Text(stringResource(R.string.questions_error_details)) }
                            if (showActiveFailure) AuthDiagnosticSheet(stringResource(R.string.questions_error_details), diagnostic) { showActiveFailure = false }
                        }
                    }
                }
            }
        }
    }
    val newId = status?.nextProfileId
    val addTarget = remember(importing) { newId?.let { AuthEditorTarget(it, "missing", "") } }
    if (importing && addTarget != null) AuthCredentialEditor(addTarget, state, dismissImport)
    else if (importing) RemodexAlertDialog(onDismissRequest = { dismissImport() },
        title = { Text(stringResource(R.string.auth_manage_import)) },
        text = { Column {
            Text(stringResource(R.string.auth_manage_import_note))
            listOf("1", "2", "3").forEach { id ->
                val entry = status?.entries?.firstOrNull { it.profile.id == id }
                val selectable = entry?.active != true
                Row(Modifier.fillMaxWidth().selectable(selected = selected == id, enabled = selectable, role = Role.RadioButton) { selected = id }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = selected == id, enabled = selectable, onClick = null)
                    Text(stringResource(when {
                        entry?.active == true -> R.string.auth_manage_slot_active
                        entry != null -> R.string.auth_manage_slot_replace
                        else -> R.string.auth_manage_slot_new
                    }, id))
                }
            }
        } },
        confirmButton = { TextButton(enabled = enabled && selected != null && status?.entries?.none { it.profile.id == selected && it.active } == true,
            onClick = {
                val id = selected ?: return@TextButton
                val revision = status?.entries?.firstOrNull { it.profile.id == id }?.profile?.revision ?: "missing"
                dismissImport(); files.chooseImport(id, revision, null)
            }) { Text(stringResource(R.string.auth_manage_choose_file)) } },
        dismissButton = { TextButton(onClick = { dismissImport() }) { Text(stringResource(R.string.auth_profiles_cancel)) } })
}

@Composable
internal fun AuthMaintenanceFailure(entry: AuthManagedEntry?) {
    if (entry?.result != "failed") return
    var expanded by remember(entry) { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        val title = if (entry.refreshRevoked) stringResource(R.string.auth_manage_token_revoked)
            else stringResource(R.string.auth_manage_auto_failed, entry.profile.id)
        val description = if (entry.refreshRevoked) stringResource(R.string.auth_manage_token_revoked_reauth)
            else entry.reason ?: stringResource(R.string.auth_recovery_maintenance)
        SettingsNavigationRow(title, description, { expanded = true })
    }
    if (expanded) AuthDiagnosticSheet(stringResource(R.string.questions_error_details), entry.diagnostic ?: entry.result) {
        expanded = false
    }
}
