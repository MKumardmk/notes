package com.d.notes.worker

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.d.notes.AppContainer
import com.d.notes.data.local.CallLogPermissionException
import com.d.notes.data.local.SafFolderState
import com.d.notes.domain.model.SyncPreferences
import com.d.notes.domain.usecase.CallCollectionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** Shared plumbing: container access, preferences and outcome reporting. */
abstract class BaseSyncWorker(
    appContext: Context,
    params: WorkerParameters,
    private val area: SyncArea,
) : CoroutineWorker(appContext, params) {

    protected val container: AppContainer get() = AppContainer.get(applicationContext)
    private val reporter by lazy { SyncStatusReporter(container.preferencesRepository) }

    final override suspend fun doWork(): Result {
        val prefs = container.preferencesRepository.preferences.first()
        container.syncLogger.log(area.name, "${javaClass.simpleName} started (attempt ${runAttemptCount + 1})")
        val result = try {
            sync(prefs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFailures(listOf(e))
        }
        container.syncLogger.log(area.name, "${javaClass.simpleName} finished: $result")
        uploadLogToDrive(prefs)
        return result
    }

    /** Uploads the detailed activity log to the Drive backup folder; never fails the worker. */
    private suspend fun uploadLogToDrive(prefs: SyncPreferences) {
        val folderId = prefs.driveFolderId
        if (folderId.isNullOrBlank() || prefs.googleAccountEmail.isNullOrBlank()) return
        container.driveRepository.upsertTextFile(folderId, LOG_FILE_NAME, container.syncLogger.snapshot())
            .onSuccess { Log.i(LOG_TAG, "Sync log uploaded to Drive (id=$it)") }
            .onFailure { Log.w(LOG_TAG, "Sync log upload failed: ${it.javaClass.simpleName}: ${it.message}") }
    }

    protected abstract suspend fun sync(prefs: SyncPreferences): Result

    protected suspend fun succeed(): Result {
        reporter.reportSuccess(area)
        return Result.success()
    }

    /** Retries transient failures with WorkManager's backoff; pauses on anything needing the user. */
    protected suspend fun handleFailures(errors: List<Throwable>): Result {
        val kind = SyncErrorClassifier.mostSevere(errors) ?: return succeed()
        errors.take(3).forEach { e ->
            // Class + message only: HttpStatusException messages exclude response bodies and no call data is logged.
            Log.w(LOG_TAG, "${javaClass.simpleName} failed ($kind): ${e.javaClass.simpleName}: ${e.message}")
            container.syncLogger.log(area.name, "${javaClass.simpleName} error ($kind): ${e.javaClass.simpleName}: ${e.message}")
        }
        reporter.reportFailure(area, kind)
        return when {
            SyncErrorClassifier.shouldRetry(kind) && runAttemptCount < MAX_RETRIES -> Result.retry()
            // Item-level failures are kept in the queue and retried next run; the job itself is done.
            kind == SyncFailureKind.PERMANENT_OTHER -> Result.success()
            else -> Result.failure()
        }
    }

    protected suspend fun fail(kind: SyncFailureKind): Result {
        reporter.reportFailure(area, kind)
        return Result.failure()
    }

    private companion object {
        const val MAX_RETRIES = 5
        const val LOG_TAG = "CallSync"
        const val LOG_FILE_NAME = "Call Backup Sync Log.txt"
    }
}

/** Scans the selected SAF folder and queues new or changed audio files. */
class RecordingScanWorker(appContext: Context, params: WorkerParameters) :
    BaseSyncWorker(appContext, params, SyncArea.RECORDINGS) {

    override suspend fun sync(prefs: SyncPreferences): Result =
        when (val state = container.safFolderManager.inspectFolder(prefs.safTreeUri)) {
            SafFolderState.NotSelected -> Result.success()
            is SafFolderState.RevokedOrMissing -> fail(SyncFailureKind.SAF_ACCESS_LOST)
            is SafFolderState.Accessible -> {
                container.recordingBackupUseCase.scanAndQueue(prefs)
                Result.success()
            }
        }
}

/** Uploads queued recordings to Drive, verifies them, then applies the opt-in deletion rule. */
class DriveUploadWorker(appContext: Context, params: WorkerParameters) :
    BaseSyncWorker(appContext, params, SyncArea.RECORDINGS) {

    override suspend fun sync(prefs: SyncPreferences): Result {
        if (prefs.googleAccountEmail.isNullOrBlank() || prefs.driveFolderId.isNullOrBlank()) {
            return Result.success()
        }
        when (container.safFolderManager.inspectFolder(prefs.safTreeUri)) {
            SafFolderState.NotSelected -> return Result.success()
            is SafFolderState.RevokedOrMissing -> return fail(SyncFailureKind.SAF_ACCESS_LOST)
            is SafFolderState.Accessible -> Unit
        }

        val summary = container.recordingBackupUseCase.runBackup(
            preferences = prefs,
            // The setting can only be turned on through the explicit consent dialog.
            hasExplicitDeletionConsent = prefs.deleteLocalAfterVerifiedUpload,
            scanFirst = inputData.getBoolean(KEY_SCAN_FIRST, true),
        )
        return handleFailures(summary.errors)
    }

    companion object {
        const val KEY_SCAN_FIRST = "scan_first"
    }
}

/** Copies permitted call-log entries into the local PENDING queue. Needs no network. */
class CallLogReadWorker(appContext: Context, params: WorkerParameters) :
    BaseSyncWorker(appContext, params, SyncArea.CALL_LOG) {

    override suspend fun sync(prefs: SyncPreferences): Result =
        when (container.callLogCollectionUseCase.collect()) {
            // Still succeeds, so the chained export can send calls already queued earlier.
            CallCollectionResult.PermissionDenied -> {
                handleFailures(listOf(CallLogPermissionException()))
                Result.success()
            }
            is CallCollectionResult.Success -> Result.success()
        }
}

/** Exports PENDING call entries to monthly tabs, then schedules the yearly summary refresh. */
class SheetsExportWorker(appContext: Context, params: WorkerParameters) :
    BaseSyncWorker(appContext, params, SyncArea.CALL_LOG) {

    override suspend fun sync(prefs: SyncPreferences): Result {
        if (prefs.googleAccountEmail.isNullOrBlank() || prefs.spreadsheetId.isNullOrBlank()) {
            return Result.success()
        }
        val summary = container.callLogExportUseCase.exportPending(prefs)
        if (summary.affectedYears.isNotEmpty()) {
            YearSummaryWorker.enqueue(applicationContext, summary.affectedYears)
        }
        return handleFailures(summary.errors)
    }
}

/** Records the device location on the location timer; needs no network. */
class LocationSampleWorker(appContext: Context, params: WorkerParameters) :
    BaseSyncWorker(appContext, params, SyncArea.LOCATION) {

    override suspend fun sync(prefs: SyncPreferences): Result {
        if (!prefs.locationTrackingEnabled) return Result.success()
        if (!container.permissionChecker.currentStatus().locationReady) return Result.success()
        container.locationTracker.recordNow()
        return Result.success()
    }
}

/** Uploads pending location samples to the per-year `Location Log` spreadsheet. */
class LocationExportWorker(appContext: Context, params: WorkerParameters) :
    BaseSyncWorker(appContext, params, SyncArea.LOCATION) {

    override suspend fun sync(prefs: SyncPreferences): Result {
        if (prefs.googleAccountEmail.isNullOrBlank() || prefs.spreadsheetId.isNullOrBlank()) {
            return Result.success()
        }
        val summary = container.locationExportUseCase.exportPending(prefs)
        return handleFailures(summary.errors)
    }
}

/** Recomputes `YYYY Summary` tabs from the spreadsheet's monthly tabs. */
class YearSummaryWorker(appContext: Context, params: WorkerParameters) :
    BaseSyncWorker(appContext, params, SyncArea.CALL_LOG) {

    override suspend fun sync(prefs: SyncPreferences): Result {
        if (prefs.googleAccountEmail.isNullOrBlank() || prefs.spreadsheetId.isNullOrBlank()) {
            return Result.success()
        }
        val years = inputData.getIntArray(KEY_YEARS)?.toList()?.takeIf { it.isNotEmpty() }
            ?: listOf(LocalDate.now().year)
        val result = container.callLogExportUseCase.refreshYearSummaries(prefs, years)
        return handleFailures(result.errors)
    }

    companion object {
        private const val KEY_YEARS = "years"
        const val UNIQUE_NAME = "unique_year_summary"

        fun enqueue(context: Context, years: List<Int>) {
            val request = OneTimeWorkRequestBuilder<YearSummaryWorker>()
                .addTag(SyncWorkScheduler.TAG_SYNC)
                .setInputData(workDataOf(KEY_YEARS to years.toIntArray()))
                .setConstraints(SyncWorkScheduler.networkOnlyConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, SyncWorkScheduler.INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
            // APPEND_OR_REPLACE queues behind a running refresh instead of overlapping with it.
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
