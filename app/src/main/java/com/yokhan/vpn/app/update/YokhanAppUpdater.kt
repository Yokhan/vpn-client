package com.yokhan.gates.app.update

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.isPreview
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnIoDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal fun isTrustedApkIdentity(
    expectedPackage: String,
    actualPackage: String,
    expectedSignerSha256: String,
    actualSignerSha256: Collection<String>,
): Boolean {
    val expectedSigner = expectedSignerSha256.normalizeFingerprint()
    return actualPackage == expectedPackage &&
        expectedSigner.isNotBlank() &&
        actualSignerSha256.any { it.normalizeFingerprint() == expectedSigner }
}

private fun String.normalizeFingerprint(): String =
    replace(":", "").trim().lowercase()

internal data class YokhanReleaseAsset(
    val name: String,
    val url: String,
)

internal data class YokhanReleaseMigration(
    val required: Boolean = false,
    val automaticUpdate: Boolean = true,
    val sourcePackageId: String = "",
    val targetApplicationId: String = "",
)

internal data class YokhanReleaseInfo(
    val latestVersion: String,
    val channel: String,
    val releaseUrl: String,
    val mandatory: Boolean,
    val minSupportedVersion: String,
    val updateAvailable: Boolean?,
    val apkAsset: YokhanReleaseAsset?,
    val installMode: String = "",
    val migration: YokhanReleaseMigration? = null,
    val signerSha256: String = "",
)

private data class ParsedSemver(
    val parts: List<Int>,
    val preRelease: List<String>,
)

private fun parseSemver(raw: String): ParsedSemver? {
    val trimmed = raw.trim().removePrefix("v").removePrefix("V")
    if (trimmed.isBlank()) return null
    val withoutBuild = trimmed.substringBefore('+')
    val dashIdx = withoutBuild.indexOf('-')
    val corePart = if (dashIdx >= 0) withoutBuild.substring(0, dashIdx) else withoutBuild
    val prePart = if (dashIdx >= 0) withoutBuild.substring(dashIdx + 1) else ""
    if (corePart.isBlank()) return null
    val numericParts = corePart.split('.').map { segment ->
        if (segment.isEmpty() || !segment.all(Char::isDigit)) return null
        segment.toIntOrNull() ?: return null
    }
    if (numericParts.isEmpty()) return null
    val preRelease = if (prePart.isBlank()) emptyList() else prePart.split('.')
    return ParsedSemver(numericParts, preRelease)
}

internal fun compareSemverOrNull(left: String, right: String): Int? {
    val parsedLeft = parseSemver(left) ?: return null
    val parsedRight = parseSemver(right) ?: return null
    val width = maxOf(parsedLeft.parts.size, parsedRight.parts.size)
    for (i in 0 until width) {
        val a = parsedLeft.parts.getOrElse(i) { 0 }
        val b = parsedRight.parts.getOrElse(i) { 0 }
        if (a != b) return a.compareTo(b)
    }
    val leftPre = parsedLeft.preRelease
    val rightPre = parsedRight.preRelease
    if (leftPre.isEmpty() && rightPre.isEmpty()) return 0
    if (leftPre.isEmpty()) return 1
    if (rightPre.isEmpty()) return -1
    val preWidth = minOf(leftPre.size, rightPre.size)
    for (i in 0 until preWidth) {
        val a = leftPre[i]
        val b = rightPre[i]
        val aNum = a.toIntOrNull()
        val bNum = b.toIntOrNull()
        val cmp = when {
            aNum != null && bNum != null -> aNum.compareTo(bNum)
            aNum != null -> -1
            bNum != null -> 1
            else -> a.compareTo(b, ignoreCase = true)
        }
        if (cmp != 0) return cmp
    }
    return leftPre.size.compareTo(rightPre.size)
}

internal fun compareSemver(left: String, right: String): Int =
    compareSemverOrNull(left, right) ?: left.trim().compareTo(right.trim(), ignoreCase = true)

