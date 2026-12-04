package com.yokhan.gates.windows

import java.io.File
import java.net.Authenticator
import java.net.CookieHandler
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WindowsConfigSafetyAndSessionTest {
    @Test
    fun readConfigRecoversFromCorruptJsonAndCreatesBackup() {
        val root = Files.createTempDirectory("gates-corrupt-config-").toFile()
        val configFile = File(root, "app-config.json")
        configFile.writeText("{corrupt-json-truncated", StandardCharsets.UTF_8)

        val controller = WindowsRuntimeController(
            allowRuntimeServiceDelegation = false,
            appDir = root,
        )
        val recovered = controller.readConfig()

        assertEquals(WindowsAppConfig().runtimeMode, recovered.runtimeMode)
        assertEquals(WindowsAppConfig().activeRoute, recovered.activeRoute)
        val backups = root.listFiles { _, name ->
            name.startsWith("app-config.json.corrupt-") && name.endsWith(".bak")
        }.orEmpty()
        assertEquals(1, backups.size, "Expected one backup file for corrupt app-config.json")
        assertEquals("{corrupt-json-truncated", backups.single().readText(StandardCharsets.UTF_8))

        val secondRead = controller.readConfig()
        assertEquals(recovered, secondRead)
        val backupsAfterSecondRead = root.listFiles { _, name ->
            name.startsWith("app-config.json.corrupt-") && name.endsWith(".bak")
        }.orEmpty()
        assertEquals(1, backupsAfterSecondRead.size)
    }

    @Test
    fun transactedAutoUploadPreferencePreservesOtherConfigFields() {
        val root = Files.createTempDirectory("gates-autoupload-tx-").toFile()
        val controller = WindowsRuntimeController(
            allowRuntimeServiceDelegation = false,
            appDir = root,
        )
        controller.writeConfig(WindowsAppConfig(activeRoute = "bridge", autoUploadRecoveryReports = true))

        val updated = controller.setAutoUploadRecoveryReports(false)

        assertEquals(false, updated.autoUploadRecoveryReports)
        assertEquals("bridge", updated.activeRoute)
        assertEquals(false, controller.readConfig().autoUploadRecoveryReports)
        assertEquals("bridge", controller.readConfig().activeRoute)
    }

    @Test
    fun dnsProxyOutboundIncludesXhttpAndTelemetryDetectsXhttp() {
        assertEquals("xhttp", selectWindowsDnsProxyOutbound("auto", setOf("auto", "xhttp", "hy2")))
        assertEquals("xhttp", detectWindowsTelemetryRoute("outbound/socks[xhttp]: outbound connection to example.com:443"))
    }

    @Test
    fun tunSessionTimerUsesSessionFileInsteadOfGeneratedConfigMtimeAndDetectsAutoRoute() = runBlocking {
        val root = Files.createTempDirectory("gates-tun-session-").toFile()
        val serviceDir = Files.createTempDirectory("gates-tun-service-").toFile()
        var serviceRunning = false
        val controller = WindowsRuntimeController(
            allowRuntimeServiceDelegation = true,
            appDir = root,
            serviceDataDir = serviceDir,
            runtimeServiceInstalled = { true },
            runtimeService = object : WindowsRuntimeControl {
                override fun health() = RuntimeCommandResult(0, if (serviceRunning) "RUNNING" else "STOPPED")
                override fun protectionStatus() = RuntimeCommandResult(0, "DISABLED")
                override fun startTunnel(configJson: String): RuntimeCommandResult {
                    serviceRunning = true
                    return RuntimeCommandResult(0, "STARTED")
                }
                override fun stop(): RuntimeCommandResult {
                    serviceRunning = false
                    return RuntimeCommandResult(0, "STOPPED")
                }
            },
            prepareRuntimeService = { RuntimeCommandResult(0, "ok") },
            validateGeneratedConfig = { RuntimeCommandResult(0, "ok") },
        )
        val profile = """{"inbounds":[{"type":"tun","tag":"tun-in"}],"outbounds":[{"type":"direct","tag":"direct"},{"type":"vless","tag":"bridge","server":"203.0.113.10","server_port":443,"uuid":"00000000-0000-4000-8000-000000000001"}]}"""
        controller.writeConfig(WindowsAppConfig(activeRoute = "auto", physicalBindEnabled = false, roomNetEnabled = false))
        assertEquals(0, controller.storeImportedProfile("manual", profile).exitCode)
        assertEquals(0, controller.run("connect").exitCode)

        val initialSnapshot = controller.queryLiveRuntimeStatus()
        val initialStartedAt = initialSnapshot.startedAtEpochMillis
        assertNotNull(initialStartedAt)
        assertEquals("bridge", initialSnapshot.resolvedRoute)

        val configFile = File(root, "runtime/config.json")
        val futureMtime = initialStartedAt + 600_000L
        assertTrue(configFile.setLastModified(futureMtime))

        val afterConfigTouch = controller.queryLiveRuntimeStatus()
        assertEquals(initialStartedAt, afterConfigTouch.startedAtEpochMillis)

        File(serviceDir, "service.log").writeText(
            "outbound/socks[xhttp]: outbound connection to www.youtube.com:443\n",
            StandardCharsets.UTF_8,
        )
        val withXhttpLog = controller.queryLiveRuntimeStatus()
        assertEquals("xhttp", withXhttpLog.resolvedRoute)
    }

    @Test
    fun connectForwardsAccessFailureAndPendingMetadataOnAccountSyncError() = runBlocking {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val root = Files.createTempDirectory("gates-connect-access-").toFile()
        val stubHttp = StubAccessHttpClient { request ->
            when {
                request.uri().path.endsWith("/api/app/singbox") ->
                    403 to """{"error":"access not linked","code":"GATES_ACCESS_NOT_LINKED"}"""
                request.uri().path.endsWith("/api/app/me") ->
                    200 to """{"status":"pending"}"""
                else -> error("Unexpected request ${request.uri()}")
            }
        }
        val controller = WindowsRuntimeController(
            allowRuntimeServiceDelegation = false,
            appDir = root,
            authHttpClient = stubHttp,
        )
        controller.writeConfig(
            WindowsAppConfig(
                profileSource = "account",
                physicalBindEnabled = false,
                roomNetEnabled = false,
            ),
        )
        val authJson = """
            {
              "issuer": "$GATES_AUTH_ISSUER",
              "clientId": "gates-windows",
              "tokenEndpoint": "$GATES_AUTH_ISSUER/protocol/openid-connect/token",
              "accessToken": "test-access-token",
              "refreshToken": "test-refresh-token",
              "expiresAtEpochSecond": ${Instant.now().epochSecond + 3600},
              "requiresReauthentication": false
            }
        """.trimIndent()
        File(root, "auth-state.json").writeText(authJson, StandardCharsets.UTF_8)

        val result = controller.run("connect")

        assertEquals(403, result.exitCode)
        assertEquals(WindowsAccessCode.ACCESS_PENDING, result.accessFailure?.code)
        assertTrue(result.accessPending)
        val uiMessage = windowsUiResultMessage("connect", result)
        assertTrue("ожидает одобрения" in uiMessage, uiMessage)
    }
}

