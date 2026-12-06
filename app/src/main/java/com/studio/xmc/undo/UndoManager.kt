package com.studio.xmc.undo

import android.util.Log
import com.studio.xmc.TrackManager
import com.studio.xmc.audio.AudioEngine
import com.studio.xmc.plugin.PluginRegistry
import com.studio.xmc.project.ProjectSerializer

class UndoManager(
    private val trackManager: TrackManager,
    private val audioEngine: AudioEngine,
    private val maxSteps: Int = 50
) {
    data class Snapshot(
        val data: ProjectSerializer.ProjectData,
        val bpm: Float,
        val quantize: Int,
        val projectName: String
    )

    private val undoStack = mutableListOf<Snapshot>()
    private val redoStack = mutableListOf<Snapshot>()
    private var isRestoring = false

    private fun takeSnapshot(bpm: Float, quantize: Int, projectName: String): Snapshot {
        val data = ProjectSerializer.fromTrackManager(
            trackManager = trackManager,
            bpm = bpm,
            quantize = quantize,
            name = projectName,
            created = System.currentTimeMillis() // ✅ created parametresi eklendi
        )
        return Snapshot(data, bpm, quantize, projectName)
    }

    fun push(bpm: Float, quantize: Int, projectName: String) {
        if (isRestoring) return
        val snap = takeSnapshot(bpm, quantize, projectName)
        undoStack.add(snap)
        if (undoStack.size > maxSteps) undoStack.removeAt(0)
        redoStack.clear()
        Log.d("UndoManager", "Push: undo=${undoStack.size} redo=${redoStack.size}")
    }

    fun undo(bpm: Float, quantize: Int, projectName: String): Snapshot? {
        if (undoStack.size < 2) return null
        val current = undoStack.removeAt(undoStack.lastIndex)
        redoStack.add(current)
        val prev = undoStack.last()

        isRestoring = true
        restoreSnapshot(prev)
        isRestoring = false

        Log.d("UndoManager", "Undo: undo=${undoStack.size} redo=${redoStack.size}")
        return prev
    }

    fun redo(bpm: Float, quantize: Int, projectName: String): Snapshot? {
        if (redoStack.isEmpty()) return null
        val next = redoStack.removeAt(redoStack.lastIndex)
        undoStack.add(next)

        isRestoring = true
        restoreSnapshot(next)
        isRestoring = false

        Log.d("UndoManager", "Redo: undo=${undoStack.size} redo=${redoStack.size}")
        return next
    }

    private fun restoreSnapshot(snap: Snapshot) {
        trackManager.clearAll()

        snap.data.tracks.forEach { tData ->
            val t = trackManager.addTrackExplicit(
                tData.id, tData.name, tData.color,
                tData.gain, tData.pan, tData.mute, tData.solo,
                isAudioTrack = tData.isAudioTrack
            ) ?: return@forEach
            val channelIdx = trackManager.tracks.indexOfFirst { it.id == t.id }
            if (channelIdx >= 0) audioEngine.setChannelInstrument(channelIdx, "stock.synth.simple")

            tData.plugins.forEach { pData ->
                val pluginInfo = PluginRegistry.findById(pData.pluginId) ?: return@forEach
                val instance = trackManager.addPluginToTrack(t.id, pluginInfo) ?: return@forEach
                instance.enabled = pData.enabled
                if (channelIdx >= 0 && pluginInfo.category.name == "INSTRUMENT") {
                    audioEngine.setChannelInstrument(channelIdx, pluginInfo.id)
                }
                pData.params.forEach { (k, v) ->
                    instance.params[k] = v
                    if (channelIdx >= 0) audioEngine.setChannelParam(channelIdx, k, v)
                }
                if (channelIdx >= 0 && pluginInfo.category.name == "EFFECT") {
                    when (pluginInfo.id) {
                        "stock.effect.compressor" -> audioEngine.setChannelCompressor(
                            channelIdx,
                            instance.enabled,
                            pData.params[AudioEngine.P_COMP_THRESHOLD] ?: 0.7f,
                            1f + (pData.params[AudioEngine.P_COMP_RATIO] ?: (3f / 19f)) * 19f
                        )
                        "stock.effect.distortion" -> audioEngine.setChannelDistortion(
                            channelIdx,
                            instance.enabled,
                            pData.params[AudioEngine.P_DISTORTION_DRIVE] ?: 0.45f,
                            pData.params[AudioEngine.P_DISTORTION_MIX] ?: 1f
                        )
                    }
                }
            }

            if (channelIdx >= 0) {
                audioEngine.setChannelGain(channelIdx, tData.gain)
                audioEngine.setChannelPan(channelIdx, tData.pan)
                audioEngine.setChannelMute(channelIdx, tData.mute)
                audioEngine.setChannelSolo(channelIdx, tData.solo)
            }

        }

        snap.data.clips.forEach { cData ->
            val clip = trackManager.addClipExplicit(
                id = cData.id,
                trackId = cData.trackId,
                startBar = cData.startBar,
                lengthBars = cData.lengthBars,
                name = cData.name,
                muted = cData.muted,
                audioPath = cData.audioPath,
                audioPeaks = cData.audioPeaks,
                audioFrames = cData.audioFrames,
                audioGain = cData.audioGain,
                fadeInBars = cData.fadeInBars,
                fadeOutBars = cData.fadeOutBars,
                loopBars = cData.loopBars,
                pitchSemitones = cData.pitchSemitones,
                fineTuneCents = cData.fineTuneCents,
                timeStretch = cData.timeStretch
            ) ?: return@forEach
            cData.notes.forEach { nData ->
                clip.notes.add(
                    TrackManager.ClipNote(
                        pitch = nData.pitch,
                        startStep = nData.startStep,
                        lengthSteps = nData.lengthSteps,
                        velocity = nData.velocity,
                        slide = nData.slide,
                        pan = nData.pan
                    )
                )
            }
        }
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }
}