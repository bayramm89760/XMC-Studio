package com.studio.xmc.project

import com.studio.xmc.TrackManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

object ProjectSerializer {
    data class ProjectData(
        var name: String = "Untitled",
        var created: Long = System.currentTimeMillis(),
        var bpm: Float = 120f,
        var quantize: Int = 16,
        var quantizeIndex: Int? = null,
        val tracks: MutableList<TrackData> = mutableListOf(),
        val clips: MutableList<ClipData> = mutableListOf()
    )

    data class TrackData(
        var id: Int = 0,
        var name: String = "",
        var color: Int = 0,
        var gain: Float = 1.0f,
        var pan: Float = 0.0f,
        var mute: Boolean = false,
        var solo: Boolean = false,
        val plugins: MutableList<PluginData> = mutableListOf(),
        var samplePath: String? = null,
        var soundFontPath: String? = null,
        var soundFontBank: Int = 0,
        var soundFontProgram: Int = 0,
        var sfzPath: String? = null,
        val aapEffects: MutableList<AapEffectData> = mutableListOf(),
        var aapPackageName: String? = null,
        var aapServiceName: String? = null,
        val aapParams: MutableMap<Int, Float> = mutableMapOf(),
        var aapPluginId: String? = null,
        var aapPluginName: String? = null,
        var aapState: ByteArray? = null,
        var armed: Boolean = false,
        var isAudioTrack: Boolean = false,
        val rackPads: MutableMap<Int, String> = mutableMapOf()
    )

    data class PluginData(var pluginId: String = "", var enabled: Boolean = true, val params: MutableMap<Int, Float> = mutableMapOf())
    data class AapEffectData(
        var slot: Int = 0,
        var packageName: String = "",
        var serviceName: String = "",
        var pluginId: String = "",
        var pluginName: String = "",
        var state: ByteArray? = null
    )
    data class ClipData(
        var id: Int = 0,
        var trackId: Int = 0,
        var startBar: Float = 0f,
        var lengthBars: Float = 0f,
        var name: String = "",
        var muted: Boolean = false,
        val notes: MutableList<NoteData> = mutableListOf(),
        var audioPath: String? = null,
        var audioPeaks: FloatArray? = null,
        var audioFrames: Int = 0,
        var audioGain: Float = 1f,
        var fadeInBars: Float = 0f,
        var fadeOutBars: Float = 0f,
        var loopBars: Float = 0f,
        var pitchSemitones: Float = 0f,
        var fineTuneCents: Float = 0f,
        var timeStretch: Float = 1f
    )
    data class NoteData(var pitch: Int = 0, var startStep: Float = 0f, var lengthSteps: Float = 0f, var velocity: Float = 0.8f, var slide: Float = -1f, var pan: Float = 0f)

    fun fromTrackManager(
        trackManager: TrackManager,
        bpm: Float,
        quantize: Int,
        name: String,
        created: Long,
        quantizeIndex: Int? = null
    ): ProjectData {
        val data = ProjectData(
            name = name,
            created = created,
            bpm = bpm,
            quantize = quantize,
            quantizeIndex = quantizeIndex
        )

        trackManager.tracks.forEach { track ->
            val tData = TrackData(
                id = track.id, name = track.name, color = track.color,
                gain = track.gain, pan = track.pan, mute = track.mute, solo = track.solo,
                samplePath = track.samplePath,
                soundFontPath = track.soundFontPath,
                soundFontBank = track.soundFontBank,
                soundFontProgram = track.soundFontProgram,
                sfzPath = track.sfzPath,
                aapPackageName = track.aapPackageName,
                aapServiceName = track.aapServiceName,
                aapParams = track.aapParams.toMutableMap(),
                aapPluginId = track.aapPluginId,
                aapPluginName = track.aapPluginName,
                aapState = track.aapState?.copyOf(),
                armed = track.armed,
                isAudioTrack = track.isAudioTrack,
                rackPads = track.rackPads.toMutableMap()
            )
            track.plugins.forEach { plugin ->
                tData.plugins.add(PluginData(pluginId = plugin.pluginInfo.id, enabled = plugin.enabled, params = plugin.params.toMutableMap()))
            }
            track.aapEffects.forEach { effect ->
                tData.aapEffects.add(
                    AapEffectData(
                        slot = effect.slot,
                        packageName = effect.packageName,
                        serviceName = effect.serviceName,
                        pluginId = effect.pluginId,
                        pluginName = effect.pluginName,
                        state = effect.state?.copyOf()
                    )
                )
            }
            data.tracks.add(tData)
        }

        trackManager.clips.forEach { clip ->
            val cData = ClipData(
                id = clip.id,
                trackId = clip.trackId,
                startBar = clip.startBar,
                lengthBars = clip.lengthBars,
                name = clip.name,
                muted = clip.muted,
                audioPath = clip.audioPath,
                audioPeaks = clip.audioPeaks?.copyOf(),
                audioFrames = clip.audioFrames,
                audioGain = clip.audioGain,
                fadeInBars = clip.fadeInBars,
                fadeOutBars = clip.fadeOutBars,
                loopBars = clip.loopBars,
                pitchSemitones = clip.pitchSemitones,
                fineTuneCents = clip.fineTuneCents,
                timeStretch = clip.timeStretch
            )
            clip.notes.forEach { note -> cData.notes.add(NoteData(pitch = note.pitch, startStep = note.startStep, lengthSteps = note.lengthSteps, velocity = note.velocity, slide = note.slide, pan = note.pan)) }
            data.clips.add(cData)
        }
        return data
    }

