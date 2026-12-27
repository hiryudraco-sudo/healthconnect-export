package com.healthconnect.export.repository

import java.time.Instant

/**
 * Reports the exact union of record intervals, not the span between the first
 * and last records. Overlapping records are not double-counted.
 *
 * These diagnostics describe *observed Health Connect records*, not verified
 * full-day energy expenditure. They never extrapolate kcal to 24 hours.
 */
internal object EnergyIntervalDiagnostics {
    data class Summary(
        val observedIntervalMinutes: Double,
        val firstRecordStartUtc: String,
        val lastRecordEndUtc: String,
    )

    fun summarize(intervals: List<Pair<Instant, Instant>>): Summary? {
        if (intervals.isEmpty()) return null
        require(intervals.all { (start, end) -> !end.isBefore(start) }) {
            "Energy record end precedes start"
        }
        val sorted = intervals.sortedWith(compareBy<Pair<Instant, Instant>> { it.first }.thenBy { it.second })
        val first = sorted.first().first
        var currentStart = first
        var currentEnd = sorted.first().second
        var observedMillis = 0L
        for ((start, end) in sorted.drop(1)) {
            if (!start.isAfter(currentEnd)) {
                if (end.isAfter(currentEnd)) currentEnd = end
            } else {
                observedMillis += java.time.Duration.between(currentStart, currentEnd).toMillis()
                currentStart = start
                currentEnd = end
            }
        }
        observedMillis += java.time.Duration.between(currentStart, currentEnd).toMillis()
        return Summary(
            observedIntervalMinutes = observedMillis / 60_000.0,
            firstRecordStartUtc = first.toString(),
            lastRecordEndUtc = sorted.maxOf { it.second }.toString(),
        )
    }
}
