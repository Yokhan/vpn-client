package com.yokhan.gates.app.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppManagerOpenPlanTest {
    @Test
    fun openingWithPerAppOffPreservesPersistedFlags() {
        val plan = planAppManagerOpen(proxyAppsEnabled = false, bypassEnabled = true)

        assertFalse(plan.proxyAppsEnabled)
        assertTrue(plan.bypassEnabled)
        assertEquals(AppManagerProxyMode.Off, plan.proxyMode)
    }

    @Test
    fun openingUsesPersistedPerAppModeWithoutChangingIt() {
        assertEquals(
            AppManagerOpenPlan(true, false, AppManagerProxyMode.Proxy),
            planAppManagerOpen(proxyAppsEnabled = true, bypassEnabled = false),
        )
        assertEquals(
            AppManagerOpenPlan(true, true, AppManagerProxyMode.Bypass),
            planAppManagerOpen(proxyAppsEnabled = true, bypassEnabled = true),
        )
    }

    @Test
    fun effectiveRuBypassIsDisabledWhenWholeTrafficModeIsActive() {
        assertFalse(resolveEffectiveRuBypass(enableRuBypass = true, wholeTrafficMode = true))
        assertFalse(resolveEffectiveRuBypass(enableRuBypass = false, wholeTrafficMode = true))
        assertTrue(resolveEffectiveRuBypass(enableRuBypass = true, wholeTrafficMode = false))
        assertFalse(resolveEffectiveRuBypass(enableRuBypass = false, wholeTrafficMode = false))
    }

    @Test
    fun hydratedAppUidsPreserveSavedAppsAndRespectBundledRuBypass() {
        val installed = mapOf(
            "org.telegram.messenger" to 1001,
            "ru.sberbankmobile" to 1002,
            "com.example.browser" to 1003,
        )
        val saved = "org.telegram.messenger\ncom.example.browser"
        val bundled = setOf("ru.sberbankmobile")

        val bypassWithRu = resolveHydratedAppUids(
            savedIndividual = saved,
            installedUidsByPackage = installed,
            bundledPackages = bundled,
            proxyMode = AppManagerProxyMode.Bypass,
            bypassRuApps = true,
        )
        assertEquals(setOf(1001, 1002, 1003), bypassWithRu)

        val bypassWithoutRu = resolveHydratedAppUids(
            savedIndividual = saved,
            installedUidsByPackage = installed,
            bundledPackages = bundled,
            proxyMode = AppManagerProxyMode.Bypass,
            bypassRuApps = false,
        )
        assertEquals(setOf(1001, 1003), bypassWithoutRu)
    }

    @Test
    fun persistGuardBlocksColdStartOverwriteBeforeHydration() {
        assertFalse(canPersistAppSelections(hydrated = false, loading = true, loadedAppCount = 0))
        assertFalse(canPersistAppSelections(hydrated = false, loading = false, loadedAppCount = 10))
        assertFalse(canPersistAppSelections(hydrated = true, loading = true, loadedAppCount = 10))
        assertFalse(canPersistAppSelections(hydrated = true, loading = false, loadedAppCount = 0))
        assertTrue(canPersistAppSelections(hydrated = true, loading = false, loadedAppCount = 10))
    }
}
