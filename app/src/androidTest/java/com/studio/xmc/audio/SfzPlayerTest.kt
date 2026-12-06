package com.studio.xmc.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class SfzPlayerTest {
    @Test
    fun presetWithRelativeSampleLoadsAndRenders() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val instrumentDir = File(context.cacheDir, "sfz-player-relative-${System.nanoTime()}")
            .apply { check(mkdirs()) }
        val sfzFile = File(instrumentDir, "preset.sfz").apply {
            writeText("<region> lokey=0 hikey=127 sample=tone.wav")
        }
        writeToneWav(File(instrumentDir, "tone.wav"))
        val engine = AudioEngine()
        assertTrue("Audio engine failed to start", engine.start())

        try {
            engine.setChannelGain(0, 1f)
            engine.setChannelInstrument(0, "stock.sfz")
            assertTrue("SFZ load request was rejected", engine.loadSfz(0, sfzFile.absolutePath))

            var loaded = false
            for (attempt in 0 until 400) {
                if (engine.isSfzLoaded(0)) {
                    loaded = true
                    break
                }
                assertTrue("SFZ preset load failed", !engine.isSfzLoadFailed(0))
                Thread.sleep(25)
            }
            assertTrue("SFZ preset with a relative WAV sample did not load", loaded)

            engine.noteOn(0, 60, 1f)
            var peak = 0f
            for (attempt in 0 until 80) {
                Thread.sleep(25)
                peak = maxOf(peak, engine.getChannelLevelL(0), engine.getChannelLevelR(0))
                if (peak > 0.01f) break
            }
            assertTrue("Relative SFZ sample rendered silence: $peak", peak > 0.01f)
        } finally {
            engine.allNotesOff()
            engine.unloadSfz(0)
            engine.release()
            instrumentDir.deleteRecursively()
        }
    }

    @Test
    fun selectedPresetLoadsWhileTrackIsMutedAndThenRenders() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sfzFile = File(context.cacheDir, "sfz-player-smoke.sfz").apply {
            writeText("<region> lokey=0 hikey=127 sample=*sine")
        }
        val engine = AudioEngine()
        assertTrue("Audio engine failed to start", engine.start())

        try {
            engine.setChannelGain(0, 1f)
            engine.setChannelInstrument(0, "stock.sfz")
            engine.setChannelMute(0, true)
            assertTrue("SFZ load request was rejected", engine.loadSfz(0, sfzFile.absolutePath))

            var loaded = false
            var failed = false
            for (attempt in 0 until 400) {
                if (engine.isSfzLoaded(0)) {
                    loaded = true
                    break
                }
                if (engine.isSfzLoadFailed(0)) {
                    failed = true
                    break
                }
                Thread.sleep(25)
            }
            assertTrue("SFZ preset load failed", !failed && loaded)

            engine.setChannelMute(0, false)
            engine.noteOn(0, 60, 1f)
            var peak = 0f
            for (attempt in 0 until 40) {
                Thread.sleep(25)
                peak = maxOf(peak, engine.getChannelLevelL(0), engine.getChannelLevelR(0))
                if (peak > 0.01f) break
            }
            assertTrue("Loaded SFZ preset rendered silence: $peak", peak > 0.01f)
        } finally {
            engine.allNotesOff()
            engine.unloadSfz(0)
            engine.release()
            sfzFile.delete()
        }
    }

    @Test
    fun presetWithMissingSampleIsReportedAsFailedInsteadOfLoaded() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sfzFile = File(context.cacheDir, "sfz-player-missing-sample.sfz").apply {
            writeText("<region> lokey=0 hikey=127 sample=missing-sample.wav")
        }
        val engine = AudioEngine()
        assertTrue("Audio engine failed to start", engine.start())

        try {
            engine.setChannelInstrument(0, "stock.sfz")
            assertTrue("SFZ load request was rejected", engine.loadSfz(0, sfzFile.absolutePath))

            var loaded = false
            var failed = false
            for (attempt in 0 until 400) {
                if (engine.isSfzLoaded(0)) {
                    loaded = true
                    break
                }
                if (engine.isSfzLoadFailed(0)) {
                    failed = true
                    break
                }
                Thread.sleep(25)
            }
            assertTrue("An SFZ with no playable sample regions must fail", failed && !loaded)
        } finally {
            engine.unloadSfz(0)
            engine.release()
            sfzFile.delete()
        }
    }

    private fun writeToneWav(file: File) {
        val frameCount = 4800
        val dataSize = frameCount * 2
        val wav = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray(Charsets.US_ASCII))
        wav.putInt(36 + dataSize)
        wav.put("WAVE".toByteArray(Charsets.US_ASCII))
        wav.put("fmt ".toByteArray(Charsets.US_ASCII))
        wav.putInt(16)
        wav.putShort(1)
        wav.putShort(1)
        wav.putInt(48000)
        wav.putInt(96000)
        wav.putShort(2)
        wav.putShort(16)
        wav.put("data".toByteArray(Charsets.US_ASCII))
        wav.putInt(dataSize)
        repeat(frameCount) { frame ->
            val sample = (sin(2.0 * PI * 440.0 * frame / 48000.0) * 12000).toInt()
            wav.putShort(sample.toShort())
        }
        file.writeBytes(wav.array())
    }
}
