package com.yokhan.gates.app.auth

import android.app.PendingIntent
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.AtomicFile
import android.util.Log
import androidx.lifecycle.lifecycleScope
import androidx.room.withTransaction
import com.yokhan.gates.app.backup.ProfileMutations
import com.yokhan.gates.app.backup.ProfileMutationGate
import com.yokhan.gates.app.manifest.YokhanRouteManifestManager
import com.yokhan.gates.app.manifest.YokhanRouteManifestStore
import com.yokhan.gates.app.manifest.YokhanRouteManifestVerifier
import com.yokhan.gates.app.ui.MainActivity
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ktx.app
import moe.matsuri.nb4a.proxy.config.ConfigBean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import net.openid.appauth.AppAuthConfiguration
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import net.openid.appauth.connectivity.ConnectionBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.ConnectionPool
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

internal data class XhttpProfileRef(
    val name: String,
    val label: String,
)

internal data class GatesAppMeResponse(
    val accountLabel: String = "",
    val devices: List<XhttpProfileRef> = emptyList(),
    val pending: Boolean = false,
    val requestId: String = "",
)

internal fun parseAppMeResponse(rawJson: String): GatesAppMeResponse {
    val root = runCatching { JsonParser.parseString(rawJson) }
        .getOrNull()
        ?.takeIf { it.isJsonObject }
        ?.asJsonObject
        ?: return GatesAppMeResponse()

    fun JsonObject.stringOrBlank(key: String): String =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()

    val status = root.stringOrBlank("status")
    val pending = status.equals("pending", ignoreCase = true)
    val requestId = root.stringOrBlank("request_id")
    val accountLabel = listOf("username", "email", "preferred_username", "subject")
        .firstNotNullOfOrNull { key -> root.stringOrBlank(key).takeIf { it.isNotBlank() } }
        .orEmpty()

    val seen = linkedSetOf<String>()
    val parsedDevices = mutableListOf<XhttpProfileRef>()
    val devicesElement = root.get("devices")
    if (devicesElement != null && devicesElement.isJsonArray) {
        devicesElement.asJsonArray.forEach { element ->
            when {
                element.isJsonPrimitive -> {
                    val name = element.asString.trim()
                    if (name.isNotBlank() && seen.add(name)) {
                        parsedDevices.add(XhttpProfileRef(name, name))
                    }
                }
                element.isJsonObject -> {
                    val deviceObj = element.asJsonObject
                    val name = deviceObj.stringOrBlank("name")
                    if (name.isNotBlank() && seen.add(name)) {
                        val label = deviceObj.stringOrBlank("label").ifBlank { name }
                        parsedDevices.add(XhttpProfileRef(name, label))
                    }
                }
            }
        }
    }
    if (parsedDevices.isEmpty()) {
        val singular = root.stringOrBlank("device")
        if (singular.isNotBlank() && seen.add(singular)) {
            parsedDevices.add(XhttpProfileRef(singular, singular))
        }
    }

    return GatesAppMeResponse(
        accountLabel = accountLabel,
        devices = parsedDevices.sortedBy { if (it.name == "main") 0 else 1 },
        pending = pending,
        requestId = requestId,
    )
}

internal fun buildManifestRequestUrl(
    baseUrl: String,
    manifestVersion: Int,
    deviceName: String? = null,
): String {
    return (baseUrl.trimEnd('/') + "/api/app/manifest")
        .toHttpUrl()
        .newBuilder()
        .addQueryParameter("v", manifestVersion.toString())
        .apply {
            if (!deviceName.isNullOrBlank()) {
                addQueryParameter("device", deviceName.trim())
            }
        }
        .build()
        .toString()
}

internal fun buildAppLinksRequestUrl(baseUrl: String): String =
    baseUrl.trimEnd('/') + "/api/app/links"

object YokhanKeycloakAuth {
    private val sessionGate by lazy { ProfileMutationGate(File(app.filesDir, "auth-session.lock")) }
    private val authScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private var deliveredResult: Intent? = null
    @Volatile
    internal var awaitingBrowserCallback: Boolean = false
    @Volatile
    internal var tokenExchangeInFlight: Boolean = false
    private val mutableSessionAvailable = MutableStateFlow(false)
    val sessionAvailable = mutableSessionAvailable.asStateFlow()
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val mutableAwaitingBrowser = MutableStateFlow(false)
    val awaitingBrowser = mutableAwaitingBrowser.asStateFlow()
    private val mutableAccountLabel = MutableStateFlow("")
    val accountLabel = mutableAccountLabel.asStateFlow()
    private val mutableAccessPending = MutableStateFlow(false)
    val accessPending = mutableAccessPending.asStateFlow()
    private val mutableAccessUnlinked = MutableStateFlow(false)
    val accessUnlinked = mutableAccessUnlinked.asStateFlow()
    private val mutableLastErrorMessage = MutableStateFlow("")
    val lastErrorMessage = mutableLastErrorMessage.asStateFlow()
    private const val LOG_TAG = "GatesAuth"
    internal const val ACTION_AUTH_COMPLETE = "com.yokhan.gates.app.auth.COMPLETE"
    internal const val ACTION_AUTH_CANCELLED = "com.yokhan.gates.app.auth.CANCELLED"
    internal const val ACTION_AUTH_RETURN = "com.yokhan.gates.app.auth.RETURN"
    internal const val EXTRA_AUTH_RESULT_ACTION = "com.yokhan.gates.app.auth.EXTRA_RESULT_ACTION"
    internal const val EXTRA_AUTH_RESULT_INTENT = "com.yokhan.gates.app.auth.EXTRA_RESULT_INTENT"
    private const val AUTH_COMPLETE_REQUEST_CODE = 24061
    private const val AUTH_CANCEL_REQUEST_CODE = 24062
    private const val AUTH_HTTP_TIMEOUT_MS = 5_000

