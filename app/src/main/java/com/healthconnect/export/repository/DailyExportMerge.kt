package com.healthconnect.export.repository

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Merge a refreshed daily JSON export with its previous version.
 *
 * Fresh, non-null metric sections win; absent sections retain their last known
 * values. This is deliberately conservative: a temporary permission/sync gap
 * must never turn a previously collected metric into missing data.
 *
 * Only the metric-section keys are merged; the latest metadata wins. Provenance
 * is reconstructed to match the retained or replaced sections.
 */
internal object DailyExportMerge {
    private val json = Json { ignoreUnknownKeys = true }
    private val metrics = setOf(
        "steps", "heart_rate", "heart_rate_variability_rmssd", "sleep", "calories", "distance",
        "floors_climbed", "active_calories", "weight", "body_fat",
        "blood_pressure", "blood_glucose", "oxygen_saturation",
        "body_temperature", "respiratory_rate", "hydration",
        "resting_heart_rate", "exercises", "nutrition", "speed", "menstruation",
    )

    fun merge(previous: String, refreshed: String): String {
        val old = json.parseToJsonElement(previous).jsonObject
        val fresh = json.parseToJsonElement(refreshed).jsonObject
        val oldDate = old["date"]?.jsonPrimitive?.contentOrNull
        val freshDate = fresh["date"]?.jsonPrimitive?.contentOrNull
        require(!oldDate.isNullOrBlank() && oldDate == freshDate) {
            "Cannot merge exports for different or missing dates"
        }
        require(fresh["metadata"] is JsonObject) { "Missing refreshed export metadata" }

        val result = old.toMutableMap()
        // Preserve unknown fields for forwards compatibility.
        result.putAll(fresh)
        val oldProvenance = old["provenance"] as? JsonObject
        val newProvenance = fresh["provenance"] as? JsonObject
        val oldSources = oldProvenance?.get("sources_by_type") as? JsonObject
        val newSources = newProvenance?.get("sources_by_type") as? JsonObject
        val retainedKeys = mutableSetOf<String>()
        for (key in metrics) {
            val replacement = fresh[key]
            val oldValue = old[key]
            val isMissing = replacement == null || replacement.toString() == "null"
            val oldCount = (oldValue as? JsonObject)?.get("records_count")
                ?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            val newCount = (replacement as? JsonObject)?.get("records_count")
                ?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            // No metric may change data origin implicitly during a catch-up merge.
            // Source switching requires an explicit reconciliation policy (per metric)
            // rather than relying on record counts from incompatible producers.
            val previousOrigin = oldSources?.get(key)
            val refreshedOrigin = newSources?.get(key)
            val changedOrigin = previousOrigin != null && refreshedOrigin != null &&
                previousOrigin != refreshedOrigin
            // Legacy exports can omit the per-metric origin. Treat this as
            // unverified, not as permission to replace data from another app.
            // Newly introduced metrics (oldValue == null) remain importable.
            val unverifiedOrigin = oldValue != null && !isMissing &&
                (previousOrigin == null || refreshedOrigin == null)
            // A lower record count from the SAME source can indicate partial sync.
            val isIncomplete = oldCount != null && newCount != null && newCount < oldCount
            if ((isMissing || isIncomplete || changedOrigin || unverifiedOrigin) && oldValue != null) {
                result[key] = oldValue
                retainedKeys.add(key)
            }
        }

        if (oldProvenance != null || newProvenance != null) {
            val sources = mutableMapOf<String, kotlinx.serialization.json.JsonElement>()
            for (key in metrics) {
                val isFresh = fresh[key] != null && fresh[key].toString() != "null" && key !in retainedKeys
                val source = if (isFresh) newSources?.get(key) else oldSources?.get(key)
                if (source != null) sources[key] = source
            }
            val p = (newProvenance ?: oldProvenance!!).toMutableMap()
            p["sources_by_type"] = JsonObject(sources)
            val newSelected = newProvenance?.get("selected_source")
            val effectiveOrigins = sources.values
                .flatMap { element ->
                    (element as? kotlinx.serialization.json.JsonArray)
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                        ?: emptyList()
                }.toSet()
            val requested = newSelected?.jsonPrimitive?.contentOrNull
            val retainedUnknownOrigin = retainedKeys.any { oldSources?.get(it) == null }
            // An explicit source cannot establish purity when a retained legacy
            // metric lacks origin metadata, even if all known origins match.
            if (effectiveOrigins.size > 1 || retainedUnknownOrigin ||
                (requested != null && effectiveOrigins.isNotEmpty() && requested !in effectiveOrigins)
            ) {
                p["selection_mode"] = JsonPrimitive("mixed_history")
                p["selected_source"] = kotlinx.serialization.json.JsonNull
            }
            result["provenance"] = JsonObject(p)
        }
        return JsonObject(result).toString()
    }
}
