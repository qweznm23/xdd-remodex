package com.remodex.mobile.ui.onboarding

import com.remodex.mobile.core.model.CODEX_PAIRING_QR_VERSION
import com.remodex.mobile.core.persistence.RelaySessionSnapshot
import com.remodex.mobile.data.QrPairingValidationResult
import com.remodex.mobile.data.resolvePairingCode
import com.remodex.mobile.data.validatePairingQrCode
import com.remodex.mobile.pairing.applyRelayHostOverride
import com.remodex.mobile.pairing.buildWebSocketConnectParams
import com.remodex.mobile.pairing.relayAddressOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.Base64
import kotlin.test.*

class ManualPairingInputTest {
    private val saved = "wss://old.example:9443/team/relay"
    private val input = parseManualPairingInput("ab23-cd34ef")

    @Test fun freshPhoneNeedsAnAddressForShortCodes() {
        assertNull(manualPairingRoute("", input, null))
        assertEquals("ws://192.0.2.44:12345/relay", manualPairingRoute("192.0.2.44:12345", input, null))
        assertEquals("wss://new.example/relay", manualPairingRoute("https://new.example", input, null))
        assertEquals("ws://[2001:db8::1]:9010/relay", manualPairingRoute("[2001:db8::1]:9010", input, null))
        assertEquals(saved, manualPairingRoute("", input, saved))
    }

    @Test fun explicitAddressWinsAndMalformedAddressNeverFallsBack() {
        val pasted = parseManualPairingInput("wss://another.example/team/relay\nPairing code: AB23-CD34EF")
        assertEquals("wss://another.example/team/relay", manualPairingRoute("", pasted, saved))
        assertEquals("ws://new.example:8123/relay", manualPairingRoute("new.example:8123", pasted, saved))
        val both = parseManualPairingInput("192.0.2.2:9234 AB23CD34EF")
        assertEquals("ws://192.0.2.2:9234/relay", manualPairingRoute("", both, saved))
        assertEquals("AB23CD34EF", both.codeOrPayload)
        for (bad in listOf("ws://", "bad host", "ftp://old", "x:99999", "unknown", "ws://x@host", "wss://x/relay/session", "wss://host?key=value")) {
            assertNull(manualPairingRoute(bad, pasted, saved), bad)
        }
    }

    @Test fun oldHostOverridesKeepTheExistingPathAndCanReplaceThePort() {
        assertEquals("wss://new.example:9443/team/relay", applyRelayHostOverride(saved, "new.example"))
        assertEquals("wss://new.example:9210/team/relay", applyRelayHostOverride(saved, "new.example:9210"))
        assertEquals("ws://new.example:9210/relay", applyRelayHostOverride(saved, "ws://new.example:9210"))
        assertEquals("ws://new.example:9210/relay", relayAddressOrNull("new.example:9210", null))
    }

    @Test fun fullPayloadsRemainSelfContained() {
        val json = """{"v":$CODEX_PAIRING_QR_VERSION,"relay":"$saved","sessionId":"test","macDeviceId":"mac","macIdentityPublicKey":"${Base64.getEncoder().encodeToString(ByteArray(32))}","expiresAt":9999999999999}"""
        for (raw in listOf(json, "RMX1:" + Base64.getUrlEncoder().encodeToString(json.toByteArray()))) {
            val parsed = parseManualPairingInput(raw)
            assertNull(parsed.relayUrl)
            assertEquals(saved, assertIs<QrPairingValidationResult.Success>(validatePairingQrCode(parsed.codeOrPayload)).payload.relay)
        }
    }

    @Test fun codeLookupUsesEnteredRelayThroughToWebSocket() = runTest {
        MockWebServer().use { server ->
            val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
            server.enqueue(MockResponse().setBody("""{"ok":true,"v":$CODEX_PAIRING_QR_VERSION,"sessionId":"test","macDeviceId":"mac","macIdentityPublicKey":"$key","expiresAt":9999999999999}"""))
            server.start()
            val route = assertNotNull(manualPairingRoute("127.0.0.1:${server.port}", input, null))
            val code = assertIs<QrPairingValidationResult.ShortCode>(validatePairingQrCode(input.codeOrPayload))
            val result = resolvePairingCode(OkHttpClient(), route, code.code)
            val payload = assertIs<QrPairingValidationResult.Success>(result).payload
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/v1/pairing/code/resolve", request.path)
            assertEquals("""{"code":"AB23CD34EF"}""", request.body.readUtf8())
            assertEquals("ws://127.0.0.1:${server.port}/relay", payload.relay)
            val snap = RelaySessionSnapshot(relayUrl = payload.relay, relaySessionId = payload.sessionId)
            assertEquals("ws://192.0.2.44:12345/relay/test", buildWebSocketConnectParams(snap, "192.0.2.44:12345").first)
        }
    }

    @Test fun lookupDoesNotFollowRedirectsAndPreservesFailures() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", server.url("/elsewhere")))
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"ok":false,"code":"pairing_code_unavailable"}"""))
            val client = OkHttpClient()
            val relay = server.url("/relay").toString()
            val redirect = assertIs<QrPairingValidationResult.ScanError>(resolvePairingCode(client, relay, "AB23CD34EF"))
            assertEquals(1, server.requestCount)
            assertEquals(307, redirect.httpStatus)
            assertNotNull(redirect.cause)
            val refusal = assertIs<QrPairingValidationResult.ScanError>(resolvePairingCode(client, relay, "AB23CD34EF"))
            assertEquals(404, refusal.httpStatus)
            assertEquals("pairing_code_unavailable", refusal.code)
        }
    }

    @Test fun lookupCancellationPropagates() = runTest {
        val client = OkHttpClient.Builder().addInterceptor { throw CancellationException("cancel lookup") }.build()
        assertFailsWith<CancellationException> { resolvePairingCode(client, saved, "AB23CD34EF") }
        Unit
    }
}
