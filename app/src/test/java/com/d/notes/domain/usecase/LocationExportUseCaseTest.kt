package com.d.notes.domain.usecase

import com.d.notes.domain.model.SyncPreferences
import com.d.notes.domain.repository.CloudSheetsRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime

class LocationExportUseCaseTest {

    private val utc = ZoneId.of("UTC")
    private val locPerYear = object : YearlySpreadsheets {
        override suspend fun spreadsheetIdFor(year: Int): Result<String> = Result.success("loc-$year")
    }

    private fun ts(y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, utc).toInstant().toEpochMilli()

    @Test
    fun `exports samples to monthly tabs and drops the ones written`() = runTest {
        val samples = FakeSamples(
            LocationSample(1, ts(2026, 1, 5, 10, 0), 13.0827, 80.2707, 12f),
            LocationSample(2, ts(2026, 2, 6, 11, 0), 12.9716, 77.5946, null),
        )
        val sheets = FakeSheetsRepo()
        val useCase = LocationExportUseCase(samples, sheets, locPerYear, zoneId = utc)

        val result = useCase.exportPending(SyncPreferences(spreadsheetId = "set"))

        assertEquals(2, result.exportedCount)
        val jan = sheets.rowsFor("loc-2026", "2026-01")
        assertEquals(1, jan.size)
        assertEquals("https://maps.google.com/?q=13.082700,80.270700", jan[0][2])
        assertEquals("12", jan[0][3])
        assertEquals(1, sheets.rowsFor("loc-2026", "2026-02").size)
        // Every written sample is removed from the pending queue.
        assertTrue(samples.pending().isEmpty())
    }

    @Test
    fun `an already-present row is reconciled, not duplicated`() = runTest {
        val sample = LocationSample(1, ts(2026, 3, 1, 9, 0), 1.0, 2.0, null)
        val sheets = FakeSheetsRepo().apply {
            seed("loc-2026", "2026-03", listOf(LocationLogFormatter.toRow(sample, utc)))
        }
        val useCase = LocationExportUseCase(FakeSamples(sample), sheets, locPerYear, zoneId = utc)

        val result = useCase.exportPending(SyncPreferences(spreadsheetId = "set"))

        assertEquals(0, result.exportedCount)
        assertEquals(1, result.reconciledAlreadyPresentCount)
        assertEquals(1, sheets.rowsFor("loc-2026", "2026-03").size)
    }

    @Test
    fun `a failed append keeps the sample pending for retry`() = runTest {
        val samples = FakeSamples(LocationSample(1, ts(2026, 4, 1, 9, 0), 1.0, 2.0, null))
        val useCase = LocationExportUseCase(samples, FakeSheetsRepo(failAppend = true), locPerYear, zoneId = utc)

        val result = useCase.exportPending(SyncPreferences(spreadsheetId = "set"))

        assertEquals(1, result.errors.size)
        assertTrue(result.errors.single() is IOException)
        assertEquals(1, samples.pending().size)
    }

    private class FakeSamples(vararg initial: LocationSample) : LocationSampleRepository {
        private val all = initial.toMutableList()
        override suspend fun save(sample: LocationSample) { all += sample }
        override suspend fun pending(): List<LocationSample> = all.sortedBy { it.timestampEpochMs }
        override suspend fun delete(ids: List<Long>) { all.removeAll { it.id in ids } }
        override suspend fun deleteOlderThan(epochMs: Long) { all.removeAll { it.timestampEpochMs < epochMs } }
    }

    private class FakeSheetsRepo(
        private val failAppend: Boolean = false,
    ) : CloudSheetsRepository {
        private val rows = mutableMapOf<String, MutableList<List<String>>>()
        private fun key(id: String, tab: String) = "$id\u0001$tab"
        fun rowsFor(id: String, tab: String) = rows[key(id, tab)].orEmpty()
        fun seed(id: String, tab: String, r: List<List<String>>) { rows[key(id, tab)] = r.toMutableList() }

        override suspend fun createSpreadsheet(title: String): Result<String> = Result.success("new")
        override suspend fun listTabTitles(spreadsheetId: String): Result<Set<String>> = Result.success(emptySet())
        override suspend fun ensureTabExists(spreadsheetId: String, tabTitle: String, headerRow: List<String>?) =
            Result.success(Unit)
        override suspend fun readRows(spreadsheetId: String, tabTitle: String) =
            Result.success(rowsFor(spreadsheetId, tabTitle))
        override suspend fun appendRows(spreadsheetId: String, tabTitle: String, rows: List<List<String>>): Result<Unit> {
            if (failAppend) return Result.failure(IOException("Simulated Sheets error"))
            this.rows.getOrPut(key(spreadsheetId, tabTitle)) { mutableListOf() }.addAll(rows)
            return Result.success(Unit)
        }
        override suspend fun writeSummaryTab(spreadsheetId: String, tabTitle: String, rows: List<List<String>>) =
            Result.success(Unit)
    }
}
