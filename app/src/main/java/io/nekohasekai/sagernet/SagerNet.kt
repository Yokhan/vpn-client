package io.nekohasekai.sagernet

import android.annotation.SuppressLint
import android.app.*
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.PowerManager
import android.os.StrictMode
import android.os.UserManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import go.Seq
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.isOss
import io.nekohasekai.sagernet.ktx.isPreview
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import com.yokhan.gates.app.ui.MainActivity
import com.yokhan.gates.app.ui.VpnRequestActivity
import io.nekohasekai.sagernet.bg.VpnService
import android.net.VpnService as AndroidVpnService
import io.nekohasekai.sagernet.utils.*
import kotlinx.coroutines.DEBUG_PROPERTY_NAME
import kotlinx.coroutines.DEBUG_PROPERTY_VALUE_ON
import libcore.Libcore
import moe.matsuri.nb4a.NativeInterface
import moe.matsuri.nb4a.net.LocalResolverImpl
import moe.matsuri.nb4a.utils.JavaUtil
import moe.matsuri.nb4a.utils.cleanWebview
import java.io.File
import androidx.work.Configuration as WorkConfiguration

class SagerNet : Application(),
    WorkConfiguration.Provider {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)

        application = this
        Thread {
            DataStore.refreshConfiguration()
        }.apply {
            name = "DataStoreWarmup"
            isDaemon = true
        }.start()
    }

    private val nativeInterface = NativeInterface()

    val externalAssets: File by lazy { getExternalFilesDir(null) ?: filesDir }
    val process: String = JavaUtil.getProcessName()
    private val isMainProcess = process == BuildConfig.APPLICATION_ID
    val isBgProcess = process.endsWith(":bg")

    override fun onCreate() {
        super.onCreate()

        Thread.setDefaultUncaughtExceptionHandler(CrashHandler)
        val bootstrapPreferences = bootstrapPreferences()

        if (isMainProcess || isBgProcess) {
            externalAssets.mkdirs()
            Seq.setContext(this)
            Libcore.initCore(
                process,
                cacheDir.absolutePath + "/",
                filesDir.absolutePath + "/",
                externalAssets.absolutePath + "/",
                bootstrapPreferences.getInt(Key.LOG_BUF_SIZE, 0),
                bootstrapPreferences.getInt(Key.LOG_LEVEL, 0) > 0,
                nativeInterface, nativeInterface, LocalResolverImpl
            )

            // fix multi process issue in Android 9+
            JavaUtil.handleWebviewDir(this)

            runOnDefaultDispatcher {
                PackageCache.register()
                cleanWebview()
            }
        }

        if (isMainProcess) {
            Theme.apply(this)
            Theme.currentNightMode = bootstrapPreferences.getInt(Key.NIGHT_THEME, 0)
            Theme.applyNightTheme()
            runOnDefaultDispatcher {
                DataStore.refreshConfiguration()
                DefaultNetworkListener.start(this) {
                    underlyingNetwork = it
                }

                updateNotificationChannels()
            }
        }

        if (BuildConfig.DEBUG) {
            System.setProperty(DEBUG_PROPERTY_NAME, DEBUG_PROPERTY_VALUE_ON)
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedSqlLiteObjects()
                    .detectLeakedClosableObjects()
                    .detectLeakedRegistrationObjects()
                    .penaltyLog()
                    .build()
            )
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateNotificationChannels()
    }

    override fun getWorkManagerConfiguration(): WorkConfiguration {
        return WorkConfiguration.Builder()
            .setDefaultProcessName("${BuildConfig.APPLICATION_ID}:bg")
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)

        Libcore.forceGc()
    }

    @SuppressLint("InlinedApi")
    companion object {
        private const val BOOTSTRAP_PREFERENCES = "bootstrap-preferences"

        lateinit var application: SagerNet

        fun bootstrapPreferences() =
            application.getSharedPreferences(BOOTSTRAP_PREFERENCES, Context.MODE_PRIVATE)

        fun bootstrapServiceMode(): String =
            bootstrapPreferences().getString(Key.SERVICE_MODE, null) ?: DataStore.serviceMode

        fun bootstrapSelectedProxy(): Long = bootstrapPreferences().let { preferences ->
            if (preferences.contains(Key.PROFILE_ID)) {
                preferences.getLong(Key.PROFILE_ID, 0L)
            } else {
                DataStore.selectedProxy
            }
        }

        fun bootstrapPersistAcrossReboot(): Boolean = bootstrapPreferences().let { preferences ->
            if (preferences.contains(Key.PERSIST_ACROSS_REBOOT)) {
                preferences.getBoolean(Key.PERSIST_ACROSS_REBOOT, false)
            } else {
                DataStore.persistAcrossReboot
            }
        }

        val isTv by lazy {
            uiMode.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        }

        val configureIntent: (Context) -> PendingIntent by lazy {
            {
                PendingIntent.getActivity(
                    it,
                    0,
                    Intent(
                        application, MainActivity::class.java
                    ).setFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
                )
            }
        }
        val activity by lazy { application.getSystemService<ActivityManager>()!! }
        val clipboard by lazy { application.getSystemService<ClipboardManager>()!! }
        val connectivity by lazy { application.getSystemService<ConnectivityManager>()!! }
        val notification by lazy { application.getSystemService<NotificationManager>()!! }
        val user by lazy { application.getSystemService<UserManager>()!! }
        val uiMode by lazy { application.getSystemService<UiModeManager>()!! }
        val power by lazy { application.getSystemService<PowerManager>()!! }

        fun getClipboardText(): String {
            return clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.text?.toString() ?: ""
        }

        fun trySetPrimaryClip(clip: String) = try {
            clipboard.setPrimaryClip(ClipData.newPlainText(null, clip))
            true
        } catch (e: RuntimeException) {
            Logs.w(e)
            false
        }

        fun updateNotificationChannels() {
            if (Build.VERSION.SDK_INT >= 26) @RequiresApi(26) {
                notification.createNotificationChannels(
                    listOf(
                        NotificationChannel(
                            "service-vpn",
                            application.getText(R.string.service_vpn),
                            if (Build.VERSION.SDK_INT >= 28) NotificationManager.IMPORTANCE_MIN
                            else NotificationManager.IMPORTANCE_LOW
                        ),   // #1355
                        NotificationChannel(
                            "service-proxy",
                            application.getText(R.string.service_proxy),
                            NotificationManager.IMPORTANCE_LOW
                        ), NotificationChannel(
                            "service-subscription",
                            application.getText(R.string.service_subscription),
                            NotificationManager.IMPORTANCE_DEFAULT
                        ), NotificationChannel(
                            "connection-test",
                            application.getText(R.string.connection_test),
                            NotificationManager.IMPORTANCE_DEFAULT
                        )
                    )
                )
            }
        }

        private fun startServiceBlocking() {
            DataStore.flushConfiguration()
            val targetService = SagerConnection.serviceClass
            if (targetService == VpnService::class.java &&
                AndroidVpnService.prepare(application) != null
            ) {
                runCatching {
                    application.startActivity(
                        Intent(application, VpnRequestActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }.onFailure { Logs.w(it) }
                return
            }
            ContextCompat.startForegroundService(
                application, Intent(application, targetService)
            )
        }

        private fun reloadServiceBlocking() {
            DataStore.flushConfiguration()
            application.sendBroadcast(Intent(Action.RELOAD).setPackage(application.packageName))
        }

        private fun stopServiceBlocking() {
            DataStore.flushConfiguration()
            application.sendBroadcast(Intent(Action.CLOSE).setPackage(application.packageName))
        }

        fun startService() = startServiceBlocking()

        fun startServiceAsync() = runOnDefaultDispatcher {
            startServiceBlocking()
        }

        fun reloadService() = reloadServiceBlocking()

        fun reloadServiceAsync() = runOnDefaultDispatcher {
            reloadServiceBlocking()
        }

        fun stopService() = stopServiceBlocking()

        fun stopServiceAsync() = runOnDefaultDispatcher {
            stopServiceBlocking()
        }

        var underlyingNetwork: Network? = null

        var appVersionNameForDisplay = {
            var n = BuildConfig.VERSION_NAME
            if (isPreview) {
                n += " " + BuildConfig.PRE_VERSION_NAME
            } else if (!isOss) {
                n += " ${BuildConfig.FLAVOR}"
            }
            if (BuildConfig.DEBUG) {
                n += " DEBUG"
            }
            n
        }()
    }

}
