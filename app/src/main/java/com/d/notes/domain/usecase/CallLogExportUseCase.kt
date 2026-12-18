package com.d.notes.domain.usecase

import com.d.notes.domain.model.CallEntry
import com.d.notes.domain.model.CallType
import com.d.notes.domain.model.ExportState
import com.d.notes.domain.model.NumberMaskingPolicy
import com.d.notes.domain.SyncEventLog
import com.d.notes.domain.model.SyncPreferences
import com.d.notes.domain.repository.CallLogRepository
import com.d.notes.domain.repository.CloudSheetsRepository
import com.d.notes.security.PhoneNumberMasker
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Result of a Google Sheets call-log export and yearly summary refresh pass. */
data class SheetsExportSummary(
    val exportedCallsCount: Int = 0,
    val reconciledAlreadyPresentCount: Int = 0,
    val updatedMonths: List<String> = emptyList(),
    /** Years whose `YYYY Summary` tab should be recomputed. */
    val affectedYears: List<Int> = emptyList(),
    val failedMonths: List<String> = emptyList(),
    /** Causes of the failed months, for retry / reconnect decisions. */
    val errors: List<Throwable> = emptyList(),
)

/** Result of recomputing `YYYY Summary` tabs. */
data class YearSummaryRefreshResult(
    val updatedYears: List<Int> = emptyList(),
    val errors: List<Throwable> = emptyList(),
)

/** Formats [CallEntry] items into monthly `YYYY-MM` Google Sheets rows. */
object SheetsMonthlyFormatter {

    val MONTHLY_HEADERS: List<String> = listOf(
        "Date",
        "Time",
        "Type",
        "Phone",
        "Contact",
        "Duration (sec)",
        "Duration (hh:mm:ss)",
    )

    private val dateFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val yearMonthFormatter = DateTimeFormatter.ofPattern("yyyy-MM")

    fun yearMonthFor(timestampEpochMs: Long, zoneId: ZoneId): String {
        val zoned = Instant.ofEpochMilli(timestampEpochMs).atZone(zoneId)
        return yearMonthFormatter.format(zoned)
    }

    fun yearFor(timestampEpochMs: Long, zoneId: ZoneId): Int {
        return Instant.ofEpochMilli(timestampEpochMs).atZone(zoneId).year
    }

    fun toRow(
        entry: CallEntry,
        maskingPolicy: NumberMaskingPolicy,
        zoneId: ZoneId,
    ): List<String> {
        val zoned = Instant.ofEpochMilli(entry.timestampEpochMs).atZone(zoneId)
        val phone = PhoneNumberMasker.mask(entry.number, maskingPolicy)
        return listOf(
            dateFormatter.format(zoned),
            timeFormatter.format(zoned),
            entry.callType.name,
            phone,
            entry.contactName.orEmpty(),
            entry.durationSeconds.toString(),
            formatHms(entry.durationSeconds),
        )
    }

    fun formatHms(durationSeconds: Long): String {
        val safe = durationSeconds.coerceAtLeast(0L)
        val hours = safe / 3600
        val minutes = (safe % 3600) / 60
        val seconds = safe % 60
        return "%02d:%02d:%02d".format(hours, minutes, seconds)
    }

    /**
     * Deterministic row fingerprint `(Date | Time | Type | Phone | DurationSec)` used to
     * compare local `PENDING` rows against rows already present in Google Sheets.
     */
    fun rowSignature(row: List<String>): String {
        val date = row.getOrElse(0) { "" }.trim()
        val time = row.getOrElse(1) { "" }.trim()
        val type = row.getOrElse(2) { "" }.trim()
        val phone = row.getOrElse(3) { "" }.trim()
        val durationSec = row.getOrElse(5) { "" }.trim()
        return "$date|$time|$type|$phone|$durationSec"
    }
}

/** One call as counted in a yearly summary. */
data class SummaryRecord(
    val yearMonth: YearMonth,
    val callType: CallType,
    val durationSeconds: Long,
)

/**
 * Recomputes `YYYY Summary` rows from source records. The source is the monthly tabs of the
 * spreadsheet itself, so totals stay correct after local data is cleared or the app reinstalled.
 */
object YearlySummaryBuilder {

    private val MONTH_TAB = Regex("""^(\d{4})-(\d{2})$""")

    fun summaryTabTitle(year: Int): String = "$year Summary"

    /** Parses a monthly tab title (`YYYY-MM`); null for any other tab. */
    fun parseMonthTab(title: String): YearMonth? {
        val match = MONTH_TAB.matchEntire(title) ?: return null
        val month = match.groupValues[2].toInt()
        if (month !in 1..12) return null
        return YearMonth.of(match.groupValues[1].toInt(), month)
    }

