package com.remodex.mobile

import android.content.Context
import com.remodex.mobile.beta.BetaDeviceInfo
import com.remodex.mobile.beta.BetaEngagementClient
import com.remodex.mobile.beta.BetaEngagementRepository
import com.remodex.mobile.beta.BetaTesterStore
import com.remodex.mobile.beta.SharedPreferencesBetaKeyValueStore
import com.remodex.mobile.core.persistence.AIChangeSetPersistence
import com.remodex.mobile.core.persistence.CodexMessagePersistence
import com.remodex.mobile.core.persistence.SessionPersistence
import com.remodex.mobile.core.security.SecureStore
import com.remodex.mobile.core.config.FeatureFlags
import com.remodex.mobile.core.readRemodexAppVersionName
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.data.PetCompanionStore
import com.remodex.mobile.services.RelayHealthClient
import com.remodex.mobile.services.SubscriptionService
import com.remodex.mobile.services.CodexService
import com.remodex.mobile.terminal.SecureTerminalKeyValueStore
import com.remodex.mobile.terminal.TerminalProfileRepository
import com.remodex.mobile.terminal.TerminalTrustedHostRepository
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient

/** Application-wide services (secure store, persistence, OkHttp, bridge client). */
object AppContainer {
    private val pendingNotificationThreadLock = Any()

    @Volatile
    private var pendingNotificationThreadId: String? = null

    @Volatile
    private var pendingStartNewChat: Boolean = false

    @Volatile
    private var pendingStartVoiceInput: Boolean = false

    private val _pendingVoiceInputVersion = MutableStateFlow(0L)
    val pendingVoiceInputVersion: StateFlow<Long> = _pendingVoiceInputVersion.asStateFlow()

    /** Set when the user taps a Quick Settings tile or launcher shortcut to start a new chat. */
    fun requestStartNewChat() {
        synchronized(pendingNotificationThreadLock) {
            pendingStartNewChat = true
            pendingNotificationThreadId = null
        }
    }

    /** Set when the user taps the Voice Chat Quick Settings tile to start a voice-dictated draft. */
    fun requestStartVoiceChat() {
        synchronized(pendingNotificationThreadLock) {
            pendingStartNewChat = true
            pendingStartVoiceInput = true
            pendingNotificationThreadId = null
        }
        _pendingVoiceInputVersion.value = _pendingVoiceInputVersion.value + 1L
    }

    fun consumePendingVoiceInput(): Boolean =
        synchronized(pendingNotificationThreadLock) {
            val v = pendingStartVoiceInput
            pendingStartVoiceInput = false
            v
        }

    fun consumePendingStartNewChat(): Boolean =
        synchronized(pendingNotificationThreadLock) {
            val v = pendingStartNewChat
            pendingStartNewChat = false
            v
        }

    /** Set when the user taps a local notification ([RemodexLocalNotificationPresenter]). */
    fun setPendingOpenThreadFromNotification(threadId: String?) {
        val t = threadId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(pendingNotificationThreadLock) {
            pendingNotificationThreadId = t
        }
    }

    fun consumePendingOpenThreadFromNotification(): String? =
        synchronized(pendingNotificationThreadLock) {
            val v = pendingNotificationThreadId
            pendingNotificationThreadId = null
            v
        }

    lateinit var appContext: Context
        private set

    lateinit var secureStore: SecureStore
        private set

    lateinit var messagePersistence: CodexMessagePersistence
        private set

    lateinit var aiChangeSetPersistence: AIChangeSetPersistence
        private set

    lateinit var sessionPersistence: SessionPersistence
        private set

    lateinit var httpClient: OkHttpClient
        private set

    lateinit var httpCallClient: OkHttpClient
        private set

    lateinit var codexRepository: CodexRepository
        private set

    lateinit var betaEngagementRepository: BetaEngagementRepository
        private set

    lateinit var terminalProfileRepository: TerminalProfileRepository
        private set

    lateinit var terminalTrustedHostRepository: TerminalTrustedHostRepository
        private set

    lateinit var petCompanionStore: PetCompanionStore
        private set

    lateinit var subscriptionService: SubscriptionService
        private set

    lateinit var relayHealthClient: RelayHealthClient
        private set

    internal lateinit var imagePreviews: com.remodex.mobile.services.WorkspacePreviewCache
        private set

    internal lateinit var appUpdates: com.remodex.mobile.update.AppUpdateController
        private set

    fun initialize(context: Context) {
        val app = context.applicationContext
        appContext = app
        imagePreviews = com.remodex.mobile.services.WorkspacePreviewCache(java.io.File(app.cacheDir,"workspace-previews"))
        secureStore = SecureStore(app)
        val terminalStore = SecureTerminalKeyValueStore(secureStore)
        terminalProfileRepository = TerminalProfileRepository(terminalStore)
        terminalTrustedHostRepository = TerminalTrustedHostRepository(terminalStore)
        messagePersistence = CodexMessagePersistence(app, secureStore)
        aiChangeSetPersistence = AIChangeSetPersistence(app)
        sessionPersistence = SessionPersistence(secureStore, app)
        httpCallClient =
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
        appUpdates = com.remodex.mobile.update.AppUpdateController(app, httpCallClient) {
            com.remodex.mobile.update.updateUrlFromRelay(
                sessionPersistence.loadRelaySnapshot().relayUrl,
                sessionPersistence.loadLocalRelayHostOverride().orEmpty(),
            )
        }
        httpClient =
            httpCallClient.newBuilder()
                .pingInterval(30, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        codexRepository =
            CodexService(
                context = app,
                httpClient = httpClient,
                httpCallClient = httpCallClient,
                secureStore = secureStore,
                sessionPersistence = sessionPersistence,
                messagePersistence = messagePersistence,
                changeLedger = aiChangeSetPersistence,
            )
        val betaStore = BetaTesterStore(SharedPreferencesBetaKeyValueStore(app))
        val betaApi =
            if (FeatureFlags.betaEngagementEnabled) {
                BetaEngagementClient(
                    httpClient = httpCallClient,
                    baseUrl = BuildConfig.BETA_API_BASE_URL,
                    apiKey = BuildConfig.BETA_API_KEY,
                )
            } else {
                null
            }
        betaEngagementRepository =
            BetaEngagementRepository(
                enabled = FeatureFlags.betaEngagementEnabled,
                store = betaStore,
                api = betaApi,
                appVersionProvider = { readRemodexAppVersionName(app) },
                deviceModelProvider = { BetaDeviceInfo.coarseDeviceModel() },
                deviceKeyProvider = { BetaDeviceInfo.stableBetaDeviceKey(app) },
            )
        petCompanionStore = PetCompanionStore(app)
        subscriptionService = SubscriptionService(app)
        relayHealthClient = RelayHealthClient(httpCallClient, sessionPersistence)
    }
}
