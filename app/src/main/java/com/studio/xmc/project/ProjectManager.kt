package com.studio.xmc.project

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.util.Log
import com.studio.xmc.TrackManager
import com.studio.xmc.audio.AudioEngine
import com.studio.xmc.plugin.PluginRegistry
import java.io.File

class ProjectManager(
    private val context: Context,
    private val trackManager: TrackManager,
    private val audioEngine: AudioEngine
) {
    var currentProjectName: String = "Untitled"
        private set
    var currentProjectCreated: Long = System.currentTimeMillis()
        private set
    var loadedBpm: Float = 120f
        private set
    var loadedQuantize: Int = 4
        private set
    var loadedQuantizeIndex: Int? = null
        private set
    var isDirty: Boolean = false
        private set

    fun markDirty() { isDirty = true }
    fun markClean() { isDirty = false }

    fun hasStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    fun getManageStorageIntent(): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        } else null
    }

    fun save(
        bpm: Float,
        quantize: Int,
        name: String = currentProjectName,
        aapInstrumentStates: Map<Int, ByteArray> = emptyMap(),
        aapEffectStates: Map<Pair<Int, Int>, ByteArray> = emptyMap(),
        quantizeIndex: Int? = null
    ): Boolean {
        trackManager.tracks.forEach { track ->
            aapInstrumentStates[track.id]?.let { track.aapState = it.copyOf() }
            track.aapEffects.forEach { effect ->
                aapEffectStates[track.id to effect.slot]?.let { effect.state = it.copyOf() }
            }
        }
        val data = ProjectSerializer.fromTrackManager(
            trackManager = trackManager,
            bpm = bpm,
            quantize = quantize,
            name = name,
            created = currentProjectCreated,
            quantizeIndex = quantizeIndex
        )

        val json = ProjectSerializer.toJson(data)
        val ok = ProjectStorage.saveProject(context, name, json)
        if (ok) {
            currentProjectName = name
            ProjectStorage.setLastProjectName(context, name)
            markClean()
            Log.d("ProjectManager", "Saved: $name")
        }
        return ok
    }

    fun load(file: File): Boolean {
        val json = ProjectStorage.loadProject(context, file) ?: return false
        val data = ProjectSerializer.fromJson(json) ?: return false
        trackManager.clearAll()

        data.tracks.forEach { tData ->
            val t = trackManager.addTrackExplicit(
                tData.id, tData.name, tData.color,
                tData.gain, tData.pan, tData.mute, tData.solo, tData.armed, tData.isAudioTrack
            ) ?: return@forEach
            t.samplePath = tData.samplePath
            t.soundFontPath = tData.soundFontPath
            t.soundFontBank = tData.soundFontBank
            t.soundFontProgram = tData.soundFontProgram
            t.sfzPath = tData.sfzPath
            t.rackPads.putAll(tData.rackPads)
            val channelIdx = trackManager.tracks.indexOfFirst { it.id == t.id }
            if (channelIdx >= 0) {
                audioEngine.setChannelInstrument(channelIdx, "stock.synth.simple")
                resetStockEffects(channelIdx)
            }
            tData.plugins.forEach { pData ->
                val pluginInfo = PluginRegistry.findById(pData.pluginId) ?: return@forEach
                val instance = trackManager.addPluginToTrack(t.id, pluginInfo) ?: return@forEach
                instance.enabled = pData.enabled
                if (channelIdx >= 0 && pluginInfo.category.name == "INSTRUMENT") {
                    audioEngine.setChannelInstrument(channelIdx, pluginInfo.id)
                }
                pData.params.forEach { (k, v) ->
                    instance.params[k] = v
                    if (channelIdx >= 0) {
                        if (pluginInfo.id == "stock.sampler") audioEngine.setSamplerParam(channelIdx, k, v)
                        else audioEngine.setChannelParam(channelIdx, k, v)
                    }
                }
                if (channelIdx >= 0 && pluginInfo.id == "stock.sampler") {
                    tData.samplePath?.let { samplePath ->
                        val sampleFile = File(samplePath)
                        if (sampleFile.isFile) {
                            if (!audioEngine.loadSample(channelIdx, sampleFile.absolutePath)) {
                                Log.e("ProjectManager", "Could not reload sampler sample: ${sampleFile.absolutePath}")
                            }
                        } else {
                            Log.w("ProjectManager", "Saved sampler sample is missing: ${sampleFile.absolutePath}")
                        }
                    }
                }
                if (channelIdx >= 0 && pluginInfo.id == "stock.soundfont") {
                    tData.soundFontPath?.let { sfPath ->
                        val sfFile = File(sfPath)
                        if (sfFile.isFile) {
                            if (audioEngine.loadSoundFont(channelIdx, sfFile.absolutePath)) {
                                audioEngine.setSoundFontPreset(channelIdx, tData.soundFontBank, tData.soundFontProgram)
                            } else {
                                Log.e("ProjectManager", "Could not reload soundfont: ${sfFile.absolutePath}")
                            }
                        } else {
                            Log.w("ProjectManager", "Saved soundfont is missing: ${sfFile.absolutePath}")
                        }
                    }
                }
                if (channelIdx >= 0 && pluginInfo.id == "stock.sfz") {
                    tData.sfzPath?.let { sfzPath ->
                        val sfzFile = File(sfzPath)
                        if (sfzFile.isFile) {
                            if (!audioEngine.loadSfz(channelIdx, sfzFile.absolutePath)) {
                                Log.e("ProjectManager", "Could not reload SFZ: ${sfzFile.absolutePath}")
                            }
                        } else {
                            Log.w("ProjectManager", "Saved SFZ instrument is missing: ${sfzFile.absolutePath}")
                        }
                    }
                }
                if (channelIdx >= 0 && pluginInfo.category.name == "EFFECT") {
                    when (pluginInfo.id) {
                        "stock.effect.reverb" -> audioEngine.setChannelReverb(
                            channelIdx,
                            instance.enabled,
                            pData.params[AudioEngine.P_REVERB_MIX] ?: 0.3f,
                            pData.params[AudioEngine.P_REVERB_SIZE] ?: 0.65f,
                            pData.params[AudioEngine.P_REVERB_DAMPING] ?: 0.35f,
                            (pData.params[AudioEngine.P_REVERB_PRE_DELAY] ?: 0.2f) * 100f
                        )
                        "stock.effect.delay" -> {
                            val normalizedTime = pData.params[AudioEngine.P_DELAY_TIME] ?: 0.56f
                            val normalizedTone = pData.params[AudioEngine.P_DELAY_TONE]
                                ?: (kotlin.math.ln(12.0) / kotlin.math.ln(18.0)).toFloat()
                            audioEngine.setChannelDelay(
                                channelIdx,
                                instance.enabled,
                                30f * Math.pow(2000.0 / 30.0, normalizedTime.toDouble()).toFloat(),
                                pData.params[AudioEngine.P_DELAY_FEEDBACK] ?: 0.4f,
                                pData.params[AudioEngine.P_DELAY_MIX] ?: 0.3f,
                                (1000.0 * Math.pow(18.0, normalizedTone.toDouble())).toFloat(),
                                (pData.params[AudioEngine.P_DELAY_PING_PONG] ?: 0f) >= 0.5f
                            )
                        }
                        "stock.effect.eq" -> audioEngine.setChannelEQEnabled(channelIdx, instance.enabled)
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
                        "stock.effect.chorus", "stock.effect.flanger" -> {
                            val rate = (0.1 * Math.pow(
                                100.0,
                                (pData.params[AudioEngine.P_CHORUS_RATE] ?: 0.5f).toDouble()
                            )).toFloat()
                            val depth = (pData.params[AudioEngine.P_CHORUS_DEPTH] ?: 0.4f) * 10f
                            val mix = pData.params[AudioEngine.P_CHORUS_MIX] ?: 0.5f
                            val feedback = (pData.params[AudioEngine.P_CHORUS_FEEDBACK] ?: 0.2f) * 0.9f
                            val typeParam = pData.params[AudioEngine.P_CHORUS_TYPE]
                            val flanger = typeParam?.let { it >= 0.5f }
                                ?: (pluginInfo.id == "stock.effect.flanger")
                            audioEngine.setChannelChorus(
                                channelIdx, instance.enabled, rate, depth, mix, feedback, flanger
                            )
                        }
                    }
                }
            }
            val aapPackageName = tData.aapPackageName
            val aapServiceName = tData.aapServiceName
            if (aapPackageName != null && aapServiceName != null) {
                trackManager.setAapPlugin(
                    t.id,
                    aapPackageName,
                    aapServiceName,
                    tData.aapPluginId,
                    tData.aapPluginName,
                    tData.aapState
                )
            }
            tData.aapEffects.forEach { effect ->
                trackManager.addAapEffect(
                    t.id,
                    TrackManager.AapEffect(
                        slot = effect.slot,
                        packageName = effect.packageName,
                        serviceName = effect.serviceName,
                        pluginId = effect.pluginId,
                        pluginName = effect.pluginName,
                        state = effect.state?.copyOf()
                    )
                )
            }
            if (channelIdx >= 0) {
                audioEngine.setChannelGain(channelIdx, tData.gain)
                audioEngine.setChannelPan(channelIdx, tData.pan)
                audioEngine.setChannelMute(channelIdx, tData.mute)
                audioEngine.setChannelSolo(channelIdx, tData.solo)
                if (tData.rackPads.isNotEmpty()) {
                    val hasDrumPads = tData.plugins.any { it.pluginId == "stock.drums.rack" }
                    tData.rackPads.forEach { (pad, path) ->
                        if (File(path).isFile) {
                            audioEngine.loadRackPad(channelIdx, pad, path)
                        } else {
                            Log.w("ProjectManager", "Pad sample not found: $path")
                        }
                    }
                    audioEngine.setRackEnabled(channelIdx, hasDrumPads)
                }
            }
        }

        data.clips.forEach { cData ->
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
            cData.notes.forEach { nData -> clip.notes.add(TrackManager.ClipNote(pitch = nData.pitch, startStep = nData.startStep, lengthSteps = nData.lengthSteps, velocity = nData.velocity, slide = nData.slide, pan = nData.pan)) }

            if (clip.isAudio) {
                val path = clip.audioPath
                if (path != null && !File(path).isFile) {
                    Log.w("ProjectManager", "Saved audio file not found: $path")
                }
            }
        }

        currentProjectName = data.name
        currentProjectCreated = data.created
        loadedBpm = data.bpm
        loadedQuantize = data.quantize
        loadedQuantizeIndex = data.quantizeIndex
        ProjectStorage.setLastProjectName(context, data.name)
        markClean()
        return true
    }

    fun newProject(name: String) {
        trackManager.clearAll()
        repeat(4) {
            val track = trackManager.addTrack() ?: return@repeat
            val channelId = trackManager.tracks.indexOfFirst { it.id == track.id }
            if (channelId >= 0) {
                audioEngine.setChannelInstrument(channelId, "stock.synth.simple")
                resetStockEffects(channelId)
                audioEngine.setChannelGain(channelId, 1f)
                audioEngine.setChannelPan(channelId, 0f)
                audioEngine.setChannelMute(channelId, false)
                audioEngine.setChannelSolo(channelId, false)
            }
        }
        currentProjectName = name
        currentProjectCreated = System.currentTimeMillis()
        loadedBpm = 120f
        loadedQuantize = 4
        loadedQuantizeIndex = 3
        markClean()
    }

    fun loadLastOrCreateDefault() {
        val lastName = ProjectStorage.getLastProjectName(context)
        if (lastName != null) {
            val dir = ProjectStorage.getProjectDir(context)
            val file = File(dir, "$lastName.xmc")
            if (file.exists() && load(file)) return
        }
        newProject("Untitled")
    }

    private fun resetStockEffects(channelId: Int) {
        audioEngine.setChannelReverb(channelId, false, 0.3f, 0.65f, 0.35f, 20f)
        val delayTime = 0.56f
        val delayTone = (kotlin.math.ln(12.0) / kotlin.math.ln(18.0)).toFloat()
        audioEngine.setChannelDelay(
            channelId,
            false,
            30f * Math.pow(2000.0 / 30.0, delayTime.toDouble()).toFloat(),
            0.4f,
            0.3f,
            (1000.0 * Math.pow(18.0, delayTone.toDouble())).toFloat(),
            false
        )

        audioEngine.setChannelParam(channelId, AudioEngine.P_EQ_LOW, 0.5f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_EQ_MID, 0.5f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_EQ_HIGH, 0.5f)
        val frequencies = floatArrayOf(40f, 100f, 250f, 600f, 1500f, 4000f, 10000f)
        frequencies.forEachIndexed { band, frequency ->
            audioEngine.setChannelParam(
                channelId,
                AudioEngine.P_EQ_BAND_FREQ_BASE + band,
                (kotlin.math.ln((frequency / 20f).toDouble()) / kotlin.math.ln(1000.0)).toFloat()
            )
            audioEngine.setChannelParam(channelId, AudioEngine.P_EQ_BAND_GAIN_BASE + band, 0.5f)
            audioEngine.setChannelParam(
                channelId,
                AudioEngine.P_EQ_BAND_Q_BASE + band,
                (kotlin.math.ln(1.0 / 0.2) / kotlin.math.ln(60.0)).toFloat()
            )
        }
        audioEngine.setChannelParam(channelId, AudioEngine.P_EQ_LOW_CUT_FREQ, 0.12f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_EQ_HIGH_CUT_FREQ, 0.96f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_EQ_LOW_CUT_ENABLED, 0f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_EQ_HIGH_CUT_ENABLED, 0f)
        audioEngine.setChannelEQEnabled(channelId, false)

        audioEngine.setChannelParam(channelId, AudioEngine.P_COMP_THRESHOLD, 0.7f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_COMP_RATIO, 3f / 19f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_COMP_ATTACK, 2f / 3f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_COMP_RELEASE, 0.5f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_COMP_KNEE, 0.5f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_COMP_MAKEUP, 0f)
        audioEngine.setChannelCompressor(channelId, false, 0.7f, 4f)

        audioEngine.setChannelParam(channelId, AudioEngine.P_DISTORTION_DRIVE, 0.45f)
        audioEngine.setChannelParam(channelId, AudioEngine.P_DISTORTION_MIX, 1f)
        audioEngine.setChannelDistortion(channelId, false, 0.45f, 1f)
    }
}