    fun toJson(data: ProjectData): String {
        val json = JSONObject().apply {
            put("name", data.name); put("created", data.created); put("bpm", data.bpm); put("quantize", data.quantize)
            data.quantizeIndex?.let { put("quantizeIndex", it) }
            val tracksJson = JSONArray()
            data.tracks.forEach { track ->
                val tJson = JSONObject().apply {
                    put("id", track.id); put("name", track.name); put("color", track.color)
                    put("gain", track.gain); put("pan", track.pan); put("mute", track.mute); put("solo", track.solo)
                    put("armed", track.armed)
                    put("isAudioTrack", track.isAudioTrack)
                    if (track.rackPads.isNotEmpty()) {
                        val rackJson = JSONObject()
                        for ((pad, path) in track.rackPads) rackJson.put(pad.toString(), path)
                        put("rackPads", rackJson)
                    }
                    if (track.samplePath != null) put("samplePath", track.samplePath)
                    if (track.soundFontPath != null) {
                        put("soundFontPath", track.soundFontPath)
                        put("soundFontBank", track.soundFontBank)
                        put("soundFontProgram", track.soundFontProgram)
                    }
                    if (track.sfzPath != null) put("sfzPath", track.sfzPath)

                    if (track.aapPackageName != null) {
                        put("aapPackageName", track.aapPackageName)
                        put("aapServiceName", track.aapServiceName)
                        track.aapPluginId?.let { put("aapPluginId", it) }
                        track.aapPluginName?.let { put("aapPluginName", it) }
                        val aapParamsJson = JSONObject()
                        for ((key, value) in track.aapParams) aapParamsJson.put(key.toString(), value)
                        put("aapParams", aapParamsJson)
                        track.aapState?.let { put("aapState", Base64.getEncoder().encodeToString(it)) }
                    }

                    val pluginsJson = JSONArray()
                    track.plugins.forEach { plugin ->
                        val pJson = JSONObject().apply {
                            put("pluginId", plugin.pluginId); put("enabled", plugin.enabled)
                            val paramsJson = JSONObject()
                            for ((key, value) in plugin.params) paramsJson.put(key.toString(), value)
                            put("params", paramsJson)
                        }
                        pluginsJson.put(pJson)
                    }
                    put("plugins", pluginsJson)

                    val aapEffectsJson = JSONArray()
                    track.aapEffects.forEach { effect ->
                        aapEffectsJson.put(JSONObject().apply {
                            put("slot", effect.slot)
                            put("packageName", effect.packageName)
                            put("serviceName", effect.serviceName)
                            put("pluginId", effect.pluginId)
                            put("pluginName", effect.pluginName)
                            effect.state?.let { put("state", Base64.getEncoder().encodeToString(it)) }
                        })
                    }
                    put("aapEffects", aapEffectsJson)
                }
                tracksJson.put(tJson)
            }
            put("tracks", tracksJson)

            val clipsJson = JSONArray()
            data.clips.forEach { clip ->
                val cJson = JSONObject().apply {
                    put("id", clip.id); put("trackId", clip.trackId); put("startBar", clip.startBar)
                    put("lengthBars", clip.lengthBars); put("name", clip.name); put("muted", clip.muted)
                    put("fadeInBars", clip.fadeInBars.toDouble()); put("fadeOutBars", clip.fadeOutBars.toDouble()); put("loopBars", clip.loopBars.toDouble())
                    put("pitchSemitones", clip.pitchSemitones.toDouble()); put("fineTuneCents", clip.fineTuneCents.toDouble()); put("timeStretch", clip.timeStretch.toDouble())
                    clip.audioPath?.let { path ->
                        put("audioPath", path)
                        put("audioFrames", clip.audioFrames)
                        put("audioGain", clip.audioGain)
                        clip.audioPeaks?.let { peaks ->
                            val peaksJson = JSONArray()
                            peaks.forEach { peaksJson.put(it.toDouble()) }
                            put("audioPeaks", peaksJson)
                        }
                    }
                    val notesJson = JSONArray()
                    clip.notes.forEach { note ->
                        notesJson.put(JSONObject().apply { put("pitch", note.pitch); put("startStep", note.startStep); put("lengthSteps", note.lengthSteps); put("velocity", note.velocity.toDouble()); put("slide", note.slide.toDouble()); put("pan", note.pan.toDouble()) })
                    }
                    put("notes", notesJson)
                }
                clipsJson.put(cJson)
            }
            put("clips", clipsJson)
        }
        return json.toString(2)
    }

