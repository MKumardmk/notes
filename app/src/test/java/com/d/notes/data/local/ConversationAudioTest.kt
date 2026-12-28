package com.d.notes.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class ConversationAudioTest {

    private fun le32(b: ByteArray, off: Int) =
        (b[off].toInt() and 0xFF) or (b[off + 1].toInt() and 0xFF shl 8) or
            (b[off + 2].toInt() and 0xFF shl 16) or (b[off + 3].toInt() and 0xFF shl 24)

    private fun le16(b: ByteArray, off: Int) =
        (b[off].toInt() and 0xFF) or (b[off + 1].toInt() and 0xFF shl 8)

    @Test
    fun `wav header carries correct riff, format and data sizes`() {
        val file = File.createTempFile("conv", ".wav").apply { deleteOnExit() }
        val writer = WavFileWriter(file, sampleRate = 16_000)
        val payload = ByteArray(4000) { (it % 97).toByte() }
        writer.write(payload)
        writer.write(payload, 1000) // partial write
        writer.close()

        val header = ByteArray(44)
        RandomAccessFile(file, "r").use { it.readFully(header) }

        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(header, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(header, 36, 4, Charsets.US_ASCII))
        assertEquals(1, le16(header, 20))                 // PCM
        assertEquals(1, le16(header, 22))                 // mono
        assertEquals(16_000, le32(header, 24))            // sample rate
        assertEquals(16, le16(header, 34))                // bits per sample
        val dataLen = 4000 + 1000
        assertEquals(dataLen, le32(header, 40))           // data chunk size
        assertEquals(36 + dataLen, le32(header, 4))       // RIFF chunk size
        assertEquals(44L + dataLen, file.length())        // header + payload on disk
    }

    @Test
    fun `wav close is idempotent`() {
        val file = File.createTempFile("conv2", ".wav").apply { deleteOnExit() }
        val writer = WavFileWriter(file, 16_000)
        writer.write(ByteArray(200))
        writer.close()
        writer.close() // must not throw
        assertEquals(244L, file.length())
    }

    @Test
    fun `rms is the amplitude for a constant tone and zero for silence`() {
        val silence = ByteArray(640) // all zero
        assertEquals(0.0, PcmRms.rms(silence), 0.001)

        // 320 samples all equal to 1000 (little-endian 16-bit).
        val loud = ByteArray(640)
        for (i in 0 until 320) {
            loud[i * 2] = (1000 and 0xFF).toByte()
            loud[i * 2 + 1] = (1000 shr 8 and 0xFF).toByte()
        }
        assertEquals(1000.0, PcmRms.rms(loud), 0.001)
    }

    @Test
    fun `detector opens after sustained speech and closes after the silence timeout`() {
        // frameMs 20, start after 240ms (12 frames), end after 100ms silence (5 frames).
        val vad = VoiceActivityDetector(frameMs = 20, startSpeechMs = 240, silenceTimeoutMs = 100)
        val speech = 6000.0
        val quiet = 0.0

        var started = false
        // 11 speech frames: not yet enough to open.
        repeat(11) { assertTrue(vad.feed(speech) == VadEvent.NONE) }
        assertTrue(!vad.recording)
        // 12th frame crosses 240ms → opens.
        assertEquals(VadEvent.SPEECH_STARTED, vad.feed(speech))
        assertTrue(vad.recording)

        // A short gap under the timeout keeps it open.
        repeat(4) { assertEquals(VadEvent.NONE, vad.feed(quiet)) }
        assertTrue(vad.recording)
        // Speaking again resets the silence run.
        assertEquals(VadEvent.NONE, vad.feed(speech))
        // Now a full silence timeout closes the segment (5 frames = 100ms).
        repeat(4) { assertEquals(VadEvent.NONE, vad.feed(quiet)) }
        assertEquals(VadEvent.SPEECH_ENDED, vad.feed(quiet))
        assertTrue(!vad.recording)
        started = true
        assertTrue(started)
    }

    @Test
    fun `brief noise does not open a segment`() {
        val vad = VoiceActivityDetector(frameMs = 20, startSpeechMs = 240, silenceTimeoutMs = 100)
        // A few loud frames then quiet, repeatedly: never sustained enough to start.
        repeat(20) {
            vad.feed(6000.0)
            vad.feed(6000.0)
            repeat(5) { vad.feed(0.0) }
        }
        assertTrue(!vad.recording)
    }
}
