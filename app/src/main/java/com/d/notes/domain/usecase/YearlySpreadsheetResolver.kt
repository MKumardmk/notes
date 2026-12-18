package com.d.notes.domain.usecase

import com.d.notes.domain.repository.CloudDriveRepository
import com.d.notes.domain.repository.CloudSheetsRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/** Gives the id of the spreadsheet that holds one year's call log. */
interface YearlySpreadsheets {
    suspend fun spreadsheetIdFor(year: Int): Result<String>

    /** Forgets cached ids, e.g. after the Google account changes. */
    suspend fun reset() {}
}

/**
 * One spreadsheet per year, titled `Call Journal YYYY`, found in Drive or created on first use.
 *
 * Earlier versions kept every year in a single `Call Journal` spreadsheet. The first lookup renames
 * that file to `Call Journal YYYY` for the latest year among its monthly tabs, so that year's data
 * stays in one file instead of being split between the old file and a new one.
 */
class YearlySpreadsheetResolver(
    private val driveRepository: CloudDriveRepository,
    private val sheetsRepository: CloudSheetsRepository,
    private val baseTitle: String = BASE_TITLE,
    private val currentYear: () -> Int = { LocalDate.now().year },
) : YearlySpreadsheets {

    private val mutex = Mutex()
    private val cache = HashMap<Int, String>()
    private var legacyChecked = false

    override suspend fun spreadsheetIdFor(year: Int): Result<String> = mutex.withLock {
        cache[year]?.let { return@withLock Result.success(it) }
        runCatching {
            if (!legacyChecked) {
                adoptLegacySpreadsheet()
                legacyChecked = true
            }
            cache[year] ?: run {
                val title = titleFor(year)
                val id = driveRepository.findAppFileId(title, SPREADSHEET_MIME).getOrThrow()
                    ?: sheetsRepository.createSpreadsheet(title).getOrThrow()
                id.also { cache[year] = it }
            }
        }
    }

    override suspend fun reset() = mutex.withLock {
        cache.clear()
        legacyChecked = false
    }

    fun titleFor(year: Int): String = "$baseTitle $year"

    private suspend fun adoptLegacySpreadsheet() {
        val legacyId = driveRepository.findAppFileId(baseTitle, SPREADSHEET_MIME).getOrThrow() ?: return
        val year = sheetsRepository.listTabTitles(legacyId).getOrThrow()
            .mapNotNull { YearlySummaryBuilder.parseMonthTab(it)?.year }
            .maxOrNull()
            ?: currentYear()
        // A file for that year already exists: leave the old one alone rather than make two.
        if (driveRepository.findAppFileId(titleFor(year), SPREADSHEET_MIME).getOrThrow() != null) return
        driveRepository.renameFile(legacyId, titleFor(year)).getOrThrow()
        cache[year] = legacyId
    }

    companion object {
        const val BASE_TITLE = "Call Journal"
        const val SPREADSHEET_MIME = "application/vnd.google-apps.spreadsheet"
    }
}
