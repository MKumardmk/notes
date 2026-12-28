package com.d.notes.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.d.notes.domain.model.SyncFrequency
import com.d.notes.domain.model.SyncPreferences
import com.d.notes.domain.repository.PreferencesRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.syncPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "sync_preferences",
)

/** DataStore-backed implementation of [PreferencesRepository]. */
class DataStorePreferencesRepository(
    private val context: Context,
) : PreferencesRepository {

    override val preferences: Flow<SyncPreferences> = context.syncPreferencesDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs -> mapPreferences(prefs) }

    override suspend fun updatePreferences(transform: (SyncPreferences) -> SyncPreferences) {
        context.syncPreferencesDataStore.edit { mutablePrefs ->
            val current = mapPreferences(mutablePrefs)
            val updated = transform(current)

            mutablePrefs[Keys.ONBOARDING_COMPLETED] = updated.onboardingCompleted
            setOrRemove(mutablePrefs, Keys.SAF_TREE_URI, updated.safTreeUri)
            setOrRemove(mutablePrefs, Keys.GOOGLE_ACCOUNT_EMAIL, updated.googleAccountEmail)
            setOrRemove(mutablePrefs, Keys.DRIVE_FOLDER_ID, updated.driveFolderId)
            setOrRemove(mutablePrefs, Keys.SPREADSHEET_ID, updated.spreadsheetId)
            mutablePrefs[Keys.DELETE_LOCAL_AFTER_VERIFIED] = updated.deleteLocalAfterVerifiedUpload
            mutablePrefs[Keys.WIFI_ONLY_RECORDINGS] = updated.wifiOnlyForRecordings
            mutablePrefs[Keys.REQUIRE_CHARGING_SYNC] = updated.requireChargingForRecordings
            mutablePrefs[Keys.RECORDING_SYNC_FREQUENCY] = updated.recordingSyncFrequency.name
            mutablePrefs[Keys.CALL_LOG_SYNC_FREQUENCY] = updated.callLogSyncFrequency.name
            mutablePrefs[Keys.SYNC_AFTER_EACH_CALL] = updated.syncAfterEachCall
            mutablePrefs[Keys.LOCATION_TRACKING_ENABLED] = updated.locationTrackingEnabled
            mutablePrefs[Keys.LOCATION_SYNC_FREQUENCY] = updated.locationSyncFrequency.name
            mutablePrefs[Keys.CONVERSATION_RECORDING_ENABLED] = updated.conversationRecordingEnabled
            mutablePrefs[Keys.CONVERSATION_SILENCE_SECONDS] = updated.conversationSilenceSeconds
            if (updated.lastSuccessfulSyncEpochMs != null) {
                mutablePrefs[Keys.LAST_SUCCESSFUL_SYNC_MS] = updated.lastSuccessfulSyncEpochMs
            } else {
                mutablePrefs.remove(Keys.LAST_SUCCESSFUL_SYNC_MS)
            }
            setOrRemove(mutablePrefs, Keys.LAST_SYNC_ERROR, updated.lastSyncError)
        }
    }

    internal fun mapPreferences(prefs: Preferences): SyncPreferences {
        val recordingFrequency = frequencyOf(prefs[Keys.RECORDING_SYNC_FREQUENCY]) ?: SyncFrequency.EVERY_24_HOURS
        // Older versions had one frequency for everything: keep it until call history gets its own.
        val callLogFrequency = frequencyOf(prefs[Keys.CALL_LOG_SYNC_FREQUENCY]) ?: recordingFrequency

        return SyncPreferences(
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            safTreeUri = prefs[Keys.SAF_TREE_URI],
            googleAccountEmail = prefs[Keys.GOOGLE_ACCOUNT_EMAIL],
            driveFolderId = prefs[Keys.DRIVE_FOLDER_ID],
            spreadsheetId = prefs[Keys.SPREADSHEET_ID],
            deleteLocalAfterVerifiedUpload = prefs[Keys.DELETE_LOCAL_AFTER_VERIFIED] ?: true,
            wifiOnlyForRecordings = prefs[Keys.WIFI_ONLY_RECORDINGS] ?: false,
            requireChargingForRecordings = prefs[Keys.REQUIRE_CHARGING_SYNC] ?: false,
            locationTrackingEnabled = prefs[Keys.LOCATION_TRACKING_ENABLED] ?: false,
            locationSyncFrequency = frequencyOf(prefs[Keys.LOCATION_SYNC_FREQUENCY]) ?: SyncFrequency.EVERY_1_HOUR,
            conversationRecordingEnabled = prefs[Keys.CONVERSATION_RECORDING_ENABLED] ?: false,
            conversationSilenceSeconds = prefs[Keys.CONVERSATION_SILENCE_SECONDS] ?: 20,
            recordingSyncFrequency = recordingFrequency,
            callLogSyncFrequency = callLogFrequency,
            syncAfterEachCall = prefs[Keys.SYNC_AFTER_EACH_CALL] ?: false,
            lastSuccessfulSyncEpochMs = prefs[Keys.LAST_SUCCESSFUL_SYNC_MS],
            lastSyncError = prefs[Keys.LAST_SYNC_ERROR],
        )
    }

    private fun frequencyOf(raw: String?): SyncFrequency? = SyncFrequency.entries.firstOrNull { it.name == raw }

    private fun setOrRemove(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        key: Preferences.Key<String>,
        value: String?,
    ) {
        if (value.isNullOrBlank()) {
            prefs.remove(key)
        } else {
            prefs[key] = value
        }
    }

    private object Keys {
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val SAF_TREE_URI = stringPreferencesKey("saf_tree_uri")
        val GOOGLE_ACCOUNT_EMAIL = stringPreferencesKey("google_account_email")
        val DRIVE_FOLDER_ID = stringPreferencesKey("drive_folder_id")
        val SPREADSHEET_ID = stringPreferencesKey("spreadsheet_id")
        val DELETE_LOCAL_AFTER_VERIFIED = booleanPreferencesKey("delete_local_after_verified")
        val WIFI_ONLY_RECORDINGS = booleanPreferencesKey("wifi_only_recordings")
        val REQUIRE_CHARGING_SYNC = booleanPreferencesKey("require_charging_sync")
        val RECORDING_SYNC_FREQUENCY = stringPreferencesKey("sync_frequency")
        val CALL_LOG_SYNC_FREQUENCY = stringPreferencesKey("call_log_sync_frequency")
        val SYNC_AFTER_EACH_CALL = booleanPreferencesKey("sync_after_each_call")
        val LOCATION_TRACKING_ENABLED = booleanPreferencesKey("location_tracking_enabled")
        val LOCATION_SYNC_FREQUENCY = stringPreferencesKey("location_sync_frequency")
        val CONVERSATION_RECORDING_ENABLED = booleanPreferencesKey("conversation_recording_enabled")
        val CONVERSATION_SILENCE_SECONDS = intPreferencesKey("conversation_silence_seconds")
        val LAST_SUCCESSFUL_SYNC_MS = longPreferencesKey("last_successful_sync_ms")
        val LAST_SYNC_ERROR = stringPreferencesKey("last_sync_error")
    }
}
