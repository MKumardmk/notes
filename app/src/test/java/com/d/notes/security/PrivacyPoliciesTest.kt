package com.d.notes.security

import com.d.notes.domain.model.CallType
import com.d.notes.domain.model.NumberMaskingPolicy
import com.d.notes.domain.model.Recording
import com.d.notes.domain.model.RecordingState
import com.d.notes.domain.model.SyncFrequency
import com.d.notes.domain.model.SyncPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyPoliciesTest {

    @Test
    fun `sync preferences default to the configured sync behaviour`() {
        val prefs = SyncPreferences()

        // Local recordings are removed once Drive has a verified copy (saves phone storage).
        assertTrue(prefs.deleteLocalAfterVerifiedUpload)
        // Recordings upload over any network (including mobile data) by default.
        assertFalse(prefs.wifiOnlyForRecordings)
        assertEquals(SyncFrequency.EVERY_24_HOURS, prefs.recordingSyncFrequency)
        assertEquals(SyncFrequency.EVERY_24_HOURS, prefs.callLogSyncFrequency)
        assertEquals(SyncFrequency.EVERY_1_HOUR, prefs.locationSyncFrequency)
        assertFalse(prefs.locationTrackingEnabled)
        // Needs the phone permission, so it is opt-in.
        assertFalse(prefs.syncAfterEachCall)
        assertEquals(NumberMaskingPolicy.NONE, prefs.numberMaskingPolicy)
    }

    @Test
    fun `deletion guard blocks deletion unless verified and explicitly consented`() {
        val unverified = Recording(
            localUri = "content://tree/1",
            name = "call1.m4a",
            mimeType = "audio/mp4",
            sizeBytes = 1024L,
            modifiedAtEpochMs = 1_700_000_000_000L,
            state = RecordingState.UPLOADED_UNVERIFIED,
            driveFileId = "drive-123",
        )
        val verified = unverified.copy(state = RecordingState.VERIFIED)
        val verifiedWithoutDriveId = verified.copy(driveFileId = null)

        val disabledPrefs = SyncPreferences(deleteLocalAfterVerifiedUpload = false)
        val enabledPrefs = SyncPreferences(deleteLocalAfterVerifiedUpload = true)

        assertFalse(DeletionGuard.canDeleteLocally(verified, disabledPrefs, hasExplicitConsent = true))
        assertFalse(DeletionGuard.canDeleteLocally(verified, enabledPrefs, hasExplicitConsent = false))
        assertFalse(DeletionGuard.canDeleteLocally(unverified, enabledPrefs, hasExplicitConsent = true))
        assertFalse(DeletionGuard.canDeleteLocally(verifiedWithoutDriveId, enabledPrefs, hasExplicitConsent = true))
        assertTrue(DeletionGuard.canDeleteLocally(verified, enabledPrefs, hasExplicitConsent = true))
    }

    @Test
    fun `phone number masker applies configured policy`() {
        assertEquals("+15551234567", PhoneNumberMasker.mask("+15551234567", NumberMaskingPolicy.NONE))
        assertEquals("********4567", PhoneNumberMasker.mask("+15551234567", NumberMaskingPolicy.LAST_4))
        assertEquals("+1********67", PhoneNumberMasker.mask("+15551234567", NumberMaskingPolicy.MASK_MIDDLE))
        assertEquals("***", PhoneNumberMasker.mask("123", NumberMaskingPolicy.LAST_4))
    }

    @Test
    fun `stable key generator is deterministic and distinguishes distinct calls`() {
        val key1 = CallStableKeyGenerator.generate("+15551234567", CallType.INCOMING, 1_700_000_000_000L, 42L)
        val key2 = CallStableKeyGenerator.generate(" +15551234567 ", CallType.INCOMING, 1_700_000_000_000L, 42L)
        val key3 = CallStableKeyGenerator.generate("+15551234567", CallType.OUTGOING, 1_700_000_000_000L, 42L)

        assertEquals(key1, key2)
        assertNotEquals(key1, key3)
    }
}
