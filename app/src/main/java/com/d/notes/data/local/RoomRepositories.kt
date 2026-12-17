package com.d.notes.data.local

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.withTransaction
import com.d.notes.data.local.db.AppDatabase
import com.d.notes.data.local.db.EntityMappers.toDomain
import com.d.notes.data.local.db.EntityMappers.toEntity
import com.d.notes.domain.model.CallEntry
import com.d.notes.domain.model.ExportState
import com.d.notes.domain.model.Recording
import com.d.notes.domain.repository.CallLogRepository
import com.d.notes.domain.repository.RecordingRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Room-backed recording queue plus SAF scanning and deletion. */
class RoomRecordingRepository(
    private val context: Context,
    private val database: AppDatabase,
    private val scanner: SafAudioScanner = SafAudioScanner(context),
    private val clock: () -> Long = System::currentTimeMillis,
) : RecordingRepository {

    private val dao get() = database.recordingDao()

    override fun observeRecordings(): Flow<List<Recording>> =
        dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override suspend fun getRecordings(): List<Recording> =
        dao.getAll().map { it.toDomain() }

    /**
     * Scans the tree and fills in a SHA-256 for every file. The hash is reused when size and
     * modified time are unchanged, so unchanged files are not re-read on every sync.
     */
    override suspend fun scanSelectedFolder(treeUri: String): List<Recording> = withContext(Dispatchers.IO) {
        val known = dao.getAll().associateBy { it.localUri }
        scanner.scanTree(treeUri, computeHash = false).map { candidate ->
            val previous = known[candidate.localUri]
            val reusableHash = previous?.contentHash?.takeIf {
                previous.sizeBytes == candidate.sizeBytes &&
                    previous.modifiedAtEpochMs == candidate.modifiedAtEpochMs
            }
            candidate.copy(contentHash = reusableHash ?: scanner.hashOf(candidate.localUri))
        }
    }

    override suspend fun upsertRecordings(recordings: List<Recording>) {
        if (recordings.isEmpty()) return
        val now = clock()
        dao.upsert(recordings.map { it.toEntity(now) })
    }

    override suspend fun deleteLocalRecording(localUri: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, Uri.parse(localUri))
        }.getOrDefault(false)
    }
}

/** Room-backed call queue fed from the device call log. */
class RoomCallLogRepository(
    private val database: AppDatabase,
    private val reader: CallLogReader,
    private val clock: () -> Long = System::currentTimeMillis,
) : CallLogRepository {

    private val callDao get() = database.callEntryDao()
    private val cursorDao get() = database.syncCursorDao()

    override fun observeCalls(): Flow<List<CallEntry>> =
        callDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun observePendingCount(): Flow<Int> =
        callDao.observeCountByState(ExportState.PENDING.name)

    override suspend fun getCallsByState(state: ExportState): List<CallEntry> =
        callDao.getByState(state.name).map { it.toDomain() }

    override suspend fun readCallsSince(sinceEpochMs: Long): List<CallEntry> =
        withContext(Dispatchers.IO) { reader.readCallsSince(sinceEpochMs) }

    /** Inserts only unseen stable keys, so an EXPORTED row is never reset to PENDING. */
    override suspend fun upsertPendingCalls(calls: List<CallEntry>): Int {
        if (calls.isEmpty()) return 0
        val rows = calls.map { it.copy(exportState = ExportState.PENDING).toEntity() }
        return callDao.insertIgnoringExisting(rows).count { it != -1L }
    }

    override suspend fun lastExportedTimestampMs(): Long =
        cursorDao.get(CURSOR_LAST_EXPORTED_CALL) ?: 0L

    override suspend fun markExported(stableKeys: List<String>, exportedUpToEpochMs: Long) {
        if (stableKeys.isEmpty()) return
        val now = clock()
        database.withTransaction {
            stableKeys.chunked(SQLITE_MAX_ARGS).forEach { chunk ->
                callDao.updateExportState(chunk, ExportState.EXPORTED.name, now)
            }
            cursorDao.advance(CURSOR_LAST_EXPORTED_CALL, exportedUpToEpochMs)
        }
    }

    private companion object {
        const val CURSOR_LAST_EXPORTED_CALL = "last_exported_call_ms"

        // Stay well under SQLite's bound-parameter limit (999 on older Android).
        const val SQLITE_MAX_ARGS = 500
    }
}
