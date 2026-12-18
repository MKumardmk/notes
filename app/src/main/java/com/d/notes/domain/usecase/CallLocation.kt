package com.d.notes.domain.usecase

import java.util.Locale

/**
 * A device location recorded on the location-tracking timer. Unrelated to call history:
 * locations go to their own `Location Log YYYY` spreadsheet.
 */
data class LocationSample(
    val id: Long = 0,
    val timestampEpochMs: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
)

/** Stores periodic location samples until they are exported to the Location Log spreadsheet. */
interface LocationSampleRepository {
    suspend fun save(sample: LocationSample)

    /** Samples not yet written to the spreadsheet, oldest first. */
    suspend fun pending(): List<LocationSample>

    /** Removes samples confirmed written to the spreadsheet. */
    suspend fun delete(ids: List<Long>)

    /** Drops samples too old to be worth keeping (e.g. when the spreadsheet was never set up). */
    suspend fun deleteOlderThan(epochMs: Long)
}

object MapsLink {
    /** Locale.US keeps the decimal point a '.', whatever the phone's language. */
    fun of(latitude: Double, longitude: Double): String =
        String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", latitude, longitude)
}