    private val authConnectionBuilder = ConnectionBuilder { uri ->
        require(uri.scheme == "https") { "Only HTTPS auth endpoints are supported" }
        (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
            connectTimeout = AUTH_HTTP_TIMEOUT_MS
            readTimeout = AUTH_HTTP_TIMEOUT_MS
            instanceFollowRedirects = false
        }
    }

    internal fun createAuthorizationService(context: Context): AuthorizationService {
        val config = AppAuthConfiguration.Builder()
            .setConnectionBuilder(authConnectionBuilder)
            .build()
        return AuthorizationService(context, config)
    }

    internal val sharedHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(6, 2, TimeUnit.MINUTES))
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private fun authHttpClient(): OkHttpClient = sharedHttpClient

    private fun candidateAppApiBases(): List<String> =
        candidateBootstrapApiBases(BuildConfig.YOKHAN_APP_API_BASE_URL)

    fun isAuthReturnIntent(intent: Intent?): Boolean = intent?.action == ACTION_AUTH_RETURN

    /**
     * Called from MainActivity.onResume() to recover when the user abandons
     * Chrome Custom Tabs without completing OAuth and returns to GATES.
     */
    fun onHostResumed(hasPendingAuthCallbackIntent: Boolean = false) {
        if (!hasPendingAuthCallbackIntent && awaitingBrowserCallback && !tokenExchangeInFlight) {
            awaitingBrowserCallback = false
            mutableAwaitingBrowser.value = false
            mutableBusy.value = false
        }
    }

    fun cancelLogin(context: Context? = null) {
        awaitingBrowserCallback = false
        mutableAwaitingBrowser.value = false
        tokenExchangeInFlight = false
        mutableBusy.value = false
        context?.applicationContext
            ?.getSharedPreferences("gates_auth_request", Context.MODE_PRIVATE)
            ?.edit()
            ?.clear()
            ?.apply()
    }

    internal fun markAwaitingBrowserForTest() {
        awaitingBrowserCallback = true
        mutableAwaitingBrowser.value = true
        tokenExchangeInFlight = false
        mutableBusy.value = true
    }

    internal fun markTokenExchangeInFlightForTest() {
        awaitingBrowserCallback = false
        mutableAwaitingBrowser.value = false
        tokenExchangeInFlight = true
        mutableBusy.value = true
    }

    suspend fun restoreSession(context: Context) = withContext(Dispatchers.IO) {
        sessionGate.withLock {
            val authorized = YokhanAuthStore.load(context)?.isAuthorized == true
            mutableSessionAvailable.value = authorized
            mutableAccountLabel.value = if (authorized) {
                YokhanAuthStore.loadAccountLabel(context)
            } else {
                ""
            }
        }
    }

    fun signOut(activity: MainActivity) {
        if (mutableBusy.value) return
        val appContext = activity.applicationContext
        mutableBusy.value = true
        mutableSessionAvailable.value = false
        mutableAccountLabel.value = ""
        mutableAccessPending.value = false
        mutableAccessUnlinked.value = false
        mutableLastErrorMessage.value = ""
        authScope.launch {
            var shouldStopTunnel = false
            try {
                sessionGate.withLock { YokhanAuthStore.clear(appContext) }
                runCatching { YokhanBootstrapAccess.revokeBestEffort(appContext) }
                YokhanBootstrapAccess.clearLocalState(appContext)
                shouldStopTunnel = clearAppAccountProfiles(appContext)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(LOG_TAG, "sign_out_cleanup_failed type=${error.javaClass.simpleName}")
            } finally {
                mutableBusy.value = false
            }
            withContext(Dispatchers.Main) {
                if (shouldStopTunnel && DataStore.serviceState.canStop) {
                    SagerNet.stopServiceAsync()
                }
                if (!activity.isFinishing && !activity.isDestroyed) {
                    activity.showDashboardMessage(R.string.yokhan_auth_signed_out)
                }
            }
        }
    }

    private suspend fun clearAppAccountProfiles(appContext: Context): Boolean {
        var removedActiveProfile = false
        ProfileMutations.withLock {
            DataStore.flushConfiguration()
            DataStore.refreshConfiguration()
            val groupName = appContext.getString(R.string.yokhan_auth_group_name)
            DataStore.ensureGroupsLoaded()
            val group = SagerDatabase.groupDao.allGroups().firstOrNull {
                it.type == GroupType.BASIC && it.name == groupName
            } ?: return@withLock
            SagerDatabase.instance.withTransaction {
                val existing = SagerDatabase.proxyDao.getByGroup(group.id)
                val removedIds = existing.map { it.id }.toSet()
                if (removedIds.isEmpty()) return@withTransaction
                removedIds.forEach { SagerDatabase.proxyDao.deleteById(it) }
                if (DataStore.selectedProxy in removedIds || DataStore.currentProfile in removedIds) {
                    removedActiveProfile = true
                    val fallbackId = SagerDatabase.groupDao.allGroups()
                        .asSequence()
                        .filter { it.id != group.id }
                        .flatMap { SagerDatabase.proxyDao.getByGroup(it.id).asSequence() }
                        .firstOrNull()
                        ?.id
                        ?: 0L
                    if (DataStore.selectedProxy in removedIds) DataStore.selectedProxy = fallbackId
                    if (DataStore.currentProfile in removedIds) DataStore.currentProfile = fallbackId
                }
            }
            DataStore.flushConfiguration()
            GroupManager.postReload(group.id)
        }
        return removedActiveProfile
    }

    fun syncOrLogin(activity: MainActivity, authService: AuthorizationService) {
        if (mutableBusy.value) return
        if (!mutableSessionAvailable.value) {
            startLogin(activity, authService)
            return
        }
        mutableBusy.value = true
        mutableLastErrorMessage.value = ""
        val appContext = activity.applicationContext
        activity.lifecycleScope.launch {
            try {
                val count = importAuthenticatedConfig(activity, authService)
                mutableAccessPending.value = false
                mutableAccessUnlinked.value = false
                mutableLastErrorMessage.value = ""
                activity.onYokhanAuthImportComplete(count)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(LOG_TAG, "config_sync_failed type=${error.javaClass.simpleName}")
                if (error is GatesAccountAccessException && !error.message.isNullOrBlank()) {
                    mutableAccessUnlinked.value = error.unlinked
                    mutableAccessPending.value = error.pending
                    mutableLastErrorMessage.value = error.message!!
                    activity.showDashboardMessage(error.message!!)
                } else {
                    mutableLastErrorMessage.value = activity.getString(R.string.yokhan_auth_sync_failed)
                    activity.showDashboardMessage(R.string.yokhan_auth_sync_failed)
                }
                if (AuthSyncRecoveryPolicy.shouldOpenLogin(mutableSessionAvailable.value, error)) {
                    clearPersistedSession(appContext)
                }
            } finally {
                mutableBusy.value = false
            }
        }
    }

    fun requestAccess(activity: MainActivity, authService: AuthorizationService) {
        if (mutableBusy.value) return
        if (!mutableSessionAvailable.value) {
            startLogin(activity, authService)
            return
        }
        mutableBusy.value = true
        mutableLastErrorMessage.value = ""
        val appContext = activity.applicationContext
        activity.lifecycleScope.launch {
            try {
                val result = requestAccessWithService(appContext, authService)
                result.onSuccess { message ->
                    mutableLastErrorMessage.value = message
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        activity.showDashboardMessage(message)
                    }
                }.onFailure { error ->
                    val message = error.message?.takeIf { it.isNotBlank() }
                        ?: "Не удалось отправить заявку на доступ."
                    mutableLastErrorMessage.value = message
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        activity.showDashboardMessage(message)
                    }
                }
            } finally {
                mutableBusy.value = false
            }
        }
    }

    suspend fun requestAccess(context: Context): Result<String> {
        if (!isConfigured()) {
            return Result.failure(IllegalStateException("Вход не настроен в этой сборке."))
        }
        val appContext = context.applicationContext
        val authService = createAuthorizationService(appContext)
        return try {
            requestAccessWithService(appContext, authService)
        } finally {
            authService.dispose()
        }
    }

    private suspend fun requestAccessWithService(
        appContext: Context,
        authService: AuthorizationService,
    ): Result<String> = withContext(Dispatchers.IO) {
        val accessToken = try {
            storedAccessToken(appContext, authService)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (AuthSyncRecoveryPolicy.shouldOpenLogin(mutableSessionAvailable.value, error)) {
                clearPersistedSession(appContext)
            }
            return@withContext Result.failure(
                IllegalStateException("Сессия истекла. Войдите в аккаунт заново.", error),
            )
        } ?: return@withContext Result.failure(
            IllegalStateException("Сначала войдите в аккаунт GATES."),
        )

        val payload = JsonObject().apply {
            addProperty("device", "android")
        }.toString()

        var lastError: Exception? = null
        var lastStatus = 0
        var lastBody = ""
        for (base in candidateAppApiBases()) {
            val url = base.trimEnd('/') + "/api/app/access-request"
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .header("Content-Type", "application/json; charset=utf-8")
                .header("X-Yokhan-Device", "android")
                .header("X-Yokhan-Client", "GATES-Android")
                .header("X-Yokhan-App-Version", BuildConfig.VERSION_NAME)
                .post(payload.toRequestBody(jsonMediaType))
                .build()
            try {
                authHttpClient().newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    lastStatus = response.code
                    lastBody = body
                    if (response.isSuccessful) {
                        mutableAccessPending.value = true
                        mutableAccessUnlinked.value = false
                        return@withContext Result.success("Заявка на доступ отправлена. Ожидайте одобрения.")
                    }
                    if (response.code == 401) {
                        clearPersistedSession(appContext)
                        return@withContext Result.failure(
                            IllegalStateException("Сессия истекла. Войдите в аккаунт заново."),
                        )
                    }
                    val code = parseBackendErrorCode(body)
                    if (response.code == 409 || code in setOf("GATES_DEVICE_PENDING", "REQUEST_OPEN")) {
                        mutableAccessPending.value = true
                        mutableAccessUnlinked.value = false
                        return@withContext Result.success("Заявка на доступ уже отправлена и ожидает одобрения.")
                    }
                    if (response.code < 500) {
                        return@withContext Result.failure(
                            IllegalStateException("Не удалось отправить заявку на доступ (HTTP ${response.code})."),
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                lastError = error
            }
        }
        val detail = when {
            lastStatus >= 500 -> "HTTP $lastStatus"
            lastBody.isNotBlank() -> lastBody.take(120)
            lastError != null -> lastError.message ?: lastError.javaClass.simpleName
            else -> "нет ответа от сервера"
        }
        Result.failure(IllegalStateException("Не удалось отправить заявку на доступ: $detail"))
    }

    private suspend fun clearPersistedSession(appContext: Context) {
        sessionGate.withLock { YokhanAuthStore.clear(appContext) }
        mutableSessionAvailable.value = false
        mutableAccountLabel.value = ""
        mutableAccessPending.value = false
        mutableAccessUnlinked.value = false
    }

    fun isConfigured(): Boolean {
        return BuildConfig.YOKHAN_KEYCLOAK_ISSUER.isNotBlank() &&
            BuildConfig.YOKHAN_KEYCLOAK_CLIENT_ID.isNotBlank() &&
            BuildConfig.YOKHAN_KEYCLOAK_REDIRECT_URI.isNotBlank() &&
            BuildConfig.YOKHAN_APP_API_BASE_URL.isNotBlank()
    }

    suspend fun freshAccessToken(context: Context): String? {
        if (!isConfigured()) return null
        val appContext = context.applicationContext
        val authService = createAuthorizationService(appContext)
        return try {
            storedAccessToken(appContext, authService)
        } finally {
            authService.dispose()
        }
    }

    private suspend fun storedAccessToken(context: Context, service: AuthorizationService): String? {
        var clearDeadSession = false
        try {
            return withStoredAuthSession(
                gate = sessionGate,
                load = { YokhanAuthStore.load(context) },
                save = { state ->
                    if (clearDeadSession) {
                        YokhanAuthStore.clear(context)
                    } else {
                        state?.let { YokhanAuthStore.save(context, it) }
                    }
                },
            ) { state ->
                try {
                    state?.let { freshAccessToken(it, service) }
                } catch (error: Throwable) {
                    if (AuthSyncRecoveryPolicy.shouldOpenLogin(sessionAvailable = true, failure = error)) {
                        clearDeadSession = true
                    }
                    throw error
                }
            }
        } finally {
            if (clearDeadSession) {
                mutableSessionAvailable.value = false
                mutableAccountLabel.value = ""
                mutableAccessPending.value = false
                mutableAccessUnlinked.value = false
            }
        }
    }

    // PKCE state must be durable before the browser can return to a recreated process.
    @SuppressLint("ApplySharedPref")
    fun startLogin(
        activity: MainActivity,
        authService: AuthorizationService,
        forceLogin: Boolean = false,
    ) {
        if (mutableBusy.value) {
            debugLog { "login_ignored_busy" }
            return
        }
        if (!isConfigured()) {
            activity.showDashboardMessage(R.string.yokhan_auth_not_configured)
            return
        }

        mutableBusy.value = true
        awaitingBrowserCallback = false
        mutableAwaitingBrowser.value = false
        tokenExchangeInFlight = false
        mutableLastErrorMessage.value = ""
        Log.i(LOG_TAG, "login_discovery_started forceLogin=$forceLogin")

        AuthorizationServiceConfiguration.fetchFromIssuer(
            Uri.parse(BuildConfig.YOKHAN_KEYCLOAK_ISSUER),
            { serviceConfiguration, exception ->
                if (exception != null || serviceConfiguration == null) {
                    mutableBusy.value = false
                    awaitingBrowserCallback = false
                    mutableAwaitingBrowser.value = false
                    Log.w(LOG_TAG, "discovery_failed type=${exception?.javaClass?.simpleName} msg=${exception?.message}")
                    Logs.w(exception ?: IllegalStateException("Missing auth service config"))
                    val messageRes = if (isAuthNetworkTimeoutOrUnreachable(exception)) {
                        R.string.yokhan_auth_network_unreachable
                    } else {
                        R.string.yokhan_auth_open_failed
                    }
                    activity.runOnUiThread {
                        mutableLastErrorMessage.value = activity.getString(messageRes)
                        activity.showDashboardMessage(messageRes)
                    }
                    return@fetchFromIssuer
                }

                val requestBuilder = AuthorizationRequest.Builder(
                    serviceConfiguration,
                    BuildConfig.YOKHAN_KEYCLOAK_CLIENT_ID,
                    ResponseTypeValues.CODE,
                    Uri.parse(BuildConfig.YOKHAN_KEYCLOAK_REDIRECT_URI),
                )
                    .setScopes("openid", "profile", "email")
                if (forceLogin) {
                    requestBuilder.setPrompt("login")
                }
                val request = requestBuilder.build()

                activity.getSharedPreferences("gates_auth_request", Context.MODE_PRIVATE).edit()
                    .putString("request", request.jsonSerializeString()).commit()

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) {
                        mutableBusy.value = false
                        awaitingBrowserCallback = false
                        mutableAwaitingBrowser.value = false
                        return@runOnUiThread
                    }
                    awaitingBrowserCallback = true
                    mutableAwaitingBrowser.value = true
                    runCatching {
                        authService.performAuthorizationRequest(
                            request,
                            createAuthPendingIntent(activity, ACTION_AUTH_COMPLETE, AUTH_COMPLETE_REQUEST_CODE),
                            createAuthPendingIntent(activity, ACTION_AUTH_CANCELLED, AUTH_CANCEL_REQUEST_CODE),
                        )
                    }.onFailure { error ->
                        awaitingBrowserCallback = false
                        mutableAwaitingBrowser.value = false
                        mutableBusy.value = false
                        Log.w(LOG_TAG, "browser_open_failed type=${error.javaClass.simpleName}")
                        mutableLastErrorMessage.value = activity.getString(R.string.yokhan_auth_open_failed)
                        activity.showDashboardMessage(R.string.yokhan_auth_open_failed)
                    }
                }
            },
            authConnectionBuilder,
        )
    }

    fun handleAuthorizationIntent(
        activity: MainActivity,
        authService: AuthorizationService,
        intent: Intent?,
    ): Boolean {
        if (intent?.action != ACTION_AUTH_RETURN) return false
        val result = extractAuthorizationResult(intent)
        if (result == null) {
            awaitingBrowserCallback = false
            mutableAwaitingBrowser.value = false
            tokenExchangeInFlight = false
            mutableBusy.value = false
            return true
        }
        return when (result.action) {
            ACTION_AUTH_COMPLETE -> {
                awaitingBrowserCallback = false
                mutableAwaitingBrowser.value = false
                tokenExchangeInFlight = true
                mutableBusy.value = true
                debugLog { "auth_complete_intent_received" }
                handleAuthorizationResponse(activity, authService, result)
                true
            }
            ACTION_AUTH_CANCELLED -> {
                awaitingBrowserCallback = false
                mutableAwaitingBrowser.value = false
                tokenExchangeInFlight = false
                mutableBusy.value = false
                activity.getSharedPreferences("gates_auth_request", Context.MODE_PRIVATE).edit().clear().apply()
                debugLog { "auth_cancel_intent_received" }
                mutableLastErrorMessage.value = activity.getString(R.string.yokhan_auth_cancelled)
                activity.showDashboardMessage(R.string.yokhan_auth_cancelled)
                true
            }
            else -> {
                awaitingBrowserCallback = false
                mutableAwaitingBrowser.value = false
                tokenExchangeInFlight = false
                mutableBusy.value = false
                false
            }
        }
    }

    internal fun deliverAuthorizationResult(context: Context, result: Intent) {
        val copy = Intent(result)
        deliveredResult = copy
        val launch = Intent(context, MainActivity::class.java)
            .setAction(ACTION_AUTH_RETURN)
            .putExtra(EXTRA_AUTH_RESULT_ACTION, copy.action)
            .putExtra(EXTRA_AUTH_RESULT_INTENT, copy)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        copy.extras?.let { launch.putExtras(it) }
        copy.data?.let { launch.setData(it) }
        context.startActivity(launch)
    }

    internal fun extractAuthorizationResult(intent: Intent?): Intent? {
        val memoryFallback = deliveredResult
        deliveredResult = null
        if (intent == null || intent.action != ACTION_AUTH_RETURN) return null
        val fromExtra = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_AUTH_RESULT_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_AUTH_RESULT_INTENT)
        }
        if (fromExtra != null) return fromExtra
        if (memoryFallback != null) return memoryFallback
        val fallbackAction = intent.getStringExtra(EXTRA_AUTH_RESULT_ACTION) ?: return null
        return Intent(fallbackAction).apply {
            intent.extras?.let { putExtras(it) }
            intent.data?.let { setData(it) }
        }
    }

    // Consume the persisted one-time request before exchanging its authorization code.
    @SuppressLint("ApplySharedPref")
    private fun handleAuthorizationResponse(
        activity: MainActivity,
        authService: AuthorizationService,
        data: Intent?,
    ) {
        if (data == null) {
            tokenExchangeInFlight = false
            mutableBusy.value = false
            Log.w(LOG_TAG, "auth_response_missing_intent")
            activity.showDashboardMessage(R.string.yokhan_auth_cancelled)
            return
        }

        val pending = activity.getSharedPreferences("gates_auth_request", Context.MODE_PRIVATE)
        val expected = pending.getString("request", null)
        pending.edit().clear().commit()
        val response = runCatching { AuthorizationResponse.fromIntent(data) }.getOrNull()
        val exception = runCatching { AuthorizationException.fromIntent(data) }.getOrNull()
        val expectedRequest = expected?.let { runCatching { AuthorizationRequest.jsonDeserialize(it) }.getOrNull() }
        if (response == null || expectedRequest?.state.isNullOrBlank() ||
            expectedRequest?.codeVerifier.isNullOrBlank() || response.authorizationCode.isNullOrBlank() ||
            response.request.state != expectedRequest.state || response.state != expectedRequest.state ||
            response.request.clientId != BuildConfig.YOKHAN_KEYCLOAK_CLIENT_ID ||
            response.request.redirectUri.toString() != BuildConfig.YOKHAN_KEYCLOAK_REDIRECT_URI ||
            response.request.codeVerifier != expectedRequest.codeVerifier ||
            response.request.configuration.tokenEndpoint != expectedRequest.configuration.tokenEndpoint ||
            response.request.configuration.authorizationEndpoint != expectedRequest.configuration.authorizationEndpoint
        ) {
            tokenExchangeInFlight = false
            mutableBusy.value = false
            Log.w(LOG_TAG, "auth_response_missing")
            Logs.w(exception ?: IllegalStateException("Missing auth response"))
            mutableLastErrorMessage.value = activity.getString(R.string.yokhan_auth_failed)
            activity.showDashboardMessage(R.string.yokhan_auth_failed)
            return
        }
        debugLog { "auth_response_received" }

        val authState = AuthState(response, exception)
        authService.performTokenRequest(response.createTokenExchangeRequest()) { token, tokenError ->
            if (tokenError != null || token == null) {
                tokenExchangeInFlight = false
                mutableBusy.value = false
                Log.w(LOG_TAG, "token_exchange_failed code=${tokenError?.code}")
                Logs.w(tokenError ?: IllegalStateException("Missing token response"))
                activity.runOnUiThread {
                    mutableLastErrorMessage.value = activity.getString(R.string.yokhan_auth_failed)
                    activity.showDashboardMessage(R.string.yokhan_auth_failed)
                }
                return@performTokenRequest
            }

            debugLog { "token_exchange_ok" }
            authState.update(token, tokenError)
            val appContext = activity.applicationContext
            authScope.launch {
                val syncService = createAuthorizationService(appContext)
                try {
                    sessionGate.withLock { YokhanAuthStore.save(appContext, authState) }
                    mutableSessionAvailable.value = true
                    try {
                        debugLog { "config_import_started" }
                        val count = importAuthenticatedConfig(appContext, syncService)
                        mutableAccessPending.value = false
                        mutableAccessUnlinked.value = false
                        mutableLastErrorMessage.value = ""
                        debugLog { "config_import_ok count=$count" }
                        withContext(Dispatchers.Main) {
                            if (!activity.isFinishing && !activity.isDestroyed) activity.onYokhanAuthImportComplete(count)
                        }
                    } catch (e: Exception) {
                        Log.w(LOG_TAG, "config_import_failed type=${e.javaClass.simpleName}")
                        val userMessage = if (e is GatesAccountAccessException && !e.message.isNullOrBlank()) {
                            mutableAccessUnlinked.value = e.unlinked
                            mutableAccessPending.value = e.pending
                            e.message!!
                        } else {
                            appContext.getString(R.string.yokhan_auth_import_failed, e.message ?: "")
                        }
                        mutableLastErrorMessage.value = userMessage
                        withContext(Dispatchers.Main) {
                            if (!activity.isFinishing && !activity.isDestroyed) {
                                activity.showDashboardMessage(userMessage)
                            }
                        }
                    }
                } finally {
                    syncService.dispose()
                    tokenExchangeInFlight = false
                    mutableBusy.value = false
                }
            }
        }
    }

    private fun createAuthPendingIntent(
        activity: MainActivity,
        action: String,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(activity, GatesAuthCallbackActivity::class.java)
            .setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(activity, requestCode, intent, pendingIntentFlags())
    }

    private fun pendingIntentFlags(): Int {
        val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        return PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag
    }

    suspend fun importAuthenticatedConfig(
        context: Context,
        authService: AuthorizationService,
    ): Int = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val accessToken = storedAccessToken(appContext, authService)
            ?: throw MissingStoredAuthSessionException()
        debugLog { "fresh_token_ok" }

        val me = fetchAppMe(appContext, accessToken)
        val primaryDevice = me.devices.firstOrNull()?.name

        val xhttpProfiles = if (BuildConfig.YOKHAN_XHTTP_SIDECAR_ENABLED) {
            me.devices.mapNotNull { profile ->
                fetchXhttpProfile(accessToken, profile.name)
            }
        } else {
            emptyList()
        }
        val proxies = if (xhttpProfiles.isNotEmpty()) {
            xhttpProfiles.toMutableList()
        } else if (BuildConfig.YOKHAN_XHTTP_SIDECAR_ENABLED) {
            // XHTTP-capable builds fail closed: never fall back to a legacy
            // VLESS/Reality or sing-box manifest route.
            val single = fetchXhttpProfile(accessToken, primaryDevice)
                ?: error(appContext.getString(R.string.no_proxies_found))
            mutableListOf(single)
        } else {
            val payload = try {
                fetchAuthenticatedManifestPayload(appContext, accessToken, deviceName = primaryDevice)
            } catch (accessError: GatesAccountAccessException) {
                throw accessError
            } catch (error: Exception) {
                Log.w(LOG_TAG, "manifest_fallback_to_links", error)
                null
            } ?: fetchAppLinks(accessToken)
            debugLog { "config_payload_loaded length=${payload.length}" }
            (RawUpdater.parseRaw(payload)
                ?: error(appContext.getString(R.string.no_proxies_found))).toMutableList()
        }
        debugLog { "config_payload_parsed count=${proxies.size}" }

        require(proxies.isNotEmpty()) { appContext.getString(R.string.no_proxies_found) }
        proxies.forEach { it.applyDefaultValues() }
        ProfileMutations.withLock {
            DataStore.flushConfiguration()
            DataStore.refreshConfiguration()
            val group = ensureAppGroup(appContext)
            val importedIds = SagerDatabase.instance.withTransaction {
                val existing = SagerDatabase.proxyDao.getByGroup(group.id)
                val plan = planProfileRefresh(
                    existing.map { it.id to it.displayName() },
                    proxies.map { it.displayName() },
                    setOf(DataStore.selectedProxy, DataStore.currentProfile),
                )
                val byId = existing.associateBy { it.id }
                val imported = proxies.mapIndexed { index, bean ->
                    val entity = plan.replacementIds[index]?.let(byId::get)
                    if (entity == null) {
                        SagerDatabase.proxyDao.addProxy(
                            ProxyEntity(groupId = group.id, userOrder = index + 1L).apply { putBean(bean) },
                        )
                    } else {
                        val previous = entity.requireBean()
                        bean.customOutboundJson = previous.customOutboundJson
                        bean.customConfigJson = previous.customConfigJson
                        entity.putBean(bean)
                        entity.userOrder = index + 1L
                        SagerDatabase.proxyDao.updateProxy(entity)
                        entity.id
                    }
                }
                plan.removedIds.forEach { SagerDatabase.proxyDao.deleteById(it) }
                imported
            }
            val xhttpId = if (BuildConfig.YOKHAN_XHTTP_SIDECAR_ENABLED) {
                importedIds.firstOrNull()
            } else {
                null
            }
            if (xhttpId != null) {
                // XHTTP is the only transport that works from the blocked entry, so a fresh
                // login selects the primary XHTTP device instead of a dead VLESS route.
                DataStore.selectedProxy = xhttpId
                DataStore.currentProfile = xhttpId
                DataStore.selectedGroup = group.id
            } else {
                val currentExists = SagerDatabase.proxyDao.getById(DataStore.currentProfile) != null
                initialImportedProfile(DataStore.selectedProxy, if (currentExists) DataStore.currentProfile else 0L,
                    DataStore.serviceState.canStop, importedIds)?.let { first ->
                    DataStore.selectedProxy = first
                    DataStore.currentProfile = first
                    DataStore.selectedGroup = group.id
                }
            }
            DataStore.flushConfiguration()
            GroupManager.postReload(group.id)
        }
        finalizeAuthenticatedProfileImport(
            isTunnelActive = { DataStore.serviceState.canStop },
            reloadTunnel = {
                withContext(Dispatchers.Main) {
                    if (DataStore.serviceState.canStop) {
                        SagerNet.reloadServiceAsync()
                    }
                }
            },
            waitForTunnelReconnect = { awaitTunnelTransitionAfterReload() },
            revokeBootstrap = { YokhanBootstrapAccess.revokeBestEffort(appContext) },
        )
        proxies.size
    }

    internal suspend fun finalizeAuthenticatedProfileImport(
        isTunnelActive: () -> Boolean,
        reloadTunnel: suspend () -> Unit,
        waitForTunnelReconnect: suspend () -> Unit,
        revokeBootstrap: suspend () -> Unit,
    ) {
        if (isTunnelActive()) {
            reloadTunnel()
            waitForTunnelReconnect()
        }
        runCatching { revokeBootstrap() }
    }

    private suspend fun awaitTunnelTransitionAfterReload() {
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt + 8_000L
        var sawTransition = false
        var stoppedSince = 0L
        while (System.currentTimeMillis() < deadline) {
            val state = DataStore.serviceState
            when {
                state == BaseService.State.Stopping || state == BaseService.State.Connecting -> {
                    sawTransition = true
                    stoppedSince = 0L
                }
                state == BaseService.State.Stopped -> {
                    sawTransition = true
                    if (stoppedSince == 0L) stoppedSince = System.currentTimeMillis()
                    if (System.currentTimeMillis() - stoppedSince >= 2_500L) return
                }
                state == BaseService.State.Connected -> {
                    if (sawTransition) {
                        delay(300L)
                        return
                    }
                    if (System.currentTimeMillis() - startedAt >= 1_500L) {
                        return
                    }
                }
                else -> if (!state.canStop) return
            }
            delay(120L)
        }
    }

    private suspend fun freshAccessToken(
        authState: AuthState,
        authService: AuthorizationService,
    ): String = suspendCancellableCoroutine { continuation ->
        authState.performActionWithFreshTokens(authService) { accessToken, _, exception ->
            when {
                exception != null -> continuation.resumeWithException(exception)
                accessToken.isNullOrBlank() -> continuation.resumeWithException(
                    IllegalStateException("Missing access token"),
                )
                else -> continuation.resume(accessToken)
            }
        }
    }

    private fun fetchAppLinks(accessToken: String): String {
        var lastError: Exception? = null
        var lastStatus = 0
        for (base in candidateAppApiBases()) {
            val url = buildAppLinksRequestUrl(base)
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "text/plain")
                .build()
            try {
                authHttpClient().newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throwIfUnlinkedAccountError(response.code, body)
                        lastStatus = response.code
                        Log.w(LOG_TAG, "links_fetch_failed http=${response.code}")
                        if (response.code < 500) {
                            throw IllegalStateException("HTTP ${response.code}")
                        }
                    } else {
                        return try {
                            String(Base64.decode(body, Base64.DEFAULT), Charsets.UTF_8)
                        } catch (_: IllegalArgumentException) {
                            body
                        }
                    }
                }
            } catch (accessError: GatesAccountAccessException) {
                throw accessError
            } catch (error: Exception) {
                lastError = error
                if (lastStatus in 400..499) throw error
            }
        }
        if (lastStatus > 0) throw IllegalStateException("HTTP $lastStatus")
        throw (lastError ?: IllegalStateException("Links endpoint unavailable"))
    }

    /**
     * Fetches the authenticated account metadata and registered devices from `GET /api/app/me`,
     * matching the backend contract (`subscription.py:807`).
     */
    private fun fetchAppMe(context: Context, accessToken: String): GatesAppMeResponse {
        var lastError: Exception? = null
        var lastStatus = 0
        for (base in candidateAppApiBases()) {
            val url = base.trimEnd('/') + "/api/app/me"
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .header("X-Yokhan-Client", "GATES-Android")
                .header("X-Yokhan-App-Version", BuildConfig.VERSION_NAME)
                .build()
            try {
                authHttpClient().newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throwIfUnlinkedAccountError(response.code, body)
                        lastStatus = response.code
                        Log.w(LOG_TAG, "me_fetch_failed http=${response.code}")
                        if (response.code < 500) {
                            return GatesAppMeResponse()
                        }
                    } else {
                        val parsed = parseAppMeResponse(body)
                        if (parsed.accountLabel.isNotBlank()) {
                            mutableAccountLabel.value = parsed.accountLabel
                            YokhanAuthStore.saveAccountLabel(context, parsed.accountLabel)
                        }
                        mutableAccessPending.value = parsed.pending
                        if (parsed.pending) {
                            mutableAccessUnlinked.value = false
                            throw GatesAccountAccessException(
                                "Заявка на доступ уже отправлена и ожидает одобрения.",
                                pending = true,
                            )
                        }
                        mutableAccessUnlinked.value = false
                        return parsed
                    }
                }
            } catch (accessError: GatesAccountAccessException) {
                throw accessError
            } catch (error: Exception) {
                lastError = error
            }
        }
        if (lastStatus >= 500 || lastError != null) {
            Log.w(LOG_TAG, "me_fetch_fallback status=$lastStatus type=${lastError?.javaClass?.simpleName}")
        }
        return GatesAppMeResponse()
    }

    private fun fetchXhttpProfile(accessToken: String, deviceName: String? = null): ConfigBean? {
        if (!BuildConfig.YOKHAN_XHTTP_SIDECAR_ENABLED) {
            if (BuildConfig.DEBUG) Log.w(LOG_TAG, "xhttp_skip disabled")
            return null
        }
        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        if (abi !in setOf("arm64-v8a", "x86_64")) {
            if (BuildConfig.DEBUG) Log.w(LOG_TAG, "xhttp_skip abi=$abi")
            return null
        }
        for (base in candidateAppApiBases()) {
            val url = (base.trimEnd('/') + "/api/app/xhttp")
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("platform", "android")
                .apply {
                    if (!deviceName.isNullOrBlank()) addQueryParameter("device", deviceName)
                }
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .build()
            try {
                authHttpClient().newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throwIfUnlinkedAccountError(response.code, body)
                        if (response.code != 404) {
                            Log.w(LOG_TAG, "xhttp_fetch_failed http=${response.code}")
                        }
                        if (response.code < 500) {
                            return null
                        }
                    } else {
                        if (!body.contains("\"xhttp\"")) {
                            Log.w(LOG_TAG, "xhttp_body_rejected length=${body.length}")
                            return null
                        }
                        if (BuildConfig.DEBUG) Log.w(LOG_TAG, "xhttp_profile_ready device=${deviceName ?: "main"}")
                        return ConfigBean().apply {
                            name = if (deviceName.isNullOrBlank() || deviceName == "main") {
                                "Edge-xhttp"
                            } else {
                                "Edge-xhttp-$deviceName"
                            }
                            type = 0
                            config = body
                        }
                    }
                }
            } catch (accessError: GatesAccountAccessException) {
                throw accessError
            } catch (error: Exception) {
                Log.w(LOG_TAG, "xhttp_fetch_transport_error type=${error.javaClass.simpleName}")
            }
        }
        return null
    }

    internal class GatesAccountAccessException(
        message: String,
        val unlinked: Boolean = false,
        val pending: Boolean = false,
    ) : IllegalStateException(message)

    private fun parseBackendErrorCode(body: String): String = runCatching {
        JsonParser.parseString(body)
            .takeIf { it.isJsonObject }
            ?.asJsonObject
            ?.get("code")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.trim()
            .orEmpty()
    }.getOrDefault("")

    internal fun throwIfUnlinkedAccountError(statusCode: Int, body: String) {
        val code = parseBackendErrorCode(body)
        when {
            code in setOf("GATES_DEVICE_PENDING", "REQUEST_OPEN") -> throw GatesAccountAccessException(
                "Заявка на доступ уже отправлена и ожидает одобрения.",
                pending = true,
            )
            code in setOf("GATES_USER_NOT_FOUND", "GATES_DEVICE_NOT_FOUND", "GATES_ACCESS_NOT_LINKED") ||
                statusCode == 403 -> throw GatesAccountAccessException(
                "Аккаунт не привязан к доступу GATES (нужна привязка Telegram в боте или выдача доступа). Пока можно войти по коду Древа.",
                unlinked = true,
            )
            code == "GATES_ROOM_FORBIDDEN" -> throw GatesAccountAccessException(
                "Устройство не привязано к выбранной комнате GATES.",
            )
        }
    }

    private fun fetchAuthenticatedManifestPayload(
        context: Context,
        accessToken: String,
        deviceName: String? = null,
    ): String? {
        if (!YokhanRouteManifestManager.isEnabled()) return null

        var lastError: Exception? = null
        var lastStatus = 0
        for (base in candidateAppApiBases()) {
            val url = buildManifestRequestUrl(
                baseUrl = base,
                manifestVersion = BuildConfig.YOKHAN_ROUTE_MANIFEST_VERSION,
                deviceName = deviceName,
            )
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("Accept", "application/json")
                .build()

            try {
                authHttpClient().newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throwIfUnlinkedAccountError(response.code, body)
                        lastStatus = response.code
                        Log.w(LOG_TAG, "manifest_fetch_failed http=${response.code}")
                        if (response.code < 500) {
                            throw IllegalStateException("Manifest HTTP ${response.code}")
                        }
                    } else {
                        val verifier = YokhanRouteManifestVerifier()
                        val manifest = verifier.verify(body)
                        debugLog { "manifest_verified routes=${manifest.routes.size}" }
                        YokhanRouteManifestStore(context.applicationContext).save(url, body, manifest)
                        return YokhanRouteManifestManager.payloadForManifest(context, manifest)
                            ?: error(context.getString(R.string.no_proxies_found))
                    }
                }
            } catch (accessError: GatesAccountAccessException) {
                throw accessError
            } catch (error: Exception) {
                lastError = error
                if (lastStatus in 400..499) throw error
            }
        }
        if (lastStatus > 0) throw IllegalStateException("Manifest HTTP $lastStatus")
        throw (lastError ?: IllegalStateException("Manifest endpoint unavailable"))
    }

    private inline fun debugLog(message: () -> String) {
        if (BuildConfig.DEBUG) Log.i(LOG_TAG, message())
    }

    internal suspend fun ensureAppGroup(context: Context): ProxyGroup {
        val name = context.getString(R.string.yokhan_auth_group_name)
        DataStore.ensureGroupsLoaded()
        return SagerDatabase.groupDao.allGroups().firstOrNull {
            it.type == GroupType.BASIC && it.name == name
        } ?: GroupManager.createGroup(
            ProxyGroup(
                type = GroupType.BASIC,
                name = name,
            ),
        )
    }
}

