package com.d.notes.data.local

import android.content.Context
import com.d.notes.domain.SyncEventLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Appends detailed, timestamped sync activity to a local file that is later uploaded to Drive.
 * The file is capped so it can never grow without bound; the oldest lines are dropped first.
 */
class SyncLogger(context: Context) : SyncEventLog {

    private val appContext = context.applicationContext
    private val mutex = Mutex()
    private val file: File get() = File(appContext.filesDir, LOG_FILE_NAME)
    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(ZoneId.systemDefault())

    override suspend fun log(area: String, message: String) {
        val line = "${timeFormat.format(Instant.now())} [$area] $message\n"
        mutex.withLock {
            withContext(Dispatchers.IO) {
                runCatching {
                    file.appendText(line)
                    if (file.length() > MAX_BYTES) trimToTail()
                }
            }
        }
    }

    /** Current log contents, for uploading to Drive. */
    suspend fun snapshot(): String = mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching { if (file.exists()) file.readText() else "" }.getOrDefault("")
        }
    }

    /** Keeps only the most recent ~[KEEP_BYTES] bytes, aligned to a line boundary. */
    private fun trimToTail() {
        runCatching {
            val text = file.readText()
            val tail = text.takeLast(KEEP_BYTES)
            val aligned = tail.substringAfter('\n', tail)
            file.writeText("… (older entries trimmed)\n$aligned")
        }
    }

    private companion object {
        const val LOG_FILE_NAME = "sync_log.txt"
        const val MAX_BYTES = 256 * 1024
        const val KEEP_BYTES = 192 * 1024
    }
}
