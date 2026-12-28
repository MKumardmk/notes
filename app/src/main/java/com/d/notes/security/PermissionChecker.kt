package com.d.notes.security

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Snapshot of the runtime permissions the app uses. */
data class AppPermissionsState(
    val callLogGranted: Boolean,
    /** Precise or approximate location while the app is in use. */
    val locationGranted: Boolean = false,
    /** "Allow all the time": needed to read the location when a call ends with the app closed. */
    val backgroundLocationGranted: Boolean = false,
    /** Lets the app hear that a call ended. */
    val phoneStateGranted: Boolean = false,
    /** Lets the app record audio from the microphone (conversation recording). */
    val microphoneGranted: Boolean = false,
) {
    /** Everything needed to record the location on a timer, including with the app closed. */
    val locationReady: Boolean
        get() = locationGranted && backgroundLocationGranted

    /** Everything needed to export call history when a call ends. */
    val afterCallSyncReady: Boolean
        get() = callLogGranted && phoneStateGranted
}

/** Checks runtime permission grants without assuming any permission is mandatory at launch. */
class PermissionChecker(
    private val context: Context,
) {
    fun currentStatus(): AppPermissionsState = AppPermissionsState(
        callLogGranted = granted(Manifest.permission.READ_CALL_LOG),
        locationGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION) ||
            granted(Manifest.permission.ACCESS_COARSE_LOCATION),
        backgroundLocationGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
        phoneStateGranted = granted(Manifest.permission.READ_PHONE_STATE),
        microphoneGranted = granted(Manifest.permission.RECORD_AUDIO),
    )

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
