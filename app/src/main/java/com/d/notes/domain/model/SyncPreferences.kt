package com.d.notes.domain.model

/** Controls how phone numbers are formatted before exporting to Google Sheets. */
enum class NumberMaskingPolicy {
    NONE,
    LAST_4,
    MASK_MIDDLE,
    OMIT,
}

/** Background sync cadence for WorkManager scheduling. */
enum class SyncFrequency(val intervalHours: Long?) {
    MANUAL(null),
    EVERY_1_HOUR(1L),
    EVERY_6_HOURS(6L),
    EVERY_12_HOURS(12L),
    EVERY_24_HOURS(24L),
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
    val requireChargingForSync: Boolean = false,
    val syncFrequency: SyncFrequency = SyncFrequency.EVERY_24_HOURS,
    val numberMaskingPolicy: NumberMaskingPolicy = NumberMaskingPolicy.NONE,
    val lastSuccessfulSyncEpochMs: Long? = null,
    val lastSyncError: String? = null,
)
