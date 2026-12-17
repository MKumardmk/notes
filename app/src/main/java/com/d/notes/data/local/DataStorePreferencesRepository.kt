package com.d.notes.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.d.notes.domain.model.NumberMaskingPolicy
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
            mutablePrefs[Keys.REQUIRE_CHARGING_SYNC] = updated.requireChargingForSync
            mutablePrefs[Keys.SYNC_FREQUENCY] = updated.syncFrequency.name
            mutablePrefs[Keys.NUMBER_MASKING_POLICY] = updated.numberMaskingPolicy.name
            if (updated.lastSuccessfulSyncEpochMs != null) {
                mutablePrefs[Keys.LAST_SUCCESSFUL_SYNC_MS] = updated.lastSuccessfulSyncEpochMs
            } else {
                mutablePrefs.remove(Keys.LAST_SUCCESSFUL_SYNC_MS)
            }
            setOrRemove(mutablePrefs, Keys.LAST_SYNC_ERROR, updated.lastSyncError)
        }
    }

    internal fun mapPreferences(prefs: Preferences): SyncPreferences {
        val frequency = prefs[Keys.SYNC_FREQUENCY]
            ?.let { raw -> SyncFrequency.entries.firstOrNull { it.name == raw } }
            ?: SyncFrequency.EVERY_24_HOURS
        val maskingPolicy = prefs[Keys.NUMBER_MASKING_POLICY]
            ?.let { raw -> NumberMaskingPolicy.entries.firstOrNull { it.name == raw } }
            ?: NumberMaskingPolicy.NONE

        return SyncPreferences(
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            safTreeUri = prefs[Keys.SAF_TREE_URI],
            googleAccountEmail = prefs[Keys.GOOGLE_ACCOUNT_EMAIL],
            driveFolderId = prefs[Keys.DRIVE_FOLDER_ID],
            spreadsheetId = prefs[Keys.SPREADSHEET_ID],
            deleteLocalAfterVerifiedUpload = prefs[Keys.DELETE_LOCAL_AFTER_VERIFIED] ?: true,
            wifiOnlyForRecordings = prefs[Keys.WIFI_ONLY_RECORDINGS] ?: false,
            requireChargingForSync = prefs[Keys.REQUIRE_CHARGING_SYNC] ?: false,
            syncFrequency = frequency,
            numberMaskingPolicy = maskingPolicy,
            lastSuccessfulSyncEpochMs = prefs[Keys.LAST_SUCCESSFUL_SYNC_MS],
            lastSyncError = prefs[Keys.LAST_SYNC_ERROR],
        )
    }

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
        val SYNC_FREQUENCY = stringPreferencesKey("sync_frequency")
        val NUMBER_MASKING_POLICY = stringPreferencesKey("number_masking_policy")
        val LAST_SUCCESSFUL_SYNC_MS = longPreferencesKey("last_successful_sync_ms")
        val LAST_SYNC_ERROR = stringPreferencesKey("last_sync_error")
    }
}
