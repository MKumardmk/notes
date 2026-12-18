package com.d.notes.worker

import androidx.work.NetworkType
import com.d.notes.data.cloud.AuthRequiredException
import com.d.notes.data.cloud.HttpStatusException
import com.d.notes.data.local.CallLogPermissionException
import com.d.notes.data.local.SafAccessLostException
import com.d.notes.domain.model.SyncPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class SyncSchedulerAndClassifierTest {

    @Test
    fun `transient network errors retry while auth and saf errors pause`() {
        val timeoutKind = SyncErrorClassifier.classify(SocketTimeoutException("timeout"))
        val ioKind = SyncErrorClassifier.classify(IOException("reset"))
        val authKind = SyncErrorClassifier.classify(AuthRequiredException("needs consent"))
        val unauthorizedKind = SyncErrorClassifier.classify(HttpStatusException(401, "{}", "Drive API"))
        val safKind = SyncErrorClassifier.classify(SafAccessLostException())
        val permKind = SyncErrorClassifier.classify(CallLogPermissionException())

        assertEquals(SyncFailureKind.TRANSIENT_NETWORK, timeoutKind)
        assertEquals(SyncFailureKind.TRANSIENT_NETWORK, ioKind)
        assertTrue(SyncErrorClassifier.shouldRetry(timeoutKind))
        assertTrue(SyncErrorClassifier.shouldRetry(ioKind))

        assertEquals(SyncFailureKind.AUTH_REVOKED_OR_EXPIRED, authKind)
        assertEquals(SyncFailureKind.AUTH_REVOKED_OR_EXPIRED, unauthorizedKind)
        assertEquals(SyncFailureKind.SAF_ACCESS_LOST, safKind)
        assertEquals(SyncFailureKind.PERMISSION_DENIED, permKind)
        assertFalse(SyncErrorClassifier.shouldRetry(authKind))
        assertFalse(SyncErrorClassifier.shouldRetry(safKind))
        assertFalse(SyncErrorClassifier.shouldRetry(permKind))
    }

    @Test
    fun `drive rate-limit 403 retries but other 403s and plain messages are not misread`() {
        val rateLimited = HttpStatusException(403, """{"error":{"errors":[{"reason":"rateLimitExceeded"}]}}""", "Drive API")
        val noScope = HttpStatusException(403, """{"error":{"errors":[{"reason":"insufficientPermissions"}]}}""", "Drive API")

        assertEquals(SyncFailureKind.TRANSIENT_NETWORK, SyncErrorClassifier.classify(rateLimited))
        assertEquals(SyncFailureKind.AUTH_REVOKED_OR_EXPIRED, SyncErrorClassifier.classify(noScope))
        assertEquals(SyncFailureKind.TRANSIENT_NETWORK, SyncErrorClassifier.classify(HttpStatusException(503, "", "Sheets API")))
        assertEquals(SyncFailureKind.DESTINATION_MISSING, SyncErrorClassifier.classify(HttpStatusException(404, "", "Sheets API")))
        // Message text no longer decides the category ("unsafe" used to match "saf").
        assertEquals(SyncFailureKind.PERMANENT_OTHER, SyncErrorClassifier.classify(IllegalStateException("unsafe token 401")))
    }

    @Test
    fun `most severe failure prefers user action over retry`() {
        val kind = SyncErrorClassifier.mostSevere(listOf(IOException("x"), AuthRequiredException("y")))
        assertEquals(SyncFailureKind.AUTH_REVOKED_OR_EXPIRED, kind)
        assertEquals(null, SyncErrorClassifier.mostSevere(emptyList()))
    }

    @Test
    fun `scheduler builds unmetered and charging constraints from preferences`() {
        val wifiCharging = SyncWorkScheduler.buildRecordingConstraints(
            SyncPreferences(wifiOnlyForRecordings = true, requireChargingForRecordings = true),
        )
        assertEquals(NetworkType.UNMETERED, wifiCharging.requiredNetworkType)
        assertTrue(wifiCharging.requiresCharging())

        val anyNetwork = SyncWorkScheduler.buildRecordingConstraints(
            SyncPreferences(wifiOnlyForRecordings = false, requireChargingForRecordings = false),
        )
        assertEquals(NetworkType.CONNECTED, anyNetwork.requiredNetworkType)
        assertFalse(anyNetwork.requiresCharging())
    }

    @Test
    fun `notification sanitizer redacts phone numbers`() {
        val sanitized = NotificationTextSanitizer.sanitize("Failed exporting +1 (555) 123-4567")
        assertFalse(sanitized.contains("4567"))
        assertTrue(sanitized.contains("[redacted]"))
    }
}
