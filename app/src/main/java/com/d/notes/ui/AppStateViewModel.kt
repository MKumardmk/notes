package com.d.notes.ui

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.d.notes.AppContainer
import com.d.notes.data.cloud.AuthorizationOutcome
import com.d.notes.data.local.SafFolderState
import com.d.notes.domain.model.RecordingState
import com.d.notes.domain.model.SyncFrequency
import com.d.notes.domain.model.SyncPreferences
import com.d.notes.security.AppPermissionsState
import com.d.notes.data.local.ConversationRecordingService
import com.d.notes.data.local.ConversationRecordingStatus
import com.d.notes.worker.SyncWorkScheduler
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The Google account chosen through Google sign-in (never typed by hand). */
sealed interface GoogleAccountState {
    data object NotConnected : GoogleAccountState
    data class Connected(val email: String) : GoogleAccountState
}

/** Progress of connecting the account and creating the Drive folder / spreadsheet. */
data class AccountSetupState(
    val inProgress: Boolean = false,
    val error: String? = null,
)

/** Queue sizes shown on the dashboard. */
data class QueueCounts(
    val recordingsPending: Int = 0,
    val recordingsBackedUp: Int = 0,
    val recordingsFailed: Int = 0,
    val callsPending: Int = 0,
)

/** Combined UI state for onboarding, dashboard, and settings screens. */
data class AppUiState(
    val isLoaded: Boolean = false,
    val preferences: SyncPreferences = SyncPreferences(),
    val folderState: SafFolderState = SafFolderState.NotSelected,
    val permissionsState: AppPermissionsState = AppPermissionsState(callLogGranted = false),
    val accountState: GoogleAccountState = GoogleAccountState.NotConnected,
    val accountSetup: AccountSetupState = AccountSetupState(),
    val queueCounts: QueueCounts = QueueCounts(),
    val conversationStatus: ConversationRecordingStatus.State = ConversationRecordingStatus.State(),
)

class AppStateViewModel(application: Application) : AndroidViewModel(application) {

    private val container = AppContainer.get(application)
    private val preferencesRepository = container.preferencesRepository
    private val safFolderManager = container.safFolderManager
    private val permissionChecker = container.permissionChecker

    private val permissionsFlow = MutableStateFlow(permissionChecker.currentStatus())
    private val folderRefreshTick = MutableStateFlow(0)
    private val accountSetup = MutableStateFlow(AccountSetupState())

    private val _consentRequest = MutableStateFlow<PendingIntent?>(null)

    /** Google consent screen the UI must launch; cleared by [onConsentLaunched]. */
    val consentRequest: StateFlow<PendingIntent?> = _consentRequest.asStateFlow()

    private val queueCounts = combine(
        container.recordingRepository.observeRecordings(),
        container.callLogRepository.observePendingCount(),
    ) { recordings, callsPending ->
        QueueCounts(
            recordingsPending = recordings.count {
                it.state == RecordingState.QUEUED || it.state == RecordingState.UPLOADING ||
                    it.state == RecordingState.UPLOADED_UNVERIFIED || it.state == RecordingState.DISCOVERED
            },
            recordingsBackedUp = recordings.count {
                it.state == RecordingState.VERIFIED || it.state == RecordingState.DELETED_LOCALLY
            },
            recordingsFailed = recordings.count { it.state == RecordingState.FAILED },
            callsPending = callsPending,
        )
    }

    init {
        viewModelScope.launch {
            val prefs = preferencesRepository.preferences.first()
            if (prefs.onboardingCompleted) {
                SyncWorkScheduler.schedulePeriodicSync(getApplication(), prefs)
            }
            if (prefs.conversationRecordingEnabled && permissionChecker.currentStatus().microphoneGranted) {
                ConversationRecordingService.start(getApplication())
            }
        }
    }

    val uiState: StateFlow<AppUiState> = combine(
        preferencesRepository.preferences,
        permissionsFlow,
        folderRefreshTick,
        accountSetup,
        queueCounts,
    ) { prefs, permissions, _, setup, counts ->
        AppUiState(
            isLoaded = true,
            preferences = prefs,
            folderState = safFolderManager.inspectFolder(prefs.safTreeUri),
            permissionsState = permissions,
            accountState = prefs.googleAccountEmail
                ?.takeIf { it.isNotBlank() }
                ?.let { GoogleAccountState.Connected(it) }
                ?: GoogleAccountState.NotConnected,
            accountSetup = setup,
            queueCounts = counts,
        )
    }.combine(ConversationRecordingStatus.state) { ui, conv ->
        ui.copy(conversationStatus = conv)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppUiState(),
    )

    fun refreshSystemState() {
        permissionsFlow.value = permissionChecker.currentStatus()
        folderRefreshTick.value += 1
    }

