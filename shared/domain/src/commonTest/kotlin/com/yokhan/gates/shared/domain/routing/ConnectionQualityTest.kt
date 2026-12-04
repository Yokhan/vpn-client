package com.yokhan.gates.shared.domain.routing

import kotlin.test.Test
import kotlin.test.assertEquals

class ConnectionQualityTest {
    @Test
    fun classifiesHealthyTransfer() {
        val result = classifyConnectionQuality(sample(bytes = 512_000, durationMs = 2_000, ttfbMs = 180))

        assertEquals(ConnectionQualityClass.Healthy, result.qualityClass)
    }

    @Test
    fun classifiesSustained150KbpsAsDegraded() {
        val result = classifyConnectionQuality(sample(bytes = 150_000, durationMs = 8_000, ttfbMs = 200))

        assertEquals(ConnectionQualityClass.Degraded, result.qualityClass)
    }

    @Test
    fun classifies16kTimeoutAsStalled() {
        val result = classifyConnectionQuality(
            sample(bytes = 16_384, durationMs = 10_000, ttfbMs = 200).copy(
                isSuccessful = false,
                isTimedOut = true,
            ),
        )

        assertEquals(ConnectionQualityClass.Stalled, result.qualityClass)
    }

    @Test
    fun classifiesTlsFailureAsDown() {
        val result = classifyConnectionQuality(
            sample(bytes = 0, durationMs = 500, ttfbMs = 0).copy(
                isSuccessful = false,
                failureStage = ConnectionFailureStage.Tls,
            ),
        )

        assertEquals(ConnectionQualityClass.Down, result.qualityClass)
    }

    @Test
    fun classifiesSubOneKbpsCrawlAsDegradedNotUnknown() {
        val result = classifyConnectionQuality(sample(bytes = 100, durationMs = 1_000, ttfbMs = 0))

        assertEquals(ConnectionQualityClass.Degraded, result.qualityClass)
        assertEquals(45, result.score)
    }

    @Test
    fun classifiesSubOneKbpsCrawlWithLowTtfbAsDegradedNotHealthy() {
        val result = classifyConnectionQuality(sample(bytes = 100, durationMs = 1_000, ttfbMs = 120))

        assertEquals(ConnectionQualityClass.Degraded, result.qualityClass)
        assertEquals(45, result.score)
    }

    @Test
    fun classifiesShortFailedTimeoutAsStalled() {
        val result = classifyConnectionQuality(
            sample(bytes = 0, durationMs = 1_000, ttfbMs = 0).copy(
                isSuccessful = false,
                isTimedOut = true,
            ),
        )

        assertEquals(ConnectionQualityClass.Stalled, result.qualityClass)
        assertEquals(20, result.score)
    }

    @Test
    fun classifiesShortSuccessfulTimeoutAsDegradedNeverHealthyOrUnknown() {
        val withPayload = classifyConnectionQuality(
            sample(bytes = 512_000, durationMs = 2_000, ttfbMs = 100).copy(
                isSuccessful = true,
                isTimedOut = true,
            ),
        )
        assertEquals(ConnectionQualityClass.Degraded, withPayload.qualityClass)
        assertEquals(45, withPayload.score)

        val withoutPayload = classifyConnectionQuality(
            sample(bytes = 0, durationMs = 1_000, ttfbMs = 0).copy(
                isSuccessful = true,
                isTimedOut = true,
            ),
        )
        assertEquals(ConnectionQualityClass.Degraded, withoutPayload.qualityClass)
        assertEquals(45, withoutPayload.score)
    }

    @Test
    fun classifiesZeroEvidenceSuccessfulSampleAsUnknown() {
        val result = classifyConnectionQuality(sample(bytes = 0, durationMs = 1_000, ttfbMs = 0))

        assertEquals(ConnectionQualityClass.Unknown, result.qualityClass)
        assertEquals(50, result.score)
    }

    private fun sample(bytes: Long, durationMs: Long, ttfbMs: Long) = ConnectionQualitySample(
        targetId = "youtube_cdn_static",
        isSuccessful = true,
        ttfbMs = ttfbMs,
        durationMs = durationMs,
        bytesTransferred = bytes,
    )
}