private object YokhanAuthStore {
    private const val PREFS = "yokhan_keycloak_auth"
    private const val KEY_AUTH_STATE = "auth_state"
    private const val KEY_ACCOUNT_LABEL = "account_label"

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "gates-auth-state.json"))

    fun load(context: Context): AuthState? {
        val store = file(context)
        val raw = if (store.baseFile.exists() || File(store.baseFile.path + ".bak").exists()) {
            runCatching { store.readFully().toString(Charsets.UTF_8) }.getOrNull() ?: return null
        } else {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_AUTH_STATE, null) ?: return null
        }
        val state = runCatching { AuthState.jsonDeserialize(raw) }.getOrNull() ?: return null
        return state.takeIf {
            authIssuerMatches(
                it.authorizationServiceConfiguration?.discoveryDoc?.issuer,
                BuildConfig.YOKHAN_KEYCLOAK_ISSUER,
            )
        }
    }

    fun loadAccountLabel(context: Context): String =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ACCOUNT_LABEL, "")
            .orEmpty()

    fun saveAccountLabel(context: Context, label: String) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACCOUNT_LABEL, label.trim())
            .apply()
    }

    fun save(context: Context, authState: AuthState) {
        val store = file(context)
        val output = store.startWrite()
        try {
            output.write(authState.jsonSerializeString().toByteArray(Charsets.UTF_8))
            store.finishWrite(output)
        } catch (error: Exception) {
            store.failWrite(output)
            throw error
        }
    }

    fun clear(context: Context) {
        val store = file(context)
        store.delete()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_AUTH_STATE)
            .remove(KEY_ACCOUNT_LABEL)
            .apply()
        context.getSharedPreferences("gates_auth_request", Context.MODE_PRIVATE).edit().clear().apply()
    }
}
