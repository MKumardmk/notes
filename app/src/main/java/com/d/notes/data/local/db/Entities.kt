package com.d.notes.data.local.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Persistent recording backup queue row. Enum states are stored as their names so that
 * renaming or adding states never silently reinterprets stored ordinals.
 */
@Entity(
    tableName = "recordings",
    indices = [Index("state")],
)
data class RecordingEntity(
    @PrimaryKey
    @ColumnInfo(name = "local_uri") val localUri: String,
    val name: String,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "modified_at_ms") val modifiedAtEpochMs: Long,
    @ColumnInfo(name = "content_hash") val contentHash: String?,
    val state: String,
    @ColumnInfo(name = "drive_file_id") val driveFileId: String?,
    @ColumnInfo(name = "upload_session_uri") val uploadSessionUri: String?,
    @ColumnInfo(name = "last_error") val lastError: String?,
    @ColumnInfo(name = "updated_at_ms") val updatedAtEpochMs: Long,
)

/** Call-log entry queued for Sheets export; [stableKey] is the deduplication key. */
@Entity(
    tableName = "call_entries",
    indices = [Index("export_state"), Index("timestamp_ms")],
)
data class CallEntryEntity(
    @PrimaryKey
    @ColumnInfo(name = "stable_key") val stableKey: String,
    val number: String,
    @ColumnInfo(name = "contact_name") val contactName: String?,
    @ColumnInfo(name = "call_type") val callType: String,
    @ColumnInfo(name = "timestamp_ms") val timestampEpochMs: Long,
    @ColumnInfo(name = "duration_seconds") val durationSeconds: Long,
    @ColumnInfo(name = "export_state") val exportState: String,
    @ColumnInfo(name = "exported_at_ms") val exportedAtEpochMs: Long?,
)

/** Periodic location sample awaiting export to the Location Log spreadsheet. */
@Entity(
    tableName = "location_samples",
    indices = [Index("timestamp_ms")],
)
data class LocationSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "timestamp_ms") val timestampEpochMs: Long,
    val latitude: Double,
    val longitude: Double,
    @ColumnInfo(name = "accuracy_m") val accuracyMeters: Float?,
)

/** Named monotonic cursors, e.g. the newest call timestamp confirmed exported to Sheets. */
@Entity(tableName = "sync_cursors")
data class SyncCursorEntity(
    @PrimaryKey val name: String,
    @ColumnInfo(name = "value_ms") val valueMs: Long,
)

/** A user-authored note shown on the home screen. User content — never wiped by sync resets. */
@Entity(
    tableName = "notes",
    indices = [Index("updated_at_ms")],
)
data class NoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val content: String,
    @ColumnInfo(name = "color_index") val colorIndex: Int,
    val pinned: Boolean,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
)