internal fun isValidReleasePageUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isBlank()) return false
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
    return uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
}

internal fun buildReleaseApiUrl(
    baseUrl: String,
    channel: String,
    version: String,
    packageId: String,
): String {
    val base = baseUrl.trim().trimEnd('/')
    require(base.isNotBlank()) { "YOKHAN_APP_API_BASE_URL is not configured." }
    val effectiveChannel = channel.trim().ifBlank { "stable" }
    val encodedVersion = URLEncoder.encode(version, "UTF-8")
    val encodedPackage = URLEncoder.encode(packageId, "UTF-8")
    val encodedChannel = URLEncoder.encode(effectiveChannel, "UTF-8")
    return "$base/api/app/release?platform=android&version=$encodedVersion" +
        "&package_id=$encodedPackage&channel=$encodedChannel&protocol=2"
}

internal fun resolveReleaseDownloadUrl(
    apiReleaseUrl: String?,
    canonicalDownloadUrl: String,
): String = apiReleaseUrl?.trim()?.takeIf { it.isNotBlank() } ?: canonicalDownloadUrl.trim()

internal fun parseReleaseResponse(
    statusCode: Int,
    body: String,
    supportedAbis: List<String> = emptyList(),
): Result<YokhanReleaseInfo> {
    if (statusCode !in 200..299) {
        val serverError = runCatching {
            val obj = JsonParser.parseString(body).asJsonObject
            obj.optNonBlankString("error")
                ?: obj.optNonBlankString("message")
                ?: obj.optNonBlankString("detail")
        }.getOrNull()
        val detail = if (!serverError.isNullOrBlank()) {
            "HTTP $statusCode: $serverError"
        } else {
            "HTTP $statusCode"
        }
        return Result.failure(IllegalStateException("Не удалось проверить обновления ($detail)."))
    }
    return runCatching {
        val parsed = JsonParser.parseString(body)
        if (!parsed.isJsonObject) {
            error("Некорректный ответ сервера обновлений.")
        }
        parseReleaseInfo(parsed.asJsonObject, supportedAbis)
    }
}

internal fun parseReleaseInfo(
    json: JsonObject,
    supportedAbis: List<String> = emptyList(),
): YokhanReleaseInfo {
    val latestVersion = json.optNonBlankString("latest_version")
        ?: json.optNonBlankString("name")
        ?: json.optNonBlankString("release_name")
        ?: ""
    val channel = json.optNonBlankString("channel") ?: ""
    val releaseUrl = json.optNonBlankString("release_url")
        ?: json.optNonBlankString("html_url")
        ?: ""
    val mandatory = json.optBoolean("mandatory", false)
    val minSupportedVersion = json.optNonBlankString("min_supported_version") ?: ""
    val updateAvailable = json.optNullableBoolean("update_available")
    val installMode = json.optNonBlankString("install_mode") ?: ""
    val signerSha256 = json.optNonBlankString("signer_sha256") ?: ""
    val migration = json.optJsonObject("migration")?.let { mig ->
        YokhanReleaseMigration(
            required = mig.optBoolean("required", false),
            automaticUpdate = mig.optBoolean("automatic_update", true),
            sourcePackageId = mig.optNonBlankString("source_package_id") ?: "",
            targetApplicationId = mig.optNonBlankString("target_application_id") ?: "",
        )
    }
    return YokhanReleaseInfo(
        latestVersion = latestVersion,
        channel = channel,
        releaseUrl = releaseUrl,
        mandatory = mandatory,
        minSupportedVersion = minSupportedVersion,
        updateAvailable = updateAvailable,
        apkAsset = json.findPreferredApkAsset(supportedAbis),
        installMode = installMode,
        migration = migration,
        signerSha256 = signerSha256,
    )
}

