package com.yokhan.gates.shared.ui.access

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.yokhan.gates.shared.ui.design.YokhanLightPalette
import com.yokhan.gates.shared.ui.design.YokhanSpacePalette
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YokhanQrCodeTest {
    @Test
    fun `encodes non-empty auth verification uri into square QR matrix`() {
        val qr = encodeYokhanQrMatrix("https://auth.yokhan.xyz/realms/yokhan/device?user_code=ABCD-EFGH")
        assertNotNull(qr)
        assertTrue(qr.size >= 21)
        assertTrue(qr.modules.size == qr.size * qr.size)
        assertTrue(qr.modules.any { it })
        assertTrue(qr.modules.any { !it })
    }

    @Test
    fun `returns null for blank qr input`() {
        assertNull(encodeYokhanQrMatrix("   "))
    }

    @Test
    fun `returns null for oversized input and exposes Russian fallback text`() {
        assertNull(encodeYokhanQrMatrix("A".repeat(4000)))
        assertEquals("Не удалось сформировать QR-код", YokhanQrFallbackMessage)
        assertTrue(YokhanQrDefaultContentDescription.isNotBlank())
    }

    @Test
    fun `qrCanvasInnerSize coerces small and negative sizes to zero`() {
        assertEquals(152.dp, qrCanvasInnerSize(172.dp))
        assertEquals(0.dp, qrCanvasInnerSize(20.dp))
        assertEquals(0.dp, qrCanvasInnerSize(12.dp))
        assertEquals(0.dp, qrCanvasInnerSize(0.dp))
        assertEquals(0.dp, qrCanvasInnerSize((-8).dp))
    }

    @Test
    fun `isLoopbackAuthUri detects 127_0_0_1 localhost and ipv6 loopback case-insensitively`() {
        assertTrue(isLoopbackAuthUri("http://127.0.0.1:8484/callback"))
        assertTrue(isLoopbackAuthUri("https://127.0.0.1/auth"))
        assertTrue(isLoopbackAuthUri("http://localhost:8080/callback"))
        assertTrue(isLoopbackAuthUri("HTTPS://LOCALHOST/auth"))
        assertTrue(isLoopbackAuthUri("http://[::1]:8484/callback"))
        assertTrue(isLoopbackAuthUri("http://[::1]/callback"))
        assertTrue(
            isLoopbackAuthUri(
                "https://auth.yokhan.xyz/realms/yokhan/protocol/openid-connect/auth?client_id=gates&redirect_uri=http%3A%2F%2F127.0.0.1%3A54321%2Fcallback",
            ),
        )
        assertTrue(
            isLoopbackAuthUri(
                "https://auth.yokhan.xyz/auth?redirect_uri=http%3A%2F%2FLOCALHOST%3A8080%2Fcallback",
            ),
        )
        assertTrue(
            isLoopbackAuthUri(
                "https://auth.yokhan.xyz/auth?redirect_uri=http%3A%2F%2F%5B%3A%3A1%5D%3A8080%2Fcallback",
            ),
        )
    }

    @Test
    fun `isLoopbackAuthUri allows remote HTTPS verification uris and avoids substring false positives`() {
        assertFalse(isLoopbackAuthUri("https://auth.yokhan.xyz/realms/yokhan/device?user_code=ABCD-EFGH"))
        assertFalse(isLoopbackAuthUri("https://localhost.example.com/device"))
        assertFalse(isLoopbackAuthUri("https://mylocalhost.example.com/device"))
        assertFalse(isLoopbackAuthUri("https://127.0.0.10/device"))
        assertFalse(isLoopbackAuthUri(""))
        assertFalse(isLoopbackAuthUri("   "))
    }

    @Test
    fun `shouldClearBootstrapInput preserves input on error and clears on success transition or epoch`() {
        assertFalse(shouldClearBootstrapInput(false, false, 0, 0))
        assertTrue(shouldClearBootstrapInput(false, true, 0, 0))
        assertFalse(shouldClearBootstrapInput(true, true, 0, 0))
        assertFalse(shouldClearBootstrapInput(true, false, 0, 0))
        assertTrue(shouldClearBootstrapInput(true, true, 0, 1))
        assertTrue(shouldClearBootstrapInput(false, false, 1, 2))
        assertFalse(shouldClearBootstrapInput(false, false, 2, 2))
    }

    @Test
    fun `resolveAccessPalette respects custom caller palette override`() {
        val customPalette = YokhanLightPalette.copy(accent = Color(0xFF123456))
        assertEquals(customPalette, resolveAccessPalette(customPalette, YokhanSpacePalette, spaceActive = true))
        assertEquals(customPalette, resolveAccessPalette(customPalette, YokhanLightPalette, spaceActive = false))
        assertEquals(YokhanSpacePalette, resolveAccessPalette(YokhanLightPalette, YokhanSpacePalette, spaceActive = true))
        assertEquals(YokhanLightPalette, resolveAccessPalette(YokhanLightPalette, YokhanLightPalette, spaceActive = false))
    }

    @Test
    fun `AccessActionDebounceGuard blocks rapid double clicks and respects blocked flag`() {
        var now = 100L
        val guard = AccessActionDebounceGuard(cooldownMillis = 800L, nowMillis = { now })
        var calls = 0

        assertFalse(guard.tryTrigger(blocked = true) { calls += 1 })
        assertEquals(0, calls)

        assertTrue(guard.tryTrigger(blocked = false) { calls += 1 })
        assertEquals(1, calls)

        now = 500L
        assertFalse(guard.tryTrigger(blocked = false) { calls += 1 })
        assertEquals(1, calls)

        now = 900L
        assertTrue(guard.tryTrigger(blocked = false) { calls += 1 })
        assertEquals(2, calls)

        guard.reset()
        assertTrue(guard.tryTrigger(blocked = false) { calls += 1 })
        assertEquals(3, calls)
    }

    @Test
    fun `GatesAccessUiLabels exposes Russian QR login action label`() {
        assertEquals("Войти по QR / коду", GatesAccessUiLabels.Russian.loginQrCode)
    }
}