private class StubAccessHttpClient(
    private val respond: (HttpRequest) -> Pair<Int, String>,
) : HttpClient() {
    override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()
    override fun connectTimeout(): Optional<Duration> = Optional.empty()
    override fun followRedirects() = Redirect.NEVER
    override fun proxy(): Optional<ProxySelector> = Optional.empty()
    override fun sslContext(): SSLContext = SSLContext.getDefault()
    override fun sslParameters() = SSLParameters()
    override fun authenticator(): Optional<Authenticator> = Optional.empty()
    override fun version() = Version.HTTP_1_1
    override fun executor(): Optional<Executor> = Optional.empty()

    override fun <T : Any?> send(request: HttpRequest, handler: HttpResponse.BodyHandler<T>): HttpResponse<T> {
        val (status, body) = respond(request)
        @Suppress("UNCHECKED_CAST")
        return object : HttpResponse<String> {
            override fun statusCode() = status
            override fun request() = request
            override fun previousResponse(): Optional<HttpResponse<String>> = Optional.empty()
            override fun headers() = HttpHeaders.of(emptyMap()) { _, _ -> true }
            override fun body() = body
            override fun sslSession(): Optional<SSLSession> = Optional.empty()
            override fun uri(): URI = request.uri()
            override fun version() = Version.HTTP_1_1
        } as HttpResponse<T>
    }

    override fun <T : Any?> sendAsync(
        request: HttpRequest,
        handler: HttpResponse.BodyHandler<T>,
    ): CompletableFuture<HttpResponse<T>> = CompletableFuture.completedFuture(send(request, handler))

    override fun <T : Any?> sendAsync(
        request: HttpRequest,
        handler: HttpResponse.BodyHandler<T>,
        push: HttpResponse.PushPromiseHandler<T>,
    ): CompletableFuture<HttpResponse<T>> = error("Unexpected push request")
}
