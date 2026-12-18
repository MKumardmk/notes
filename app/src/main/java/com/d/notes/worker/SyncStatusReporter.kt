package com.d.notes.worker

import com.d.notes.domain.repository.PreferencesRepository

/** Which part of the sync a status update belongs to. */
enum class SyncArea(val label: String) {
    RECORDINGS("Recordings"),
    CALL_LOG("Call log"),
    LOCATION("Location"),
}

/**
 * Records sync outcomes in preferences for the dashboard. The app posts no notifications;
 * problems that need the user (reconnect, re-select folder, grant permission) show on the dashboard.
 * Text never contains phone numbers.
 */
class SyncStatusReporter(
    private val preferencesRepository: PreferencesRepository,
) {
    suspend fun reportSuccess(area: SyncArea) {
        preferencesRepository.updatePreferences { prefs ->
            prefs.copy(
                lastSuccessfulSyncEpochMs = System.currentTimeMillis(),
                // Only clear an error that this area reported; another area's error stays visible.
                lastSyncError = prefs.lastSyncError?.takeUnless { it.startsWith(prefixFor(area)) },
            )
        }
    }

    suspend fun reportFailure(area: SyncArea, kind: SyncFailureKind) {
        val message = NotificationTextSanitizer.sanitize(prefixFor(area) + SyncErrorClassifier.userActionMessage(kind))
        preferencesRepository.updatePreferences { it.copy(lastSyncError = message) }
    }

    private fun prefixFor(area: SyncArea) = "${area.label}: "
}
