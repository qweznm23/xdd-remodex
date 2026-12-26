package com.remodex.mobile.ui.turn

import android.annotation.SuppressLint
import android.util.Base64
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.remodex.mobile.R
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.ui.theme.CodeFontFamily
import com.remodex.mobile.ui.theme.RemodexModalBottomSheet
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.RemodexSheetHeightTier
import com.remodex.mobile.ui.theme.RemodexSheetScaffold
import java.io.ByteArrayInputStream
import java.net.URI
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

internal val LocalOpenLocalhostPreview = staticCompositionLocalOf<((String) -> Unit)?> { null }

private val ALLOWED_LOCALHOST_HOSTS = setOf("localhost", "127.0.0.1", "::1", "[::1]")

/**
 * Normalizes a user-entered port or loopback URL into a canonical `http://localhost:...` URL.
 * Returns null for non-loopback hosts, non-HTTP schemes, or invalid ports.
 */
internal fun normalizeLocalhostPreviewUrl(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val candidate = when {
        trimmed.all { it.isDigit() } -> {
            val port = trimmed.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
            "http://localhost:$port/"
        }
        trimmed.startsWith("localhost:", ignoreCase = true) ||
            trimmed.startsWith("127.0.0.1:", ignoreCase = true) -> "http://$trimmed"
        else -> trimmed
    }
    val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
    if (!uri.scheme.equals("http", ignoreCase = true)) return null
    if (!uri.userInfo.isNullOrEmpty()) return null
    val host = uri.host?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    if (host !in ALLOWED_LOCALHOST_HOSTS) return null
    val port = if (uri.port == -1) 80 else uri.port
    if (port !in 1..65535) return null
    val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
    val query = uri.rawQuery?.let { "?$it" }.orEmpty()
    val fragment = uri.rawFragment?.let { "#$it" }.orEmpty()
    val portSuffix = if (uri.port == -1) "" else ":$port"
    return "http://$host$portSuffix$path$query$fragment"
}

internal fun isLocalhostPreviewUrl(raw: String?): Boolean {
    val trimmed = raw?.trim().orEmpty()
    if (!trimmed.startsWith("http://", ignoreCase = true)) return false
    return normalizeLocalhostPreviewUrl(trimmed) != null
}

