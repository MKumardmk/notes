package com.d.notes.data.local.db

import com.d.notes.domain.model.CallEntry
import com.d.notes.domain.model.CallType
import com.d.notes.domain.model.ExportState
import com.d.notes.domain.model.Note
import com.d.notes.domain.model.Recording
import com.d.notes.domain.model.RecordingState

/** Converts between Room rows and domain models, tolerating unknown stored enum names. */
object EntityMappers {

    fun Recording.toEntity(nowMs: Long): RecordingEntity = RecordingEntity(
        localUri = localUri,
        name = name,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        modifiedAtEpochMs = modifiedAtEpochMs,
        contentHash = contentHash,
        state = state.name,
        driveFileId = driveFileId,
        uploadSessionUri = uploadSessionUri,
        lastError = lastError,
        updatedAtEpochMs = nowMs,
    )

    fun RecordingEntity.toDomain(): Recording = Recording(
        localUri = localUri,
        name = name,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        modifiedAtEpochMs = modifiedAtEpochMs,
        contentHash = contentHash,
        // An unknown state is retried from scratch rather than trusted as VERIFIED.
        state = RecordingState.entries.firstOrNull { it.name == state } ?: RecordingState.QUEUED,
        driveFileId = driveFileId,
        uploadSessionUri = uploadSessionUri,
        lastError = lastError,
    )

    fun CallEntry.toEntity(): CallEntryEntity = CallEntryEntity(
        stableKey = stableKey,
        number = number,
        contactName = contactName,
        callType = callType.name,
        timestampEpochMs = timestampEpochMs,
        durationSeconds = durationSeconds,
        exportState = exportState.name,
        exportedAtEpochMs = null,
    )

    fun CallEntryEntity.toDomain(): CallEntry = CallEntry(
        stableKey = stableKey,
        number = number,
        contactName = contactName,
        callType = CallType.entries.firstOrNull { it.name == callType } ?: CallType.UNKNOWN,
        timestampEpochMs = timestampEpochMs,
        durationSeconds = durationSeconds,
        exportState = ExportState.entries.firstOrNull { it.name == exportState } ?: ExportState.PENDING,
    )

    fun Note.toEntity(): NoteEntity = NoteEntity(
        id = id,
        title = title,
        content = content,
        colorIndex = colorIndex,
        pinned = pinned,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )

    fun NoteEntity.toDomain(): Note = Note(
        id = id,
        title = title,
        content = content,
        colorIndex = colorIndex,
        pinned = pinned,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )
}
