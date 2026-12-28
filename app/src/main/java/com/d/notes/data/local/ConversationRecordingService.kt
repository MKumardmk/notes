package com.d.notes.data.local

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.d.notes.AppContainer
import com.d.notes.MainActivity
import com.d.notes.R
import com.d.notes.worker.SyncWorkScheduler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Listens to the microphone continuously and, when it detects speech, records that stretch of
 * conversation to a WAV file in the user's selected folder (under a "Conversations" subfolder),
 * then kicks off the existing Drive upload. A segment ends after a configurable silence gap, and
 * the trailing silence is trimmed. Runs as a microphone foreground service so it keeps working
 * with the app closed or the screen off; Android requires the ongoing notification and shows the
 * mic indicator while it listens.
 */
class ConversationRecordingService : Service() {

    @Volatile
    private var running = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Started via startForegroundService(): we must call startForeground() promptly or the
        // system crashes the app. Do it first (safely), then decide whether we can actually record.
        if (!hasMicPermission()) {
            startForegroundSafe(microphone = false)
            Log.w(TAG, "RECORD_AUDIO not granted; stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!startForegroundSafe(microphone = true)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            worker = Thread({ recordLoop() }, "conversation-rec").also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        worker?.join(2_000)
        worker = null
        super.onDestroy()
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Builds the channel/notification and enters the foreground; returns false if it threw. */
    private fun startForegroundSafe(microphone: Boolean): Boolean {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Conversation recording", NotificationManager.IMPORTANCE_LOW)
            channel.setShowBadge(false)
            manager.createNotificationChannel(channel)
        }
        val openApp = android.app.PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Conversation recording on")
            .setContentText("Listening; records automatically when it hears speech.")
            .setSmallIcon(R.drawable.ic_cloud_backup)
            .setOngoing(true)
            .setContentIntent(openApp)
            .build()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val type = if (microphone) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
                startForeground(NOTIFICATION_ID, notification, type)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed: ${e.message}")
            false
        }
    }

