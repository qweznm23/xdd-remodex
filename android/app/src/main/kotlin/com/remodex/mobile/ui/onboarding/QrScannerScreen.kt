package com.remodex.mobile.ui.onboarding

import com.remodex.mobile.ui.theme.conversationColors
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.Button
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import com.remodex.mobile.ui.theme.RemodexPageHeader
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.remodex.mobile.AppContainer
import com.remodex.mobile.R
import com.remodex.mobile.core.config.AppEnvironment
import com.remodex.mobile.core.model.CodexPairingQRPayload
import com.remodex.mobile.pairing.relayAddressOrNull
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.data.QrPairingValidationResult
import com.remodex.mobile.data.resolvePairingCode
import com.remodex.mobile.data.validatePairingQrCode
import com.remodex.mobile.pairing.LoopbackRelayException
import com.remodex.mobile.pairing.applyQrPayloadAndConnect
import com.remodex.mobile.ui.dev.PairingQrScanner
import com.remodex.mobile.ui.home.BridgeUpdateSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class PairingMethod { Scan, Manual }

@Composable
private fun suggestedPairingRelay(): String? {
    val context = LocalContext.current
    return remember {
        val store = AppContainer.sessionPersistence
        val saved = store.loadRelaySnapshot().relayUrl ?: AppEnvironment.relayBaseURL(context)
        relayAddressOrNull(store.loadLocalRelayHostOverride().orEmpty(), saved)
            ?.let { relayAddressOrNull(it) }
    }
}

@Composable
internal fun QrScannerScreen(
    repository: CodexRepository,
    onBack: () -> Unit,
    onPairingComplete: () -> Unit,
    initialMethod: PairingMethod? = null,
    suggestedRelay: String? = suggestedPairingRelay(),
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var connecting by remember { mutableStateOf(false) }
    var bridgeUpdateTitle by remember { mutableStateOf("") }
    var bridgeUpdateMessage by remember { mutableStateOf("") }
    var bridgeUpdateCommand by remember { mutableStateOf<String?>(null) }
    var bridgeUpdateVisible by remember { mutableStateOf(false) }
    var scanEnabled by remember { mutableStateOf(true) }
    var pendingPayload by remember { mutableStateOf<CodexPairingQRPayload?>(null) }
    var scannerResetNonce by remember { mutableStateOf(0) }
    var method by rememberSaveable(initialMethod) { mutableStateOf(initialMethod) }
    var manualPairingText by remember { mutableStateOf("") }

    var manualAddress by rememberSaveable { mutableStateOf("") }
    fun resetScanner() {
        pendingPayload = null
        scanEnabled = true
        statusMessage = null
        errorMessage = null
        bridgeUpdateTitle = ""
        bridgeUpdateMessage = ""
        bridgeUpdateCommand = null
        bridgeUpdateVisible = false
        scannerResetNonce += 1
    }

    fun runConnect(payload: CodexPairingQRPayload) {
        if (connecting) return
        connecting = true
        scope.launch {
            errorMessage = null
            statusMessage = context.getString(R.string.qr_connecting)
            try {
                applyQrPayloadAndConnect(
                    repository = repository,
                    sessionPersistence = AppContainer.sessionPersistence,
                    secureStore = AppContainer.secureStore,
                    payload = payload,
                    relayHostOverride = "",
                    tokenOverride = "",
                )
                try {
                    AppContainer.betaEngagementRepository.recordMissionEvent(
                        eventType = "qr_pairing_completed",
                        screen = "qr_pairing",
                    )
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (eventError: Exception) {
                    android.util.Log.w("RemodexPairing", "Could not record pairing event", eventError)
                }
                onPairingComplete()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: LoopbackRelayException) {
                errorMessage = e.message
                pendingPayload = null
            } catch (e: Exception) {
                errorMessage = e.message ?: e::class.simpleName
                pendingPayload = null
            } finally {
                connecting = false
            }
        }
    }

    fun handlePairingResult(result: QrPairingValidationResult) {
        when (result) {
            is QrPairingValidationResult.Success -> {
                pendingPayload = result.payload
                scanEnabled = false
                runConnect(result.payload)
            }
            is QrPairingValidationResult.ShortCode -> {
                manualPairingText = result.code
                method = PairingMethod.Manual
            }
            is QrPairingValidationResult.ScanError -> {
                scanEnabled = false
                errorMessage = when (result.code) {
                    "pairing_code_expired" -> context.getString(R.string.pair_code_expired)
                    "pairing_code_unavailable" -> context.getString(R.string.pair_code_unavailable)
                    else -> result.message
                }
            }
            is QrPairingValidationResult.BridgeUpdateRequired -> {
                scanEnabled = false
                bridgeUpdateTitle = result.title
                bridgeUpdateMessage = result.message
                bridgeUpdateCommand = result.command
                bridgeUpdateVisible = true
            }
        }
    }

    fun submitManualPairing() {
        if (connecting) return
        val input = parseManualPairingInput(manualPairingText)
        val result = validatePairingQrCode(input.codeOrPayload)
        val route = manualPairingRoute(manualAddress, input, suggestedRelay)
        if (manualAddress.isNotBlank() && route == null) {
            errorMessage = context.getString(R.string.pair_relay_invalid)
            return
        }
        errorMessage = null
        when (result) {
            is QrPairingValidationResult.ShortCode -> {
                if (route == null) {
                    errorMessage = context.getString(R.string.pair_relay_invalid)
                    return
                }
                connecting = true
                statusMessage = context.getString(R.string.pair_code_lookup)
                scope.launch {
                    try {
                        val resolved = resolvePairingCode(AppContainer.httpCallClient, route, result.code)
                        connecting = false
                        handlePairingResult(resolved)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        connecting = false
                        errorMessage = error.message ?: error.javaClass.simpleName
                    }
                }
            }
            is QrPairingValidationResult.Success -> {
                // Full JSON and RMX1 payloads carry their own route unless explicitly overridden.
                val payload = if (manualAddress.isBlank()) result.payload else result.payload.copy(relay = requireNotNull(route))
                handlePairingResult(QrPairingValidationResult.Success(payload))
            }
            is QrPairingValidationResult.ScanError -> {
                errorMessage = if (input.codeOrPayload.startsWith("{") || input.codeOrPayload.startsWith("RMX1:"))
                    result.message else context.getString(R.string.pair_code_invalid)
            }
            is QrPairingValidationResult.BridgeUpdateRequired -> handlePairingResult(result)
        }
    }

    fun select(next: PairingMethod?) {
        resetScanner()
        method = next
    }
    fun back() {
        if (connecting) return
        if (method != null && method != initialMethod) select(null) else onBack()
    }
    BackHandler { back() }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.conversationColors().reading,
        topBar = { RemodexPageHeader(stringResource(R.string.pair_screen_title), ::back) },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets).imePadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            PairingMethodPicker(method, enabled = !connecting, onSelect = ::select)
            when (method) {
                PairingMethod.Manual -> ManualPairingForm(
                    address = manualAddress,
                    code = manualPairingText,
                    suggestedRelay = suggestedRelay,
                    enabled = !connecting,
                    onAddressChange = { manualAddress = it; errorMessage = null },
                    onCodeChange = { manualPairingText = it; errorMessage = null },
                    onSubmit = ::submitManualPairing,
                )
                PairingMethod.Scan -> if (scanEnabled && pendingPayload == null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.conversationColors().dialog,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        key(scannerResetNonce) {
                            PairingQrScanner(
                                modifier = Modifier.fillMaxWidth(),
                                onDecodedPayload = { raw ->
                                    if (method == PairingMethod.Scan && !connecting) {
                                        errorMessage = null
                                        handlePairingResult(validatePairingQrCode(raw))
                                    }
                                },
                            )
                        }
                    }
                }
                null -> Text(stringResource(R.string.pair_method_help), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (connecting) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    Text(statusMessage ?: stringResource(R.string.qr_connecting))
                }
            }
            errorMessage?.let { error ->
                Text(error, color = MaterialTheme.colorScheme.error)
                if (method == PairingMethod.Scan) {
                    TextButton(onClick = ::resetScanner, enabled = !connecting) {
                        Text(stringResource(R.string.qr_scan_again))
                    }
                }
            }
        }
    }

    BridgeUpdateSheet(
        visible = bridgeUpdateVisible,
        title = bridgeUpdateTitle,
        message = bridgeUpdateMessage,
        installCommand = bridgeUpdateCommand,
        onDismiss = {
            bridgeUpdateVisible = false
            bridgeUpdateCommand = null
            resetScanner()
        },
        onRetry = {
            bridgeUpdateVisible = false
            bridgeUpdateCommand = null
            resetScanner()
        },
        onScanNewQr = {
            select(PairingMethod.Scan)
        },
    )

}

