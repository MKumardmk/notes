package com.d.notes.data.local

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

/** Represents the live accessibility state of the user-selected SAF recording folder. */
sealed interface SafFolderState {
    data object NotSelected : SafFolderState

    data class Accessible(
        val treeUri: String,
        val displayName: String,
        val canWrite: Boolean,
    ) : SafFolderState

    data class RevokedOrMissing(
        val treeUri: String,
    ) : SafFolderState
}

/**
 * Manages persisted Storage Access Framework (SAF) folder permissions and
 * detects moved, deleted, or revoked folders across app restarts.
 */
class SafFolderManager(
    private val context: Context,
) {
    /**
     * Persists read (and optional write) access for [uri] returned by `ACTION_OPEN_DOCUMENT_TREE`.
     * Returns the resulting [SafFolderState].
     */
    fun persistFolderAccess(uri: Uri, requestWriteAccess: Boolean): SafFolderState {
        val resolver = context.contentResolver
        val baseFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val requestedFlags = if (requestWriteAccess) {
            baseFlags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        } else {
            baseFlags
        }

        try {
            resolver.takePersistableUriPermission(uri, requestedFlags)
        } catch (_: SecurityException) {
            // Fall back to read-only if the provider only granted read access.
            try {
                resolver.takePersistableUriPermission(uri, baseFlags)
            } catch (_: SecurityException) {
                return SafFolderState.RevokedOrMissing(uri.toString())
            }
        }
        return inspectFolder(uri.toString())
    }

    /** Checks whether [treeUriString] is still persisted and readable on disk. */
    fun inspectFolder(treeUriString: String?): SafFolderState {
        if (treeUriString.isNullOrBlank()) {
            return SafFolderState.NotSelected
        }
        val uri = runCatching { Uri.parse(treeUriString) }.getOrNull()
            ?: return SafFolderState.RevokedOrMissing(treeUriString)

        val hasPersistedRead = context.contentResolver.persistedUriPermissions.any { permission ->
            permission.uri == uri && permission.isReadPermission
        }
        if (!hasPersistedRead) {
            return SafFolderState.RevokedOrMissing(treeUriString)
        }

        val document = DocumentFile.fromTreeUri(context, uri)
        if (document == null || !document.exists() || !document.isDirectory || !document.canRead()) {
            return SafFolderState.RevokedOrMissing(treeUriString)
        }

        return SafFolderState.Accessible(
            treeUri = treeUriString,
            displayName = document.name ?: uri.lastPathSegment ?: "Selected folder",
            canWrite = document.canWrite(),
        )
    }

    /** Releases any previously persisted permission for [treeUriString] when changing folders. */
    fun releaseFolderAccess(treeUriString: String?) {
        if (treeUriString.isNullOrBlank()) return
        val uri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            context.contentResolver.releasePersistableUriPermission(uri, flags)
        }
    }
}

/** The selected recording folder was moved, deleted, or its permission revoked. */
class SafAccessLostException : IllegalStateException("Recording folder access lost")
