package com.remodex.mobile.services

import android.util.Log
import com.remodex.mobile.core.model.RelayHealthParser
import com.remodex.mobile.core.model.RelayHealthSnapshot
import com.remodex.mobile.core.persistence.SessionPersistence
import com.remodex.mobile.core.transport.validateRelayUrl
import com.remodex.mobile.pairing.relayAddressOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val RELAY_HEALTH_LOG_TAG = "RemodexRelayHealth"

class RelayHealthClient(
    private val httpClient: OkHttpClient,
    private val sessionPersistence: SessionPersistence,
) {
    suspend fun fetchHealth(relayHostOverride: String = ""): RelayHealthSnapshot? = withContext(Dispatchers.IO) {
        val adjusted = relayAddressOrNull(relayHostOverride, sessionPersistence.loadRelaySnapshot().relayUrl)
            ?: return@withContext null
        val parsed = validateRelayUrl(adjusted)?.httpUrl ?: return@withContext null
        val healthUrl = parsed.newBuilder().encodedPath("/health").query(null).fragment(null).build()
        val request = Request.Builder().url(healthUrl).get().build()
        try {
            httpClient.newCall(request).execute().use { httpResponse ->
                if (httpResponse.code == 404) {
                    Log.i(RELAY_HEALTH_LOG_TAG, "Relay health endpoint unavailable host=${healthUrl.host} status=404")
                    return@withContext null
                }
                if (!httpResponse.isSuccessful) {
                    Log.w(
                        RELAY_HEALTH_LOG_TAG,
                        "Relay health returned failure host=${healthUrl.host} status=${httpResponse.code}",
                    )
                    return@withContext RelayHealthSnapshot(ok = false)
                }
                val body = httpResponse.body?.string().orEmpty()
                return@withContext RelayHealthParser.parse(body)
            }
        } catch (error: java.io.IOException) {
            Log.w(RELAY_HEALTH_LOG_TAG, "Relay health request failed host=${healthUrl.host}", error)
            null
        }
    }
}
