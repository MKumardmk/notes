package com.d.notes.domain.usecase

import com.d.notes.domain.model.CallEntry
import com.d.notes.domain.model.CallType
import com.d.notes.domain.model.ExportState
import com.d.notes.domain.model.NumberMaskingPolicy
import com.d.notes.domain.model.SyncPreferences
import com.d.notes.domain.repository.CallLogRepository
import com.d.notes.domain.repository.CloudSheetsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime

class CallLogExportUseCaseTest {

    private val utc = ZoneId.of("UTC")
    private val perYear = object : YearlySpreadsheets {
        override suspend fun spreadsheetIdFor(year: Int): Result<String> = Result.success("sheet-$year")
    }

    @Test
    fun `splits calls across month and year boundaries and preserves leading zeros`() = runTest {
        val decTs = ZonedDateTime.of(2026, 12, 31, 23, 59, 50, 0, utc).toInstant().toEpochMilli()
        val janTs = ZonedDateTime.of(2027, 1, 1, 0, 0, 10, 0, utc).toInstant().toEpochMilli()

        val decCall = CallEntry("k1", "004412345678", "Bob", CallType.INCOMING, decTs, 75L)
        val janCall = CallEntry("k2", "0987654321", null, CallType.OUTGOING, janTs, 45L)

        val callRepo = FakeCallRepo(listOf(decCall, janCall))
        val sheetsRepo = FakeSheetsRepo()
        val useCase = CallLogExportUseCase(callRepo, sheetsRepo, perYear, zoneId = utc)

        val result = useCase.exportPending(
            SyncPreferences(
                spreadsheetId = "sheet-1",
                numberMaskingPolicy = NumberMaskingPolicy.NONE,
            ),
        )

        assertEquals(2, result.exportedCallsCount)
        assertEquals(listOf("2026-12", "2027-01"), result.updatedMonths)
        assertEquals(listOf(2026, 2027), result.affectedYears)
        assertTrue(result.failedMonths.isEmpty())

        // Leading zeros preserved in RAW row values
        val decRows = sheetsRepo.rowsFor("sheet-2026", "2026-12")
        assertEquals(1, decRows.size)
        assertEquals("004412345678", decRows[0][3])
        assertEquals("00:01:15", decRows[0][6])

        // Each year goes to its own spreadsheet.
        assertEquals(1, sheetsRepo.rowsFor("sheet-2026", "2026-12").size)
        assertEquals(1, sheetsRepo.rowsFor("sheet-2027", "2027-01").size)
    }

    @Test
    fun `duplicate runs do not re-append already exported calls`() = runTest {
        val ts = ZonedDateTime.of(2026, 6, 15, 10, 30, 0, 0, utc).toInstant().toEpochMilli()
        val call = CallEntry("k1", "+15551234567", "Alice", CallType.MISSED, ts, 0L)
        val callRepo = FakeCallRepo(listOf(call))
        val sheetsRepo = FakeSheetsRepo()
        val useCase = CallLogExportUseCase(callRepo, sheetsRepo, perYear, zoneId = utc)
        val prefs = SyncPreferences(spreadsheetId = "sheet-1")

        val first = useCase.exportPending(prefs)
        val second = useCase.exportPending(prefs)

        assertEquals(1, first.exportedCallsCount)
        assertEquals(0, second.exportedCallsCount)
        assertEquals(1, sheetsRepo.rowsFor("sheet-2026", "2026-06").size)
    }

