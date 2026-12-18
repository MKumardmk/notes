package com.d.notes.domain.usecase

import com.d.notes.domain.repository.CallLogRepository
import kotlinx.coroutines.flow.first

/** Result of a call-history collection pass. */
sealed interface CallCollectionResult {
    data object PermissionDenied : CallCollectionResult
    data class Success(
        val readCount: Int,
        val newlyQueuedCount: Int,
        val totalPendingCount: Int,
    ) : CallCollectionResult
}

/**
 * Collects permitted call-log entries into the persistent `PENDING` queue.
 *
 * Uses a small overlap window before `lastExportedTimestampMs` to catch late-written
 * entries while relying on deterministic `stableKey` deduplication. Never advances the
 * export cursor simply because rows were read.
 */
class CallLogCollectionUseCase(
    private val callLogRepository: CallLogRepository,
    private val hasCallLogPermission: () -> Boolean,
    private val overlapWindowMs: Long = DEFAULT_OVERLAP_WINDOW_MS,
) {
    suspend fun collect(): CallCollectionResult {
        if (!hasCallLogPermission()) {
            return CallCollectionResult.PermissionDenied
        }

        val lastExported = callLogRepository.lastExportedTimestampMs()
        val querySince = if (lastExported > 0L) {
            (lastExported - overlapWindowMs).coerceAtLeast(0L)
        } else {
            0L
        }

        val readEntries = callLogRepository.readCallsSince(querySince)
        // The repository ignores stable keys it already holds, so overlap re-reads are harmless.
        val inserted = callLogRepository.upsertPendingCalls(readEntries)
        val totalPending = callLogRepository.observePendingCount().first()

        return CallCollectionResult.Success(
            readCount = readEntries.size,
            newlyQueuedCount = inserted,
            totalPendingCount = totalPending,
        )
    }

    companion object {
        /** Entries are dated by call start, so a long call is logged hours "late" if another was exported during it. */
        const val DEFAULT_OVERLAP_WINDOW_MS: Long = 24 * 60 * 60 * 1000L
    }
}
