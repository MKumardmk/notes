package com.d.notes.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.d.notes.domain.model.SyncFrequency
import com.d.notes.domain.model.SyncPreferences
import java.util.concurrent.TimeUnit

/** Builds constraints and schedules unique, retryable WorkManager sync chains. */
object SyncWorkScheduler {

    const val UNIQUE_RECORDING_SYNC = "unique_recording_sync"
    const val UNIQUE_CALL_LOG_SYNC = "unique_call_log_sync"
    const val UNIQUE_PERIODIC_SYNC = "unique_periodic_sync"
    const val UNIQUE_PERIODIC_CALL_COLLECT = "unique_periodic_call_collect"
    const val UNIQUE_PERIODIC_SHEETS_SYNC = "unique_periodic_sheets_sync"
    const val INITIAL_BACKOFF_SECONDS = 30L

    /** Tag on every request, so all sync work can be cancelled at once. */
    const val TAG_SYNC = "call_utility_sync"

    fun buildRecordingConstraints(preferences: SyncPreferences): Constraints {
        return Constraints.Builder()
            .setRequiredNetworkType(
                if (preferences.wifiOnlyForRecordings) NetworkType.UNMETERED else NetworkType.CONNECTED,
            )
            .setRequiresCharging(preferences.requireChargingForSync)
            .build()
    }

    fun buildMetadataConstraints(preferences: SyncPreferences): Constraints {
        return Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresCharging(preferences.requireChargingForSync)
            .build()
    }

    fun networkOnlyConstraints(): Constraints =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Runs both the recording backup and the call-history export now. */
    fun enqueueOneTimeSync(context: Context, preferences: SyncPreferences) {
        enqueueRecordingSync(context, preferences)
        enqueueCallLogSync(context, preferences)
    }

    /** Scans the folder and uploads recordings (with duplicate-skip and verified-delete) now. */
    fun enqueueRecordingSync(context: Context, preferences: SyncPreferences) {
        val scanRequest = OneTimeWorkRequestBuilder<RecordingScanWorker>()
            .addTag(TAG_SYNC)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        val uploadRequest = OneTimeWorkRequestBuilder<DriveUploadWorker>()
            .addTag(TAG_SYNC)
            .setInputData(workDataOf(DriveUploadWorker.KEY_SCAN_FIRST to false))
            .setConstraints(buildRecordingConstraints(preferences))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

        // REPLACE (not KEEP): a manual sync rebuilds the chain with the current network
        // settings, so a previous upload parked on an unmet constraint never blocks future syncs.
        WorkManager.getInstance(context)
            .beginUniqueWork(UNIQUE_RECORDING_SYNC, ExistingWorkPolicy.REPLACE, scanRequest)
            .then(uploadRequest)
            .enqueue()
    }

    /** Reads new call-log entries and exports them to Sheets now (deduped by stable key). */
    fun enqueueCallLogSync(context: Context, preferences: SyncPreferences) {
        // The yearly summary is enqueued by SheetsExportWorker for the years it touched.
        val readCallsRequest = OneTimeWorkRequestBuilder<CallLogReadWorker>()
            .addTag(TAG_SYNC)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        val exportSheetsRequest = OneTimeWorkRequestBuilder<SheetsExportWorker>()
            .addTag(TAG_SYNC)
            .setConstraints(buildMetadataConstraints(preferences))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context)
            .beginUniqueWork(UNIQUE_CALL_LOG_SYNC, ExistingWorkPolicy.REPLACE, readCallsRequest)
            .then(exportSheetsRequest)
            .enqueue()
    }

    fun schedulePeriodicSync(context: Context, preferences: SyncPreferences) {
        val workManager = WorkManager.getInstance(context)
        val intervalHours = preferences.syncFrequency.intervalHours
        if (preferences.syncFrequency == SyncFrequency.MANUAL || intervalHours == null) {
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_SYNC)
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_CALL_COLLECT)
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_SHEETS_SYNC)
            return
        }

        val intervalMillis = TimeUnit.HOURS.toMillis(intervalHours)
            .coerceAtLeast(PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS)

        // 1. Offline-capable call-log collection (no network constraint so calls made offline are queued).
        val periodicCallCollect = PeriodicWorkRequestBuilder<CallLogReadWorker>(intervalMillis, TimeUnit.MILLISECONDS)
            .addTag(TAG_SYNC)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

        // 2. Network-constrained Sheets export; it enqueues the yearly summary refresh itself.
        val periodicSheetsExport = PeriodicWorkRequestBuilder<SheetsExportWorker>(intervalMillis, TimeUnit.MILLISECONDS)
            .addTag(TAG_SYNC)
            .setConstraints(buildMetadataConstraints(preferences))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

        // 3. Folder scan + Drive backup with Wi-Fi / charging preferences.
        val periodicDriveUpload = PeriodicWorkRequestBuilder<DriveUploadWorker>(intervalMillis, TimeUnit.MILLISECONDS)
            .addTag(TAG_SYNC)
            .setInputData(workDataOf(DriveUploadWorker.KEY_SCAN_FIRST to true))
            .setConstraints(buildRecordingConstraints(preferences))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

        workManager.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_CALL_COLLECT, ExistingPeriodicWorkPolicy.UPDATE, periodicCallCollect)
        workManager.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_SHEETS_SYNC, ExistingPeriodicWorkPolicy.UPDATE, periodicSheetsExport)
        workManager.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_SYNC, ExistingPeriodicWorkPolicy.UPDATE, periodicDriveUpload)
    }

    /** Stops every scheduled and running sync job (used when the user clears local data). */
    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).cancelAllWorkByTag(TAG_SYNC)
    }
}
