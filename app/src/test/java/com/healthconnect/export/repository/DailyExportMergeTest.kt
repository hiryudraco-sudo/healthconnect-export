package com.healthconnect.export.repository

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class DailyExportMergeTest {
    private val json = Json

    @Test
    fun `legacy steps without provenance are retained alongside missing distance`() {
        val previous = """{"date":"2026-11-24","steps":{"total_steps":100},"distance":{"total_distance_meters":500},"metadata":{"export_timestamp":"old"}}"""
        val refreshed = """{"date":"2026-11-24","steps":{"total_steps":120},"metadata":{"export_timestamp":"new"},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"]}}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(previous, refreshed)).jsonObject
        assertEquals("100", merged.getValue("steps").jsonObject.getValue("total_steps").jsonPrimitive.content)
        assertEquals("500", merged.getValue("distance").jsonObject.getValue("total_distance_meters").jsonPrimitive.content)
        assertEquals("new", merged.getValue("metadata").jsonObject.getValue("export_timestamp").jsonPrimitive.content)
        assertEquals("mixed_history", merged.getValue("provenance").jsonObject.getValue("selection_mode").jsonPrimitive.content)
        assertEquals("null", merged.getValue("provenance").jsonObject.getValue("selected_source").toString())
    }

    @Test
    fun `new metrics are added to old export`() {
        val old = """{"date":"2026-11-24","steps":{"total_steps":100},"metadata":{}}"""
        val fresh = """{"date":"2026-11-24","distance":{"total_distance_meters":999},"metadata":{}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(old, fresh)).jsonObject
        assertTrue("steps" in merged)
        assertTrue("distance" in merged)
    }

    @Test
    fun `provenance follows retained and refreshed metrics`() {
        val old = """{"date":"2026-11-24","steps":{"total_steps":100},"distance":{"total_distance_meters":500},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"fit","sources_by_type":{"steps":["fit"],"distance":["fit"]}}}"""
        val fresh = """{"date":"2026-11-24","steps":{"total_steps":101},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"]}}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(old, fresh)).jsonObject
        val provenance = merged.getValue("provenance").jsonObject
        assertEquals("mixed_history", provenance.getValue("selection_mode").jsonPrimitive.content)
        val sources = provenance.getValue("sources_by_type").jsonObject
        // DT03 must not silently switch source even if the new source has more records.
        assertEquals("fit", sources.getValue("steps").toString().trim('[',']','"'))
        assertEquals("fit", sources.getValue("distance").toString().trim('[',']','"'))
        assertEquals("100", merged.getValue("steps").jsonObject.getValue("total_steps").jsonPrimitive.content)
    }


    @Test
    fun `lower record count cannot overwrite a more complete day`() {
        val previous = """{"date":"2026-11-24","steps":{"total_steps":2703,"records_count":53},"metadata":{"export_timestamp":"old"}}"""
        val partial = """{"date":"2026-11-24","steps":{"total_steps":100,"records_count":2},"metadata":{"export_timestamp":"new"}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(previous, partial)).jsonObject
        assertEquals("2703", merged.getValue("steps").jsonObject.getValue("total_steps").jsonPrimitive.content)
        assertEquals("53", merged.getValue("steps").jsonObject.getValue("records_count").jsonPrimitive.content)
    }

    @Test
    fun `source change cannot overwrite previously collected heart rate with more samples`() {
        val previous = """{"date":"2026-12-26","heart_rate":{"avg_bpm":51,"records_count":5},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"heart_rate":["zepp"]}}}"""
        val refreshed = """{"date":"2026-12-26","heart_rate":{"avg_bpm":89,"records_count":40},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"fit","sources_by_type":{"heart_rate":["fit"]}}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(previous, refreshed)).jsonObject
        assertEquals("51", merged.getValue("heart_rate").jsonObject.getValue("avg_bpm").jsonPrimitive.content)
        val p = merged.getValue("provenance").jsonObject
        assertEquals("zepp", p.getValue("sources_by_type").jsonObject.getValue("heart_rate").toString().trim('[',']','"'))
        assertEquals("mixed_history", p.getValue("selection_mode").jsonPrimitive.content)
        assertTrue(p.getValue("selected_source").toString() == "null")
    }

    @Test
    fun `calorie aggregates from two providers cannot silently replace each other`() {
        val previous = """{"date":"2026-12-25","calories":{"total_calories_kcal":1715,"records_count":16},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"fit","sources_by_type":{"calories":["fit"]}}}"""
        val refreshed = """{"date":"2026-12-25","calories":{"total_calories_kcal":139,"records_count":20},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"calories":["zepp"]}}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(previous, refreshed)).jsonObject
        assertEquals("1715", merged.getValue("calories").jsonObject.getValue("total_calories_kcal").jsonPrimitive.content)
        assertEquals("fit", merged.getValue("provenance").jsonObject.getValue("sources_by_type")
            .jsonObject.getValue("calories").toString().trim('[',']','"'))
    }

    @Test
    fun `same source can refresh when it supplies at least as many records`() {
        val previous = """{"date":"2026-12-26","steps":{"total_steps":100,"records_count":2},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"]}}}"""
        val refreshed = """{"date":"2026-12-26","steps":{"total_steps":140,"records_count":3},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"]}}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(previous, refreshed)).jsonObject
        assertEquals("140", merged.getValue("steps").jsonObject.getValue("total_steps").jsonPrimitive.content)
        assertEquals("explicit", merged.getValue("provenance").jsonObject.getValue("selection_mode").jsonPrimitive.content)
    }

    @Test
    fun `mixed origins are flagged even when old selected source is null`() {
        val previous = """{"date":"2026-12-25","steps":{"total_steps":90,"records_count":10},"distance":{"total_distance_meters":1500,"records_count":2},"metadata":{},"provenance":{"selection_mode":"mixed_history","selected_source":null,"sources_by_type":{"steps":["zepp"],"distance":["fit"]}}}"""
        val refreshed = """{"date":"2026-12-25","steps":{"total_steps":100,"records_count":11},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"]}}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(previous, refreshed)).jsonObject
        val p = merged.getValue("provenance").jsonObject
        assertEquals("mixed_history", p.getValue("selection_mode").jsonPrimitive.content)
        assertEquals("null", p.getValue("selected_source").toString())
    }

    @Test
    fun `historical Fit distance remains while Zepp steps refresh without erasing mixed provenance`() {
        // Synthetic reproduction of 25 December's real structure; no personal health records committed.
        val before = """{"date":"2026-12-25","steps":{"total_steps":6331,"records_count":50},"distance":{"total_distance_meters":4120.54,"records_count":20},"calories":{"total_calories_kcal":139,"records_count":5},"metadata":{"export_timestamp":"old"},"provenance":{"selection_mode":"mixed_history","selected_source":null,"sources_by_type":{"steps":["com.huami.watch.hmwatchmanager"],"distance":["com.google.android.apps.fitness"],"calories":["com.huami.watch.hmwatchmanager"]}}}"""
        val update = """{"date":"2026-12-25","steps":{"total_steps":6360,"records_count":52},"distance":{"total_distance_meters":3050,"records_count":30},"calories":{"total_calories_kcal":150,"records_count":6},"metadata":{"export_timestamp":"new"},"provenance":{"selection_mode":"explicit","selected_source":"com.huami.watch.hmwatchmanager","sources_by_type":{"steps":["com.huami.watch.hmwatchmanager"],"distance":["com.huami.watch.hmwatchmanager"],"calories":["com.huami.watch.hmwatchmanager"]}}}"""
        val once = DailyExportMerge.merge(before, update)
        val merged = json.parseToJsonElement(once).jsonObject
        assertEquals("6360", merged.getValue("steps").jsonObject.getValue("total_steps").jsonPrimitive.content)
        assertEquals("4120.54", merged.getValue("distance").jsonObject.getValue("total_distance_meters").jsonPrimitive.content)
        assertEquals("150", merged.getValue("calories").jsonObject.getValue("total_calories_kcal").jsonPrimitive.content)
        val provenance = merged.getValue("provenance").jsonObject
        assertEquals("mixed_history", provenance.getValue("selection_mode").jsonPrimitive.content)
        assertEquals("null", provenance.getValue("selected_source").toString())
        assertEquals(
            """["com.google.android.apps.fitness"]""",
            provenance.getValue("sources_by_type").jsonObject.getValue("distance").toString(),
        )
        // A retry with the same source snapshot must not change values or origins.
        val twice = json.parseToJsonElement(DailyExportMerge.merge(once, update)).jsonObject
        assertEquals(merged.getValue("steps"), twice.getValue("steps"))
        assertEquals(merged.getValue("distance"), twice.getValue("distance"))
        assertEquals(merged.getValue("provenance"), twice.getValue("provenance"))
    }

    @Test
    fun `unknown legacy source blocks replacement and preserves uncertainty`() {
        val previous = """{"date":"2026-12-25","distance":{"total_distance_meters":4321,"records_count":3},"metadata":{}}"""
        val refreshed = """{"date":"2026-12-25","distance":{"total_distance_meters":9999,"records_count":9},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"distance":["zepp"]}}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(previous, refreshed)).jsonObject
        assertEquals("4321", merged.getValue("distance").jsonObject.getValue("total_distance_meters").jsonPrimitive.content)
        val provenance = merged.getValue("provenance").jsonObject
        assertEquals("mixed_history", provenance.getValue("selection_mode").jsonPrimitive.content)
        assertEquals("null", provenance.getValue("selected_source").toString())
        assertFalse("distance" in provenance.getValue("sources_by_type").jsonObject)
    }

    @Test
    fun `missing new per-type source also blocks replacement`() {
        val previous = """{"date":"2026-12-25","steps":{"total_steps":123,"records_count":4},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"fit","sources_by_type":{"steps":["fit"]}}}"""
        val refreshed = """{"date":"2026-12-25","steps":{"total_steps":456,"records_count":7},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{}}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(previous, refreshed)).jsonObject
        assertEquals("123", merged.getValue("steps").jsonObject.getValue("total_steps").jsonPrimitive.content)
        assertEquals("""["fit"]""", merged.getValue("provenance").jsonObject.getValue("sources_by_type")
            .jsonObject.getValue("steps").toString())
    }

    @Test
    fun `recovered homogeneous source returns to explicit without false mixed flag`() {
        val previous = """{"date":"2026-12-25","steps":{"total_steps":90,"records_count":3},"metadata":{},"provenance":{"selection_mode":"mixed_history","selected_source":null,"sources_by_type":{"steps":["zepp"]}}}"""
        val refreshed = """{"date":"2026-12-25","steps":{"total_steps":100,"records_count":4},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"]}}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(previous, refreshed)).jsonObject
        assertEquals("100", merged.getValue("steps").jsonObject.getValue("total_steps").jsonPrimitive.content)
        assertEquals("explicit", merged.getValue("provenance").jsonObject.getValue("selection_mode").jsonPrimitive.content)
        assertEquals("zepp", merged.getValue("provenance").jsonObject.getValue("selected_source").jsonPrimitive.content)
    }

    @Test
    fun `new metric with verified origin can still be introduced`() {
        val previous = """{"date":"2026-12-25","steps":{"total_steps":90,"records_count":3},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"]}}}"""
        val refreshed = """{"date":"2026-12-25","steps":{"total_steps":99,"records_count":4},"calories":{"total_calories_kcal":13,"records_count":2},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"],"calories":["zepp"]}}}"""
        val merged = json.parseToJsonElement(DailyExportMerge.merge(previous, refreshed)).jsonObject
        assertEquals("13", merged.getValue("calories").jsonObject.getValue("total_calories_kcal").jsonPrimitive.content)
        assertEquals("explicit", merged.getValue("provenance").jsonObject.getValue("selection_mode").jsonPrimitive.content)
    }

    @Test
    fun `new HRV metric merges with Zepp provenance and is retained on partial refresh`() {
        val previous = """{"date":"2026-12-28","steps":{"total_steps":100,"records_count":3},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"]}}}"""
        val refreshed = """{"date":"2026-12-28","steps":{"total_steps":120,"records_count":4},"heart_rate_variability_rmssd":{"avg_rmssd_ms":29.0,"min_rmssd_ms":22.0,"max_rmssd_ms":38.0,"records_count":2},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"],"heart_rate_variability_rmssd":["zepp"]}}}"""
        val merged = DailyExportMerge.merge(previous, refreshed)
        val parsed = json.parseToJsonElement(merged).jsonObject
        assertEquals("29.0", parsed.getValue("heart_rate_variability_rmssd").jsonObject.getValue("avg_rmssd_ms").jsonPrimitive.content)
        assertEquals("""["zepp"]""", parsed.getValue("provenance").jsonObject.getValue("sources_by_type").jsonObject.getValue("heart_rate_variability_rmssd").toString())
        val partial = """{"date":"2026-12-28","steps":{"total_steps":130,"records_count":5},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"]}}}"""
        val twice = json.parseToJsonElement(DailyExportMerge.merge(merged, partial)).jsonObject
        assertEquals(parsed.getValue("heart_rate_variability_rmssd"), twice.getValue("heart_rate_variability_rmssd"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `different dates are never merged`() {
        DailyExportMerge.merge(
            """{"date":"2026-11-23","metadata":{}}""",
            """{"date":"2026-11-24","metadata":{}}""",
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `broken previous export cannot be overwritten silently`() {
        DailyExportMerge.merge("not json", """{"date":"2026-11-24","metadata":{}}""")
    }
}