internal fun isNewerRelease(
    release: YokhanReleaseInfo,
    currentVersion: String,
    currentPreVersion: String = currentVersion,
    isPreviewBuild: Boolean = false,
    checkPreview: Boolean = false,
): Boolean {
    release.updateAvailable?.let { return it }
    val latest = release.latestVersion.trim()
    if (latest.isBlank()) return false
    val baseline = if (isPreviewBuild && checkPreview) currentPreVersion else currentVersion
    val cmp = compareSemverOrNull(latest, baseline) ?: return false
    return cmp > 0
}

private fun JsonObject.optNonBlankString(key: String): String? {
    val el = get(key) ?: return null
    if (!el.isJsonPrimitive) return null
    return runCatching { el.asString.trim() }.getOrNull()?.takeIf { it.isNotBlank() }
}

private fun JsonObject.optBoolean(key: String, default: Boolean): Boolean {
    val el = get(key) ?: return default
    if (!el.isJsonPrimitive || !el.asJsonPrimitive.isBoolean) return default
    return el.asBoolean
}

private fun JsonObject.optNullableBoolean(key: String): Boolean? {
    val el = get(key) ?: return null
    if (!el.isJsonPrimitive || !el.asJsonPrimitive.isBoolean) return null
    return el.asBoolean
}

private fun JsonObject.optJsonObject(key: String): JsonObject? {
    val el = get(key) ?: return null
    return if (el.isJsonObject) el.asJsonObject else null
}

private fun JsonObject.findPreferredApkAsset(supportedAbis: List<String>): YokhanReleaseAsset? {
    optJsonObject("asset")?.let { asset ->
        val name = asset.optNonBlankString("name") ?: ""
        val url = asset.optNonBlankString("download_url")
            ?: asset.optNonBlankString("browser_download_url")
            ?: ""
        if (name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()) {
            return YokhanReleaseAsset(name = name, url = url)
        }
    }

    val assetsEl = get("assets")
    val apkAssets = if (assetsEl != null && assetsEl.isJsonArray) {
        assetsEl.asJsonArray.mapNotNull { elem ->
            if (!elem.isJsonObject) return@mapNotNull null
            val asset = elem.asJsonObject
            val name = asset.optNonBlankString("name") ?: ""
            val url = asset.optNonBlankString("download_url")
                ?: asset.optNonBlankString("browser_download_url")
                ?: ""
            if (name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()) {
                YokhanReleaseAsset(name = name, url = url)
            } else {
                null
            }
        }
    } else {
        emptyList()
    }

    if (apkAssets.isEmpty()) return null

    apkAssets.firstOrNull { it.name.contains("universal", ignoreCase = true) }?.let { return it }
    supportedAbis.forEach { abi ->
        apkAssets.firstOrNull { it.name.contains(abi, ignoreCase = true) }?.let { return it }
    }
    return apkAssets.first()
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.findHostActivity()
    else -> null
}

object YokhanAppUpdater {

    private val downloadInFlight = AtomicBoolean(false)

    internal fun tryAcquireDownload(): Boolean = downloadInFlight.compareAndSet(false, true)

    internal fun releaseDownload() {
        downloadInFlight.set(false)
    }

    internal fun isDownloadInFlight(): Boolean = downloadInFlight.get()

