package com.healthconnect.export.repository

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EnergyIntervalDiagnosticsTest {
    private fun at(time: String) = Instant.parse("2026-12-26T$time" + "Z")

    @Test
    fun `empty interval collection has no coverage`() {
        assertNull(EnergyIntervalDiagnostics.summarize(emptyList()))
    }

    @Test
    fun `disjoint intervals include gaps only in span not observed duration`() {
        val result =
            EnergyIntervalDiagnostics.summarize(
                listOf(at("00:00:00") to at("00:10:00"), at("23:00:00") to at("23:15:00")),
            )!!
        assertEquals(25.0, result.observedIntervalMinutes, 0.001)
        assertEquals("2026-12-26T00:00:00Z", result.firstRecordStartUtc)
        assertEquals("2026-12-26T23:15:00Z", result.lastRecordEndUtc)
    }

    @Test
    fun `overlap and containment never count the same minute twice`() {
        val result =
            EnergyIntervalDiagnostics.summarize(
                listOf(
                    at("01:05:00") to at("01:15:00"),
                    at("01:00:00") to at("01:10:00"),
                    at("01:02:00") to at("01:04:00"),
                    at("01:15:00") to at("01:20:00"),
                ),
            )!!
        assertEquals(20.0, result.observedIntervalMinutes, 0.001)
    }

    @Test
    fun `partial minute is preserved and not rounded up`() {
        val result =
            EnergyIntervalDiagnostics.summarize(
                listOf(at("02:00:00") to at("02:00:30")),
            )!!
        assertEquals(0.5, result.observedIntervalMinutes, 0.001)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `reversed interval is rejected`() {
        EnergyIntervalDiagnostics.summarize(
            listOf(at("02:10:00") to at("02:00:00")),
        )
    }
}
