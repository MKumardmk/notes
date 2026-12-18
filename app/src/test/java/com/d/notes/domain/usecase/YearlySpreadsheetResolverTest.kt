package com.d.notes.domain.usecase

import com.d.notes.domain.model.Recording
import com.d.notes.domain.repository.CloudDriveRepository
import com.d.notes.domain.repository.CloudSheetsRepository
import com.d.notes.domain.repository.RemoteFileMetadata
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class YearlySpreadsheetResolverTest {

    @Test
    fun `creates one spreadsheet per year and reuses it`() = runTest {
        val drive = FakeDrive()
        val sheets = FakeSheets(drive)
        val resolver = YearlySpreadsheetResolver(drive, sheets, currentYear = { 2026 })

        val id2026 = resolver.spreadsheetIdFor(2026).getOrThrow()
        val id2027 = resolver.spreadsheetIdFor(2027).getOrThrow()

        assertNotEquals(id2026, id2027)
        assertEquals(id2026, resolver.spreadsheetIdFor(2026).getOrThrow())
        assertEquals(setOf("Call Journal 2026", "Call Journal 2027"), drive.files.values.toSet())
    }

    @Test
    fun `finds an existing year file after a reinstall instead of creating another`() = runTest {
        val drive = FakeDrive().apply { files["existing"] = "Call Journal 2026" }
        val resolver = YearlySpreadsheetResolver(drive, FakeSheets(drive), currentYear = { 2026 })

        assertEquals("existing", resolver.spreadsheetIdFor(2026).getOrThrow())
        assertEquals(1, drive.files.size)
    }

    @Test
    fun `old single spreadsheet is renamed to its latest year`() = runTest {
        val drive = FakeDrive().apply { files["legacy"] = "Call Journal" }
        val sheets = FakeSheets(drive).apply { tabs["legacy"] = setOf("2025-12", "2026-11", "2026 Summary") }
        val resolver = YearlySpreadsheetResolver(drive, sheets, currentYear = { 2027 })

        assertEquals("legacy", resolver.spreadsheetIdFor(2026).getOrThrow())
        assertEquals("Call Journal 2026", drive.files["legacy"])

        val id2027 = resolver.spreadsheetIdFor(2027).getOrThrow()
        assertNotEquals("legacy", id2027)
    }

    @Test
    fun `old spreadsheet without month tabs takes the current year`() = runTest {
        val drive = FakeDrive().apply { files["legacy"] = "Call Journal" }
        val resolver = YearlySpreadsheetResolver(drive, FakeSheets(drive), currentYear = { 2026 })

        assertEquals("legacy", resolver.spreadsheetIdFor(2026).getOrThrow())
        assertEquals("Call Journal 2026", drive.files["legacy"])
    }

    private class FakeDrive : CloudDriveRepository {
        /** id -> name */
        val files = linkedMapOf<String, String>()

        override suspend fun findAppFileId(name: String, mimeType: String): Result<String?> =
            Result.success(files.entries.firstOrNull { it.value == name }?.key)

        override suspend fun renameFile(fileId: String, newName: String): Result<Unit> {
            files[fileId] = newName
            return Result.success(Unit)
        }

        override suspend fun findExistingFile(
            driveFolderId: String,
            fileName: String,
            contentHash: String?,
            sizeBytes: Long,
        ): Result<RemoteFileMetadata?> = Result.success(null)

        override suspend fun uploadRecording(
            recording: Recording,
            driveFolderId: String,
            onSessionStarted: suspend (String) -> Unit,
        ): Result<String> = error("unused")

        override suspend fun fetchRemoteMetadata(driveFileId: String): Result<RemoteFileMetadata> = error("unused")

        override suspend fun findOrCreateFolder(name: String): Result<String> = Result.success("folder")

        override suspend fun upsertTextFile(driveFolderId: String, name: String, content: String): Result<String> =
            error("unused")
    }

    private class FakeSheets(private val drive: FakeDrive) : CloudSheetsRepository {
        val tabs = mutableMapOf<String, Set<String>>()
        private var next = 0

        override suspend fun createSpreadsheet(title: String): Result<String> {
            val id = "created-${next++}"
            drive.files[id] = title
            return Result.success(id)
        }

        override suspend fun listTabTitles(spreadsheetId: String): Result<Set<String>> =
            Result.success(tabs[spreadsheetId].orEmpty())

        override suspend fun ensureTabExists(spreadsheetId: String, tabTitle: String, headerRow: List<String>?) =
            Result.success(Unit)

        override suspend fun readRows(spreadsheetId: String, tabTitle: String): Result<List<List<String>>> =
            Result.success(emptyList())

        override suspend fun appendRows(spreadsheetId: String, tabTitle: String, rows: List<List<String>>) =
            Result.success(Unit)

        override suspend fun writeSummaryTab(spreadsheetId: String, tabTitle: String, rows: List<List<String>>) =
            Result.success(Unit)
    }
}