    fun onFolderPicked(uri: Uri) {
        viewModelScope.launch {
            val previousUri = preferencesRepository.preferences.first().safTreeUri
            // Always ask for write access too, so turning on deletion later works without re-picking.
            val newState = safFolderManager.persistFolderAccess(uri = uri, requestWriteAccess = true)
            if (newState is SafFolderState.Accessible) {
                if (previousUri != null && previousUri != uri.toString()) {
                    safFolderManager.releaseFolderAccess(previousUri)
                }
                preferencesRepository.updatePreferences { it.copy(safTreeUri = newState.treeUri) }
            }
            folderRefreshTick.value += 1
        }
    }

    fun clearSelectedFolder() {
        viewModelScope.launch {
            val currentUri = preferencesRepository.preferences.first().safTreeUri
            safFolderManager.releaseFolderAccess(currentUri)
            preferencesRepository.updatePreferences { it.copy(safTreeUri = null) }
            folderRefreshTick.value += 1
        }
    }

    /** Starts Google sign-in / authorization for Drive and Sheets. */
    fun connectGoogleAccount() {
        if (accountSetup.value.inProgress) return
        accountSetup.value = AccountSetupState(inProgress = true)
        viewModelScope.launch {
            runCatching { container.authManager.authorize(accountEmail = null) }
                .onSuccess { handleAuthorization(it) }
                .onFailure { failSetup(describeSignInError(it)) }
        }
    }

    fun onConsentLaunched() {
        _consentRequest.value = null
    }

    /** Called with the result of the Google consent screen. */
    fun onConsentResult(resultOk: Boolean, data: Intent?) {
        if (!resultOk && data == null) {
            failSetup("Google sign-in was cancelled.")
            return
        }
        viewModelScope.launch {
            // Even a non-OK result can carry Google's real error (e.g. an unregistered OAuth client).
            runCatching { container.authManager.outcomeFromConsentIntent(data) }
                .onSuccess { handleAuthorization(it) }
                .onFailure { failSetup(describeSignInError(it)) }
        }
    }

    private fun describeSignInError(error: Throwable): String {
        val status = (error as? ApiException)?.statusCode
        return when (status) {
            CommonStatusCodes.DEVELOPER_ERROR ->
                "Google sign-in failed (code 10): this app isn't registered in Google Cloud. " +
                    "Create an Android OAuth client for package com.d.notes with this build's SHA-1."
            CommonStatusCodes.CANCELED, 12501 -> "Google sign-in was cancelled."
            CommonStatusCodes.NETWORK_ERROR -> "Google sign-in failed: no internet connection."
            null -> "Google sign-in failed: ${error.message}"
            else -> "Google sign-in failed (code $status): ${CommonStatusCodes.getStatusCodeString(status)}"
        }
    }

    /** Re-runs Drive folder / spreadsheet setup for the connected account. */
    fun retryDestinationSetup() {
        if (accountSetup.value.inProgress) return
        accountSetup.value = AccountSetupState(inProgress = true)
        viewModelScope.launch { setUpDestinations() }
    }

    private suspend fun handleAuthorization(outcome: AuthorizationOutcome) {
        when (outcome) {
            is AuthorizationOutcome.NeedsUserConsent -> _consentRequest.value = outcome.pendingIntent
            is AuthorizationOutcome.Granted -> {
                val email = outcome.email?.takeIf { it.isNotBlank() }
                    ?: runCatching { container.authManager.accountEmailFor(outcome.accessToken) }
                        .getOrElse {
                            failSetup("Signed in, but couldn't read the account email: ${it.message}")
                            return
                        }
                val previous = preferencesRepository.preferences.first().googleAccountEmail
                preferencesRepository.updatePreferences {
                    if (previous == email) {
                        it.copy(googleAccountEmail = email)
                    } else {
                        // A different account cannot see the old account's folder or spreadsheet.
                        it.copy(googleAccountEmail = email, driveFolderId = null, spreadsheetId = null)
                    }
                }
                setUpDestinations()
            }
        }
    }

    private suspend fun setUpDestinations() {
        container.cloudDestinationSetupUseCase.ensureDestinations()
            .onSuccess { destinations ->
                preferencesRepository.updatePreferences {
                    it.copy(
                        driveFolderId = destinations.driveFolderId,
                        spreadsheetId = destinations.spreadsheetId,
                        lastSyncError = null,
                    )
                }
                accountSetup.value = AccountSetupState()
            }
            .onFailure { failSetup("Could not set up the Drive folder and spreadsheet: ${it.message}") }
    }

    private fun failSetup(message: String) {
        accountSetup.value = AccountSetupState(inProgress = false, error = message)
    }

