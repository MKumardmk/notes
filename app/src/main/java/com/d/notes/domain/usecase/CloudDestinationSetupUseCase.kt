package com.d.notes.domain.usecase

import com.d.notes.domain.repository.CloudDriveRepository
import java.time.LocalDate

/** Drive folder and spreadsheet the app backs up into. */
data class CloudDestinations(
    val driveFolderId: String,
    val spreadsheetId: String,
)

/**
 * Finds the app's backup folder and this year's spreadsheet in the user's Drive, creating them if
 * missing. Other years' spreadsheets are found or created when calls from those years are exported.
 *
 * With the `drive.file` scope the app only sees what it created itself, so reconnecting the same
 * account (even after a reinstall) finds the earlier folder and spreadsheet instead of duplicating them.
 */
class CloudDestinationSetupUseCase(
    private val driveRepository: CloudDriveRepository,
    private val spreadsheets: YearlySpreadsheets,
) {
    suspend fun ensureDestinations(
        folderName: String = DEFAULT_FOLDER_NAME,
        year: Int = LocalDate.now().year,
    ): Result<CloudDestinations> = runCatching {
        // The account may have changed: ids cached for the previous one must not be reused.
        spreadsheets.reset()
        val folderId = driveRepository.findOrCreateFolder(folderName).getOrThrow()
        val spreadsheetId = spreadsheets.spreadsheetIdFor(year).getOrThrow()
        CloudDestinations(folderId, spreadsheetId)
    }

    companion object {
        const val DEFAULT_FOLDER_NAME = "Call Recordings Backup"
    }
}
