package com.d.notes.domain.model

/** Lifecycle state of a locally discovered audio recording in the backup pipeline. */
enum class RecordingState {
    DISCOVERED,
    QUEUED,
    UPLOADING,
    UPLOADED_UNVERIFIED,
    VERIFIED,
    FAILED,
    DELETED_LOCALLY,
}

/** Domain representation of a local audio recording and its Google Drive backup state. */
data class Recording(
    val localUri: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val modifiedAtEpochMs: Long,
    val contentHash: String? = null,
    val state: RecordingState = RecordingState.DISCOVERED,
    val driveFileId: String? = null,
    /** Drive resumable-upload session URI, kept so an interrupted upload can continue. */
    val uploadSessionUri: String? = null,
    val lastError: String? = null,
)
