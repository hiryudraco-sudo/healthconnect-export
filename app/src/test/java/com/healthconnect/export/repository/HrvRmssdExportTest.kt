package com.healthconnect.export.repository

import android.content.Context
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import com.healthconnect.export.data.HealthDataType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HrvRmssdExportTest {
    private val repo = HealthConnectRepository(mock<Context>())
    private val metadata = Metadata.unknownRecordingMethod(null)

    private fun hrv(
        time: String,
        value: Double,
        offset: ZoneOffset = ZoneOffset.UTC,
    ) = HeartRateVariabilityRmssdRecord(
        time = Instant.parse(time),
        zoneOffset = offset,
        heartRateVariabilityMillis = value,
        metadata = metadata,
    )

    @Test
    fun `HRV permission is canonical and independent from heart rate`() {
        val hrv = repo.getPermissionsForTypes(setOf(HealthDataType.HEART_RATE_VARIABILITY_RMSSD))
        val heartRate = repo.getPermissionsForTypes(setOf(HealthDataType.HEART_RATE))
        assertEquals(setOf("android.permission.health.READ_HEART_RATE_VARIABILITY"), hrv)
        assertEquals(setOf("android.permission.health.READ_HEART_RATE"), heartRate)
        assertEquals(
            setOf(HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class)),
            hrv,
        )
        assertTrue(hrv.intersect(heartRate).isEmpty())
    }

    @Test
    fun `HRV export preserves values order and provenance`() {
        val newer = hrv("2026-12-28T07:00:00Z", 35.0, ZoneOffset.ofHours(1))
        val older = hrv("2026-12-28T06:00:00Z", 25.0)
        val data = repo.extractHrvRmssd(listOf(newer, older))
        assertNotNull(data)
        assertEquals(2, data!!.recordsCount)
        assertEquals(30.0, data.avgRmssdMs, 0.0001)
        assertEquals(25.0, data.minRmssdMs, 0.0001)
        assertEquals(35.0, data.maxRmssdMs, 0.0001)
        assertEquals(listOf(25.0, 35.0), data.readings.map { it.rmssdMs })
        assertEquals("2026-12-28T08:00+01:00", data.readings[1].time)
        assertEquals(newer.metadata.dataOrigin.packageName, data.readings[1].source)
    }

    @Test
    fun `HRV no records emits no section`() {
        assertNull(repo.extractHrvRmssd(emptyList()))
    }

    @Test
    fun `sleep effective duration excludes awake within full session`() {
        val start = Instant.parse("2026-12-28T00:00:00Z")
        fun stage(minStart: Long, minEnd: Long, type: Int) =
            SleepSessionRecord.Stage(
                startTime = start.plusSeconds(minStart * 60),
                endTime = start.plusSeconds(minEnd * 60),
                stage = type,
            )
        val session = SleepSessionRecord(
            startTime = start,
            startZoneOffset = ZoneOffset.UTC,
            endTime = start.plusSeconds(474 * 60),
            endZoneOffset = ZoneOffset.UTC,
            stages = listOf(
                stage(0, 281, SleepSessionRecord.STAGE_TYPE_LIGHT),
                stage(281, 334, SleepSessionRecord.STAGE_TYPE_DEEP),
                stage(334, 433, SleepSessionRecord.STAGE_TYPE_REM),
                stage(433, 474, SleepSessionRecord.STAGE_TYPE_AWAKE),
            ),
            metadata = metadata,
        )
        val data = repo.extractSleepForTest(listOf(session))
        assertNotNull(data)
        assertEquals(474L, data!!.totalDurationMinutes)
        assertEquals(433L, data.sleepDurationMinutes)
    }
}