    @Test
    fun `failed append does not mark calls exported or advance cursor`() = runTest {
        val ts = ZonedDateTime.of(2026, 8, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        val call = CallEntry("k1", "+15551234567", null, CallType.INCOMING, ts, 30L)
        val callRepo = FakeCallRepo(listOf(call))
        val sheetsRepo = FakeSheetsRepo(failAppend = true)
        val useCase = CallLogExportUseCase(callRepo, sheetsRepo, perYear, zoneId = utc)

        val result = useCase.exportPending(SyncPreferences(spreadsheetId = "sheet-1"))

        assertEquals(0, result.exportedCallsCount)
        assertEquals(listOf("2026-08"), result.failedMonths)
        assertEquals(0L, callRepo.lastExportedTimestampMs())
        assertEquals(ExportState.PENDING, callRepo.current().first().exportState)
    }

    @Test
    fun `yearly summary totals equal monthly totals and recomputation is idempotent`() = runTest {
        val janTs = ZonedDateTime.of(2026, 1, 10, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        val febTs = ZonedDateTime.of(2026, 2, 20, 14, 0, 0, 0, utc).toInstant().toEpochMilli()

        val calls = listOf(
            CallEntry("k1", "+111", null, CallType.INCOMING, janTs, 60L),
            CallEntry("k2", "+222", null, CallType.OUTGOING, febTs, 120L),
            CallEntry("k3", "+333", null, CallType.MISSED, febTs + 1000, 0L),
        )
        val callRepo = FakeCallRepo(calls)
        val sheetsRepo = FakeSheetsRepo()
        val useCase = CallLogExportUseCase(callRepo, sheetsRepo, perYear, zoneId = utc)

        val prefs = SyncPreferences(spreadsheetId = "sheet-1")
        val export = useCase.exportPending(prefs)
        useCase.refreshYearSummaries(prefs, export.affectedYears)
        val firstSummary = sheetsRepo.summaryFor("sheet-2026", "2026 Summary")
        useCase.refreshYearSummaries(prefs, export.affectedYears)
        assertEquals(firstSummary, sheetsRepo.summaryFor("sheet-2026", "2026 Summary"))

        val summaryRows = sheetsRepo.summaryFor("sheet-2026", "2026 Summary")
        val totalCallsRow = summaryRows.first { it.firstOrNull() == "Total Calls" }
        val totalDurationRow = summaryRows.first { it.firstOrNull() == "Total Duration (sec)" }

        assertEquals("3", totalCallsRow[1])
        assertEquals("180", totalDurationRow[1])

        // Sum of monthly rows (header starts at row index 8, months 1..12 follow)
        val monthRows = summaryRows.drop(9)
        assertEquals(12, monthRows.size)
        val sumMonthlyCalls = monthRows.sumOf { it[1].toInt() }
        val sumMonthlyDuration = monthRows.sumOf { it[5].toLong() }
        assertEquals(3, sumMonthlyCalls)
        assertEquals(180L, sumMonthlyDuration)
    }

    @Test
    fun `compares against google sheet and pushes only missing offline calls`() = runTest {
        val ts1 = ZonedDateTime.of(2026, 9, 5, 10, 0, 0, 0, utc).toInstant().toEpochMilli()
        val ts2 = ZonedDateTime.of(2026, 9, 5, 11, 0, 0, 0, utc).toInstant().toEpochMilli()

        val alreadyPushedCall = CallEntry("k1", "+15550001111", "Alice", CallType.INCOMING, ts1, 40L)
        val missingOfflineCall = CallEntry("k2", "+15550002222", "Bob", CallType.OUTGOING, ts2, 90L)

        val callRepo = FakeCallRepo(listOf(alreadyPushedCall, missingOfflineCall))
        val sheetsRepo = FakeSheetsRepo().apply {
            seed("sheet-2026", "2026-09", listOf(SheetsMonthlyFormatter.toRow(alreadyPushedCall, NumberMaskingPolicy.NONE, utc)))
        }
        val useCase = CallLogExportUseCase(callRepo, sheetsRepo, perYear, zoneId = utc)

        val result = useCase.exportPending(SyncPreferences(spreadsheetId = "sheet-1"))

        assertEquals(1, result.reconciledAlreadyPresentCount)
        assertEquals(1, result.exportedCallsCount)
        assertEquals(2, sheetsRepo.rowsFor("sheet-2026", "2026-09").size)
        assertTrue(callRepo.current().all { it.exportState == ExportState.EXPORTED })
    }

    @Test
    fun `year summary is rebuilt from sheet tabs even when local call data was cleared`() = runTest {
        val sheetsRepo = FakeSheetsRepo().apply {
            seed("sheet-2026", "2026-03", listOf(
                listOf("2026-03-01", "10:00:00", "INCOMING", "+1", "", "30", "00:00:30"),
                listOf("2026-03-02", "11:00:00", "MISSED", "+2", "", "0", "00:00:00"),
            ))
            seed("sheet-2026", "2025-12", listOf(
                listOf("2025-12-31", "23:00:00", "OUTGOING", "+3", "", "99", "00:01:39"),
            ))
            seed("sheet-2026", "Notes", listOf(listOf("not", "a", "month")))
        }
        val useCase = CallLogExportUseCase(FakeCallRepo(emptyList()), sheetsRepo, perYear, zoneId = utc)

        val result = useCase.refreshYearSummaries(SyncPreferences(spreadsheetId = "sheet-1"), listOf(2026))

        assertEquals(listOf(2026), result.updatedYears)
        val rows = sheetsRepo.summaryFor("sheet-2026", "2026 Summary")
        assertEquals("2", rows.first { it.firstOrNull() == "Total Calls" }[1])
        assertEquals("30", rows.first { it.firstOrNull() == "Total Duration (sec)" }[1])
        assertEquals("1", rows.first { it.firstOrNull() == "Missed" }[1])
    }

    @Test
    fun `failed month reports its error for retry decisions`() = runTest {
        val ts = ZonedDateTime.of(2026, 8, 1, 9, 0, 0, 0, utc).toInstant().toEpochMilli()
        val callRepo = FakeCallRepo(listOf(CallEntry("k1", "+1", null, CallType.INCOMING, ts, 30L)))
        val useCase = CallLogExportUseCase(callRepo, FakeSheetsRepo(failAppend = true), perYear, zoneId = utc)

        val result = useCase.exportPending(SyncPreferences(spreadsheetId = "sheet-1"))

        assertEquals(1, result.errors.size)
        assertTrue(result.errors.single() is IOException)
        assertTrue(result.affectedYears.isEmpty())
    }

    private class FakeCallRepo(initial: List<CallEntry>) : CallLogRepository {
        private val flow = MutableStateFlow(initial)
        private var cursor = 0L

        override fun observeCalls(): Flow<List<CallEntry>> = flow

        override fun observePendingCount(): Flow<Int> = flow.map { list -> list.count { it.exportState == ExportState.PENDING } }

        override suspend fun getCallsByState(state: ExportState): List<CallEntry> =
            flow.value.filter { it.exportState == state }

        override suspend fun readCallsSince(sinceEpochMs: Long): List<CallEntry> = flow.value

        override suspend fun upsertPendingCalls(calls: List<CallEntry>): Int = 0

        override suspend fun lastExportedTimestampMs(): Long = cursor

        override suspend fun markExported(stableKeys: List<String>, exportedUpToEpochMs: Long) {
            val keys = stableKeys.toSet()
            flow.value = flow.value.map { entry ->
                if (entry.stableKey in keys) entry.copy(exportState = ExportState.EXPORTED) else entry
            }
            if (exportedUpToEpochMs > cursor) {
                cursor = exportedUpToEpochMs
            }
        }

        fun current(): List<CallEntry> = flow.value
    }

    /** Keys rows by spreadsheet AND tab, since the journal and location files share tab titles. */
    private class FakeSheetsRepo(
        private val failAppend: Boolean = false,
    ) : CloudSheetsRepository {
        private val appendedRows = mutableMapOf<String, MutableList<List<String>>>()
        private val summaries = mutableMapOf<String, List<List<String>>>()

        private fun key(id: String, tab: String) = "$id\u0001$tab"

        fun rowsFor(id: String, tab: String): List<List<String>> = appendedRows[key(id, tab)].orEmpty()
        fun summaryFor(id: String, tab: String): List<List<String>> = summaries[key(id, tab)].orEmpty()
        fun seed(id: String, tab: String, rows: List<List<String>>) {
            appendedRows[key(id, tab)] = rows.toMutableList()
        }

        override suspend fun createSpreadsheet(title: String): Result<String> = Result.success("new-sheet")

        override suspend fun listTabTitles(spreadsheetId: String): Result<Set<String>> {
            val prefix = "$spreadsheetId\u0001"
            val titles = (appendedRows.keys + summaries.keys)
                .filter { it.startsWith(prefix) }
                .mapTo(mutableSetOf()) { it.removePrefix(prefix) }
            return Result.success(titles)
        }

        override suspend fun ensureTabExists(
            spreadsheetId: String,
            tabTitle: String,
            headerRow: List<String>?,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun readRows(
            spreadsheetId: String,
            tabTitle: String,
        ): Result<List<List<String>>> = Result.success(rowsFor(spreadsheetId, tabTitle))

        override suspend fun appendRows(
            spreadsheetId: String,
            tabTitle: String,
            rows: List<List<String>>,
        ): Result<Unit> {
            if (failAppend) return Result.failure(IOException("Simulated Sheets error"))
            appendedRows.getOrPut(key(spreadsheetId, tabTitle)) { mutableListOf() }.addAll(rows)
            return Result.success(Unit)
        }

        override suspend fun writeSummaryTab(
            spreadsheetId: String,
            tabTitle: String,
            rows: List<List<String>>,
        ): Result<Unit> {
            summaries[key(spreadsheetId, tabTitle)] = rows
            return Result.success(Unit)
        }
    }
}
