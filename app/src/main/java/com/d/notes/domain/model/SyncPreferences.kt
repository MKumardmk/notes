package com.d.notes.domain.model

/**
 * Background sync cadence for WorkManager scheduling.
 *
 * [intervalMinutes] is null for MANUAL. 15 minutes is WorkManager's smallest periodic interval,
 * giving at most 96 syncs a day — well within the Sheets API's per-minute quota.
 */
enum class SyncFrequency(val intervalMinutes: Long?) {
    MANUAL(null),
    EVERY_15_MINUTES(15L),
    EVERY_1_HOUR(60L),
    EVERY_6_HOURS(6L * 60),
    EVERY_12_HOURS(12L * 60),
    EVERY_24_HOURS(24L * 60),
}

/**
 * User-configured sync, privacy, and cloud destination settings.
 *
 * Local deletion defaults to OFF (`false`) and requires explicit consent plus remote verification.
 */
data class SyncPreferences(
    val onboardingCompleted: Boolean = false,
    val safTreeUri: String? = null,
    val googleAccountEmail: String? = null,
    val driveFolderId: String? = null,
    val spreadsheetId: String? = null,
    val deleteLocalAfterVerifiedUpload: Boolean = true,
    val wifiOnlyForRecordings: Boolean = false,
    /** Applies to recordings only: call history is tiny and never waits for a charger. */
    val requireChargingForRecordings: Boolean = false,
    val recordingSyncFrequency: SyncFrequency = SyncFrequency.EVERY_24_HOURS,
    val callLogSyncFrequency: SyncFrequency = SyncFrequency.EVERY_24_HOURS,
    /** Export call history shortly after each call ends, in addition to [callLogSyncFrequency]. */
    val syncAfterEachCall: Boolean = false,
    /** Record the device location on a timer and export it to the separate `Location Log YYYY` file. */
    val locationTrackingEnabled: Boolean = false,
    val locationSyncFrequency: SyncFrequency = SyncFrequency.EVERY_1_HOUR,
    /** Continuously listen to the mic and auto-record in-person conversations when speech is heard. */
    val conversationRecordingEnabled: Boolean = false,
    /** Silence gap (seconds) that ends one conversation recording and starts the next file. */
    val conversationSilenceSeconds: Int = 20,
    val lastSuccessfulSyncEpochMs: Long? = null,
    val lastSyncError: String? = null,
)
