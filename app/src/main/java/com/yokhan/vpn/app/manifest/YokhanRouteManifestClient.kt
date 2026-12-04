package com.yokhan.gates.app.manifest

import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import libcore.Libcore
import moe.matsuri.nb4a.utils.Util

class YokhanRouteManifestClient(
    private val verifier: YokhanRouteManifestVerifier,
    private val store: YokhanRouteManifestStore,
) {

    fun fetchAndCache(url: String): YokhanRouteManifestResult {
        return try {
            val rawJson = fetchRawManifest(url, useProxy = false)
            val manifest = verifier.verify(rawJson)
            store.save(url, rawJson, manifest)
            YokhanRouteManifestResult.Updated(manifest)
        } catch (directError: Exception) {
            runCatching { Logs.w(directError) }
            try {
                val rawJson = fetchRawManifest(url, useProxy = true)
                val manifest = verifier.verify(rawJson)
                store.save(url, rawJson, manifest)
                YokhanRouteManifestResult.Updated(manifest)
            } catch (proxyError: Exception) {
                runCatching { Logs.w(proxyError) }
                resolveOfflineFallback(store.loadRaw(url), verifier, proxyError)
            }
        }
    }

    internal companion object {
        const val USER_AGENT = "GATES-Android/manifest-v1"

        internal fun resolveOfflineFallback(
            rawCachedJson: String?,
            verifier: YokhanRouteManifestVerifier,
            fetchError: Exception,
        ): YokhanRouteManifestResult {
            val cached = rawCachedJson?.let { raw ->
                runCatching { verifier.verifyOfflineFallback(raw) }.getOrNull()
            }
            return if (cached != null) {
                YokhanRouteManifestResult.Cached(cached)
            } else {
                YokhanRouteManifestResult.Unavailable(
                    fetchError.message ?: fetchError.javaClass.simpleName,
                    null,
                )
            }
        }
    }

    private fun fetchRawManifest(url: String, useProxy: Boolean): String {
        val client = Libcore.newHttpClient().apply {
            modernTLS()
            tryH3Direct()
            if (useProxy) {
                trySocks5(DataStore.mixedPort)
            }
        }
        return try {
            val response = client.newRequest().apply {
                setURL(url)
                setUserAgent(USER_AGENT)
            }.execute()
            Util.getStringBox(response.contentString)
        } catch (e: Exception) {
            throw e
        } finally {
            client.close()
        }
    }
}