@Composable
internal fun PairingMethodPicker(selected: PairingMethod?, enabled: Boolean, onSelect: (PairingMethod) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        PairingMethod.entries.forEachIndexed { index, method ->
            SegmentedButton(
                selected = selected == method,
                icon = {},
                enabled = enabled,
                onClick = { if (selected != method) onSelect(method) },
                shape = SegmentedButtonDefaults.itemShape(index, PairingMethod.entries.size),
            ) {
                Text(stringResource(if (method == PairingMethod.Scan) R.string.pair_scan else R.string.pair_manual))
            }
        }
    }
}

@Composable
internal fun ManualPairingForm(
    address: String,
    code: String,
    suggestedRelay: String?,
    enabled: Boolean,
    onAddressChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = address,
            onValueChange = onAddressChange,
            label = { Text(stringResource(R.string.pair_relay_label)) },
            placeholder = { Text(stringResource(R.string.pair_relay_example)) },
            supportingText = { Text(if (address.isBlank() && suggestedRelay != null)
                stringResource(R.string.pair_relay_default, suggestedRelay)
                else stringResource(R.string.pair_relay_help)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = enabled,
        )
        OutlinedTextField(
            value = code,
            onValueChange = onCodeChange,
            label = { Text(stringResource(R.string.pairing_code_label)) },
            placeholder = { Text(stringResource(R.string.pair_code_hint)) },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
        )
        Button(onClick = onSubmit, enabled = enabled && code.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.pairing_connect))
        }
    }
}