    /** Converts monthly-tab data rows (`Date | Time | Type | Phone | Contact | Duration (sec) | ...`). */
    fun recordsFromRows(yearMonth: YearMonth, rows: List<List<String>>): List<SummaryRecord> =
        rows.filter { row -> row.any { it.isNotBlank() } }.map { row ->
            SummaryRecord(
                yearMonth = yearMonth,
                callType = CallType.entries.firstOrNull { it.name == row.getOrNull(2)?.trim() } ?: CallType.UNKNOWN,
                durationSeconds = row.getOrNull(5)?.trim()?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            )
        }

    fun buildRows(year: Int, records: List<SummaryRecord>): List<List<String>> {
        val inYear = records.filter { it.yearMonth.year == year }
        val totalCalls = inYear.size
        val incomingCount = inYear.count { it.callType == CallType.INCOMING }
        val outgoingCount = inYear.count { it.callType == CallType.OUTGOING }
        val missedCount = inYear.count { it.callType == CallType.MISSED }
        val totalDurationSec = inYear.sumOf { it.durationSeconds }
        val byMonth = inYear.groupBy { it.yearMonth }

        val rows = mutableListOf<List<String>>()
        rows += listOf("Year Summary", year.toString())
        rows += listOf("Total Calls", totalCalls.toString())
        rows += listOf("Incoming", incomingCount.toString())
        rows += listOf("Outgoing", outgoingCount.toString())
        rows += listOf("Missed", missedCount.toString())
        rows += listOf("Total Duration (sec)", totalDurationSec.toString())
        rows += listOf("Total Duration (hh:mm:ss)", SheetsMonthlyFormatter.formatHms(totalDurationSec))
        rows.add(emptyList())
        rows += listOf("Month", "Total Calls", "Incoming", "Outgoing", "Missed", "Duration (sec)", "Duration (hh:mm:ss)")

        for (monthNum in 1..12) {
            val ym = YearMonth.of(year, monthNum)
            val monthCalls = byMonth[ym].orEmpty()
            val monthDuration = monthCalls.sumOf { it.durationSeconds }
            rows += listOf(
                ym.toString(),
                monthCalls.size.toString(),
                monthCalls.count { it.callType == CallType.INCOMING }.toString(),
                monthCalls.count { it.callType == CallType.OUTGOING }.toString(),
                monthCalls.count { it.callType == CallType.MISSED }.toString(),
                monthDuration.toString(),
                SheetsMonthlyFormatter.formatHms(monthDuration),
            )
        }
        return rows
    }
}

/**
 * Exports `PENDING` call-log entries to monthly `YYYY-MM` tabs, and recomputes
 * `YYYY Summary` tabs from the monthly tabs already in the spreadsheet.
 * Each year has its own spreadsheet, given by [spreadsheets].
 */
