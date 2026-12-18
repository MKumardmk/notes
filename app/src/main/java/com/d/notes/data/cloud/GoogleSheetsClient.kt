package com.d.notes.data.cloud

import com.d.notes.domain.repository.CloudSheetsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Google Sheets REST v4 client supporting:
 * - Tab discovery, concurrent-safe `addSheet` creation, and header repair
 * - `valueInputOption=RAW` appends to preserve phone numbers and leading zeros
 * - Idempotent summary writes; retries/backoff and token refresh come from [GoogleHttp]
 */
class GoogleSheetsClient(
    tokenProvider: AccessTokenProvider,
) : CloudSheetsRepository {

    private val http = GoogleHttp(tokenProvider, apiName = "Sheets API")

    override suspend fun createSpreadsheet(title: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject()
                .put("properties", JSONObject().put("title", title))
                .toString()
            JSONObject(http.request("POST", SPREADSHEETS_URL, payload)).getString("spreadsheetId")
        }
    }

    override suspend fun listTabTitles(spreadsheetId: String): Result<Set<String>> = withContext(Dispatchers.IO) {
        runCatching { fetchSheetTitles(spreadsheetId) }
    }

    override suspend fun ensureTabExists(
        spreadsheetId: String,
        tabTitle: String,
        headerRow: List<String>?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (tabTitle !in fetchSheetTitles(spreadsheetId)) {
                val created = createSheetTab(spreadsheetId, tabTitle)
                // Another run may have created it first: confirm it now exists.
                if (!created && tabTitle !in fetchSheetTitles(spreadsheetId)) {
                    throw IllegalStateException("Failed to create or locate sheet tab")
                }
            }
            // Checked on every run so a header lost to an earlier failure is repaired, and a tab
            // made before a column was added (e.g. Location) gets the new header cells.
            if (!headerRow.isNullOrEmpty()) {
                val existing = readRange(spreadsheetId, "${quote(tabTitle)}!A1:Z1").firstOrNull().orEmpty()
                val isOlderHeader = existing.size < headerRow.size && headerRow.take(existing.size) == existing
                if (existing.isEmpty() || isOlderHeader) {
                    writeRange(spreadsheetId, "${quote(tabTitle)}!A1", listOf(headerRow))
                }
            }
        }
    }

    override suspend fun readRows(
        spreadsheetId: String,
        tabTitle: String,
    ): Result<List<List<String>>> = withContext(Dispatchers.IO) {
        runCatching { readRange(spreadsheetId, "${quote(tabTitle)}!A2:G") }
    }

    override suspend fun appendRows(
        spreadsheetId: String,
        tabTitle: String,
        rows: List<List<String>>,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (rows.isEmpty()) return@withContext Result.success(Unit)
        runCatching {
            val range = encode("${quote(tabTitle)}!A1")
            val url = "${valuesUrl(spreadsheetId)}/$range:append?valueInputOption=RAW&insertDataOption=INSERT_ROWS"
            http.request("POST", url, JSONObject().put("values", toJsonRows(rows)).toString())
            Unit
        }
    }

    override suspend fun writeSummaryTab(
        spreadsheetId: String,
        tabTitle: String,
        rows: List<List<String>>,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clearRange = encode("${quote(tabTitle)}!A:Z")
            http.request("POST", "${valuesUrl(spreadsheetId)}/$clearRange:clear", "{}")
            if (rows.isNotEmpty()) {
                writeRange(spreadsheetId, "${quote(tabTitle)}!A1", rows)
            }
        }
    }

    private suspend fun readRange(spreadsheetId: String, a1Range: String): List<List<String>> {
        val body = http.request("GET", "${valuesUrl(spreadsheetId)}/${encode(a1Range)}")
        val values = JSONObject(body).optJSONArray("values") ?: return emptyList()
        return (0 until values.length()).mapNotNull { i ->
            val rowArray = values.optJSONArray(i) ?: return@mapNotNull null
            (0 until rowArray.length()).map { j -> rowArray.optString(j) }
        }
    }

    private suspend fun writeRange(spreadsheetId: String, a1Range: String, rows: List<List<String>>) {
        val url = "${valuesUrl(spreadsheetId)}/${encode(a1Range)}?valueInputOption=RAW"
        http.request("PUT", url, JSONObject().put("values", toJsonRows(rows)).toString())
    }

    private suspend fun fetchSheetTitles(spreadsheetId: String): Set<String> {
        val body = http.request("GET", "$SPREADSHEETS_URL/${encode(spreadsheetId)}?fields=sheets.properties.title")
        val sheets = JSONObject(body).optJSONArray("sheets") ?: return emptySet()
        return (0 until sheets.length()).mapNotNullTo(HashSet()) { i ->
            sheets.getJSONObject(i).optJSONObject("properties")?.optString("title")?.takeIf { it.isNotBlank() }
        }
    }

    private suspend fun createSheetTab(spreadsheetId: String, tabTitle: String): Boolean {
        val payload = JSONObject().put(
            "requests",
            JSONArray().put(
                JSONObject().put("addSheet", JSONObject().put("properties", JSONObject().put("title", tabTitle))),
            ),
        ).toString()
        return try {
            http.request("POST", "$SPREADSHEETS_URL/${encode(spreadsheetId)}:batchUpdate", payload)
            true
        } catch (e: HttpStatusException) {
            if (e.code == 400 && e.body.contains("already exists", ignoreCase = true)) false else throw e
        }
    }

    private fun valuesUrl(spreadsheetId: String) = "$SPREADSHEETS_URL/${encode(spreadsheetId)}/values"

    /** A1 notation requires single quotes around titles, with embedded quotes doubled. */
    private fun quote(tabTitle: String) = "'" + tabTitle.replace("'", "''") + "'"

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")


    private fun toJsonRows(rows: List<List<String>>): JSONArray = JSONArray().apply {
        rows.forEach { row -> put(JSONArray().apply { row.forEach { put(it) } }) }
    }

    private companion object {
        const val SPREADSHEETS_URL = "https://sheets.googleapis.com/v4/spreadsheets"
    }
}
