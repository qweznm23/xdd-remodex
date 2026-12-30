package com.remodex.mobile.ui.onboarding

import com.remodex.mobile.pairing.relayAddressOrNull

internal data class ManualPairingInput(
    val codeOrPayload: String,
    val relayUrl: String?,
)

private val manualPairingRelayUrlRegex = Regex("""(?i)(?:\b(?:wss?|https?)://[^\s,;)"']+|(?<!\S)(?:[a-z\d.-]+|\[[a-f\d:]+]):\d+(?:/relay)?(?=\s|$))""")
private val manualPairingCodeLabelRegex =
    Regex("""(?im)^\s*(?:pairing\s+)?code\s*[:=]\s*([A-Za-z0-9._:-]+)\s*$""")
private val manualPairingShortCodeRegex = Regex("""\b[ABCDEFGHJKLMNPQRSTUVWXYZ23456789]{8,12}\b""")
private val manualPairingTokenRegex = Regex("""[A-Za-z0-9._:-]{4,256}""")

internal fun parseManualPairingInput(rawText: String): ManualPairingInput {
    val trimmed = rawText.trim()
    if (trimmed.isEmpty()) return ManualPairingInput(codeOrPayload = "", relayUrl = null)

    if (trimmed.startsWith("{") || trimmed.startsWith("RMX1:")) {
        return ManualPairingInput(codeOrPayload = trimmed, relayUrl = null)
    }
    val relayUrl = extractManualRelayUrl(trimmed)

    val labeledCode = manualPairingCodeLabelRegex.find(trimmed)?.groups?.get(1)?.value
    if (!labeledCode.isNullOrBlank()) {
        return ManualPairingInput(codeOrPayload = labeledCode.trim(), relayUrl = relayUrl)
    }

    val textWithoutRelay =
        relayUrl?.let { trimmed.replace(it, " ") } ?: trimmed
    if (manualPairingShortCodeRegex.matches(com.remodex.mobile.data.normalizeShortPairingCode(textWithoutRelay))) {
        return ManualPairingInput(textWithoutRelay.trim(), relayUrl)
    }
    val shortCode = manualPairingShortCodeRegex.find(textWithoutRelay.uppercase())?.value
    if (!shortCode.isNullOrBlank()) {
        return ManualPairingInput(codeOrPayload = shortCode, relayUrl = relayUrl)
    }

    val token =
        manualPairingTokenRegex
            .findAll(textWithoutRelay)
            .map { it.value.trim() }
            .firstOrNull { token ->
                !token.equals("code", ignoreCase = true) &&
                    !token.equals("pairing", ignoreCase = true)
            }
    return ManualPairingInput(codeOrPayload = token ?: textWithoutRelay.trim(), relayUrl = relayUrl)
}

private fun extractManualRelayUrl(rawText: String): String? =
    manualPairingRelayUrlRegex
        .find(rawText)
        ?.value
        ?.trim()
        ?.trimEnd('.', ',', ';', ')', ']', '}', '"', '\'')
        ?.takeIf { it.isNotBlank() }

/** Never try another saved computer after the user specified a relay. */
internal fun manualPairingRoute(address: String, input: ManualPairingInput, defaultRelay: String?): String? {
    val explicit = address.trim().ifEmpty { input.relayUrl.orEmpty() }
    return if (explicit.isNotEmpty()) relayAddressOrNull(explicit)
    else defaultRelay?.let { relayAddressOrNull(it) }
}