class CallLogExportUseCase(
    private val callLogRepository: CallLogRepository,
    private val sheetsRepository: CloudSheetsRepository,
    private val spreadsheets: YearlySpreadsheets,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val log: SyncEventLog = SyncEventLog.NONE,
) {
    private val exportMutex = Mutex()

    /**
     * One export at a time: after-call, scheduled and manual syncs can overlap, and two exports
     * reading the sheet before either appends would write the same call twice.
     */
    suspend fun exportPending(preferences: SyncPreferences): SheetsExportSummary =
        exportMutex.withLock { exportPendingLocked(preferences) }

    private suspend fun exportPendingLocked(preferences: SyncPreferences): SheetsExportSummary {
        // Set once the account's destinations are set up; the ids used below are per year.
        if (preferences.spreadsheetId.isNullOrBlank()) {
            return SheetsExportSummary()
        }

        val pending = callLogRepository.getCallsByState(ExportState.PENDING)
            .sortedBy { it.timestampEpochMs }
        if (pending.isEmpty()) {
            log.log("calls", "Call export: nothing pending")
            return SheetsExportSummary()
        }
        log.log("calls", "Call export started: ${pending.size} pending across ${pending.groupBy { SheetsMonthlyFormatter.yearMonthFor(it.timestampEpochMs, zoneId) }.size} month(s)")

        var exportedCount = 0
        var reconciledCount = 0
        val updatedMonths = mutableListOf<String>()
        val failedMonths = mutableListOf<String>()
        val errors = mutableListOf<Throwable>()
        val affectedYears = linkedSetOf<Int>()

        fun fail(yearMonth: String, error: Throwable) {
            failedMonths += yearMonth
            errors += error
        }

        val groupedByMonth = pending.groupBy { SheetsMonthlyFormatter.yearMonthFor(it.timestampEpochMs, zoneId) }
        for ((yearMonth, monthCalls) in groupedByMonth) {
            val year = SheetsMonthlyFormatter.yearFor(monthCalls.first().timestampEpochMs, zoneId)
            val spreadsheetId = spreadsheets.spreadsheetIdFor(year)
                .getOrElse { fail(yearMonth, it); continue }
            sheetsRepository.ensureTabExists(spreadsheetId, yearMonth, SheetsMonthlyFormatter.MONTHLY_HEADERS)
                .onFailure { fail(yearMonth, it); continue }

            // Compare against rows already in the tab, so an append whose response was lost
            // is reconciled instead of duplicated.
            val existingRemoteRows = sheetsRepository.readRows(spreadsheetId, yearMonth)
                .getOrElse { fail(yearMonth, it); continue }
            val remoteSignatures = existingRemoteRows.mapTo(HashSet()) { SheetsMonthlyFormatter.rowSignature(it) }

            val formattedPairs = monthCalls.map { entry ->
                entry to SheetsMonthlyFormatter.toRow(entry, preferences.numberMaskingPolicy, zoneId)
            }
            val (alreadyInSheet, missingPairs) = formattedPairs.partition { (_, row) ->
                SheetsMonthlyFormatter.rowSignature(row) in remoteSignatures
            }

            if (missingPairs.isNotEmpty()) {
                sheetsRepository.appendRows(spreadsheetId, yearMonth, missingPairs.map { it.second })
                    .onFailure { fail(yearMonth, it); continue }
            }

            val monthEntries = alreadyInSheet.map { it.first } + missingPairs.map { it.first }
            if (monthEntries.isNotEmpty()) {
                callLogRepository.markExported(
                    stableKeys = monthEntries.map { it.stableKey },
                    exportedUpToEpochMs = monthEntries.maxOf { it.timestampEpochMs },
                )
                reconciledCount += alreadyInSheet.size
                exportedCount += missingPairs.size
                monthEntries.forEach { affectedYears += SheetsMonthlyFormatter.yearFor(it.timestampEpochMs, zoneId) }
            }
            updatedMonths += yearMonth
        }

        log.log(
            "calls",
            "Call export done: exported=$exportedCount reconciled=$reconciledCount " +
                "months=${updatedMonths.size} failedMonths=${failedMonths.size}" +
                if (errors.isEmpty()) "" else " errors=${errors.joinToString { it.javaClass.simpleName }}",
        )
        return SheetsExportSummary(
            exportedCallsCount = exportedCount,
            reconciledAlreadyPresentCount = reconciledCount,
            updatedMonths = updatedMonths,
            affectedYears = affectedYears.sorted(),
            failedMonths = failedMonths,
            errors = errors,
        )
    }

    /** Rebuilds each year's summary tab from the monthly tabs of that year's spreadsheet. Safe to repeat. */
    suspend fun refreshYearSummaries(preferences: SyncPreferences, years: Collection<Int>): YearSummaryRefreshResult {
        if (preferences.spreadsheetId.isNullOrBlank() || years.isEmpty()) return YearSummaryRefreshResult()

        val updatedYears = mutableListOf<Int>()
        val errors = mutableListOf<Throwable>()
        yearLoop@ for (year in years.toSortedSet()) {
            val spreadsheetId = spreadsheets.spreadsheetIdFor(year)
                .getOrElse { errors += it; continue@yearLoop }
            val tabs = sheetsRepository.listTabTitles(spreadsheetId)
                .getOrElse { errors += it; continue@yearLoop }
            val records = mutableListOf<SummaryRecord>()
            for (title in tabs) {
                val yearMonth = YearlySummaryBuilder.parseMonthTab(title)?.takeIf { it.year == year } ?: continue
                val rows = sheetsRepository.readRows(spreadsheetId, title)
                    .getOrElse { errors += it; continue@yearLoop }
                records += YearlySummaryBuilder.recordsFromRows(yearMonth, rows)
            }

            val summaryTitle = YearlySummaryBuilder.summaryTabTitle(year)
            sheetsRepository.ensureTabExists(spreadsheetId, summaryTitle, headerRow = null)
                .onFailure { errors += it; continue@yearLoop }
            sheetsRepository.writeSummaryTab(spreadsheetId, summaryTitle, YearlySummaryBuilder.buildRows(year, records))
                .onSuccess { updatedYears += year }
                .onFailure { errors += it }
        }
        return YearSummaryRefreshResult(updatedYears, errors)
    }
}
