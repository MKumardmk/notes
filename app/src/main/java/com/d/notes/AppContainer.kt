package com.d.notes

import android.content.Context
import com.d.notes.data.cloud.GoogleAccessTokenProvider
import com.d.notes.data.cloud.GoogleAuthManager
import com.d.notes.data.cloud.GoogleDriveClient
import com.d.notes.data.cloud.GoogleSheetsClient
import com.d.notes.data.local.LocationTracker
import com.d.notes.data.local.CallLogReader
import com.d.notes.data.local.DeviceLocationReader
import com.d.notes.data.local.RoomLocationSampleRepository
import com.d.notes.data.local.DataStorePreferencesRepository
import com.d.notes.data.local.RoomCallLogRepository
import com.d.notes.data.local.RoomNoteRepository
import com.d.notes.data.local.RoomRecordingRepository
import com.d.notes.data.local.SafFolderManager
import com.d.notes.data.local.SyncLogger
import com.d.notes.data.local.db.AppDatabase
import com.d.notes.data.updater.AppUpdater
import com.d.notes.domain.usecase.CallLogCollectionUseCase
import com.d.notes.domain.usecase.CallLogExportUseCase
import com.d.notes.domain.usecase.LocationExportUseCase
import com.d.notes.domain.usecase.CloudDestinationSetupUseCase
import com.d.notes.domain.usecase.RecordingBackupUseCase
import com.d.notes.domain.usecase.YearlySpreadsheetResolver
import com.d.notes.security.PermissionChecker
import kotlinx.coroutines.flow.first

/** Manual dependency wiring shared by the UI and WorkManager workers. */
class AppContainer private constructor(context: Context) {

    private val appContext = context.applicationContext

    val database: AppDatabase by lazy { AppDatabase.getInstance(appContext) }
    val preferencesRepository by lazy { DataStorePreferencesRepository(appContext) }
    val safFolderManager by lazy { SafFolderManager(appContext) }
    val permissionChecker by lazy { PermissionChecker(appContext) }
    val authManager by lazy { GoogleAuthManager(appContext) }

    val recordingRepository by lazy { RoomRecordingRepository(appContext, database) }
    val callLogRepository by lazy { RoomCallLogRepository(database, CallLogReader(appContext)) }
    val noteRepository by lazy { RoomNoteRepository(database) }
    val syncLogger by lazy { SyncLogger(appContext) }
    val appUpdater by lazy { AppUpdater(appContext) }
    val locationSampleRepository by lazy { RoomLocationSampleRepository(database) }
    val locationTracker by lazy {
        LocationTracker(
            DeviceLocationReader(appContext),
            locationSampleRepository,
            isEnabled = { preferencesRepository.preferences.first().locationTrackingEnabled },
            log = syncLogger,
        )
    }

    private val tokenProvider by lazy {
        GoogleAccessTokenProvider(authManager) { preferencesRepository.preferences.first().googleAccountEmail }
    }
    val driveRepository by lazy { GoogleDriveClient(appContext, tokenProvider) }
    val sheetsRepository by lazy { GoogleSheetsClient(tokenProvider) }

    val recordingBackupUseCase by lazy { RecordingBackupUseCase(recordingRepository, driveRepository, syncLogger) }
    val callLogCollectionUseCase by lazy {
        CallLogCollectionUseCase(callLogRepository, hasCallLogPermission = { permissionChecker.currentStatus().callLogGranted })
    }
    val yearlySpreadsheets by lazy { YearlySpreadsheetResolver(driveRepository, sheetsRepository) }
    // Call history and location are separate purposes, so they go to separate files.
    val locationSpreadsheets by lazy {
        YearlySpreadsheetResolver(driveRepository, sheetsRepository, baseTitle = "Location Log")
    }
    val callLogExportUseCase by lazy {
        CallLogExportUseCase(callLogRepository, sheetsRepository, yearlySpreadsheets, log = syncLogger)
    }
    val locationExportUseCase by lazy {
        LocationExportUseCase(locationSampleRepository, sheetsRepository, locationSpreadsheets, log = syncLogger)
    }
    val cloudDestinationSetupUseCase by lazy { CloudDestinationSetupUseCase(driveRepository, yearlySpreadsheets) }

    companion object {
        @Volatile
        private var instance: AppContainer? = null

        fun get(context: Context): AppContainer =
            instance ?: synchronized(this) {
                instance ?: AppContainer(context).also { instance = it }
            }
    }
}
