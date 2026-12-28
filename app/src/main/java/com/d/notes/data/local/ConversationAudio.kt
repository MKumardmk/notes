package com.d.notes.data.local

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.sqrt

/**
 * Streams 16-bit PCM into a WAV file with a correct RIFF header. The data-size fields are
 * patched on [close], so a segment of any length is written without knowing its size up front.
 * Uses a seekable [RandomAccessFile] (a local temp file), never a one-shot SAF stream.
 */
class WavFileWriter(
    file: File,
    private val sampleRate: Int,
    private val channels: Int = 1,
    private val bitsPerSample: Int = 16,
) {
    private val raf = RandomAccessFile(file, "rw")
    private var dataSize = 0
    private var closed = false

    init {
        raf.setLength(0)
        raf.write(ByteArray(HEADER_SIZE)) // placeholder, patched on close()
    }

    fun write(bytes: ByteArray, length: Int = bytes.size) {
        check(!closed) { "WavFileWriter already closed" }
        raf.write(bytes, 0, length)
        dataSize += length
    }

    /** Patches the RIFF/data sizes and closes the file. Idempotent. */
    fun close() {
        if (closed) return
        closed = true
        raf.seek(0)
        raf.write(buildHeader(dataSize))
        raf.fd.sync()
        raf.close()
    }

    private fun buildHeader(dataLen: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val h = ByteArray(HEADER_SIZE)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(h, 0)
        putLe32(h, 4, 36 + dataLen)
        "WAVE".toByteArray(Charsets.US_ASCII).copyInto(h, 8)
        "fmt ".toByteArray(Charsets.US_ASCII).copyInto(h, 12)
        putLe32(h, 16, 16)              // PCM fmt chunk size
        putLe16(h, 20, 1)              // audio format = PCM
        putLe16(h, 22, channels)
        putLe32(h, 24, sampleRate)
        putLe32(h, 28, byteRate)
        putLe16(h, 32, blockAlign)
        putLe16(h, 34, bitsPerSample)
        "data".toByteArray(Charsets.US_ASCII).copyInto(h, 36)
        putLe32(h, 40, dataLen)
        return h
    }

    companion object {
        const val HEADER_SIZE = 44

        fun putLe32(b: ByteArray, off: Int, v: Int) {
            b[off] = (v and 0xFF).toByte()
            b[off + 1] = (v ushr 8 and 0xFF).toByte()
            b[off + 2] = (v ushr 16 and 0xFF).toByte()
            b[off + 3] = (v ushr 24 and 0xFF).toByte()
        }

        fun putLe16(b: ByteArray, off: Int, v: Int) {
            b[off] = (v and 0xFF).toByte()
            b[off + 1] = (v ushr 8 and 0xFF).toByte()
        }
    }
}

/** Root-mean-square loudness of a 16-bit little-endian PCM frame, 0..32767. */
object PcmRms {
    fun rms(pcm: ByteArray, length: Int = pcm.size): Double {
        val samples = length / 2
        if (samples == 0) return 0.0
        var sumSquares = 0.0
        var i = 0
        while (i + 1 < length) {
            val sample = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
            val s = sample.toShort().toInt()
            sumSquares += (s.toDouble() * s)
            i += 2
        }
        return sqrt(sumSquares / samples)
    }
}

/** What the detector decided for the frame just fed in. */
enum class VadEvent { NONE, SPEECH_STARTED, SPEECH_ENDED }

/**
 * Energy-based voice-activity detector. A frame counts as speech when its loudness clears an
 * adaptive noise floor (and an absolute minimum). Speech must be sustained for [startSpeechMs]
 * to open a segment; the segment ends after [silenceTimeoutMs] of continuous silence.
 *
 * Pure logic (no Android), driven by per-frame RMS values, so it is unit-testable.
 */
class VoiceActivityDetector(
    private val frameMs: Int,
    private val startSpeechMs: Int = 240,
    val silenceTimeoutMs: Int = 20_000,
    private val absoluteThreshold: Double = 550.0,
    private val speechFactor: Double = 2.5,
    private val noiseFloorAdapt: Double = 0.05,
) {
    var recording = false
        private set
    var lastFrameWasSpeech = false
        private set

    private var noiseFloor = absoluteThreshold
    private var speechRunMs = 0
    private var silenceRunMs = 0

    /** Feeds one frame's RMS and returns the resulting state transition, if any. */
    fun feed(rms: Double): VadEvent {
        val threshold = maxOf(absoluteThreshold, noiseFloor * speechFactor)
        val isSpeech = rms > threshold
        lastFrameWasSpeech = isSpeech

        // Let the noise floor drift toward quiet frames only, so speech never raises it.
        if (!isSpeech) {
            noiseFloor += (rms - noiseFloor) * noiseFloorAdapt
        }

        if (!recording) {
            if (isSpeech) {
                speechRunMs += frameMs
                if (speechRunMs >= startSpeechMs) {
                    recording = true
                    speechRunMs = 0
                    silenceRunMs = 0
                    return VadEvent.SPEECH_STARTED
                }
            } else {
                speechRunMs = 0
            }
            return VadEvent.NONE
        }

        // recording
        if (isSpeech) {
            silenceRunMs = 0
        } else {
            silenceRunMs += frameMs
            if (silenceRunMs >= silenceTimeoutMs) {
                recording = false
                silenceRunMs = 0
                return VadEvent.SPEECH_ENDED
            }
        }
        return VadEvent.NONE
    }

    /** Current trailing-silence duration, used to trim silence from the end of a segment. */
    val trailingSilenceMs: Int get() = silenceRunMs
}
