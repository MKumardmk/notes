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
    const val UNIQUE_AFTER_CALL_SYNC = "unique_after_call_sync"
    const val UNIQUE_PERIODIC_SYNC = "unique_periodic_sync"
    const val UNIQUE_PERIODIC_CALL_COLLECT = "unique_periodic_call_collect"
    const val UNIQUE_PERIODIC_SHEETS_SYNC = "unique_periodic_sheets_sync"
    const val UNIQUE_LOCATION_SYNC = "unique_location_sync"
    const val UNIQUE_PERIODIC_LOCATION_SAMPLE = "unique_periodic_location_sample"
    const val UNIQUE_PERIODIC_LOCATION_EXPORT = "unique_periodic_location_export"
    const val INITIAL_BACKOFF_SECONDS = 30L

    /** Android writes the call-log entry shortly after the call ends. */
    private const val AFTER_CALL_DELAY_SECONDS = 10L

    /** Tag on every request, so all sync work can be cancelled at once. */
    const val TAG_SYNC = "call_utility_sync"

    fun buildRecordingConstraints(preferences: SyncPreferences): Constraints {
        return Constraints.Builder()
            .setRequiredNetworkType(
                if (preferences.wifiOnlyForRecordings) NetworkType.UNMETERED else NetworkType.CONNECTED,
            )
            .setRequiresCharging(preferences.requireChargingForRecordings)
            .build()
    }

    fun networkOnlyConstraints(): Constraints =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Runs both the recording backup and the call-history export now. */
    fun enqueueOneTimeSync(context: Context, preferences: SyncPreferences) {
        enqueueRecordingSync(context, preferences)
        enqueueCallLogSync(context)
    }

    /** Records the location now and uploads pending location samples. */
    fun enqueueLocationSync(context: Context) {
        val sampleRequest = OneTimeWorkRequestBuilder<LocationSampleWorker>()
            .addTag(TAG_SYNC)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        val exportRequest = OneTimeWorkRequestBuilder<LocationExportWorker>()
            .addTag(TAG_SYNC)
            .setConstraints(networkOnlyConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context)
            .beginUniqueWork(UNIQUE_LOCATION_SYNC, ExistingWorkPolicy.REPLACE, sampleRequest)
            .then(exportRequest)
            .enqueue()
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
    fun enqueueCallLogSync(context: Context) = enqueueCallLogChain(context, UNIQUE_CALL_LOG_SYNC, delaySeconds = 0L)

    /**
     * Exports call history shortly after a call ends. Android may announce one call end twice and
     * calls can follow each other quickly; each announcement restarts the wait, so they share one sync.
     */
    fun enqueueAfterCallSync(context: Context) =
        enqueueCallLogChain(context, UNIQUE_AFTER_CALL_SYNC, AFTER_CALL_DELAY_SECONDS)

    private fun enqueueCallLogChain(context: Context, uniqueName: String, delaySeconds: Long) {
        // The yearly summary is enqueued by SheetsExportWorker for the years it touched.
        val readCallsRequest = OneTimeWorkRequestBuilder<CallLogReadWorker>()
            .addTag(TAG_SYNC)
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        val exportSheetsRequest = OneTimeWorkRequestBuilder<SheetsExportWorker>()
            .addTag(TAG_SYNC)
            .setConstraints(networkOnlyConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(context)
            .beginUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, readCallsRequest)
            .then(exportSheetsRequest)
            .enqueue()
    }

    /** Applies the call-history, recording and location schedules, which are independent. */
    fun schedulePeriodicSync(context: Context, preferences: SyncPreferences) {
        schedulePeriodicCallLogSync(context, preferences)
        schedulePeriodicRecordingSync(context, preferences)
        schedulePeriodicLocationSync(context, preferences)
    }

    private fun schedulePeriodicLocationSync(context: Context, preferences: SyncPreferences) {
        val workManager = WorkManager.getInstance(context)
        val intervalMillis = periodicIntervalMillis(preferences.locationSyncFrequency)
        if (!preferences.locationTrackingEnabled || intervalMillis == null) {
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_LOCATION_SAMPLE)
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_LOCATION_EXPORT)
            return
        }

        // Recording the location needs no network, so a fix taken offline is uploaded once online.
        val periodicSample = PeriodicWorkRequestBuilder<LocationSampleWorker>(intervalMillis, TimeUnit.MILLISECONDS)
            .addTag(TAG_SYNC)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        val periodicExport = PeriodicWorkRequestBuilder<LocationExportWorker>(intervalMillis, TimeUnit.MILLISECONDS)
            .addTag(TAG_SYNC)
            .setConstraints(networkOnlyConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_LOCATION_SAMPLE, ExistingPeriodicWorkPolicy.UPDATE, periodicSample)
        workManager.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_LOCATION_EXPORT, ExistingPeriodicWorkPolicy.UPDATE, periodicExport)
    }

    private fun schedulePeriodicCallLogSync(context: Context, preferences: SyncPreferences) {
        val workManager = WorkManager.getInstance(context)
        val intervalMillis = periodicIntervalMillis(preferences.callLogSyncFrequency)
        if (intervalMillis == null) {
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_CALL_COLLECT)
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_SHEETS_SYNC)
            return
        }

        // 1. Offline-capable call-log collection (no network constraint so calls made offline are queued).
        val periodicCallCollect = PeriodicWorkRequestBuilder<CallLogReadWorker>(intervalMillis, TimeUnit.MILLISECONDS)
            .addTag(TAG_SYNC)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

        // 2. Network-constrained Sheets export; it enqueues the yearly summary refresh itself.
        val periodicSheetsExport = PeriodicWorkRequestBuilder<SheetsExportWorker>(intervalMillis, TimeUnit.MILLISECONDS)
            .addTag(TAG_SYNC)
            .setConstraints(networkOnlyConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

        workManager.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_CALL_COLLECT, ExistingPeriodicWorkPolicy.UPDATE, periodicCallCollect)
        workManager.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_SHEETS_SYNC, ExistingPeriodicWorkPolicy.UPDATE, periodicSheetsExport)
    }

    private fun schedulePeriodicRecordingSync(context: Context, preferences: SyncPreferences) {
        val workManager = WorkManager.getInstance(context)
        val intervalMillis = periodicIntervalMillis(preferences.recordingSyncFrequency)
        if (intervalMillis == null) {
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_SYNC)
            return
        }

        // Folder scan + Drive backup with Wi-Fi / charging preferences.
        val periodicDriveUpload = PeriodicWorkRequestBuilder<DriveUploadWorker>(intervalMillis, TimeUnit.MILLISECONDS)
            .addTag(TAG_SYNC)
            .setInputData(workDataOf(DriveUploadWorker.KEY_SCAN_FIRST to true))
            .setConstraints(buildRecordingConstraints(preferences))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

        workManager.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_SYNC, ExistingPeriodicWorkPolicy.UPDATE, periodicDriveUpload)
    }

    /** Null for [SyncFrequency.MANUAL]: no periodic work. */
    private fun periodicIntervalMillis(frequency: SyncFrequency): Long? =
        frequency.intervalMinutes?.let {
            TimeUnit.MINUTES.toMillis(it).coerceAtLeast(PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS)
        }

    /** Stops every scheduled and running sync job (used when the user clears local data). */
    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).cancelAllWorkByTag(TAG_SYNC)
    }
}
