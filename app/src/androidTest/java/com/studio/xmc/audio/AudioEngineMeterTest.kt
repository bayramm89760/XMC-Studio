package com.studio.xmc.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioEngineMeterTest {
    @Test
    fun analogSynthWithStockEffectsProducesAudio() {
        val engine = AudioEngine()
        assertTrue("Audio engine failed to start", engine.start())

        try {
            engine.setChannelGain(0, 1f)
            engine.setChannelInstrument(0, "stock.synth.analog")
            engine.setChannelParam(0, AudioEngine.P_CUTOFF, 0.75f)
            engine.setChannelParam(0, AudioEngine.P_RESONANCE, 0.4f)
            engine.setChannelParam(0, AudioEngine.P_ANALOG_DETUNE, 0.5f)
            engine.setChannelParam(0, AudioEngine.P_DISTORTION_DRIVE, 0.25f)
            engine.setChannelParam(0, AudioEngine.P_DISTORTION_MIX, 0.8f)
            engine.setChannelParam(0, AudioEngine.P_COMP_THRESHOLD, 0.7f)
            engine.setChannelParam(0, AudioEngine.P_COMP_RATIO, 0.2f)
            engine.setChannelParam(0, AudioEngine.P_COMP_ATTACK, 0.5f)
            engine.setChannelParam(0, AudioEngine.P_COMP_RELEASE, 0.5f)
            engine.setChannelParam(0, AudioEngine.P_COMP_KNEE, 0.5f)
            engine.setChannelParam(0, AudioEngine.P_COMP_MAKEUP, 0.2f)
            engine.noteOn(0, 60, 1f)

            var peak = 0f
            repeat(20) {
                Thread.sleep(25)
                peak = maxOf(peak, engine.getChannelLevelL(0), engine.getChannelLevelR(0))
            }
            assertTrue("Analog synth/effect chain rendered silence: $peak", peak > 0.01f)
        } finally {
            engine.allNotesOff()
            engine.release()
        }
    }

    @Test
    fun channelPanRoutesAudioToLeftAndRightMeters() {
        val engine = AudioEngine()
        assertTrue("Audio engine failed to start", engine.start())

        try {
            engine.setMasterGain(1f)
            engine.setChannelGain(0, 1f)
            engine.setChannelInstrument(0, "stock.synth.simple")
            engine.setChannelPan(0, -1f)
            engine.noteOn(0, 69, 1f)
            val leftPeak = waitForChannelPeak(engine, left = true)
            val rightLeak = waitForChannelPeak(engine, left = false)
            engine.noteOff(0, 69)
            Thread.sleep(400)

            engine.setChannelPan(0, 1f)
            engine.noteOn(0, 69, 1f)
            val rightPeak = waitForChannelPeak(engine, left = false)
            val leftLeak = waitForChannelPeak(engine, left = true)

            assertTrue("Hard-left pan did not reach the left channel: $leftPeak", leftPeak > 0.01f)
            assertTrue("Hard-left pan leaked into the right channel: $rightLeak", rightLeak < leftPeak * 0.05f)
            assertTrue("Hard-right pan did not reach the right channel: $rightPeak", rightPeak > 0.01f)
            assertTrue("Hard-right pan leaked into the left channel: $leftLeak", leftLeak < rightPeak * 0.05f)
        } finally {
            engine.allNotesOff()
            engine.release()
        }
    }

    @Test
    fun noteOutputDrivesChannelAndMasterMeters() {
        val engine = AudioEngine()
        assertTrue("Audio engine failed to start", engine.start())

        try {
            engine.setMasterGain(1f)
            engine.setChannelGain(0, 1f)
            engine.setChannelPan(0, 0f)
            engine.noteOn(0, 69, 1f)

            var channelPeak = 0f
            var masterPeak = 0f
            for (attempt in 0 until 40) {
                Thread.sleep(25)
                channelPeak = maxOf(
                    channelPeak,
                    engine.getChannelLevelL(0),
                    engine.getChannelLevelR(0)
                )
                masterPeak = maxOf(
                    masterPeak,
                    engine.getMasterLevelL(),
                    engine.getMasterLevelR()
                )
                if (channelPeak > 0.01f && masterPeak > 0.01f) break
            }

            assertTrue("Channel meter did not detect the playing note: $channelPeak", channelPeak > 0.01f)
            assertTrue("Master meter did not detect the playing note: $masterPeak", masterPeak > 0.01f)
        } finally {
            engine.allNotesOff()
            engine.release()
        }
    }

    private fun waitForChannelPeak(engine: AudioEngine, left: Boolean): Float {
        var peak = 0f
        repeat(20) {
            Thread.sleep(25)
            peak = maxOf(
                peak,
                if (left) engine.getChannelLevelL(0) else engine.getChannelLevelR(0)
            )
        }
        return peak
    }
}
