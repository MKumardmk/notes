package com.d.notes.data.cloud

import android.content.Context
import android.net.Uri
import com.d.notes.domain.model.Recording
import com.d.notes.domain.repository.CloudDriveRepository
import com.d.notes.domain.repository.RemoteFileMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.URLEncoder

/**
 * Google Drive REST v3 client supporting:
 * - Duplicate lookup by `appProperties` content hash (or name + size) before uploading
 * - Streaming resumable upload whose session survives process death, so retries continue
 *   from the last byte Drive acknowledged instead of starting over
 * - Remote metadata verification (`size`, `sha256Checksum`)
 *
 * With the `drive.file` scope the app only sees files and folders it created itself.
 */
class GoogleDriveClient(
    private val context: Context,
    tokenProvider: AccessTokenProvider,
) : CloudDriveRepository {

    private val http = GoogleHttp(tokenProvider, apiName = "Drive API")

    /** Upload chunks are not retried in-process: a failed chunk is resumed from the server's offset. */
    private val uploadHttp = GoogleHttp(tokenProvider, apiName = "Drive upload", maxAttempts = 1)

    override suspend fun findExistingFile(
        driveFolderId: String,
        fileName: String,
        contentHash: String?,
        sizeBytes: Long,
    ): Result<RemoteFileMetadata?> = withContext(Dispatchers.IO) {
        runCatching {
            val folder = escapeQueryValue(driveFolderId)
            val query = if (!contentHash.isNullOrBlank()) {
                "'$folder' in parents and trashed = false and " +
                    "appProperties has { key='contentSha256' and value='${escapeQueryValue(contentHash)}' }"
            } else {
                "'$folder' in parents and trashed = false and name = '${escapeQueryValue(fileName)}'"
            }
            listFiles(query, pageSize = 10)
                // Without a hash, a same-named file only counts when its size also matches.
                .firstOrNull { contentHash != null || it.sizeBytes == sizeBytes }
        }
    }

    override suspend fun uploadRecording(
        recording: Recording,
        driveFolderId: String,
        onSessionStarted: suspend (String) -> Unit,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            var sessionUri = recording.uploadSessionUri
            var startOffset = 0L
            if (sessionUri != null) {
                when (val status = querySession(sessionUri, recording.sizeBytes)) {
                    is SessionStatus.Complete -> return@runCatching status.fileId
                    is SessionStatus.Resume -> startOffset = status.nextOffset
                    SessionStatus.Expired -> sessionUri = null
                }
            }
            if (sessionUri == null) {
                sessionUri = initiateResumableUpload(recording, driveFolderId)
                onSessionStarted(sessionUri)
                startOffset = 0L
            }

            val input = context.contentResolver.openInputStream(Uri.parse(recording.localUri))
                ?: throw IllegalStateException("Unable to open local recording stream")
            input.use { stream ->
                skipFully(stream, startOffset)
                uploadChunks(sessionUri, stream, recording.mimeType, recording.sizeBytes, startOffset)
            }
        }
    }

    override suspend fun fetchRemoteMetadata(driveFileId: String): Result<RemoteFileMetadata> =
        withContext(Dispatchers.IO) {
            runCatching {
                val id = URLEncoder.encode(driveFileId, Charsets.UTF_8.name())
                val body = http.request("GET", "$FILES_URL/$id?fields=$FILE_FIELDS")
                parseMetadata(JSONObject(body))
            }
        }

    override suspend fun findOrCreateFolder(name: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            findAppFile(name, FOLDER_MIME) ?: run {
                val metadata = JSONObject()
                    .put("name", name)
                    .put("mimeType", FOLDER_MIME)
                    .toString()
                JSONObject(http.request("POST", "$FILES_URL?fields=id", metadata)).getString("id")
            }
        }
    }

    override suspend fun findAppFileId(name: String, mimeType: String): Result<String?> =
        withContext(Dispatchers.IO) { runCatching { findAppFile(name, mimeType) } }

    override suspend fun renameFile(fileId: String, newName: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val id = URLEncoder.encode(fileId, Charsets.UTF_8.name())
                http.request("PATCH", "$FILES_URL/$id?fields=id", JSONObject().put("name", newName).toString())
                Unit
            }
        }

    override suspend fun upsertTextFile(
        driveFolderId: String,
        name: String,
        content: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = content.toByteArray(Charsets.UTF_8)
            val query = "'${escapeQueryValue(driveFolderId)}' in parents and " +
                "name = '${escapeQueryValue(name)}' and trashed = false"
            val existingId = listFiles(query, pageSize = 1).firstOrNull()?.driveFileId

            val fileId = existingId ?: run {
                val metadata = JSONObject()
                    .put("name", name)
                    .put("parents", JSONArray().put(driveFolderId))
                    .put("mimeType", TEXT_MIME)
                    .toString()
                JSONObject(http.request("POST", "$FILES_URL?fields=id", metadata)).getString("id")
            }

            val response = http.send(
                method = "PATCH",
                url = "$UPLOAD_URL/$fileId?uploadType=media",
                body = bytes,
                contentType = TEXT_MIME,
            )
            if (response.code !in 200..299) throw HttpStatusException(response.code, response.body, "Drive upload")
            fileId
        }
    }

    private suspend fun findAppFile(name: String, mimeType: String): String? {
        val query = "name = '${escapeQueryValue(name)}' and mimeType = '${escapeQueryValue(mimeType)}' and trashed = false"
        return listFiles(query, pageSize = 1).firstOrNull()?.driveFileId
    }

    private suspend fun listFiles(query: String, pageSize: Int): List<RemoteFileMetadata> {
        val q = URLEncoder.encode(query, Charsets.UTF_8.name())
        val body = http.request("GET", "$FILES_URL?q=$q&fields=files($FILE_FIELDS)&pageSize=$pageSize")
        val files = JSONObject(body).optJSONArray("files") ?: return emptyList()
        return (0 until files.length()).map { parseMetadata(files.getJSONObject(it)) }
    }

    private suspend fun initiateResumableUpload(recording: Recording, driveFolderId: String): String {
        val metadata = JSONObject().apply {
            put("name", recording.name)
            put("parents", JSONArray().put(driveFolderId))
            if (!recording.contentHash.isNullOrBlank()) {
                put("appProperties", JSONObject().put("contentSha256", recording.contentHash))
            }
        }.toString()

        val headers = buildMap {
            put("X-Upload-Content-Type", recording.mimeType)
            put("X-Upload-Content-Length", recording.sizeBytes.toString())
        }
        val response = http.send(
            method = "POST",
            url = "$UPLOAD_URL?uploadType=resumable&fields=id",
            body = metadata.toByteArray(Charsets.UTF_8),
            contentType = GoogleHttp.CONTENT_TYPE_JSON,
            extraHeaders = headers,
        )
        if (response.code !in 200..299) throw HttpStatusException(response.code, response.body, "Drive upload")
        return response.header("Location")
            ?: throw IllegalStateException("Drive resumable upload missing Location header")
    }

    /** Asks Drive how much of an earlier session it already stored. */
    private suspend fun querySession(sessionUri: String, totalBytes: Long): SessionStatus {
        val response = uploadHttp.send(
            method = "PUT",
            url = sessionUri,
            body = ByteArray(0),
            contentType = null,
            extraHeaders = mapOf("Content-Range" to "bytes */$totalBytes"),
        )
        return when (response.code) {
            in 200..299 -> SessionStatus.Complete(JSONObject(response.body).getString("id"))
            308 -> SessionStatus.Resume(nextOffsetFrom(response))
            404, 410 -> SessionStatus.Expired
            else -> throw HttpStatusException(response.code, response.body, "Drive upload")
        }
    }

    private suspend fun uploadChunks(
        sessionUri: String,
        input: InputStream,
        mimeType: String,
        totalBytes: Long,
        startOffset: Long,
    ): String {
        val buffer = ByteArray(CHUNK_SIZE)
        var offset = startOffset
        while (true) {
            val bytesRead = readFullChunk(input, buffer)
            val chunk = if (bytesRead == buffer.size) buffer else buffer.copyOf(bytesRead)
            val range = if (bytesRead == 0) {
                // Zero-byte file, or the file shrank: let Drive finalize with what it has.
                "bytes */$totalBytes"
            } else {
                "bytes $offset-${offset + bytesRead - 1}/$totalBytes"
            }
            val response = uploadHttp.send(
                method = "PUT",
                url = sessionUri,
                body = chunk,
                contentType = mimeType,
                extraHeaders = mapOf("Content-Range" to range),
            )
            when (response.code) {
                in 200..299 -> return JSONObject(response.body).getString("id")
                308 -> {
                    val acknowledged = nextOffsetFrom(response)
                    if (bytesRead == 0 || acknowledged <= offset) {
                        throw IllegalStateException("Drive did not accept upload data at offset $offset")
                    }
                    // Drive may keep fewer bytes than sent; rewind is not possible on a stream,
                    // so treat a partial acknowledgement as a failure and resume next run.
                    if (acknowledged != offset + bytesRead) {
                        throw IllegalStateException("Drive acknowledged a partial chunk; will resume")
                    }
                    offset = acknowledged
                }
                else -> throw HttpStatusException(response.code, response.body, "Drive upload")
            }
        }
    }

    /** Parses `Range: bytes=0-N` from a 308; no header means nothing was stored yet. */
    private fun nextOffsetFrom(response: HttpResponse): Long {
        val range = response.header("Range") ?: return 0L
        return range.substringAfterLast('-').trim().toLongOrNull()?.plus(1) ?: 0L
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var remaining = bytes
        val scratch = ByteArray(CHUNK_SIZE)
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
                continue
            }
            val read = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (read == -1) throw IllegalStateException("Local file is shorter than the uploaded part")
            remaining -= read
        }
    }

    private fun readFullChunk(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read == -1) break
            total += read
        }
        return total
    }

    private fun parseMetadata(json: JSONObject): RemoteFileMetadata = RemoteFileMetadata(
        driveFileId = json.getString("id"),
        name = json.optString("name"),
        sizeBytes = json.optString("size", "0").toLongOrNull() ?: 0L,
        sha256Checksum = json.optString("sha256Checksum").takeIf { it.isNotBlank() },
    )

    private fun escapeQueryValue(value: String): String =
        value.replace("\\", "\\\\").replace("'", "\\'")

    private sealed interface SessionStatus {
        data class Complete(val fileId: String) : SessionStatus
        data class Resume(val nextOffset: Long) : SessionStatus
        data object Expired : SessionStatus
    }

    companion object {
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        const val SPREADSHEET_MIME = "application/vnd.google-apps.spreadsheet"
        private const val TEXT_MIME = "text/plain"
        private const val FILES_URL = "https://www.googleapis.com/drive/v3/files"
        private const val UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
        private const val FILE_FIELDS = "id,name,size,sha256Checksum"

        // 512 KiB chunks (Drive requires multiples of 256 KiB except for the last chunk).
        private const val CHUNK_SIZE = 512 * 1024
    }
}
