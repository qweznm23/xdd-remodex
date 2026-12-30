package com.remodex.mobile.pairing

import com.remodex.mobile.core.transport.validateRelayUrl

/** A complete address stands alone. A bare host replaces only the host on an existing route. */
internal fun relayAddressOrNull(input: String, saved: String? = null): String? {
    val address = input.trim()
    val base = saved?.let { validateRelayUrl(it) }
    if (address.isBlank()) return base?.websocketUrl
    if (address.any { it.isWhitespace() || it.isISOControl() || it in "@?#\\" }) return null
    val explicitScheme = "://" in address
    val authority = address.substringAfter("://").substringBefore('/')
    if (authority.isEmpty() || authority.endsWith(':')) return null
    val scheme = if (base?.cleartext == false) "wss" else "ws"
    val parsed = validateRelayUrl(if (explicitScheme) address else "$scheme://$address") ?: return null
    val url = parsed.httpUrl
    if (url.port == 0) return null
    val path = url.encodedPath.trimEnd('/')
    if (path.isNotEmpty() && !path.endsWith("/relay")) return null
    val hasPort = ':' in authority.substringAfterLast(']')
    val destination = when {
        !explicitScheme && base != null && address.trimEnd('/') == authority -> {
            val builder = base.httpUrl.newBuilder().host(url.host)
            if (hasPort) builder.port(url.port)
            builder.build()
        }
        !explicitScheme && !hasPort && path.isEmpty() -> return null
        else -> url.newBuilder().encodedPath(path.ifEmpty { "/relay" }).build()
    }
    return validateRelayUrl(destination.toString())?.websocketUrl
}
