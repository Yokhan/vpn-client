package com.yokhan.gates.windows

import com.google.gson.JsonParser
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class WindowsXhttpBindContractTest {

    @Test
    fun activeXhttpWithoutPhysicalBindFailsClosed() = runBlocking {
        listOf(
            WindowsAppConfig(physicalBindEnabled = false),
            WindowsAppConfig(physicalBindEnabled = true, physicalBindInterface = "", physicalBindIpv4 = "192.0.2.10"),
            WindowsAppConfig(physicalBindEnabled = true, physicalBindInterface = "  ", physicalBindIpv4 = "192.0.2.10"),
            WindowsAppConfig(physicalBindEnabled = true, physicalBindInterface = "GATES", physicalBindIpv4 = "192.0.2.10"),
        ).forEach { overrides ->
            val fixture = Fixture()
            fixture.controller.writeConfig(xhttpConfig(overrides))
            fixture.seedXhttpProfile()

            val result = fixture.controller.run("generate")

            assertEquals(1, result.exitCode)
            assertTrue(result.output.contains("Physical bind"), result.output)
            assertFalse(fixture.root.resolve("runtime/xhttp-spec.json").exists())
            assertFalse(fixture.root.resolve("runtime/config.json").exists())
        }
    }

    @Test
    fun activeXhttpWithPhysicalBindEmitsSidecarInterface() = runBlocking {
        val fixture = Fixture()
        fixture.controller.writeConfig(
            xhttpConfig(WindowsAppConfig(physicalBindEnabled = true, physicalBindInterface = "Wi-Fi", physicalBindIpv4 = "192.0.2.10")),
        )
        fixture.seedXhttpProfile()

        val result = fixture.controller.run("generate")

        assertEquals(0, result.exitCode, result.output)
        val spec = JsonParser.parseString(
            fixture.root.resolve("runtime/xhttp-spec.json").readText(),
        ).asJsonObject
        val stream = spec.getAsJsonObject("xray_config")
            .getAsJsonArray("outbounds").first().asJsonObject
            .getAsJsonObject("streamSettings")
        assertEquals("Wi-Fi", stream.getAsJsonObject("sockopt").get("interface").asString)
    }

    @Test
    fun proxyOnlyConfigDoesNotNeedPhysicalBind() = runBlocking {
        val fixture = Fixture()
        fixture.controller.writeConfig(
            xhttpConfig(WindowsAppConfig(runtimeMode = "proxy", physicalBindEnabled = false)),
        )
        fixture.seedPlainProfile()

        val result = fixture.controller.run("generate")

        assertEquals(0, result.exitCode, result.output)
        assertFalse(fixture.root.resolve("runtime/xhttp-spec.json").exists())
    }

    @Test
    fun autoModeKeepsXhttpInAutoOutboundAndWritesOptionalSidecarSpec() = runBlocking {
        val fixture = Fixture()
        fixture.controller.writeConfig(
            WindowsAppConfig(
                profileSource = "account",
                runtimeMode = "tun",
                activeRoute = "auto",
                physicalBindEnabled = true,
                physicalBindInterface = "Wi-Fi",
                physicalBindIpv4 = "192.0.2.10",
                restoreSystemProxyOnStop = false,
                roomNetEnabled = false,
            ),
        )
        fixture.root.resolve("runtime").mkdirs()
        fixture.root.resolve("runtime/account.singbox.json").writeText(XHTTP_AND_FALLBACK_PROFILE)

        val result = fixture.controller.run("generate")

        assertEquals(0, result.exitCode, result.output)
        val generated = JsonParser.parseString(
            fixture.root.resolve("runtime/config.json").readText(),
        ).asJsonObject
        val autoOutbound = generated.getAsJsonArray("outbounds")
            .first { it.asJsonObject.get("tag").asString == "auto" }.asJsonObject
        val autoCandidates = autoOutbound.getAsJsonArray("outbounds").map { it.asString }
        assertTrue("xhttp" in autoCandidates, "Expected xhttp in AUTO candidates, got $autoCandidates")
        assertTrue("nl-tcp" in autoCandidates, "Expected nl-tcp in AUTO candidates, got $autoCandidates")

        val spec = JsonParser.parseString(
            fixture.root.resolve("runtime/xhttp-spec.json").readText(),
        ).asJsonObject
        assertFalse(spec.get("required").asBoolean)
    }

    @Test
    fun missingXrayPinFailsBeforeWritingGeneratedConfig() = runBlocking {
        val fixture = Fixture(xrayPin = null)
        fixture.controller.writeConfig(
            xhttpConfig(WindowsAppConfig(physicalBindEnabled = true, physicalBindInterface = "Wi-Fi", physicalBindIpv4 = "192.0.2.10")),
        )
        fixture.seedXhttpProfile()

        val result = fixture.controller.run("generate")

        assertEquals(1, result.exitCode)
        assertTrue(result.output.contains("pinned", ignoreCase = true), result.output)
        assertFalse(fixture.root.resolve("runtime/config.json").exists(), "Must not write config.json before checking Xray pin")
        assertFalse(fixture.root.resolve("runtime/xhttp-spec.json").exists())
    }

    @Test
    fun offlineDnsFallbackUsesCachedXhttpResolutionOnSubsequentGenerate() = runBlocking {
        var online = true
        val fixture = Fixture(
            dnsResolver = { host ->
                if (online && host == "entry.example.com") listOf("203.0.113.42") else emptyList()
            },
        )
        fixture.controller.writeConfig(
            xhttpConfig(WindowsAppConfig(physicalBindEnabled = true, physicalBindInterface = "Wi-Fi", physicalBindIpv4 = "192.0.2.10")),
        )
        fixture.root.resolve("runtime").mkdirs()
        fixture.root.resolve("runtime/subscription.singbox.json").writeText(XHTTP_HOSTNAME_PROFILE)

        val onlineResult = fixture.controller.run("generate")
        assertEquals(0, onlineResult.exitCode, onlineResult.output)
        assertTrue(fixture.root.resolve("runtime/xhttp-last-resolve.json").isFile)

        online = false
        val offlineResult = fixture.controller.run("generate")
        assertEquals(0, offlineResult.exitCode, offlineResult.output)
        val spec = JsonParser.parseString(fixture.root.resolve("runtime/xhttp-spec.json").readText()).asJsonObject
        val address = spec.getAsJsonObject("xray_config")
            .getAsJsonArray("outbounds").first().asJsonObject
            .getAsJsonObject("settings").getAsJsonArray("vnext").first().asJsonObject
            .get("address").asString
        assertEquals("203.0.113.42", address)
    }

    private fun xhttpConfig(overrides: WindowsAppConfig): WindowsAppConfig = WindowsAppConfig(
        profileSource = "legacy",
        runtimeMode = "tun",
        activeRoute = "xhttp",
        restoreSystemProxyOnStop = false,
        roomNetEnabled = false,
    ).let { defaults ->
        defaults.copy(
            runtimeMode = overrides.runtimeMode,
            physicalBindEnabled = overrides.physicalBindEnabled,
            physicalBindInterface = overrides.physicalBindInterface,
            physicalBindIpv4 = overrides.physicalBindIpv4,
        )
    }

    private class Fixture(
        xrayPin: String? = "a".repeat(64),
        dnsResolver: (String) -> List<String> = ::resolveWindowsIpv4,
    ) {
        val root: File = Files.createTempDirectory("gates-xhttp-bind-").toFile()
        val controller = WindowsRuntimeController(
            appDir = root,
            runtimeService = object : WindowsRuntimeControl {
                override fun health() = RuntimeCommandResult(1, "unavailable")
                override fun startTunnel(configJson: String): RuntimeCommandResult = error("Must not start")
                override fun stop(): RuntimeCommandResult = error("Must not stop")
            },
            prepareRuntimeService = { error("Must not install") },
            validateGeneratedConfig = { RuntimeCommandResult(0, "Valid") },
            xrayPinProvider = { xrayPin },
            xhttpDnsResolver = dnsResolver,
        )

        fun seedXhttpProfile() {
            root.resolve("runtime").mkdirs()
            root.resolve("runtime/subscription.singbox.json").writeText(XHTTP_PROFILE)
        }

        fun seedPlainProfile() {
            root.resolve("runtime").mkdirs()
            root.resolve("runtime/subscription.singbox.json").writeText(PLAIN_PROFILE)
        }
    }

    private companion object {
        // Synthetic RFC 4122 documentation-style value, not a credential.
        const val UUID = "00000000-0000-4000-8000-000000000001"
        const val XHTTP_PROFILE = """{"inbounds":[{"type":"tun","tag":"tun-in"}],"outbounds":[
            {"type":"direct","tag":"direct"},
            {"type":"vless","tag":"xhttp","server":"203.0.113.10","server_port":443,
             "uuid":"$UUID","flow":"",
             "tls":{"enabled":true,"server_name":"entry.example.com",
               "reality":{"enabled":true,"public_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","short_id":"abcd"},
               "utls":{"enabled":true,"fingerprint":"chrome"}},
             "transport":{"type":"xhttp","host":"entry.example.com","path":"/lab","mode":"auto"}}
        ]}"""
        const val PLAIN_PROFILE = """{"inbounds":[{"type":"tun","tag":"tun-in"}],"outbounds":[
            {"type":"direct","tag":"direct"},
            {"type":"vless","tag":"bridge","server":"203.0.113.10","server_port":443,"uuid":"$UUID"}
        ]}"""
        const val XHTTP_AND_FALLBACK_PROFILE = """{"inbounds":[{"type":"tun","tag":"tun-in"}],"outbounds":[
            {"type":"direct","tag":"direct"},
            {"type":"vless","tag":"xhttp","server":"203.0.113.10","server_port":443,
             "uuid":"$UUID","flow":"",
             "tls":{"enabled":true,"server_name":"entry.example.com",
               "reality":{"enabled":true,"public_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","short_id":"abcd"},
               "utls":{"enabled":true,"fingerprint":"chrome"}},
             "transport":{"type":"xhttp","host":"entry.example.com","path":"/lab","mode":"auto"}},
            {"type":"vless","tag":"nl-tcp","server":"203.0.113.11","server_port":443,"uuid":"$UUID"}
        ]}"""
        const val XHTTP_HOSTNAME_PROFILE = """{"inbounds":[{"type":"tun","tag":"tun-in"}],"outbounds":[
            {"type":"direct","tag":"direct"},
            {"type":"vless","tag":"xhttp","server":"entry.example.com","server_port":443,
             "uuid":"$UUID","flow":"",
             "tls":{"enabled":true,"server_name":"entry.example.com",
               "reality":{"enabled":true,"public_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","short_id":"abcd"},
               "utls":{"enabled":true,"fingerprint":"chrome"}},
             "transport":{"type":"xhttp","host":"entry.example.com","path":"/lab","mode":"auto"}}
        ]}"""
    }
}
