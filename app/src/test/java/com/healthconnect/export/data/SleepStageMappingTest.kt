package com.healthconnect.export.data

import androidx.health.connect.client.records.SleepSessionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SleepStageMappingTest {
    @Test
    fun `maps every Health Connect sleep stage constant`() {
        val expected =
            mapOf(
                SleepSessionRecord.STAGE_TYPE_UNKNOWN to "Unknown",
                SleepSessionRecord.STAGE_TYPE_AWAKE to "Awake",
                SleepSessionRecord.STAGE_TYPE_SLEEPING to "Sleeping (stage unknown)",
                SleepSessionRecord.STAGE_TYPE_OUT_OF_BED to "Out of bed",
                SleepSessionRecord.STAGE_TYPE_LIGHT to "Light sleep",
                SleepSessionRecord.STAGE_TYPE_DEEP to "Deep sleep",
                SleepSessionRecord.STAGE_TYPE_REM to "REM sleep",
                SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED to "Awake in bed",
            )
        expected.forEach { (stage, name) ->
            assertEquals("stage code $stage", name, sleepStageToString(stage))
        }
    }

    @Test
    fun `handles null and future unknown stage codes`() {
        assertNull(sleepStageToString(null))
        assertEquals("Other (999)", sleepStageToString(999))
    }

    @Test
    fun `maps observed Zepp stage codes without swapping REM and light sleep`() {
        assertEquals("Light sleep", sleepStageToString(4))
        assertEquals("Deep sleep", sleepStageToString(5))
        assertEquals("REM sleep", sleepStageToString(6))
    }
}
