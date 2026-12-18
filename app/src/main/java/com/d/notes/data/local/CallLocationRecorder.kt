package com.d.notes.data.local

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.telephony.TelephonyManager
import com.d.notes.AppContainer
import com.d.notes.data.local.db.AppDatabase
import com.d.notes.data.local.db.LocationSampleEntity
import com.d.notes.domain.SyncEventLog
import com.d.notes.worker.SyncWorkScheduler
import com.d.notes.domain.usecase.LocationSample
import com.d.notes.domain.usecase.LocationSampleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class RoomLocationSampleRepository(private val database: AppDatabase) : LocationSampleRepository {
    private val dao get() = database.locationSampleDao()

    override suspend fun save(sample: LocationSample) {
        dao.insert(
            LocationSampleEntity(
                timestampEpochMs = sample.timestampEpochMs,
                latitude = sample.latitude,
                longitude = sample.longitude,
                accuracyMeters = sample.accuracyMeters,
            ),
        )
    }

    override suspend fun pending(): List<LocationSample> =
        dao.all().map { LocationSample(it.id, it.timestampEpochMs, it.latitude, it.longitude, it.accuracyMeters) }

    override suspend fun delete(ids: List<Long>) {
        if (ids.isNotEmpty()) dao.deleteByIds(ids)
    }

    override suspend fun deleteOlderThan(epochMs: Long) = dao.deleteOlderThan(epochMs)
}

/** Reads the device's current location with the platform LocationManager (no Play services needed). */
class DeviceLocationReader(context: Context) {
    private val locationManager = context.getSystemService(LocationManager::class.java)

    /** A fresh fix, or a recent cached one; null when location is off or nothing recent is known. */
    @SuppressLint("MissingPermission") // Callers check the location permissions first.
    suspend fun currentLocation(timeoutMs: Long): Location? {
        val manager = locationManager ?: return null
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
        }.filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val fresh = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val signal = CancellationSignal()
                    cont.invokeOnCancellation { signal.cancel() }
                    manager.getCurrentLocation(providers.first(), signal, Runnable::run) { location ->
                        if (cont.isActive) cont.resume(location)
                    }
                }
            }
            if (fresh != null) return fresh
        }
        return providers
            .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { ageMs(it) <= MAX_CACHED_AGE_MS }
            .maxByOrNull { it.elapsedRealtimeNanos }
    }

    private fun ageMs(location: Location): Long =
        TimeUnit.NANOSECONDS.toMillis(SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos)

    private companion object {
        const val MAX_CACHED_AGE_MS = 10 * 60 * 1000L
    }
}

/** Records the device's current location into the pending queue when the location timer fires. */
class LocationTracker(
    private val reader: DeviceLocationReader,
    private val samples: LocationSampleRepository,
    private val isEnabled: suspend () -> Boolean = { true },
    private val log: SyncEventLog = SyncEventLog.NONE,
) {
    suspend fun recordNow() {
        if (!isEnabled()) return
        val now = System.currentTimeMillis()
        val location = reader.currentLocation(LOCATION_TIMEOUT_MS)
        if (location == null) {
            log.log("location", "Location timer: no location available")
            return
        }
        samples.save(
            LocationSample(
                timestampEpochMs = now,
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
            ),
        )
        // Bound the queue if the spreadsheet is unreachable for a long time.
        samples.deleteOlderThan(now - RETENTION_MS)
        log.log("location", "Location timer: sample recorded")
    }

    private companion object {
        const val LOCATION_TIMEOUT_MS = 20_000L
        const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000
    }
}

/**
 * Wakes the app when a call ends (phone state back to IDLE), even if the app is closed, and
 * schedules the call-history export. Does nothing unless "Sync after every call" is on and the
 * call-log and phone permissions are granted. Location tracking is separate and timer-based.
 */
class CallEndedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        if (intent.getStringExtra(TelephonyManager.EXTRA_STATE) != TelephonyManager.EXTRA_STATE_IDLE) return
        val container = AppContainer.get(context)
        if (!container.permissionChecker.currentStatus().afterCallSyncReady) return

        val pending = goAsync()
        scope.launch {
            try {
                // Never crash the receiver: a failed schedule just misses this one after-call sync.
                runCatching {
                    if (container.preferencesRepository.preferences.first().syncAfterEachCall) {
                        SyncWorkScheduler.enqueueAfterCallSync(context.applicationContext)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
