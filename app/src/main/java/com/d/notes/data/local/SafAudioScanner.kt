package com.d.notes.data.local

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.d.notes.domain.model.Recording
import com.d.notes.domain.model.RecordingState
import java.io.InputStream
import java.security.MessageDigest

/** Detects audio files by MIME type or configurable file extensions. */
object AudioFileFilter {

    val DEFAULT_EXTENSIONS: Set<String> = setOf(
        "m4a", "amr", "3gp", "wav", "mp3", "aac", "ogg", "flac", "opus",
    )

    fun isAudioFile(
        name: String?,
        mimeType: String?,
        allowedExtensions: Set<String> = DEFAULT_EXTENSIONS,
    ): Boolean {
        val normalizedMime = mimeType?.lowercase()?.trim().orEmpty()
        if (normalizedMime.startsWith("audio/")) {
            return true
        }
        val ext = name?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase()
            ?.trim()
            .orEmpty()
        return ext.isNotEmpty() && ext in allowedExtensions
    }
}

/** Computes SHA-256 digests using bounded-memory streaming. */
object StreamingContentHasher {

    private const val BUFFER_SIZE = 64 * 1024

    fun sha256Hex(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = inputStream.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString(separator = "") { byte -> "%02x".format(byte) }
    }
}

/**
 * Recursively traverses a user-selected SAF [DocumentFile] tree to discover audio files
 * without assuming any fixed OEM recording path.
 */
class SafAudioScanner(
    private val context: Context,
    private val allowedExtensions: Set<String> = AudioFileFilter.DEFAULT_EXTENSIONS,
) {
    fun scanTree(treeUriString: String, computeHash: Boolean = true): List<Recording> {
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return emptyList()
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        if (!root.exists() || !root.isDirectory || !root.canRead()) {
            return emptyList()
        }

        val discovered = mutableListOf<Recording>()
        traverseDirectory(root, computeHash, discovered)
        return discovered
    }

    /** Streams [localUri] through SHA-256; null when the file cannot be opened. */
    fun hashOf(localUri: String): String? = runCatching {
        context.contentResolver.openInputStream(Uri.parse(localUri))?.use { stream ->
            StreamingContentHasher.sha256Hex(stream)
        }
    }.getOrNull()

    private fun traverseDirectory(
        directory: DocumentFile,
        computeHash: Boolean,
        out: MutableList<Recording>,
    ) {
        val children = runCatching { directory.listFiles() }.getOrNull() ?: return
        for (child in children) {
            if (child.isDirectory) {
                if (child.canRead()) {
                    traverseDirectory(child, computeHash, out)
                }
                continue
            }
            if (!child.isFile || !child.canRead()) continue

            val name = child.name ?: continue
            val mimeType = child.type ?: "application/octet-stream"
            if (!AudioFileFilter.isAudioFile(name, mimeType, allowedExtensions)) {
                continue
            }

            val hash = if (computeHash) hashOf(child.uri.toString()) else null

            out += Recording(
                localUri = child.uri.toString(),
                name = name,
                mimeType = mimeType,
                sizeBytes = child.length(),
                modifiedAtEpochMs = child.lastModified(),
                contentHash = hash,
                state = RecordingState.DISCOVERED,
            )
        }
    }
}