private fun parseMimeAndCharset(contentType: String?): Pair<String, String> {
    val raw = contentType?.trim().orEmpty()
    if (raw.isEmpty()) return "application/octet-stream" to "utf-8"
    val parts = raw.split(';').map { it.trim() }
    val mime = parts.firstOrNull()?.takeIf { it.isNotEmpty() } ?: "application/octet-stream"
    val charset = parts.drop(1)
        .firstOrNull { it.startsWith("charset=", ignoreCase = true) }
        ?.substringAfter('=')
        ?.trim()
        ?.trim('"')
        ?.takeIf { it.isNotEmpty() }
        ?: "utf-8"
    return mime to charset
}

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalhostPreviewSheet(
    initialUrl: String?,
    repository: CodexRepository,
    onDismiss: () -> Unit,
) {
    val normalizedInitial = remember(initialUrl) { normalizeLocalhostPreviewUrl(initialUrl).orEmpty() }
    var addressInput by remember(initialUrl) { mutableStateOf(normalizedInitial.ifBlank { "http://localhost:3000/" }) }
    var activeUrl by remember(initialUrl) { mutableStateOf(normalizedInitial.takeIf { it.isNotBlank() }) }
    var pageLoading by remember { mutableStateOf(false) }
    var boundaryError by remember { mutableStateOf<String?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }

    val invalidUrlText = stringResource(R.string.localhost_preview_invalid_url)
    val notListeningText = stringResource(R.string.localhost_preview_not_listening)
    val timeoutText = stringResource(R.string.localhost_preview_timeout)
    val portBlockedText = stringResource(R.string.localhost_preview_port_blocked)
    val externalRedirectText = stringResource(R.string.localhost_preview_external_redirect)
    val sseUnsupportedText = stringResource(R.string.localhost_preview_sse_unsupported)

    fun openEnteredUrl() {
        val next = normalizeLocalhostPreviewUrl(addressInput)
        if (next == null) {
            boundaryError = invalidUrlText
            return
        }
        boundaryError = null
        addressInput = next
        if (activeUrl == next) {
            webViewRef?.reload()
        } else {
            activeUrl = next
            webViewRef?.loadUrl(next)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, webViewRef) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> webViewRef?.onPause()
                Lifecycle.Event.ON_RESUME -> webViewRef?.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    RemodexModalBottomSheet(
        onDismissRequest = onDismiss,
        detent = RemodexSheetDetent.Compact,
        sheetGesturesEnabled = true,
    ) {
        RemodexSheetScaffold(
            title = stringResource(R.string.localhost_preview_title),
            subtitle = stringResource(R.string.localhost_preview_ws_note),
            maxHeightFraction = RemodexSheetDetent.Compact.maxHeightFraction,
            fixedHeightFraction = RemodexSheetHeightTier.Large.heightFraction,
            headerActions = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(enabled = canGoBack, onClick = { webViewRef?.goBack() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.localhost_preview_back_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(enabled = canGoForward, onClick = { webViewRef?.goForward() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                            contentDescription = stringResource(R.string.localhost_preview_forward_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(enabled = activeUrl != null, onClick = { boundaryError = null; webViewRef?.reload() }) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.localhost_preview_refresh_cd),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = addressInput,
                        onValueChange = { addressInput = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFontFamily),
                        placeholder = {
                            Text(
                                text = stringResource(R.string.localhost_preview_url_placeholder),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { openEnteredUrl() }),
                    )
                    Button(onClick = ::openEnteredUrl) {
                        Text(stringResource(R.string.localhost_preview_go))
                    }
                }

                if (pageLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                boundaryError?.let { err ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                if (activeUrl != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    ) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    overScrollMode = android.view.View.OVER_SCROLL_NEVER
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    settings.cacheMode = WebSettings.LOAD_NO_CACHE
                                    webViewClient = object : WebViewClient() {
                                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                            pageLoading = true
                                            url?.let { addressInput = it }
                                            canGoBack = view?.canGoBack() == true
                                            canGoForward = view?.canGoForward() == true
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            pageLoading = false
                                            canGoBack = view?.canGoBack() == true
                                            canGoForward = view?.canGoForward() == true
                                        }

                                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                            val target = request?.url?.toString() ?: return true
                                            // Keep navigation strictly inside loopback URLs.
                                            return !isLocalhostPreviewUrl(target)
                                        }

                                        override fun shouldInterceptRequest(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                        ): WebResourceResponse? {
                                            val reqUrl = request?.url?.toString() ?: return null
                                            if (!isLocalhostPreviewUrl(reqUrl)) return null
                                            val isMainFrame = request.isForMainFrame
                                            val method = request.method ?: "GET"
                                            val headerMap = buildMap<String, JSONValue> {
                                                request.requestHeaders?.forEach { (k, v) ->
                                                    if (!k.isNullOrBlank() && v != null) put(k, JSONValue.Str(v))
                                                }
                                            }
                                            val rpcResult = runCatching {
                                                runBlocking {
                                                    withTimeoutOrNull(15_000L) {
                                                        repository.sendRequest(
                                                            "remodex/localhost/proxyFetch",
                                                            JSONValue.Obj(
                                                                mapOf(
                                                                    "url" to JSONValue.Str(reqUrl),
                                                                    "method" to JSONValue.Str(method),
                                                                    "headers" to JSONValue.Obj(headerMap),
                                                                ),
                                                            ),
                                                        )
                                                    }
                                                }
                                            }.getOrNull()

                                            if (rpcResult == null) {
                                                if (isMainFrame) view?.post { boundaryError = timeoutText }
                                                return WebResourceResponse("text/plain", "utf-8", 504, "Gateway Timeout", emptyMap(), ByteArrayInputStream(timeoutText.toByteArray()))
                                            }
                                            rpcResult.error?.let { err ->
                                                val errCode = err.data?.objectValue?.get("errorCode")?.stringValue
                                                val human = when (errCode) {
                                                    "LOCALHOST_NOT_LISTENING" -> notListeningText
                                                    "LOCALHOST_TIMEOUT" -> timeoutText
                                                    "LOCALHOST_PORT_BLOCKED" -> portBlockedText
                                                    "LOCALHOST_EXTERNAL_REDIRECT_BLOCKED" -> externalRedirectText
                                                    "LOCALHOST_EVENT_STREAM_UNSUPPORTED" -> sseUnsupportedText
                                                    else -> err.message
                                                }
                                                if (isMainFrame) view?.post { boundaryError = human }
                                                return WebResourceResponse("text/plain", "utf-8", 502, "Bad Gateway", emptyMap(), ByteArrayInputStream(human.toByteArray()))
                                            }
                                            val obj = rpcResult.result?.objectValue ?: return null
                                            if (isMainFrame) view?.post { boundaryError = null }
                                            val status = obj["status"]?.intValue ?: 200
                                            val statusText = obj["statusText"]?.stringValue?.takeIf { it.isNotBlank() } ?: "OK"
                                            val (mime, charset) = parseMimeAndCharset(obj["contentType"]?.stringValue)
                                            val bodyBytes = obj["bodyBase64"]?.stringValue
                                                ?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
                                                ?: ByteArray(0)
                                            val respHeaders = buildMap<String, String> {
                                                obj["headers"]?.objectValue?.forEach { (k, v) ->
                                                    val textVal = v.stringValue
                                                    if (textVal != null && !k.equals("content-encoding", true)) {
                                                        put(k, textVal)
                                                    }
                                                }
                                            }
                                            return WebResourceResponse(
                                                mime,
                                                charset,
                                                status.coerceIn(100, 599),
                                                statusText,
                                                respHeaders,
                                                ByteArrayInputStream(bodyBytes),
                                            )
                                        }
                                    }
                                    webViewRef = this
                                    loadUrl(activeUrl!!)
                                }
                            },
                            update = { view ->
                                webViewRef = view
                            },
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.localhost_preview_invalid_url),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
