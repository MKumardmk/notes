package com.d.notes.domain.usecase

import com.d.notes.domain.repository.CloudDriveRepository
import com.d.notes.domain.repository.CloudSheetsRepository

/** Drive folder and spreadsheet the app backs up into. */
data class CloudDestinations(
    val driveFolderId: String,
    val spreadsheetId: String,
)

/**
 * Finds the app's backup folder and spreadsheet in the user's Drive, creating them if missing.
 *
 * With the `drive.file` scope the app only sees what it created itself, so reconnecting the same
 * account (even after a reinstall) finds the earlier folder and spreadsheet instead of duplicating them.
 */
class CloudDestinationSetupUseCase(
    private val driveRepository: CloudDriveRepository,
    private val sheetsRepository: CloudSheetsRepository,
) {
    suspend fun ensureDestinations(
        folderName: String = DEFAULT_FOLDER_NAME,
        spreadsheetTitle: String = DEFAULT_SPREADSHEET_TITLE,
    ): Result<CloudDestinations> = runCatching {
        val folderId = driveRepository.findOrCreateFolder(folderName).getOrThrow()
        val spreadsheetId = driveRepository.findAppFileId(spreadsheetTitle, SPREADSHEET_MIME).getOrThrow()
            ?: sheetsRepository.createSpreadsheet(spreadsheetTitle).getOrThrow()
        CloudDestinations(folderId, spreadsheetId)
    }

    companion object {
        const val DEFAULT_FOLDER_NAME = "Call Recordings Backup"
        const val DEFAULT_SPREADSHEET_TITLE = "Call Journal"
        private const val SPREADSHEET_MIME = "application/vnd.google-apps.spreadsheet"
    }
}
