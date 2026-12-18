package com.d.notes.domain.usecase

import com.d.notes.domain.SyncEventLog
import com.d.notes.domain.model.SyncPreferences
import com.d.notes.domain.repository.CloudSheetsRepository
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Result of a location export pass. */
data class LocationExportSummary(
    val exportedCount: Int = 0,
    val reconciledAlreadyPresentCount: Int = 0,
    val updatedMonths: List<String> = emptyList(),
    val errors: List<Throwable> = emptyList(),
)

/** Formats [LocationSample] items into `Location Log` rows. Independent of call history. */
object LocationLogFormatter {

    val HEADERS: List<String> = listOf("Date", "Time", "Location", "Accuracy (m)")

    private val dateFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val yearMonthFormatter = DateTimeFormatter.ofPattern("yyyy-MM")

    fun yearMonthFor(timestampEpochMs: Long, zoneId: ZoneId): String =
        yearMonthFormatter.format(Instant.ofEpochMilli(timestampEpochMs).atZone(zoneId))

    fun yearFor(timestampEpochMs: Long, zoneId: ZoneId): Int =
        Instant.ofEpochMilli(timestampEpochMs).atZone(zoneId).year

    fun toRow(sample: LocationSample, zoneId: ZoneId): List<String> {
        val zoned = Instant.ofEpochMilli(sample.timestampEpochMs).atZone(zoneId)
        return listOf(
            dateFormatter.format(zoned),
            timeFormatter.format(zoned),
            MapsLink.of(sample.latitude, sample.longitude),
            sample.accuracyMeters?.let { "%.0f".format(it) } ?: "",
        )
    }

    /** `(Date | Time | Location)` fingerprint for deduplicating against rows already in the sheet. */
    fun rowSignature(row: List<String>): String =
        (0..2).joinToString("|") { row.getOrElse(it) { "" }.trim() }
}

/**
 * Exports pending location samples to monthly `YYYY-MM` tabs of the per-year `Location Log YYYY`
 * spreadsheet, then removes the samples it confirmed written. Idempotent: an append whose response
 * was lost is reconciled against the sheet's existing rows instead of duplicated.
 */
class LocationExportUseCase(
    private val samples: LocationSampleRepository,
    private val sheetsRepository: CloudSheetsRepository,
    private val spreadsheets: YearlySpreadsheets,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val log: SyncEventLog = SyncEventLog.NONE,
) {
    suspend fun exportPending(preferences: SyncPreferences): LocationExportSummary {
        if (preferences.spreadsheetId.isNullOrBlank()) return LocationExportSummary()
        val pending = samples.pending()
        if (pending.isEmpty()) return LocationExportSummary()
        log.log("location", "Location export started: ${pending.size} pending sample(s)")

        var exported = 0
        var reconciled = 0
        val updatedMonths = mutableListOf<String>()
        val errors = mutableListOf<Throwable>()
        val handledIds = mutableListOf<Long>()

        val byMonth = pending.groupBy { LocationLogFormatter.yearMonthFor(it.timestampEpochMs, zoneId) }
        for ((yearMonth, monthSamples) in byMonth) {
            val year = LocationLogFormatter.yearFor(monthSamples.first().timestampEpochMs, zoneId)
            val spreadsheetId = spreadsheets.spreadsheetIdFor(year).getOrElse { errors += it; continue }
            sheetsRepository.ensureTabExists(spreadsheetId, yearMonth, LocationLogFormatter.HEADERS)
                .getOrElse { errors += it; continue }
            val remoteSignatures = sheetsRepository.readRows(spreadsheetId, yearMonth)
                .getOrElse { errors += it; continue }
                .mapTo(HashSet()) { LocationLogFormatter.rowSignature(it) }

            val pairs = monthSamples.map { it to LocationLogFormatter.toRow(it, zoneId) }
            val (present, missing) = pairs.partition { LocationLogFormatter.rowSignature(it.second) in remoteSignatures }
            if (missing.isNotEmpty()) {
                sheetsRepository.appendRows(spreadsheetId, yearMonth, missing.map { it.second })
                    .getOrElse { errors += it; continue }
            }
            // Only drop samples once the month is safely written (or already present).
            handledIds += (present + missing).map { it.first.id }
            reconciled += present.size
            exported += missing.size
            updatedMonths += yearMonth
        }

        if (handledIds.isNotEmpty()) samples.delete(handledIds)
        log.log("location", "Location export done: exported=$exported reconciled=$reconciled failed=${errors.size}")
        return LocationExportSummary(exported, reconciled, updatedMonths, errors)
    }
}