    fun disconnectGoogleAccount() {
        viewModelScope.launch {
            val email = preferencesRepository.preferences.first().googleAccountEmail
            if (!email.isNullOrBlank()) {
                // Best effort: local disconnect still happens if offline.
                runCatching { container.authManager.revokeAccess(email) }
            }
            preferencesRepository.updatePreferences {
                it.copy(googleAccountEmail = null, driveFolderId = null, spreadsheetId = null)
            }
            accountSetup.value = AccountSetupState()
        }
    }

    fun setWifiOnly(enabled: Boolean) = updateAndReschedule { it.copy(wifiOnlyForRecordings = enabled) }

    fun setRequireCharging(enabled: Boolean) = updateAndReschedule { it.copy(requireChargingForRecordings = enabled) }

    fun setRecordingSyncFrequency(frequency: SyncFrequency) =
        updateAndReschedule { it.copy(recordingSyncFrequency = frequency) }

    fun setCallLogSyncFrequency(frequency: SyncFrequency) =
        updateAndReschedule { it.copy(callLogSyncFrequency = frequency) }

    fun setSyncAfterEachCall(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences { it.copy(syncAfterEachCall = enabled) }
        }
    }

    fun setLocationTracking(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences { it.copy(locationTrackingEnabled = enabled) }
            val prefs = preferencesRepository.preferences.first()
            if (prefs.onboardingCompleted) {
                SyncWorkScheduler.schedulePeriodicSync(getApplication(), prefs)
            }
            if (enabled) SyncWorkScheduler.enqueueLocationSync(getApplication())
        }
    }

    fun setLocationSyncFrequency(frequency: SyncFrequency) =
        updateAndReschedule { it.copy(locationSyncFrequency = frequency) }

    /** Turns continuous conversation recording on/off and starts or stops the mic service. */
    fun setConversationRecording(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences { it.copy(conversationRecordingEnabled = enabled) }
            if (enabled) {
                // Start only once the mic is granted; starting a mic foreground service without the
                // permission crashes on Android 14+. The UI requests it, then calls the helper below.
                if (permissionChecker.currentStatus().microphoneGranted) {
                    ConversationRecordingService.start(getApplication())
                }
            } else {
                ConversationRecordingService.stop(getApplication())
            }
        }
    }

    /** Starts the recorder if it is enabled and the mic permission is now granted (after a prompt). */
    fun startConversationServiceIfReady() {
        viewModelScope.launch {
            val prefs = preferencesRepository.preferences.first()
            if (prefs.conversationRecordingEnabled && permissionChecker.currentStatus().microphoneGranted) {
                ConversationRecordingService.start(getApplication())
            }
        }
    }

    private fun updateAndReschedule(transform: (SyncPreferences) -> SyncPreferences) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences(transform)
            val prefs = preferencesRepository.preferences.first()
            if (prefs.onboardingCompleted) {
                SyncWorkScheduler.schedulePeriodicSync(getApplication(), prefs)
            }
        }
    }

    fun triggerSyncNow() {
        viewModelScope.launch {
            SyncWorkScheduler.enqueueOneTimeSync(getApplication(), preferencesRepository.preferences.first())
        }
    }

    /** Runs only the call-history read + Sheets export. */
    fun triggerCallHistorySync() {
        viewModelScope.launch {
            SyncWorkScheduler.enqueueCallLogSync(getApplication())
        }
    }

    /** Runs only the recording scan + Drive upload. */
    fun triggerRecordingSync() {
        viewModelScope.launch {
            SyncWorkScheduler.enqueueRecordingSync(getApplication(), preferencesRepository.preferences.first())
        }
    }

    fun setDeleteLocalAfterVerifiedUpload(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.updatePreferences { it.copy(deleteLocalAfterVerifiedUpload = enabled) }
        }
    }

    fun completeOnboarding() {
        viewModelScope.launch {
            preferencesRepository.updatePreferences { it.copy(onboardingCompleted = true) }
            SyncWorkScheduler.schedulePeriodicSync(getApplication(), preferencesRepository.preferences.first())
        }
    }

    /** Stops all sync, disconnects, and wipes local queues and settings. Drive/Sheets data is kept. */
    fun clearAllLocalData() {
        viewModelScope.launch {
            SyncWorkScheduler.cancelAll(getApplication())
            val prefs = preferencesRepository.preferences.first()
            prefs.googleAccountEmail?.takeIf { it.isNotBlank() }?.let { email ->
                runCatching { container.authManager.revokeAccess(email) }
            }
            safFolderManager.releaseFolderAccess(prefs.safTreeUri)
            container.database.clearLocalData()
            preferencesRepository.updatePreferences { SyncPreferences(onboardingCompleted = false) }
            accountSetup.value = AccountSetupState()
            folderRefreshTick.value += 1
        }
    }
}

