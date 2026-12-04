package io.nekohasekai.sagernet.bg

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.*
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.yokhan.gates.app.diagnostics.AndroidDiagnosticsObserver
import com.yokhan.gates.app.roomnet.RoomNetClient
import io.nekohasekai.sagernet.Action
import io.nekohasekai.sagernet.BootReceiver
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.aidl.ISagerNetServiceCallback
import io.nekohasekai.sagernet.bg.proto.ProxyInstance
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.plugin.PluginManager
import io.nekohasekai.sagernet.utils.DefaultNetworkListener
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import libcore.Libcore
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.utils.Util
import java.net.UnknownHostException

class BaseService {

    enum class State(
        val canStop: Boolean = false,
        val started: Boolean = false,
        val connected: Boolean = false,
    ) {
        /**
         * Idle state is only used by UI and will never be returned by BaseService.
         */
        Idle, Connecting(true, true, false), Connected(true, true, true), Stopping, Stopped,
    }

    interface ExpectedException

    class Data internal constructor(private val service: Interface) {
        var state = State.Stopped
        @Volatile
        var connectedAtElapsedMs: Long = 0L
        var proxy: ProxyInstance? = null
        var notification: ServiceNotification? = null

        val receiver = broadcastReceiver { ctx, intent ->
            when (intent.action) {
                Intent.ACTION_SHUTDOWN -> service.persistStats()
                Action.RELOAD -> service.reload()
                // Action.SWITCH_WAKE_LOCK -> runOnDefaultDispatcher { service.switchWakeLock() }
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        if (SagerNet.power.isDeviceIdleMode) {
                            (service as? VpnService)?.let { AndroidDiagnosticsObserver.deviceIdleChanged(it, true) }
                            proxy?.box?.sleep()
                        } else {
                            (service as? VpnService)?.let { AndroidDiagnosticsObserver.deviceIdleChanged(it, false) }
                            proxy?.box?.wake()
                            if (DataStore.wakeResetConnections) {
                                Libcore.resetAllConnections(true)
                                val proxyInstance = proxy as? io.nekohasekai.sagernet.bg.proto.BoxInstance
                                if (proxyInstance != null) {
                                    io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher {
                                        proxyInstance.restartXhttpSidecarOnNetworkChange()
                                    }
                                }
                            }
                        }
                    }
                }

                Action.RESET_UPSTREAM_CONNECTIONS -> runOnDefaultDispatcher {
                    Libcore.resetAllConnections(true)
                    (proxy as? io.nekohasekai.sagernet.bg.proto.BoxInstance)?.restartXhttpSidecarOnNetworkChange()
                    runOnMainDispatcher {
                        Util.collapseStatusBar(ctx)
                        Toast.makeText(ctx, "Reset upstream connections done", Toast.LENGTH_SHORT)
                            .show()
                    }
                }

