package com.remodex.mobile.ui.turn

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import java.net.URI
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Extracts the host for external HTTP(S) image links that should require explicit user consent
 * before issuing outbound network requests. Local files, data URIs, localhost, and RFC1918 LAN
 * addresses return null so local screenshots and workspace previews load immediately.
 */
internal fun extractExternalImageHost(link: String?): String? {
    val trimmed = link?.trim().orEmpty()
    if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
        return null
    }
    val host = runCatching { URI(trimmed).host }.getOrNull()?.trim()?.lowercase()
        ?.takeIf { it.isNotEmpty() }
        ?: return null
    if (isLocalOrPrivateHost(host)) return null
    return host
}

private fun isLocalOrPrivateHost(host: String): Boolean {
    if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]" || host.endsWith(".local")) {
        return true
    }
    if (host.startsWith("10.") || host.startsWith("192.168.")) return true
    if (host.startsWith("172.")) {
        val second = host.removePrefix("172.").substringBefore('.').toIntOrNull()
        if (second != null && second in 16..31) return true
    }
    return false
}

internal object ExternalImageConsentStore {
    private val _allowedUrls = MutableStateFlow<Set<String>>(emptySet())
    private val _allowedHosts = MutableStateFlow<Set<String>>(emptySet())

    val allowedUrls: StateFlow<Set<String>> = _allowedUrls.asStateFlow()
    val allowedHosts: StateFlow<Set<String>> = _allowedHosts.asStateFlow()

    fun isAllowed(url: String, host: String): Boolean =
        url in _allowedUrls.value || host.lowercase() in _allowedHosts.value

    fun allowUrl(url: String) {
        _allowedUrls.update { it + url }
    }

    fun allowHost(host: String) {
        _allowedHosts.update { it + host.lowercase() }
    }

    internal fun resetForTesting() {
        _allowedUrls.value = emptySet()
        _allowedHosts.value = emptySet()
    }
}

@Composable
internal fun ExternalImageConsentCard(
    host: String,
    url: String,
    onLoadOnce: () -> Unit,
    onAllowHost: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.external_image_privacy_title),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.external_image_privacy_host, host),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = url,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(onClick = onLoadOnce) {
                    Text(stringResource(R.string.external_image_load_once))
                }
                TextButton(onClick = onAllowHost) {
                    Text(stringResource(R.string.external_image_allow_host, host))
                }
            }
        }
    }
}
