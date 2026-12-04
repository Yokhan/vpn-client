package com.yokhan.gates.windows

import com.yokhan.gates.shared.domain.VpnProtocol
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowsProfileRoutesTest {
    @Test fun routeListComesFromTheImportedProfileNotTheLegacyCatalog() {
        val routes = windowsProfileRoutes("""{"outbounds":[{"type":"direct","tag":"direct"},{"type":"vless","tag":"nl-tcp","server":"test.example","server_port":443,"uuid":"private-value"},{"type":"hysteria2","tag":"hy2","server":"test.example","server_port":443,"password":"private-value"},{"type":"hysteria2","tag":"se-hy2","server":"se.example","server_port":4443,"password":"private-value"}]}""")
        assertEquals(listOf("nl-tcp", "hy2", "se-hy2"), routes.map { it.tag })
        assertEquals("Finland VLESS (r1)", routes.first().label)
        assertEquals("SE Stockholm", routes.last().label)
        assertFalse(routes.toString().contains("private-value"))
        assertEquals("auto", windowsRouteTagForProfileId(1, routes))
        assertEquals("nl-tcp", windowsRouteTagForProfileId(2, routes))
        assertEquals("hy2", windowsRouteTagForProfileId(3, routes))
        assertEquals("se-hy2", windowsRouteTagForProfileId(4, routes))
        assertNull(windowsRouteTagForProfileId(5, routes))
        assertNull(windowsRouteTagForProfileId(Long.MAX_VALUE, routes))
    }

    @Test fun missingOrInvalidProfilesDoNotFabricateServers() {
        assertEquals(emptyList(), windowsProfileRoutes("invalid"))
        assertEquals(emptyList(), windowsProfileRoutes("{}"))
        assertEquals(emptyList(), windowsProfileRoutes("""{"outbounds":[{"type":"vless","tag":"nl-tcp","server":"test.example","server_port":0}]}"""))
    }

    @Test fun activeRouteTitleCoversNlTcpSeHy2AndKnownRoutes() {
        assertEquals("FINLAND VLESS (R1)", activeRouteTitle("nl-tcp"))
        assertEquals("SE STOCKHOLM (HY2)", activeRouteTitle("se-hy2"))
        assertEquals("HY2 (HYSTERIA2)", activeRouteTitle("hy2"))
        assertEquals("NAIVE (HTTPS)", activeRouteTitle("naive"))
        assertEquals("BRIDGE (VLESS)", activeRouteTitle("bridge"))
        assertEquals("RELAY (VLESS)", activeRouteTitle("relay"))
        assertEquals("XHTTP (XRAY)", activeRouteTitle("xhttp"))
        assertEquals("CUSTOM-NODE", activeRouteTitle("custom-node"))
    }

    @Test fun routeProtocolAndLabelsCoverVlessHy2AndNaive() {
        assertEquals(VpnProtocol.Vless, windowsRouteProtocol("xhttp"))
        assertEquals(VpnProtocol.Vless, windowsRouteProtocol("bridge"))
        assertEquals(VpnProtocol.Vless, windowsRouteProtocol("relay"))
        assertEquals(VpnProtocol.Vless, windowsRouteProtocol("nl-tcp"))
        assertEquals(VpnProtocol.Unknown, windowsRouteProtocol("hy2"))
        assertEquals(VpnProtocol.Unknown, windowsRouteProtocol("se-hy2"))
        assertEquals(VpnProtocol.Unknown, windowsRouteProtocol("naive"))

        assertEquals("XHTTP", windowsRouteProtocolLabel("xhttp"))
        assertEquals("VLESS", windowsRouteProtocolLabel("nl-tcp"))
        assertEquals("HYSTERIA2", windowsRouteProtocolLabel("hy2"))
        assertEquals("HYSTERIA2", windowsRouteProtocolLabel("se-hy2"))
        assertEquals("HTTPS", windowsRouteProtocolLabel("naive"))
        assertEquals("AUTO", windowsRouteProtocolLabel("auto"))
        assertTrue(windowsRouteProtocolLabel("hy2").isNotBlank())
    }
}
