package com.studio.xmc.project

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.studio.xmc.TrackManager
import com.studio.xmc.audio.AudioEngine
import com.studio.xmc.plugin.PluginRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipMuteSerializationTest {

    @Test
    fun mutedClipStateSurvivesProjectSaveAndLoad() {
        val manager = TrackManager()
        val track = manager.addTrack()!!
        val clip = manager.addClip(track.id, 0f)!!
        assertTrue(manager.setClipMuted(clip.id, true))

        val project = ProjectSerializer.fromTrackManager(
            trackManager = manager,
            bpm = 120f,
            quantize = 16,
            name = "Test",
            created = 1L
        )
        val restored = ProjectSerializer.fromJson(ProjectSerializer.toJson(project))!!

        assertTrue(restored.clips.single().muted)
    }

    @Test
    fun aapInstrumentAndEffectStatesRoundTrip() {
        val instrumentState = byteArrayOf(0, 1, -1, 42)
        val effectState = byteArrayOf(7, 0, 3)
        val manager = TrackManager()
        val track = manager.addTrack()!!
        manager.setAapPlugin(
            track.id,
            "com.example.instrument",
            "com.example.instrument.Service",
            "urn:example:instrument",
            "Instrument",
            instrumentState
        )
        assertTrue(
            manager.addAapEffect(
                track.id,
                TrackManager.AapEffect(
                    slot = 0,
                    packageName = "com.example.effect",
                    serviceName = "com.example.effect.Service",
                    pluginId = "urn:example:effect",
                    pluginName = "Effect",
                    state = effectState
                )
            )
        )

        val project = ProjectSerializer.fromTrackManager(manager, 120f, 16, "Test", 1L)
        val restored = ProjectSerializer.fromJson(ProjectSerializer.toJson(project))!!

        assertArrayEquals(instrumentState, checkNotNull(restored.tracks.single().aapState))
        assertArrayEquals(effectState, checkNotNull(restored.tracks.single().aapEffects.single().state))
    }

    @Test
    fun projectsWithoutAapStateRemainLoadable() {
        val restored = ProjectSerializer.fromJson(
            """{"tracks":[{"id":1,"aapPackageName":"com.example","aapServiceName":"Service","aapEffects":[{"slot":0,"packageName":"com.example","serviceName":"Service","pluginId":"urn:example","pluginName":"Effect"}]}]}"""
        )!!

        assertNull(restored.tracks.single().aapState)
        assertNull(restored.tracks.single().aapEffects.single().state)
    }

    @Test
    fun stockInstrumentAndEffectPresetValuesRoundTrip() {
        val manager = TrackManager()
        val track = manager.addTrack()!!
        val synth = manager.addPluginToTrack(
            track.id,
            PluginRegistry.findById("stock.synth.analog")!!
        )!!
        synth.params[AudioEngine.P_SYNTH_MONO] = 1f
        synth.params[AudioEngine.P_ANALOG_DETUNE] = 0.72f
        val reverb = manager.addPluginToTrack(
            track.id,
            PluginRegistry.findById("stock.effect.reverb")!!
        )!!
        reverb.enabled = false
        reverb.params[AudioEngine.P_REVERB_MIX] = 0.81f
        reverb.params[AudioEngine.P_REVERB_SIZE] = 0.42f
        manager.setSoundFont(track.id, "/files/samples/library.sf2", bank = 2, program = 17)
        manager.setSfz(track.id, "/files/sfz/kit/kit.sfz")

        val restored = ProjectSerializer.fromJson(
            ProjectSerializer.toJson(
                ProjectSerializer.fromTrackManager(manager, 120f, 1, "Test", 1L, quantizeIndex = 9)
            )
        )!!
        val restoredSynth = restored.tracks.single().plugins.first { it.pluginId == "stock.synth.analog" }
        val restoredReverb = restored.tracks.single().plugins.first { it.pluginId == "stock.effect.reverb" }

        assertEquals(1f, restoredSynth.params[AudioEngine.P_SYNTH_MONO])
        assertEquals(0.72f, restoredSynth.params[AudioEngine.P_ANALOG_DETUNE])
        assertTrue(!restoredReverb.enabled)
        assertEquals(0.81f, restoredReverb.params[AudioEngine.P_REVERB_MIX])
        assertEquals(0.42f, restoredReverb.params[AudioEngine.P_REVERB_SIZE])
        assertEquals(9, restored.quantizeIndex)
        assertEquals("/files/samples/library.sf2", restored.tracks.single().soundFontPath)
        assertEquals(2, restored.tracks.single().soundFontBank)
        assertEquals(17, restored.tracks.single().soundFontProgram)
        assertEquals("/files/sfz/kit/kit.sfz", restored.tracks.single().sfzPath)
    }
}
