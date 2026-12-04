package com.yokhan.gates.shared.ui.route

import kotlin.test.Test
import kotlin.test.assertEquals

class YokhanRouteProgressBarTest {
    @Test
    fun nonFiniteProgressFractionsSanitizeToZero() {
        assertEquals(0f, sanitizeRouteProgressFraction(Float.NaN))
        assertEquals(0f, sanitizeRouteProgressFraction(Float.POSITIVE_INFINITY))
        assertEquals(0f, sanitizeRouteProgressFraction(Float.NEGATIVE_INFINITY))
        assertEquals(0f, sanitizeRouteProgressFraction(0f / 0f))
    }

    @Test
    fun outOfRangeProgressFractionsClampToUnitInterval() {
        assertEquals(0f, sanitizeRouteProgressFraction(-0.5f))
        assertEquals(0f, sanitizeRouteProgressFraction(0f))
        assertEquals(0.42f, sanitizeRouteProgressFraction(0.42f))
        assertEquals(1f, sanitizeRouteProgressFraction(1f))
        assertEquals(1f, sanitizeRouteProgressFraction(2.5f))
    }
}
