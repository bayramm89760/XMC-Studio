package com.studio.xmc.export

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.media.MediaExtractor
import android.media.MediaFormat
import com.studio.xmc.TrackManager
import com.studio.xmc.audio.AudioEngine
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioExportEncodingTest {

    @Test
    fun wavExportUsesPcm16StereoHeader() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pcm = createSilentPcm(context.cacheDir)
        val encoded = File.createTempFile("xmc-wav-test-", ".wav", context.cacheDir)
        try {
            WaveExporter.writeWav(pcm, encoded)
            DataInputStream(encoded.inputStream()).use { input ->
                val header = ByteArray(44)
                input.readFully(header)
                val values = java.nio.ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                assertTrue(String(header, 0, 4, Charsets.US_ASCII) == "RIFF")
                assertTrue(String(header, 8, 4, Charsets.US_ASCII) == "WAVE")
                assertTrue(String(header, 36, 4, Charsets.US_ASCII) == "data")
                assertTrue("WAV must contain PCM16 data", values.getShort(20).toInt() == 1)
                assertTrue("WAV must be stereo", values.getShort(22).toInt() == 2)
                assertTrue("WAV sample rate is incorrect", values.getInt(24) == 48000)
                assertTrue("WAV must be 16-bit", values.getShort(34).toInt() == 16)
                assertTrue("WAV data length is incorrect", values.getInt(40) == 4096 * 4)
            }
            assertTrue("WAV file length is incorrect", encoded.length() == 44L + pcm.length())
        } finally {
            pcm.delete()
            encoded.delete()
        }
    }

    @Test
    fun mp3EncoderWritesMpegAudioFrames() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pcm = createSilentPcm(context.cacheDir)
        val encoded = File.createTempFile("xmc-mp3-test-", ".mp3", context.cacheDir)
        try {
            WaveExporter.encodeMp3(pcm, encoded)
            val header = encoded.inputStream().use { input ->
                byteArrayOf(input.read().toByte(), input.read().toByte())
            }
            assertTrue("MP3 output is empty", encoded.length() > 0)
            assertTrue(
                "Output does not start with an MPEG audio frame",
                (header[0].toInt() and 0xFF) == 0xFF &&
                    (header[1].toInt() and 0xE0) == 0xE0
            )
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(encoded.absolutePath)
                assertTrue("MP3 output has no audio track", extractor.trackCount > 0)
                assertEquals(
                    MediaFormat.MIMETYPE_AUDIO_MPEG,
                    extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME)
                )
            } finally {
                extractor.release()
            }
        } finally {
            pcm.delete()
            encoded.delete()
        }
    }

    @Test
    fun opusEncoderWritesOggContainer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pcm = createSilentPcm(context.cacheDir)
        val encoded = File.createTempFile("xmc-ogg-test-", ".ogg", context.cacheDir)
        try {
            WaveExporter.encodeOggOpus(pcm, encoded)
            val signature = encoded.inputStream().use { input ->
                ByteArray(4).also { input.read(it) }
            }
            assertTrue("Ogg output is empty", encoded.length() > 0)
            assertTrue("Output is not an Ogg container", signature.decodeToString() == "OggS")
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(encoded.absolutePath)
                assertTrue("Ogg output has no audio track", extractor.trackCount > 0)
                assertEquals(
                    MediaFormat.MIMETYPE_AUDIO_OPUS,
                    extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME)
                )
            } finally {
                extractor.release()
            }
        } finally {
            pcm.delete()
            encoded.delete()
        }
    }

    @Test
    fun wavExportRendersNotesAndRestartsRealtimeEngine() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = TrackManager()
        val track = manager.addTrack()!!
        val clip = manager.addClip(track.id, 0f, 1f)!!
        clip.notes.add(TrackManager.ClipNote(pitch = 60, startStep = 0f, lengthSteps = 4f))
        val engine = AudioEngine()
        assertTrue("Audio engine failed to start", engine.start())
        engine.setChannelGain(0, 1f)
        engine.setChannelInstrument(0, "stock.synth.simple")

        var uri: android.net.Uri? = null
        try {
            val result = WaveExporter.export(
                context = context,
                trackManager = manager,
                audioEngine = engine,
                bpm = 120f,
                durationSeconds = 1f,
                format = AudioExportFormat.WAV,
                progress = {}
            )
            uri = result.uri
            assertTrue("Realtime audio engine was not restarted", engine.isRunning)
            val audioBytes = context.contentResolver.openInputStream(result.uri)!!.use { input ->
                input.skip(44)
                ByteArray(4096).also { input.read(it) }
            }
            assertTrue("Rendered WAV contains silence", audioBytes.any { it.toInt() != 0 })
        } finally {
            uri?.let { context.contentResolver.delete(it, null, null) }
            engine.release()
        }
    }

    private fun createSilentPcm(directory: File): File =
        File.createTempFile("xmc-pcm-test-", ".pcm", directory).apply {
            FileOutputStream(this).use { it.write(ByteArray(4096 * 4)) }
        }
}