    fun resumePendingInstall(context: Context) {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !appContext.packageManager.canRequestPackageInstalls()
        ) return
        val preferences = SagerNet.bootstrapPreferences()
        val path = preferences.getString(PENDING_INSTALL_PATH_KEY, null) ?: return
        preferences.edit().remove(PENDING_INSTALL_PATH_KEY).apply()
        val file = File(path).takeIf(File::isFile) ?: return
        runCatching {
            requireTrustedDownloadedApk(appContext, file)
            installDownloadedApk(appContext, file)
        }.onFailure { error ->
            Logs.w(error)
            Toast.makeText(appContext, error.readableMessage, Toast.LENGTH_LONG).show()
        }
    }

    fun checkManually(context: Context, checkPreview: Boolean) {
        checkUpdate(
            context = context,
            checkPreview = checkPreview,
            notifyNoUpdate = true,
            notifyErrors = true,
            recordAutoCheckTimestamp = false,
        )
    }

    fun checkOnLaunch(context: Context) {
        val preferences = SagerNet.bootstrapPreferences()
        val now = System.currentTimeMillis()
        val lastCheck = preferences.getLong(LAST_AUTO_CHECK_KEY, 0L)
        if (now - lastCheck < AUTO_CHECK_INTERVAL_MS) return

        checkUpdate(
            context = context,
            checkPreview = isPreview,
            notifyNoUpdate = false,
            notifyErrors = false,
            recordAutoCheckTimestamp = true,
        )
    }

    private fun checkUpdate(
        context: Context,
        checkPreview: Boolean,
        notifyNoUpdate: Boolean,
        notifyErrors: Boolean,
        recordAutoCheckTimestamp: Boolean,
    ) {
        val appContext = context.applicationContext
        runOnIoDispatcher {
            try {
                val request = Request.Builder()
                    .url(releaseApiUrl(checkPreview))
                    .header("Accept", "application/json")
                    .header("X-Yokhan-Client", "GATES-Android")
                    .header("X-Yokhan-App-Version", BuildConfig.VERSION_NAME)
                    .get()
                    .build()

                val release = updaterHttpClient().newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw parseReleaseResponse(response.code, body).exceptionOrNull()
                            ?: IllegalStateException("Не удалось проверить обновления (HTTP ${response.code}).")
                    }
                    parseReleaseResponse(
                        statusCode = response.code,
                        body = body,
                        supportedAbis = Build.SUPPORTED_ABIS.toList(),
                    ).getOrThrow()
                }

                if (recordAutoCheckTimestamp) {
                    SagerNet.bootstrapPreferences().edit()
                        .putLong(LAST_AUTO_CHECK_KEY, System.currentTimeMillis())
                        .apply()
                }

                val releaseName = release.latestVersion
                val releaseUrl = resolveReleaseDownloadUrl(
                    release.releaseUrl,
                    BuildConfig.YOKHAN_APP_DOWNLOAD_URL,
                )
                val haveUpdate = isNewerRelease(
                    release = release,
                    currentVersion = BuildConfig.VERSION_NAME,
                    currentPreVersion = BuildConfig.PRE_VERSION_NAME,
                    isPreviewBuild = isPreview,
                    checkPreview = checkPreview,
                )

                runOnMainDispatcher {
                    if (haveUpdate) {
                        showUpdateDialog(
                            context = context,
                            releaseName = releaseName,
                            releaseUrl = releaseUrl,
                            apkAsset = release.apkAsset,
                            mandatory = release.mandatory,
                        )
                    } else if (notifyNoUpdate) {
                        Toast.makeText(appContext, R.string.check_update_no, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Logs.w(e)
                if (notifyErrors) {
                    runOnMainDispatcher {
                        Toast.makeText(appContext, e.readableMessage, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(
        context: Context,
        releaseName: String,
        releaseUrl: String,
        apkAsset: YokhanReleaseAsset?,
        mandatory: Boolean,
    ) {
        val activity = context.findHostActivity()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            Logs.d("[updater] skipping update dialog: host activity is finishing or destroyed")
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_dialog_title)
            .setMessage(
                activity.getString(
                    R.string.update_dialog_message,
                    SagerNet.appVersionNameForDisplay,
                    releaseName,
                )
            )
            .setCancelable(!mandatory)
            .setPositiveButton(R.string.download) { _, _ ->
                if (apkAsset != null) {
                    downloadAndInstallUpdate(activity, apkAsset)
                } else {
                    openReleasePage(activity, releaseUrl)
                }
            }
            .apply {
                if (!mandatory) setNegativeButton(R.string.no, null)
            }
            .show()
    }

    private fun downloadAndInstallUpdate(context: Context, asset: YokhanReleaseAsset) {
        val appContext = context.applicationContext
        if (!isValidReleasePageUrl(asset.url)) {
            Toast.makeText(appContext, "Небезопасный URL загрузки обновления.", Toast.LENGTH_LONG).show()
            return
        }
        if (!tryAcquireDownload()) {
            Toast.makeText(appContext, "Загрузка обновления уже выполняется…", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(appContext, "Загрузка обновления…", Toast.LENGTH_SHORT).show()
        showDownloadProgressNotification(appContext, progressPercent = 0, indeterminate = true)

        try {
            runOnIoDispatcher {
                try {
                    val request = Request.Builder()
                        .url(asset.url)
                        .header("X-Yokhan-Client", "GATES-Android")
                        .header("X-Yokhan-App-Version", BuildConfig.VERSION_NAME)
                        .get()
                        .build()

                    val updateDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
                    val outputFile = File(updateDir, asset.safeFileName())
                    val tempFile = File(updateDir, "${outputFile.name}.tmp")
                    if (tempFile.exists()) tempFile.delete()

                    updaterHttpClient(readTimeoutSeconds = 120L).newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            error("Не удалось скачать обновление (HTTP ${response.code}).")
                        }
                        val body = response.body ?: error("Пустой ответ при загрузке обновления.")
                        val totalBytes = body.contentLength()
                        var downloadedBytes = 0L
                        var lastReportedPercent = -1
                        body.byteStream().use { input ->
                            tempFile.outputStream().use { output ->
                                val buffer = ByteArray(16 * 1024)
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    output.write(buffer, 0, read)
                                    downloadedBytes += read
                                    if (totalBytes > 0L) {
                                        val percent =
                                            ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                        if (percent >= lastReportedPercent + 5 || percent == 100) {
                                            lastReportedPercent = percent
                                            showDownloadProgressNotification(
                                                appContext,
                                                progressPercent = percent,
                                                indeterminate = false,
                                            )
                                        }
                                    }
                                }
                                output.flush()
                            }
                        }
                    }

                    updateDir.listFiles()
                        ?.filter { it.extension.equals("apk", ignoreCase = true) && it != outputFile }
                        ?.forEach { it.delete() }

                    if (outputFile.exists()) outputFile.delete()
                    if (!tempFile.renameTo(outputFile)) {
                        tempFile.copyTo(outputFile, overwrite = true)
                        tempFile.delete()
                    }

                    requireTrustedDownloadedApk(appContext, outputFile)
                    cancelDownloadProgressNotification(appContext)

                    runOnMainDispatcher {
                        installDownloadedApk(appContext, outputFile)
                    }
                } catch (cancelled: CancellationException) {
                    cancelDownloadProgressNotification(appContext)
                    throw cancelled
                } catch (e: Exception) {
                    Logs.w(e)
                    cancelDownloadProgressNotification(appContext)
                    runOnMainDispatcher {
                        Toast.makeText(appContext, e.readableMessage, Toast.LENGTH_LONG).show()
                    }
                } finally {
                    releaseDownload()
                }
            }
        } catch (t: Throwable) {
            cancelDownloadProgressNotification(appContext)
            releaseDownload()
            throw t
        }
    }

    private fun ensureUpdateNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(UPDATE_NOTIFICATION_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            UPDATE_NOTIFICATION_CHANNEL_ID,
            context.getString(R.string.update_dialog_title),
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    private fun showDownloadProgressNotification(
        context: Context,
        progressPercent: Int,
        indeterminate: Boolean,
    ) {
        runCatching {
            ensureUpdateNotificationChannel(context)
            val contentText = if (indeterminate) {
                "Загрузка обновления…"
            } else {
                "Загрузка обновления: $progressPercent%"
            }
            val notification = NotificationCompat.Builder(context, UPDATE_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_service_active)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(contentText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(100, progressPercent.coerceIn(0, 100), indeterminate)
                .build()
            NotificationManagerCompat.from(context).notify(UPDATE_NOTIFICATION_ID, notification)
        }
    }

    private fun cancelDownloadProgressNotification(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(UPDATE_NOTIFICATION_ID)
        }
    }

    private fun installDownloadedApk(context: Context, file: File) {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !appContext.packageManager.canRequestPackageInstalls()
        ) {
            SagerNet.bootstrapPreferences().edit()
                .putString(PENDING_INSTALL_PATH_KEY, file.absolutePath)
                .apply()
            Toast.makeText(appContext, R.string.update_unknown_sources_required, Toast.LENGTH_LONG).show()
            appContext.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${appContext.packageName}".toUri(),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }

        SagerNet.bootstrapPreferences().edit().remove(PENDING_INSTALL_PATH_KEY).apply()

        val apkUri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.cache", file)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            appContext.startActivity(installIntent)
        } catch (e: Exception) {
            Logs.w(e)
            Toast.makeText(appContext, e.readableMessage, Toast.LENGTH_LONG).show()
        }
    }

    private fun requireTrustedDownloadedApk(context: Context, file: File) {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: error("Downloaded update is not a valid Android package.")
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners.orEmpty().toList()
        } else {
            @Suppress("DEPRECATION")
            info.signatures.orEmpty().toList()
        }
        val signerFingerprints = signatures.map { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        }
        val isTrusted = isTrustedApkIdentity(
            expectedPackage = context.packageName,
            actualPackage = info.packageName,
            expectedSignerSha256 = BuildConfig.YOKHAN_UPDATE_SIGNER_SHA256,
            actualSignerSha256 = signerFingerprints,
        )
        if (!isTrusted) {
            file.delete()
            error("Downloaded update has an unexpected package or signing certificate.")
        }
    }

    private fun openReleasePage(context: Context, releaseUrl: String) {
        val appContext = context.applicationContext
        if (!isValidReleasePageUrl(releaseUrl)) {
            Logs.w("[updater] blocked non-https release URL")
            Toast.makeText(appContext, "Небезопасная ссылка на релиз.", Toast.LENGTH_LONG).show()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW, releaseUrl.trim().toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            appContext.startActivity(intent)
        }.onFailure { error ->
            Logs.w(error)
            Toast.makeText(appContext, error.readableMessage, Toast.LENGTH_LONG).show()
        }
    }

    private fun updaterHttpClient(readTimeoutSeconds: Long = 15L): OkHttpClient {
        val proxyPort = DataStore.mixedPort
        val useSocksFallback = DataStore.serviceState.connected && proxyPort in 1..65535
        return OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .apply {
                if (useSocksFallback) {
                    proxySelector(
                        object : ProxySelector() {
                            override fun select(uri: URI?): List<Proxy> = listOf(
                                Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", proxyPort)),
                                Proxy.NO_PROXY,
                            )

                            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
                                // intentional-ignore: OkHttp automatically falls back to Proxy.NO_PROXY
                            }
                        },
                    )
                }
            }
            .build()
    }

    private fun YokhanReleaseAsset.safeFileName(): String {
        return name.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    private fun releaseApiUrl(checkPreview: Boolean): String {
        val version = if (checkPreview) BuildConfig.PRE_VERSION_NAME else BuildConfig.VERSION_NAME
        return buildReleaseApiUrl(
            baseUrl = BuildConfig.YOKHAN_APP_API_BASE_URL,
            channel = BuildConfig.YOKHAN_UPDATE_CHANNEL,
            version = version,
            packageId = BuildConfig.APPLICATION_ID,
        )
    }

    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val LAST_AUTO_CHECK_KEY = "yokhan_last_auto_update_check"
    private const val PENDING_INSTALL_PATH_KEY = "yokhan_pending_update_apk"
    private const val AUTO_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
    private const val UPDATE_NOTIFICATION_CHANNEL_ID = "app-update"
    private const val UPDATE_NOTIFICATION_ID = 2048
}
