package com.d.notes.domain.usecase

import com.d.notes.domain.SyncEventLog
import com.d.notes.domain.model.Recording
import com.d.notes.domain.model.RecordingState
import com.d.notes.domain.model.SyncPreferences
import com.d.notes.domain.repository.CloudDriveRepository
import com.d.notes.domain.repository.RecordingRepository
import com.d.notes.domain.repository.RemoteFileMetadata
import com.d.notes.security.DeletionGuard
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Summary of a single recording backup & verification pass. */
data class BackupRunSummary(
    val discoveredCount: Int = 0,
    val uploadedCount: Int = 0,
    val reusedExistingCount: Int = 0,
    val verifiedCount: Int = 0,
    val deletedLocallyCount: Int = 0,
    val failedCount: Int = 0,
    /** Causes of failed items, for retry / reconnect decisions. */
    val errors: List<Throwable> = emptyList(),
)

/**
 * Orchestrates Phase 3:
 * 1. SAF discovery -> persistent queue merge (without duplicating already-verified items)
 * 2. Duplicate check on Google Drive before uploading uncertain retries
 * 3. Streaming, resumable upload -> remote metadata verification -> `VERIFIED` receipt
 * 4. Optional local deletion strictly gated by [DeletionGuard]
 */
class RecordingBackupUseCase(
    private val recordingRepository: RecordingRepository,
    private val cloudDriveRepository: CloudDriveRepository,
    private val log: SyncEventLog = SyncEventLog.NONE,
) {
    /** Discovers files in the selected folder and merges them into the persistent queue. */
    suspend fun scanAndQueue(preferences: SyncPreferences): Int {
        val treeUri = preferences.safTreeUri
        if (treeUri.isNullOrBlank()) return 0

        val existingByUri = recordingRepository.getRecordings().associateBy { it.localUri }
        val scanned = recordingRepository.scanSelectedFolder(treeUri)
        val toUpsert = scanned.mapNotNull { candidate ->
            val existing = existingByUri[candidate.localUri]
            when {
                existing == null -> candidate.copy(state = RecordingState.QUEUED)
                existing.state == RecordingState.VERIFIED ||
                    existing.state == RecordingState.DELETED_LOCALLY -> null
                existing.hasSameContentAs(candidate) -> null
                // Content changed since the last attempt: any old upload session is for stale bytes.
                else -> existing.copy(
                    sizeBytes = candidate.sizeBytes,
                    modifiedAtEpochMs = candidate.modifiedAtEpochMs,
                    contentHash = candidate.contentHash ?: existing.contentHash,
                    uploadSessionUri = null,
                    driveFileId = null,
                    state = RecordingState.QUEUED,
                )
            }
        }
        recordingRepository.upsertRecordings(toUpsert)
        return scanned.size
    }

    suspend fun runBackup(
        preferences: SyncPreferences,
        hasExplicitDeletionConsent: Boolean,
        scanFirst: Boolean = true,
    ): BackupRunSummary {
        val driveFolderId = preferences.driveFolderId
        if (preferences.safTreeUri.isNullOrBlank() || driveFolderId.isNullOrBlank()) {
            return BackupRunSummary()
        }

        val discovered = if (scanFirst) scanAndQueue(preferences) else 0

        // UPLOADING is included: it means a previous run died mid-upload.
        val queue = recordingRepository.getRecordings().filter { it.state in RETRYABLE_STATES }
        log.log(AREA, "Recording backup started: ${queue.size} queued, scanned $discovered, scanFirst=$scanFirst")

        var summary = BackupRunSummary(discoveredCount = discovered)
        // Conversation recordings go to their own Drive folder, resolved once and only if needed.
        var conversationFolderId: String? = null
        for (item in queue) {
            // Stop promptly when WorkManager cancels the job; the upload session is already saved.
            currentCoroutineContext().ensureActive()
            val isConversation = item.name.startsWith(CONVERSATION_PREFIX, ignoreCase = true)
            val targetFolderId: String? = if (!isConversation) {
                driveFolderId
            } else {
                if (conversationFolderId == null) {
                    conversationFolderId = cloudDriveRepository.findOrCreateFolder(CONVERSATION_FOLDER_NAME).getOrNull()
                }
                conversationFolderId
            }
            if (targetFolderId == null) {
                // Never fall back to the wrong folder: report and retry this item next run.
                log.log(AREA, "Conversation Drive folder unavailable; will retry ${item.name}")
                summary = summary.copy(
                    failedCount = summary.failedCount + 1,
                    errors = summary.errors + IllegalStateException("Conversation Drive folder unavailable"),
                )
                continue
            }
            val result = processSingleRecording(item, targetFolderId, preferences, hasExplicitDeletionConsent)
            summary = summary.copy(
                uploadedCount = summary.uploadedCount + result.uploaded,
                reusedExistingCount = summary.reusedExistingCount + result.reusedExisting,
                verifiedCount = summary.verifiedCount + result.verified,
                deletedLocallyCount = summary.deletedLocallyCount + result.deletedLocally,
                failedCount = summary.failedCount + if (result.error != null) 1 else 0,
                errors = summary.errors + listOfNotNull(result.error),
            )
        }
        log.log(
            AREA,
            "Recording backup done: uploaded=${summary.uploadedCount} reused=${summary.reusedExistingCount} " +
                "verified=${summary.verifiedCount} deletedLocal=${summary.deletedLocallyCount} failed=${summary.failedCount}",
        )
        return summary
    }

    private suspend fun processSingleRecording(
        item: Recording,
        driveFolderId: String,
        preferences: SyncPreferences,
        hasExplicitDeletionConsent: Boolean,
    ): SingleItemOutcome {
        var current = item
        var reused = 0
        var uploaded = 0
        var verifiedMeta: RemoteFileMetadata? = null

        // 1. An earlier upload that finished but was never verified.
        val previousId = current.driveFileId
        if (current.state == RecordingState.UPLOADED_UNVERIFIED && !previousId.isNullOrBlank()) {
            val meta = cloudDriveRepository.fetchRemoteMetadata(previousId)
                .getOrElse { return fail(current, "Remote verification fetch failed", it) }
            if (matchesLocalRecording(current, meta)) verifiedMeta = meta
        }

        // 2. A copy already on Drive (e.g. the receipt was lost after a successful upload).
        if (verifiedMeta == null) {
            val existing = cloudDriveRepository.findExistingFile(
                driveFolderId = driveFolderId,
                fileName = current.name,
                contentHash = current.contentHash,
                sizeBytes = current.sizeBytes,
            ).getOrElse { return fail(current, "Drive duplicate check failed", it) }
            if (existing != null) {
                val meta = cloudDriveRepository.fetchRemoteMetadata(existing.driveFileId)
                    .getOrElse { return fail(current, "Remote verification fetch failed", it) }
                // A same-named file with different content is ignored and a fresh copy uploaded.
                if (matchesLocalRecording(current, meta)) {
                    verifiedMeta = meta
                    reused = 1
                    log.log(AREA, "Already on Drive, skipped upload: ${current.name} (${current.sizeBytes} B)")
                }
            }
        }

        // 3. Upload (resuming an earlier session when one was saved), then verify.
        if (verifiedMeta == null) {
            current = current.copy(state = RecordingState.UPLOADING, lastError = null)
            recordingRepository.upsertRecordings(listOf(current))
            val newId = cloudDriveRepository.uploadRecording(current, driveFolderId) { sessionUri ->
                current = current.copy(uploadSessionUri = sessionUri)
                recordingRepository.upsertRecordings(listOf(current))
            }.getOrElse { return fail(current, "Upload failed", it) }
            uploaded = 1
            log.log(AREA, "Uploaded: ${current.name} (${current.sizeBytes} B) -> $newId")

            // Receipt is persisted before verification so a crash here is not re-uploaded.
            current = current.copy(
                state = RecordingState.UPLOADED_UNVERIFIED,
                driveFileId = newId,
                uploadSessionUri = null,
            )
            recordingRepository.upsertRecordings(listOf(current))

            val meta = cloudDriveRepository.fetchRemoteMetadata(newId)
                .getOrElse { return fail(current, "Remote verification fetch failed", it, uploaded, reused) }
            if (!matchesLocalRecording(current, meta)) {
                return fail(
                    current.copy(driveFileId = null),
                    "Remote verification mismatch (expected size=${current.sizeBytes}, actual=${meta.sizeBytes})",
                    null,
                    uploaded,
                    reused,
                )
            }
            verifiedMeta = meta
        }

        val verified = current.copy(
            state = RecordingState.VERIFIED,
            driveFileId = verifiedMeta.driveFileId,
            uploadSessionUri = null,
            lastError = null,
        )
        recordingRepository.upsertRecordings(listOf(verified))

        var deletedLocally = 0
        if (DeletionGuard.canDeleteLocally(verified, preferences, hasExplicitDeletionConsent)) {
            val deleted = runCatching { recordingRepository.deleteLocalRecording(verified.localUri) }
                .getOrDefault(false)
            if (deleted) {
                recordingRepository.upsertRecordings(listOf(verified.copy(state = RecordingState.DELETED_LOCALLY)))
                deletedLocally = 1
                log.log(AREA, "Deleted local copy after verified upload: ${verified.name}")
            } else {
                // Stays VERIFIED (backed up); the user sees why the local copy remains.
                recordingRepository.upsertRecordings(
                    listOf(verified.copy(lastError = "Backed up, but the local file could not be deleted")),
                )
            }
        }

        return SingleItemOutcome(uploaded = uploaded, reusedExisting = reused, verified = 1, deletedLocally = deletedLocally)
    }

    private fun matchesLocalRecording(local: Recording, remote: RemoteFileMetadata): Boolean {
        if (remote.sizeBytes != local.sizeBytes) return false
        val localHash = local.contentHash
        val remoteHash = remote.sha256Checksum
        if (!localHash.isNullOrBlank() && !remoteHash.isNullOrBlank()) {
            return localHash.equals(remoteHash, ignoreCase = true)
        }
        return true
    }

    private fun Recording.hasSameContentAs(other: Recording): Boolean =
        sizeBytes == other.sizeBytes &&
            modifiedAtEpochMs == other.modifiedAtEpochMs &&
            (other.contentHash == null || contentHash == other.contentHash)

    private suspend fun fail(
        recording: Recording,
        message: String,
        cause: Throwable?,
        uploaded: Int = 0,
        reused: Int = 0,
    ): SingleItemOutcome {
        val detail = cause?.message?.let { "$message: $it" } ?: message
        log.log(AREA, "FAILED: ${recording.name}: $detail")
        recordingRepository.upsertRecordings(
            listOf(recording.copy(state = RecordingState.FAILED, lastError = detail)),
        )
        return SingleItemOutcome(
            uploaded = uploaded,
            reusedExisting = reused,
            error = cause ?: IllegalStateException(message),
        )
    }

    private data class SingleItemOutcome(
        val uploaded: Int = 0,
        val reusedExisting: Int = 0,
        val verified: Int = 0,
        val deletedLocally: Int = 0,
        val error: Throwable? = null,
    )

    private companion object {
        /** Conversation recordings (named by the recorder) back up to their own Drive folder. */
        const val CONVERSATION_PREFIX = "conversation_"
        const val CONVERSATION_FOLDER_NAME = "Conversation Recordings"

        const val AREA = "recordings"
        val RETRYABLE_STATES = setOf(
            RecordingState.QUEUED,
            RecordingState.UPLOADING,
            RecordingState.UPLOADED_UNVERIFIED,
            RecordingState.FAILED,
        )
    }
}