    fun fromJson(jsonString: String): ProjectData? {
        return try {
            val json = JSONObject(jsonString)
            val data = ProjectData(
                name = json.optString("name", "Untitled"),
                created = json.optLong("created", System.currentTimeMillis()),
                bpm = json.optDouble("bpm", 120.0).toFloat(),
                quantize = json.optInt("quantize", 16),
                quantizeIndex = if (json.has("quantizeIndex")) json.optInt("quantizeIndex").coerceIn(0, 9) else null
            )

            val tracksJson = json.optJSONArray("tracks")
            if (tracksJson != null) {
                for (i in 0 until tracksJson.length()) {
                    val tJson = tracksJson.getJSONObject(i)
                    val track = TrackData(
                        id = tJson.optInt("id", 0),
                        name = tJson.optString("name", ""),
                        color = tJson.optInt("color", 0),
                        gain = tJson.optDouble("gain", 1.0).toFloat(),
                        pan = tJson.optDouble("pan", 0.0).toFloat(),
                        mute = tJson.optBoolean("mute", false),
                        solo = tJson.optBoolean("solo", false),
                        armed = tJson.optBoolean("armed", false),
                        isAudioTrack = tJson.optBoolean("isAudioTrack", false),
                        samplePath = if (tJson.has("samplePath")) tJson.optString("samplePath") else null,
                        soundFontPath = if (tJson.has("soundFontPath")) tJson.optString("soundFontPath") else null,
                        soundFontBank = tJson.optInt("soundFontBank", 0),
                        soundFontProgram = tJson.optInt("soundFontProgram", 0),
                        sfzPath = if (tJson.has("sfzPath")) tJson.optString("sfzPath") else null,
                        aapPackageName = if (tJson.has("aapPackageName")) tJson.optString("aapPackageName") else null,
                        aapServiceName = if (tJson.has("aapServiceName")) tJson.optString("aapServiceName") else null,
                        aapPluginId = if (tJson.has("aapPluginId")) tJson.optString("aapPluginId") else null,
                        aapPluginName = if (tJson.has("aapPluginName")) tJson.optString("aapPluginName") else null,
                        aapState = if (tJson.has("aapState")) {
                            Base64.getDecoder().decode(tJson.getString("aapState"))
                        } else null
                    )

                    if (tJson.has("aapParams")) {
                        val aapParamsJson = tJson.getJSONObject("aapParams")
                        val keys = aapParamsJson.keys()
                        while (keys.hasNext()) {
                            val key = keys.next().toInt()
                            track.aapParams[key] = aapParamsJson.getDouble(key.toString()).toFloat()
                        }
                    }

                    if (tJson.has("rackPads")) {
                        val rackJson = tJson.getJSONObject("rackPads")
                        val rackKeys = rackJson.keys()
                        while (rackKeys.hasNext()) {
                            val key = rackKeys.next().toIntOrNull() ?: continue
                            val path = rackJson.optString(key.toString())
                            if (path.isNotEmpty()) track.rackPads[key] = path
                        }
                    }

                    val pluginsJson = tJson.optJSONArray("plugins")
                    if (pluginsJson != null) {
                        for (j in 0 until pluginsJson.length()) {
                            val pJson = pluginsJson.getJSONObject(j)
                            val plugin = PluginData(pluginId = pJson.optString("pluginId", ""), enabled = pJson.optBoolean("enabled", true))
                            val paramsJson = pJson.optJSONObject("params")
                            if (paramsJson != null) {
                                val keys = paramsJson.keys()
                                while (keys.hasNext()) {
                                    val key = keys.next().toInt()
                                    plugin.params[key] = paramsJson.getDouble(key.toString()).toFloat()
                                }
                            }
                            track.plugins.add(plugin)
                        }
                    }

                    val aapEffectsJson = tJson.optJSONArray("aapEffects")
                    if (aapEffectsJson != null) {
                        for (j in 0 until aapEffectsJson.length()) {
                            val effectJson = aapEffectsJson.getJSONObject(j)
                            track.aapEffects.add(
                                AapEffectData(
                                    slot = effectJson.optInt("slot", 0),
                                    packageName = effectJson.optString("packageName", ""),
                                    serviceName = effectJson.optString("serviceName", ""),
                                    pluginId = effectJson.optString("pluginId", ""),
                                    pluginName = effectJson.optString("pluginName", ""),
                                    state = if (effectJson.has("state")) {
                                        Base64.getDecoder().decode(effectJson.getString("state"))
                                    } else null
                                )
                            )
                        }
                    }
                    data.tracks.add(track)
                }
            }

            val clipsJson = json.optJSONArray("clips")
            if (clipsJson != null) {
                for (i in 0 until clipsJson.length()) {
                    val cJson = clipsJson.getJSONObject(i)
                    val clip = ClipData(
                        id = cJson.optInt("id", 0),
                        trackId = cJson.optInt("trackId", 0),
                        startBar = cJson.optDouble("startBar", 0.0).toFloat(),
                        lengthBars = cJson.optDouble("lengthBars", 0.0).toFloat(),
                        name = cJson.optString("name", ""),
                        muted = cJson.optBoolean("muted", false),
                        audioPath = if (cJson.has("audioPath")) cJson.optString("audioPath") else null,
                        audioFrames = cJson.optInt("audioFrames", 0),
                        audioGain = cJson.optDouble("audioGain", 1.0).toFloat(),
                        fadeInBars = cJson.optDouble("fadeInBars", 0.0).toFloat(),
                        fadeOutBars = cJson.optDouble("fadeOutBars", 0.0).toFloat(),
                        loopBars = cJson.optDouble("loopBars", 0.0).toFloat(),
                        pitchSemitones = cJson.optDouble("pitchSemitones", 0.0).toFloat(),
                        fineTuneCents = cJson.optDouble("fineTuneCents", 0.0).toFloat(),
                        timeStretch = cJson.optDouble("timeStretch", 1.0).toFloat().coerceAtLeast(0.1f),
                        audioPeaks = cJson.optJSONArray("audioPeaks")?.let { peaksJson ->
                            FloatArray(peaksJson.length()) { index ->
                                peaksJson.optDouble(index, 0.0).toFloat()
                            }
                        }
                    )
                    val notesJson = cJson.optJSONArray("notes")
                    if (notesJson != null) {
                        for (j in 0 until notesJson.length()) {
                            val nJson = notesJson.getJSONObject(j)
                            clip.notes.add(NoteData(pitch = nJson.optInt("pitch", 0), startStep = nJson.optDouble("startStep", 0.0).toFloat(), lengthSteps = nJson.optDouble("lengthSteps", 0.0).toFloat(), velocity = nJson.optDouble("velocity", 0.8).toFloat(), slide = nJson.optDouble("slide", -1.0).toFloat(), pan = nJson.optDouble("pan", 0.0).toFloat()))
                        }
                    }
                    data.clips.add(clip)
                }
            }
            data
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}