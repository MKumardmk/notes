package com.d.notes.domain.repository

import com.d.notes.domain.model.CallEntry
import com.d.notes.domain.model.ExportState
import com.d.notes.domain.model.Note
import com.d.notes.domain.model.Recording
import com.d.notes.domain.model.SyncPreferences
import kotlinx.coroutines.flow.Flow

/** Stores and observes the user's personal notes. */
interface NoteRepository {
    fun observeNotes(): Flow<List<Note>>
    suspend fun getNote(id: Long): Note?
    /** Inserts or updates [note], stamping timestamps; returns the note's id. */
    suspend fun saveNote(note: Note): Long
    suspend fun deleteNote(id: Long)
}

/** Persists and observes user sync, privacy, and cloud destination preferences. */
interface PreferencesRepository {
    val preferences: Flow<SyncPreferences>
    suspend fun updatePreferences(transform: (SyncPreferences) -> SyncPreferences)
}

/** Discovers audio files via SAF and manages the local recording backup queue. */
interface RecordingRepository {
    fun observeRecordings(): Flow<List<Recording>>
    suspend fun getRecordings(): List<Recording>
    suspend fun scanSelectedFolder(treeUri: String): List<Recording>
    suspend fun upsertRecordings(recordings: List<Recording>)
    suspend fun deleteLocalRecording(localUri: String): Boolean
}

/** Reads device call logs (when permitted) and tracks Sheets export state. */
interface CallLogRepository {
    fun observeCalls(): Flow<List<CallEntry>>
    fun observePendingCount(): Flow<Int>
    suspend fun getCallsByState(state: ExportState): List<CallEntry>
    suspend fun readCallsSince(sinceEpochMs: Long): List<CallEntry>
    suspend fun upsertPendingCalls(calls: List<CallEntry>): Int
    suspend fun lastExportedTimestampMs(): Long
    suspend fun markExported(stableKeys: List<String>, exportedUpToEpochMs: Long)
}

/** Remote metadata returned by Google Drive for upload verification and deduplication. */
data class RemoteFileMetadata(
    val driveFileId: String,
    val name: String,
    val sizeBytes: Long,
    val sha256Checksum: String? = null,
)

/** Uploads and verifies audio files in the user's Google Drive backup folder. */
interface CloudDriveRepository {
    /** Finds an already-uploaded copy by content hash, or by name and size when no hash is known. */
    suspend fun findExistingFile(
        driveFolderId: String,
        fileName: String,
        contentHash: String?,
        sizeBytes: Long,
    ): Result<RemoteFileMetadata?>

    /**
     * Uploads (or resumes uploading) [recording]. [onSessionStarted] receives a new resumable
     * session URI before any bytes are sent, so it can be persisted for later resumption.
     */
    suspend fun uploadRecording(
        recording: Recording,
        driveFolderId: String,
        onSessionStarted: suspend (String) -> Unit,
    ): Result<String>

    suspend fun fetchRemoteMetadata(driveFileId: String): Result<RemoteFileMetadata>

    /** Returns the id of an app-created folder named [name], creating it if needed. */
    suspend fun findOrCreateFolder(name: String): Result<String>

    /** Returns the id of an app-created, non-trashed file with this name and MIME type, if any. */
    suspend fun findAppFileId(name: String, mimeType: String): Result<String?>

    /** Renames an app-created file. */
    suspend fun renameFile(fileId: String, newName: String): Result<Unit>

    /** Creates or overwrites a plain-text file named [name] inside [driveFolderId]; returns its id. */
    suspend fun upsertTextFile(driveFolderId: String, name: String, content: String): Result<String>
}

/** Exports call entries to monthly `YYYY-MM` tabs and updates `YYYY Summary`. */
interface CloudSheetsRepository {
    suspend fun createSpreadsheet(title: String): Result<String>

    suspend fun listTabTitles(spreadsheetId: String): Result<Set<String>>

    suspend fun ensureTabExists(
        spreadsheetId: String,
        tabTitle: String,
        headerRow: List<String>?,
    ): Result<Unit>

    /** Data rows (header excluded) of a monthly tab. */
    suspend fun readRows(
        spreadsheetId: String,
        tabTitle: String,
    ): Result<List<List<String>>>

    suspend fun appendRows(
        spreadsheetId: String,
        tabTitle: String,
        rows: List<List<String>>,
    ): Result<Unit>

    suspend fun writeSummaryTab(
        spreadsheetId: String,
        tabTitle: String,
        rows: List<List<String>>,
    ): Result<Unit>
}
