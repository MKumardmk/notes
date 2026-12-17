package com.d.notes.security

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/** Snapshot of the runtime permissions the app uses. */
data class AppPermissionsState(
    val callLogGranted: Boolean,
)

/** Checks runtime permission grants without assuming any permission is mandatory at launch. */
class PermissionChecker(
    private val context: Context,
) {
    fun currentStatus(): AppPermissionsState = AppPermissionsState(
        callLogGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALL_LOG,
        ) == PackageManager.PERMISSION_GRANTED,
    )
}