    private fun recordLoop() {
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        if (minBuffer <= 0) {
            Log.e(TAG, "AudioRecord unsupported config"); stopSelf(); return
        }
        val frameBytes = SAMPLE_RATE * FRAME_MS / 1000 * 2 // 16-bit mono
        val recorder = try {
            @Suppress("MissingPermission")
            AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, CHANNEL, ENCODING, maxOf(minBuffer, frameBytes * 4))
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord init failed: ${e.message}"); stopSelf(); return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord not initialized"); recorder.release(); stopSelf(); return
        }

        val vad = VoiceActivityDetector(frameMs = FRAME_MS, silenceTimeoutMs = silenceTimeoutMs())
        val preRoll = PreRollBuffer(maxBytes = SAMPLE_RATE * PRE_ROLL_MS / 1000 * 2, frameBytes = frameBytes)
        val pendingSilence = ArrayList<ByteArray>()
        var writer: WavFileWriter? = null
        var tempFile: File? = null
        val frame = ByteArray(frameBytes)

        recorder.startRecording()
        ConversationRecordingStatus.onStarted()
        log("Conversation listening started")
        try {
            while (running) {
                var off = 0
                while (off < frameBytes) {
                    val read = recorder.read(frame, off, frameBytes - off)
                    if (read <= 0) break
                    off += read
                }
                if (off < frameBytes) continue
                val rms = PcmRms.rms(frame, frameBytes)
                preRoll.add(frame)

                when (vad.feed(rms)) {
                    VadEvent.SPEECH_STARTED -> {
                        ConversationRecordingStatus.setPhase(ConversationRecordingStatus.Phase.RECORDING)
                        tempFile = File(cacheDir, "conv_${System.currentTimeMillis()}.wav")
                        writer = WavFileWriter(tempFile!!, SAMPLE_RATE).also { w ->
                            preRoll.drainInto { bytes -> w.write(bytes) }
                        }
                        pendingSilence.clear()
                    }
                    VadEvent.SPEECH_ENDED -> {
                        writer?.close()
                        finalizeSegment(tempFile)
                        ConversationRecordingStatus.setPhase(ConversationRecordingStatus.Phase.LISTENING)
                        writer = null
                        tempFile = null
                        pendingSilence.clear()
                    }
                    VadEvent.NONE -> {
                        val w = writer
                        if (w != null) {
                            if (vad.lastFrameWasSpeech) {
                                // Resumed speech: keep the gap, then this frame.
                                pendingSilence.forEach { w.write(it) }
                                pendingSilence.clear()
                                w.write(frame.copyOf())
                            } else {
                                // Hold silence; it is trimmed if the segment ends, kept if speech resumes.
                                pendingSilence.add(frame.copyOf())
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "record loop error: ${e.message}")
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
            // Flush any in-progress segment so no audio is lost on stop.
            writer?.let { runCatching { it.close() }; finalizeSegment(tempFile) }
            ConversationRecordingStatus.onStopped()
            log("Conversation listening stopped")
        }
    }

    /** Copies the finished temp WAV into the user's folder and triggers the Drive upload. */
    private fun finalizeSegment(temp: File?) {
        if (temp == null || !temp.exists() || temp.length() <= WavFileWriter.HEADER_SIZE.toLong()) {
            temp?.delete()
            return
        }
        val svc = this
        val prefs = runCatching { runBlocking { AppContainer.get(svc).preferencesRepository.preferences.first() } }.getOrNull()
        val treeUri = prefs?.safTreeUri
        val name = "conversation_${TIMESTAMP.format(Date())}.wav"
        var saved = false
        if (!treeUri.isNullOrBlank()) {
            saved = runCatching { saveToTree(treeUri, name, temp) }.getOrDefault(false)
        }
        if (saved) {
            temp.delete()
            ConversationRecordingStatus.incrementRecorded()
            log("Conversation segment saved ($name); uploading")
            runCatching { SyncWorkScheduler.enqueueRecordingSync(applicationContext, prefs!!) }
        } else {
            // Keep the audio in app storage so it is never lost; it just can't auto-upload yet.
            val fallbackDir = File(getExternalFilesDir(null), "Conversations").apply { mkdirs() }
            runCatching { temp.copyTo(File(fallbackDir, name), overwrite = true) }
            temp.delete()
            Log.w(TAG, "No writable folder; kept conversation in app storage")
            log("Conversation segment kept in app storage (no writable folder selected)")
        }
    }

    private fun saveToTree(treeUri: String, name: String, temp: File): Boolean {
        val root = DocumentFile.fromTreeUri(this, Uri.parse(treeUri)) ?: return false
        if (!root.canWrite()) return false
        val dir = root.findFile(SUBDIR)?.takeIf { it.isDirectory } ?: root.createDirectory(SUBDIR) ?: return false
        val doc = dir.createFile("audio/wav", name) ?: return false
        val out = contentResolver.openOutputStream(doc.uri) ?: return false
        out.use { o -> temp.inputStream().use { it.copyTo(o) } }
        return true
    }

    private fun silenceTimeoutMs(): Int {
        val svc = this
        val seconds = runCatching {
            runBlocking { AppContainer.get(svc).preferencesRepository.preferences.first().conversationSilenceSeconds }
        }.getOrDefault(DEFAULT_SILENCE_SECONDS)
        return seconds * 1000
    }

    private fun log(message: String) {
        val svc = this
        runCatching { runBlocking { AppContainer.get(svc).syncLogger.log("conversation", message) } }
    }

    /** Fixed-size ring of recent frames so the first word before detection is not clipped. */
    private class PreRollBuffer(private val maxBytes: Int, frameBytes: Int) {
        private val frames = ArrayDeque<ByteArray>()
        private var bytes = 0
        fun add(frame: ByteArray) {
            frames.addLast(frame.copyOf())
            bytes += frame.size
            while (bytes > maxBytes && frames.isNotEmpty()) {
                bytes -= frames.removeFirst().size
            }
        }
        fun drainInto(write: (ByteArray) -> Unit) {
            frames.forEach(write)
            frames.clear()
            bytes = 0
        }
    }

    companion object {
        private const val TAG = "ConvRec"
        private const val CHANNEL_ID = "conversation_recording"
        private const val NOTIFICATION_ID = 4201
        private const val SAMPLE_RATE = 16_000
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val FRAME_MS = 20
        private const val PRE_ROLL_MS = 1_000
        private const val DEFAULT_SILENCE_SECONDS = 20
        private const val SUBDIR = "Conversations"
        private const val ACTION_STOP = "com.d.notes.CONVERSATION_STOP"

        private val TIMESTAMP = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

        fun start(context: Context) {
            val intent = Intent(context, ConversationRecordingService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ConversationRecordingService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