                else -> service.stopRunner()
            }
        }
        var closeReceiverRegistered = false

        val binder = Binder(this)
        var connectingJob: Job? = null

        fun changeState(s: State, msg: String? = null) {
            if (state == s && msg == null) return
            state = s
            connectedAtElapsedMs = when {
                s == State.Connected && connectedAtElapsedMs > 0L -> connectedAtElapsedMs
                s == State.Connected -> SystemClock.elapsedRealtime()
                else -> 0L
            }
            DataStore.serviceState = s
            binder.stateChanged(s, msg)
        }
    }

    class Binder(private var data: Data? = null) : ISagerNetService.Stub(), CoroutineScope,
        AutoCloseable {
        private val callbacks = object : RemoteCallbackList<ISagerNetServiceCallback>() {
            override fun onCallbackDied(callback: ISagerNetServiceCallback?, cookie: Any?) {
                super.onCallbackDied(callback, cookie)
            }
        }

        val callbackIdMap = mutableMapOf<ISagerNetServiceCallback, Int>()

        override val coroutineContext = Dispatchers.Main.immediate + Job()

        override fun getState(): Int = (data?.state ?: State.Idle).ordinal
        override fun getProfileName(): String = data?.proxy?.displayProfileName ?: "Idle"
        override fun getConnectedElapsedMs(): Long = data?.connectedAtElapsedMs ?: 0L

        override fun registerCallback(cb: ISagerNetServiceCallback, id: Int) {
            if (id == SagerConnection.CONNECTION_ID_RESTART_BG) {
                Runtime.getRuntime().exit(0)
                return
            }
            if (!callbackIdMap.contains(cb)) {
                callbacks.register(cb)
            }
            callbackIdMap[cb] = id
        }

        private val broadcastMutex = Mutex()

        suspend fun broadcast(work: (ISagerNetServiceCallback) -> Unit) {
            broadcastMutex.withLock {
                val count = callbacks.beginBroadcast()
                try {
                    repeat(count) {
                        try {
                            work(callbacks.getBroadcastItem(it))
                        } catch (_: RemoteException) {
                        } catch (_: Exception) {
                        }
                    }
                } finally {
                    callbacks.finishBroadcast()
                }
            }
        }

        override fun unregisterCallback(cb: ISagerNetServiceCallback) {
            callbackIdMap.remove(cb)
            callbacks.unregister(cb)
        }

        override fun urlTest(): Int {
            val box = data?.proxy?.box ?: error("core not started")

            fun testAny(name: String, urls: List<String>): Int {
                var lastError: String? = null
                for (url in urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
                    try {
                        val elapsed = Libcore.urlTest(box, url, 3800)
                        if (elapsed > 0) return elapsed
                        lastError = "$url returned $elapsed"
                    } catch (e: Exception) {
                        lastError = "$url: ${e.readableMessage}"
                    }
                }
                error("$name: ${lastError ?: "connection test failed"}")
            }

            val serviceChecks = listOf(
                "YouTube" to listOf(
                    "https://www.youtube.com/generate_204",
                    "https://www.youtube.com/robots.txt",
                ),
                "Instagram" to listOf(
                    "https://www.instagram.com/robots.txt",
                    "https://www.instagram.com/",
                ),
                "Telegram" to listOf(
                    "https://telegram.org/",
                    "https://t.me/",
                ),
            )

            val firstSuccess = CompletableDeferred<Int>()
            val allResults = CompletableDeferred<List<Result<Int>>>()
            val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val probeJob = probeScope.launch {
                val results = serviceChecks.map { (name, urls) ->
                    async(Dispatchers.IO) {
                        runCatching { testAny(name, urls) }.also { outcome ->
                            outcome.getOrNull()?.takeIf { it > 0 }?.let { firstSuccess.complete(it) }
                        }
                    }
                }.awaitAll()
                allResults.complete(results)
            }

            val results = try {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(8_500L) {
                        val winner = launch {
                            val latency = firstSuccess.await()
                            allResults.complete(listOf(Result.success(latency)))
                        }
                        try {
                            allResults.await()
                        } finally {
                            winner.cancel()
                        }
                    }
                }
            } finally {
                probeJob.cancel()
                probeScope.cancel()
            } ?: error("Превышено время проверки соединения")
            val latencies = results.mapNotNull { it.getOrNull() }.filter { it > 0 }
            if (latencies.isNotEmpty()) {
                return latencies.minOrNull() ?: 0
            }
            val failures = results.mapNotNull { it.exceptionOrNull()?.readableMessage }
            error(Protocols.genFriendlyMsg(failures.joinToString("; ")))
        }

        fun stateChanged(s: State, msg: String?) = launch {
            val profileName = profileName
            broadcast { it.stateChanged(s.ordinal, profileName, msg) }
        }

        fun missingPlugin(pluginName: String) = launch {
            val profileName = profileName
            broadcast { it.missingPlugin(profileName, pluginName) }
        }

        override fun close() {
            callbacks.kill()
            cancel()
            data = null
        }
    }

    interface Interface {
        val data: Data
        val tag: String
        fun createNotification(profileName: String): ServiceNotification

        fun onBind(intent: Intent): IBinder? =
            if (intent.action == Action.SERVICE) data.binder else null

        fun reload() {
            val context = this as Context
            runOnDefaultDispatcher {
                DataStore.refreshConfiguration()
                if (DataStore.selectedProxy == 0L) {
                    stopRunner(false, context.getString(R.string.profile_empty))
                    return@runOnDefaultDispatcher
                }
                if (canReloadSelector()) {
                    val ent = SagerDatabase.proxyDao.getById(DataStore.selectedProxy)
                    val tag = data.proxy!!.config.profileTagMap[ent?.id] ?: ""
                    if (tag.isNotBlank() && ent != null) {
                        // select from GUI
                        data.proxy!!.box.selectOutbound(tag)
                        // or select from webui
                        // => selector_OnProxySelected
                    }
                    return@runOnDefaultDispatcher
                }

                val s = data.state
                when {
                    s == State.Stopped -> startRunner()
                    s.canStop -> stopRunner(true)
                    else -> Logs.w("Illegal state $s when invoking use")
                }
            }
        }

        fun canReloadSelector(): Boolean {
            if ((data.proxy?.config?.selectorGroupId ?: -1L) < 0) return false
            val ent = SagerDatabase.proxyDao.getById(DataStore.selectedProxy) ?: return false
            val tmpBox = ProxyInstance(ent)
            tmpBox.buildConfigTmp()
            if (tmpBox.lastSelectorGroupId == data.proxy?.lastSelectorGroupId) {
                return true
            }
            return false
        }

        suspend fun startProcesses() {
            data.proxy!!.launch()
        }

        fun onConnected() {
            val vpnService = this as? VpnService ?: return
            AndroidDiagnosticsObserver.connected(vpnService)
            RoomNetClient.start(vpnService)
        }

        fun startRunner() {
            this as Context
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(Intent(this, javaClass))
            else startService(Intent(this, javaClass))
        }

        fun killProcesses() {
            (this as? VpnService)?.let {
                AndroidDiagnosticsObserver.stop(it)
                RoomNetClient.stop(it)
            }
            data.proxy?.close()
            wakeLock?.apply {
                release()
                wakeLock = null
            }
            runOnDefaultDispatcher {
                DefaultNetworkListener.stop(this)
            }
        }

        fun stopRunner(restart: Boolean = false, msg: String? = null) {
            (this as? VpnService)?.let(AndroidDiagnosticsObserver::stop)
            DataStore.baseService = null
            DataStore.vpnService = null

            if (data.state == State.Stopping) return
            data.notification?.destroy()
            data.notification = null
            this as Service

            data.changeState(State.Stopping)

            runOnMainDispatcher {
                data.connectingJob?.cancelAndJoin() // ensure stop connecting first
                withContext(Dispatchers.IO) {
                    killProcesses()
                }
                val data = data
                if (data.closeReceiverRegistered) {
                    unregisterReceiver(data.receiver)
                    data.closeReceiverRegistered = false
                }
                data.proxy = null

                // change the state
                data.changeState(State.Stopped, msg)
                // stop the service if nothing has bound to it
                if (restart) startRunner() else {
                    stopSelf()
                }
            }
        }

        fun persistStats() {
            // TODO NEW save app stats?
        }

        // networks
        var upstreamInterfaceName: String?

        suspend fun preInit() {
            var lastStableInterfaceName: String? = null
            var networkLostSinceLastActive = false
            DefaultNetworkListener.start(this) { network ->
                if (network == null) {
                    SagerNet.underlyingNetwork = null
                    upstreamInterfaceName = null
                    networkLostSinceLastActive = true
                    DataStore.vpnService?.updateUnderlyingNetwork()
                    return@start
                }
                SagerNet.connectivity.getLinkProperties(network)?.also { link ->
                    SagerNet.underlyingNetwork = network
                    DataStore.vpnService?.updateUnderlyingNetwork()
                    val oldName = upstreamInterfaceName
                    val newName = link.interfaceName
                    if (oldName != newName) {
                        upstreamInterfaceName = newName
                    }
                    val interfaceChanged = lastStableInterfaceName != null &&
                        newName != null &&
                        lastStableInterfaceName != newName
                    val recoveredAfterLoss = lastStableInterfaceName != null &&
                        networkLostSinceLastActive &&
                        newName != null
                    if (interfaceChanged || recoveredAfterLoss) {
                        Logs.d("Network changed: ${lastStableInterfaceName} -> $newName (afterLoss=$networkLostSinceLastActive)")
                        if (DataStore.networkChangeResetConnections) {
                            Libcore.resetAllConnections(true)
                        }
                        val proxyInstance = data.proxy as? io.nekohasekai.sagernet.bg.proto.BoxInstance
                        if (proxyInstance != null) {
                            io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher {
                                proxyInstance.restartXhttpSidecarOnNetworkChange()
                            }
                        }
                    }
                    if (newName != null) {
                        lastStableInterfaceName = newName
                        networkLostSinceLastActive = false
                    }
                }
            }
        }

        var wakeLock: PowerManager.WakeLock?
        fun acquireWakeLock()

        suspend fun lateInit() {
            wakeLock?.apply {
                release()
                wakeLock = null
            }

            if (DataStore.acquireWakeLock) {
                acquireWakeLock()
                data.notification?.postNotificationWakeLockStatus(true)
            } else {
                data.notification?.postNotificationWakeLockStatus(false)
            }
        }

        fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
            DataStore.baseService = this

            val data = data
            if (data.state != State.Stopped) return Service.START_NOT_STICKY
            this as Context
            if (!data.closeReceiverRegistered) {
                val filter = IntentFilter().apply {
                    addAction(Action.RELOAD)
                    addAction(Intent.ACTION_SHUTDOWN)
                    addAction(Action.CLOSE)
                    // addAction(Action.SWITCH_WAKE_LOCK)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                    }
                    addAction(Action.RESET_UPSTREAM_CONNECTIONS)
                }
                ContextCompat.registerReceiver(
                    this,
                    data.receiver,
                    filter,
                    "$packageName.SERVICE",
                    null,
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                data.closeReceiverRegistered = true
            }

            data.changeState(State.Connecting)
            val service = this
            data.connectingJob = runOnDefaultDispatcher {
                try {
                    DataStore.refreshConfiguration()
                    BootReceiver.enabled = DataStore.persistAcrossReboot
                    val profile = SagerDatabase.proxyDao.getById(DataStore.selectedProxy)
                    if (profile == null) { // gracefully shutdown: https://stackoverflow.com/q/47337857/2245107
                        data.notification = createNotification("")
                        stopRunner(false, getString(R.string.profile_empty))
                        return@runOnDefaultDispatcher
                    }

                    val proxy = ProxyInstance(profile, service)
                    data.proxy = proxy
                    data.notification = createNotification(ServiceNotification.genTitle(profile))

                    Executable.killAll()    // clean up old processes
                    preInit()
                    proxy.init()
                    (service as? VpnService)?.let {
                        AndroidDiagnosticsObserver.start(
                            it,
                            proxy.box,
                            AndroidDiagnosticsObserver.transportFor(profile),
                        )
                    }
                    DataStore.currentProfile = profile.id

                    proxy.processes = GuardedProcessPool {
                        (service as? VpnService)?.let(AndroidDiagnosticsObserver::runtimeFailure)
                        Logs.w(it)
                        stopRunner(false, it.readableMessage)
                    }

                    startProcesses()
                    data.changeState(State.Connected)
                    runCatching { onConnected() }.onFailure { Logs.w(it) }

                    lateInit()
                } catch (_: CancellationException) { // if the job was cancelled, it is canceller's responsibility to call stopRunner
                } catch (_: UnknownHostException) {
                    (service as? VpnService)?.let(AndroidDiagnosticsObserver::runtimeFailure)
                    stopRunner(false, getString(R.string.invalid_server))
                } catch (e: PluginManager.PluginNotFoundException) {
                    Toast.makeText(this@Interface, e.readableMessage, Toast.LENGTH_SHORT).show()
                    Logs.w(e)
                    data.binder.missingPlugin(e.plugin)
                    stopRunner(false, null)
                } catch (exc: Throwable) {
                    (service as? VpnService)?.let(AndroidDiagnosticsObserver::runtimeFailure)
                    if (exc.javaClass.name.endsWith("proxyerror")) {
                        // error from golang
                        Logs.w(exc.readableMessage)
                    } else {
                        Logs.w(exc)
                    }
                    stopRunner(
                        false, "${getString(R.string.service_failed)}: ${exc.readableMessage}"
                    )
                } finally {
                    data.connectingJob = null
                }
            }
            return Service.START_NOT_STICKY
        }
    }

}
