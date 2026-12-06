package com.studio.xmc

import com.studio.xmc.plugin.ChannelPlugin
import com.studio.xmc.plugin.PluginCategory
import com.studio.xmc.plugin.PluginInfo
import kotlin.math.ceil
import kotlin.math.floor

class TrackManager {
    private val colorPalette = listOf(
        0xFFE5484D.toInt(), 0xFFE5C07B.toInt(),
        0xFF3DD68C.toInt(), 0xFF4A9EFF.toInt(),
        0xFFA26BFF.toInt(), 0xFFFF8C42.toInt(),
        0xFF42D4E5.toInt(), 0xFFFF6BAA.toInt(),
    )

    data class ClipNote(
        var pitch: Int,
        var startStep: Float,
        var lengthSteps: Float,
        var velocity: Float = 0.8f,
        var slide: Float = -1f, // -1 = channel default, >=0 = glide seconds
        var pan: Float = 0f // -1 = left, 0 = center, 1 = right
    )

    data class NoteEvent(
        val channelId: Int,
        val pitch: Int,
        val velocity: Float,
        val slide: Float,
        val pan: Float = 0f
    )

    data class Clip(
        val id: Int,
        val trackId: Int,
        var startBar: Float,
        var lengthBars: Float,
        var name: String,
        val notes: MutableList<ClipNote> = mutableListOf(),
        var muted: Boolean = false,
        // Dolu ise bu bir ses (audio) klibidir; notes kullanılmaz.
        var audioPath: String? = null,
        var audioPeaks: FloatArray? = null,
        var audioFrames: Int = 0,
        var audioGain: Float = 1f,
        var fadeInBars: Float = 0f,
        var fadeOutBars: Float = 0f,
        var loopBars: Float = 0f,
        // Sample editor: yarım ses adımı, sent, hız çarpanı (1 = normal)
        var pitchSemitones: Float = 0f,
        var fineTuneCents: Float = 0f,
        var timeStretch: Float = 1f
    ) {
        val isAudio: Boolean get() = audioPath != null
        val loopSteps: Int get() = (loopBars * 16f).toInt().coerceAtLeast(0)
    }

    data class AapEffect(
        val slot: Int,
        val packageName: String,
        val serviceName: String,
        val pluginId: String,
        val pluginName: String,
        var state: ByteArray? = null
    )

    data class Track(
        val id: Int,
        val name: String,
        val color: Int,
        val plugins: MutableList<ChannelPlugin> = mutableListOf(),
        var samplePath: String? = null,
        var soundFontPath: String? = null,
        var soundFontBank: Int = 0,
        var soundFontProgram: Int = 0,
        var sfzPath: String? = null,
        val aapEffects: MutableList<AapEffect> = mutableListOf(),
        // ═══ YENİ: AAP Plugin Bilgileri ═══
        var aapPackageName: String? = null,
        var aapServiceName: String? = null,
        var aapParams: MutableMap<Int, Float> = mutableMapOf(),
        var aapPluginId: String? = null,
        var aapPluginName: String? = null,
        var aapState: ByteArray? = null,
        // Sample pad grid: pad index -> WAV dosya yolu
        val rackPads: MutableMap<Int, String> = mutableMapOf(),
        var gain: Float = 0.75f,
        var pan: Float = 0f,
        var mute: Boolean = false,
        var solo: Boolean = false,
        // Kayıt için hazır (armed) kanal. Aynı anda tek kanal armed olabilir.
        var armed: Boolean = false,
        // true = ses (audio) kaydı için ayrılmış kanal; nota klibi almaz.
        var isAudioTrack: Boolean = false
    ) {
        val hasAapPlugin: Boolean
            get() = aapPackageName != null && aapServiceName != null
    }

    private val _tracks = mutableListOf<Track>()
    private val _clips = mutableListOf<Clip>()
    private var nextTrackId = 1
    private var nextClipId = 1
    private var nextPluginInstanceId = 1
    private var _selectedTrackId: Int = -1
    private var copiedClip: Clip? = null
    private var copiedClips: MutableList<Clip> = mutableListOf()

    companion object {
        const val MIN_TRACKS = 1
        const val MAX_TRACKS = 16
        const val MAX_EFFECT_SLOTS = 8
    }

    val tracks: List<Track> get() = _tracks.toList()
    val clips: List<Clip> get() = _clips.toList()
    val count: Int get() = _tracks.size
    val selectedTrackId: Int get() = _selectedTrackId
    val selectedTrack: Track? get() = _tracks.find { it.id == _selectedTrackId }

    private val trackListeners = mutableListOf<() -> Unit>()
    private val clipListeners = mutableListOf<() -> Unit>()
    private val selectionListeners = mutableListOf<() -> Unit>()
    private val pluginListeners = mutableListOf<() -> Unit>()

    fun addTrackListener(l: () -> Unit) { trackListeners.add(l) }
    fun addClipListener(l: () -> Unit) { clipListeners.add(l) }
    fun addSelectionListener(l: () -> Unit) { selectionListeners.add(l) }
    fun addPluginListener(l: () -> Unit) { pluginListeners.add(l) }

    private fun notifyTracksChanged() { trackListeners.forEach { it() } }
    fun notifyClipsChanged() { clipListeners.forEach { it() } }
    private fun notifySelectionChanged() { selectionListeners.forEach { it() } }
    private fun notifyPluginsChanged() { pluginListeners.forEach { it() } }

    fun canAdd(): Boolean = _tracks.size < MAX_TRACKS
    fun canRemove(): Boolean = _tracks.size > MIN_TRACKS

    fun addTrack(isAudio: Boolean = false): Track? {
        if (!canAdd()) return null
        val color = colorPalette[_tracks.size % colorPalette.size]
        val prefix = if (isAudio) "AUD" else "TR"
        val t = Track(nextTrackId++, "$prefix ${_tracks.size + 1}", color).apply {
            isAudioTrack = isAudio
        }
        _tracks.add(t)
        notifyTracksChanged()
        return t
    }

    fun removeTrack(id: Int): Boolean {
        if (!canRemove()) return false
        val t = _tracks.find { it.id == id } ?: return false
        _tracks.remove(t)
        _clips.removeAll { it.trackId == id }
        if (_selectedTrackId == id) {
            _selectedTrackId = _tracks.firstOrNull()?.id ?: -1
            notifySelectionChanged()
        }
        notifyTracksChanged()
        notifyClipsChanged()
        return true
    }

    fun getTrack(id: Int): Track? = _tracks.find { it.id == id }

    fun selectTrack(id: Int) {
        if (_selectedTrackId == id) return
        _selectedTrackId = id
        notifySelectionChanged()
    }

    fun addPluginToTrack(trackId: Int, pluginInfo: PluginInfo): ChannelPlugin? {
        val t = _tracks.find { it.id == trackId } ?: return null
        if (pluginInfo.category == PluginCategory.INSTRUMENT && t.isAudioTrack) return null
        if (pluginInfo.category == PluginCategory.INSTRUMENT) {
            t.plugins.removeAll { it.pluginInfo.category == PluginCategory.INSTRUMENT }
        }
        val instance = ChannelPlugin(instanceId = nextPluginInstanceId++, pluginInfo = pluginInfo)
        t.plugins.add(instance)
        notifyPluginsChanged()
        return instance
    }

    fun removePluginFromTrack(trackId: Int, instanceId: Int): Boolean {
        val t = _tracks.find { it.id == trackId } ?: return false
        val removed = t.plugins.removeAll { it.instanceId == instanceId }
        if (removed) notifyPluginsChanged()
        return removed
    }

    fun getPlugins(trackId: Int): List<ChannelPlugin> = _tracks.find { it.id == trackId }?.plugins?.toList() ?: emptyList()
    fun getInstrumentPlugin(trackId: Int): ChannelPlugin? = _tracks.find { it.id == trackId }?.plugins?.find { it.pluginInfo.category == PluginCategory.INSTRUMENT }
    fun getEffectPlugins(trackId: Int): List<ChannelPlugin> = _tracks.find { it.id == trackId }?.plugins?.filter { it.pluginInfo.category == PluginCategory.EFFECT } ?: emptyList()
    fun hasDrumRack(trackId: Int): Boolean = _tracks.find { it.id == trackId }?.plugins?.any { it.pluginInfo.id == "stock.drums.rack" } == true

    fun removeInstrumentFromTrack(trackId: Int): Boolean {
        val t = _tracks.find { it.id == trackId } ?: return false
        val removed = t.plugins.removeAll { it.pluginInfo.category == PluginCategory.INSTRUMENT }
        if (removed) notifyPluginsChanged()
        return removed
    }

    fun setSamplePath(trackId: Int, path: String?) {
        val t = _tracks.find { it.id == trackId } ?: return
        t.samplePath = path
        notifyPluginsChanged()
    }

    fun getSamplePath(trackId: Int): String? = _tracks.find { it.id == trackId }?.samplePath
    fun getSampleFileName(trackId: Int): String? = getSamplePath(trackId)?.substringAfterLast('/')
    fun clearSamplePath(trackId: Int) { setSamplePath(trackId, null) }

    fun setSoundFont(trackId: Int, path: String?, bank: Int = 0, program: Int = 0) {
        val t = _tracks.find { it.id == trackId } ?: return
        t.soundFontPath = path
        t.soundFontBank = bank
        t.soundFontProgram = program
        notifyPluginsChanged()
    }
    fun getSoundFontPath(trackId: Int): String? = _tracks.find { it.id == trackId }?.soundFontPath
    fun getSoundFontBank(trackId: Int): Int = _tracks.find { it.id == trackId }?.soundFontBank ?: 0
    fun getSoundFontProgram(trackId: Int): Int = _tracks.find { it.id == trackId }?.soundFontProgram ?: 0

    fun setSfz(trackId: Int, path: String?) {
        val t = _tracks.find { it.id == trackId } ?: return
        t.sfzPath = path
        notifyPluginsChanged()
    }
    fun getSfzPath(trackId: Int): String? = _tracks.find { it.id == trackId }?.sfzPath

    // ═══ SAMPLE PAD GRID ═══
    fun setRackPad(trackId: Int, pad: Int, path: String) {
        val t = _tracks.find { it.id == trackId } ?: return
        t.rackPads[pad] = path
        notifyPluginsChanged()
    }

    fun clearRackPad(trackId: Int, pad: Int) {
        val t = _tracks.find { it.id == trackId } ?: return
        t.rackPads.remove(pad)
        notifyPluginsChanged()
    }

    fun getRackPads(trackId: Int): Map<Int, String> =
        _tracks.find { it.id == trackId }?.rackPads?.toMap() ?: emptyMap()

    // Canlı görünüm — kopya yok, çizim sırasında kullanılır
    fun rackPadsLive(trackId: Int): Map<Int, String> =
        _tracks.find { it.id == trackId }?.rackPads ?: emptyMap()

    fun clearAllRackPads(trackId: Int) {
        val t = _tracks.find { it.id == trackId } ?: return
        if (t.rackPads.isEmpty()) return
        t.rackPads.clear()
        notifyPluginsChanged()
    }

    fun addAapEffect(trackId: Int, effect: AapEffect): Boolean {
        val t = _tracks.find { it.id == trackId } ?: return false
        if (effect.slot !in 0 until MAX_EFFECT_SLOTS) return false
        if (t.aapEffects.any { it.slot == effect.slot }) return false
        t.aapEffects.add(effect)
        notifyPluginsChanged()
        return true
    }

    fun removeAapEffect(trackId: Int, slot: Int): Boolean {
        val t = _tracks.find { it.id == trackId } ?: return false
        val removed = t.aapEffects.removeAll { it.slot == slot }
        if (removed) notifyPluginsChanged()
        return removed
    }

    fun getAapEffects(trackId: Int): List<AapEffect> =
        _tracks.find { it.id == trackId }?.aapEffects?.sortedBy { it.slot } ?: emptyList()

    fun getAapEffectAtSlot(trackId: Int, slot: Int): AapEffect? =
        _tracks.find { it.id == trackId }?.aapEffects?.find { it.slot == slot }

    fun findFreeEffectSlot(trackId: Int, maxSlots: Int = MAX_EFFECT_SLOTS): Int {
        val t = _tracks.find { it.id == trackId } ?: return -1
        val used = t.aapEffects.map { it.slot }.toSet()
        for (i in 0 until maxSlots) { if (i !in used) return i }
        return -1
    }

    // ═══ AAP PLUGIN YÖNETİMİ ═══
    fun setAapPlugin(
        trackId: Int,
        packageName: String,
        serviceName: String,
        pluginId: String? = null,
        pluginName: String? = null,
        state: ByteArray? = null
    ) {
        val t = _tracks.find { it.id == trackId } ?: return
        val identityChanged = t.aapPackageName != packageName ||
            t.aapServiceName != serviceName ||
            t.aapPluginId != pluginId
        t.aapPackageName = packageName
        t.aapServiceName = serviceName
        t.aapPluginId = pluginId
        t.aapPluginName = pluginName
        t.aapState = state?.copyOf() ?: if (identityChanged) null else t.aapState
        notifyPluginsChanged()
    }

    fun clearAapPlugin(trackId: Int) {
        val t = _tracks.find { it.id == trackId } ?: return
        t.aapPackageName = null
        t.aapServiceName = null
        t.aapPluginId = null
        t.aapPluginName = null
        t.aapState = null
        t.aapParams.clear()
        notifyPluginsChanged()
    }

    fun hasAapPlugin(trackId: Int): Boolean = _tracks.find { it.id == trackId }?.hasAapPlugin ?: false
    fun getAapPackageName(trackId: Int): String? = _tracks.find { it.id == trackId }?.aapPackageName
    fun getAapServiceName(trackId: Int): String? = _tracks.find { it.id == trackId }?.aapServiceName

    fun setAapParam(trackId: Int, paramId: Int, value: Float) {
        val t = _tracks.find { it.id == trackId } ?: return
        t.aapParams[paramId] = value
    }

    fun getAapParams(trackId: Int): Map<Int, Float> = _tracks.find { it.id == trackId }?.aapParams?.toMap() ?: emptyMap()

    fun addClip(trackId: Int, startBar: Float, lengthBars: Float = 4f): Clip? {
        if (_clips.any { it.trackId == trackId && kotlin.math.abs(it.startBar - startBar) < 0.01f }) return null
        val clipIndex = _clips.count { it.trackId == trackId } + 1
        val c = Clip(nextClipId++, trackId, startBar, lengthBars, "Clip $clipIndex")
        _clips.add(c)
        notifyClipsChanged()
        return c
    }

    /** Kayıttan gelen ses dosyasını yeni bir audio klip olarak ekler. */
    fun addAudioClip(
        trackId: Int,
        startBar: Float,
        lengthBars: Float,
        name: String,
        audioPath: String,
        audioPeaks: FloatArray?,
        audioFrames: Int
    ): Clip? {
        if (_tracks.none { it.id == trackId }) return null
        val clipIndex = _clips.count { it.trackId == trackId } + 1
        val c = Clip(
            id = nextClipId++,
            trackId = trackId,
            startBar = startBar,
            lengthBars = lengthBars.coerceAtLeast(0.0625f),
            name = name.ifBlank { "Audio $clipIndex" },
            audioPath = audioPath,
            audioPeaks = audioPeaks,
            audioFrames = audioFrames
        )
        _clips.add(c)
        notifyClipsChanged()
        return c
    }

    /** Aynı anda yalnızca tek kanal kayda hazır olabilir. */
    fun setArmedTrack(trackId: Int) {
        _tracks.forEach { track -> track.armed = track.id == trackId }
    }

    fun clearArmedTrack() {
        _tracks.forEach { it.armed = false }
    }

    fun armedTrack(): Track? = _tracks.firstOrNull { it.armed }

    fun audioClipsStartingAt(globalStep: Int): List<Pair<Int, Clip>> {
        val result = mutableListOf<Pair<Int, Clip>>()
        _clips.forEach { clip ->
            if (clip.audioPath == null || clip.muted) return@forEach
            val startStep = floor(clip.startBar * 16f).toInt()
            if (startStep != globalStep) return@forEach
            val channelId = _tracks.indexOfFirst { it.id == clip.trackId }
            if (channelId >= 0) result.add(channelId to clip)
        }
        return result
    }

    fun audioClipsEndingAt(globalStep: Int): List<Pair<Int, Clip>> {
        val result = mutableListOf<Pair<Int, Clip>>()
        _clips.forEach { clip ->
            if (clip.audioPath == null) return@forEach
            val startStep = floor(clip.startBar * 16f).toInt()
            val endStep = startStep + ceil(clip.lengthBars * 16f).toInt()
            if (endStep != globalStep) return@forEach
            val channelId = _tracks.indexOfFirst { it.id == clip.trackId }
            if (channelId >= 0) result.add(channelId to clip)
        }
        return result
    }

    fun copyClip(clipId: Int): Boolean {
        val clip = _clips.find { it.id == clipId } ?: return false
        copiedClip = clip.copy(notes = clip.notes.map { it.copy() }.toMutableList())
        return true
    }

    fun copyClips(clipIds: Collection<Int>): Int {
        val clipsToCopy = _clips.filter { it.id in clipIds }
        if (clipsToCopy.isEmpty()) return 0
        // Store multiple clips for multi-paste
        copiedClips = clipsToCopy.map { it.copy(notes = it.notes.map { it.copy() }.toMutableList()) }.toMutableList()
        return copiedClips.size
    }

    fun hasCopiedClip(): Boolean = copiedClip != null
    fun hasCopiedClips(): Boolean = copiedClips.isNotEmpty()

    fun pasteClip(trackId: Int, startBar: Float): Clip? {
        val source = copiedClip ?: return null
        if (_tracks.none { it.id == trackId } ||
            _clips.any { it.trackId == trackId && kotlin.math.abs(it.startBar - startBar) < 0.01f }
        ) return null

        val clip = Clip(
            id = nextClipId++,
            trackId = trackId,
            startBar = startBar,
            lengthBars = source.lengthBars,
            name = "${source.name} Copy",
            notes = source.notes.map { it.copy() }.toMutableList(),
            muted = source.muted,
            audioPath = source.audioPath,
            audioPeaks = source.audioPeaks,
            audioFrames = source.audioFrames,
            audioGain = source.audioGain,
            fadeInBars = source.fadeInBars,
            fadeOutBars = source.fadeOutBars,
            loopBars = source.loopBars,
            pitchSemitones = source.pitchSemitones,
            fineTuneCents = source.fineTuneCents,
            timeStretch = source.timeStretch
        )
        _clips.add(clip)
        notifyClipsChanged()
        return clip
    }

    /** Paste multiple clips maintaining relative positions. First clip at startBar, others offset accordingly. */
    fun pasteClips(trackId: Int, startBar: Float): List<Clip> {
        val sources = copiedClips
        if (sources.isEmpty()) return emptyList()
        if (_tracks.none { it.id == trackId }) return emptyList()

        // Find minimum startBar among copied clips to maintain relative positions
        val minSourceBar = sources.minOf { it.startBar }
        val created = mutableListOf<Clip>()

        sources.forEach { source ->
            val relativeOffset = source.startBar - minSourceBar
            val targetBar = startBar + relativeOffset
            // Check if clip already exists at this position
            if (_clips.any { it.trackId == trackId && kotlin.math.abs(it.startBar - targetBar) < 0.01f }) {
                return emptyList() // Abort if any collision
            }
        }

        sources.forEach { source ->
            val relativeOffset = source.startBar - minSourceBar
            val targetBar = startBar + relativeOffset
            val clip = Clip(
                id = nextClipId++,
                trackId = trackId,
                startBar = targetBar,
                lengthBars = source.lengthBars,
                name = "${source.name} Copy",
                notes = source.notes.map { it.copy() }.toMutableList(),
                muted = source.muted,
                audioPath = source.audioPath,
                audioPeaks = source.audioPeaks,
                audioFrames = source.audioFrames,
                audioGain = source.audioGain,
                fadeInBars = source.fadeInBars,
                fadeOutBars = source.fadeOutBars,
                loopBars = source.loopBars,
                pitchSemitones = source.pitchSemitones,
                fineTuneCents = source.fineTuneCents,
                timeStretch = source.timeStretch
            )
            _clips.add(clip)
            created.add(clip)
        }
        notifyClipsChanged()
        return created
    }

    fun setClipMuted(clipId: Int, muted: Boolean): Boolean {
        val clip = _clips.find { it.id == clipId } ?: return false
        if (clip.muted == muted) return true
        clip.muted = muted
        notifyClipsChanged()
        return true
    }

    fun removeClip(clipId: Int): Boolean {
        val c = _clips.find { it.id == clipId } ?: return false
        _clips.remove(c)
        notifyClipsChanged()
        return true
    }

    fun removeClips(clipIds: Collection<Int>): Int {
        var removed = 0
        clipIds.forEach { id ->
            val c = _clips.find { it.id == id }
            c?.let { _clips.remove(it); removed++ }
        }
        if (removed > 0) notifyClipsChanged()
        return removed
    }

    fun moveClip(clipId: Int, newTrackId: Int, newStartBar: Float): Boolean {
        val c = _clips.find { it.id == clipId } ?: return false
        val idx = _clips.indexOf(c)
        _clips[idx] = c.copy(trackId = newTrackId, startBar = newStartBar)
        notifyClipsChanged()
        return true
    }

    fun resizeClip(clipId: Int, newStartBar: Float, newLengthBars: Float): Boolean {
        val c = _clips.find { it.id == clipId } ?: return false
        val idx = _clips.indexOf(c)
        _clips[idx] = c.copy(startBar = newStartBar, lengthBars = newLengthBars)
        notifyClipsChanged()
        return true
    }

    fun getClip(id: Int): Clip? = _clips.find { it.id == id }
    fun clipsForTrack(trackId: Int): List<Clip> = _clips.filter { it.trackId == trackId }

    internal fun fadeFactor(clip: Clip, noteLocalStart: Float, noteLocalEnd: Float): Float {
        val clipLenSteps = clip.lengthBars * 16f
        var f = 1f
        if (clip.fadeInBars > 0f) {
            val fadeSteps = clip.fadeInBars * 16f
            f *= (noteLocalStart / fadeSteps).coerceIn(0f, 1f)
        }
        if (clip.fadeOutBars > 0f) {
            val fadeSteps = clip.fadeOutBars * 16f
            f *= ((clipLenSteps - noteLocalEnd) / fadeSteps).coerceIn(0f, 1f)
        }
        return f
    }

    fun notesStartingAtEvents(globalStep: Int): List<NoteEvent> {
        val result = mutableListOf<NoteEvent>()
        _clips.forEach { clip ->
            if (clip.muted) return@forEach
            val clipStartStep = floor(clip.startBar * 16f).toInt()
            val clipEndStep = clipStartStep + ceil(clip.lengthBars * 16f).toInt()
            if (globalStep in clipStartStep until clipEndStep) {
                val localStep = globalStep - clipStartStep
                val channelId = _tracks.indexOfFirst { it.id == clip.trackId }
                if (channelId < 0) return@forEach
                val loopSteps = clip.loopSteps
                val effLocal = if (loopSteps > 0) localStep % loopSteps else localStep
                clip.notes.forEach { note ->
                    if (floor(note.startStep).toInt() == effLocal) {
                        val vel = (note.velocity * fadeFactor(clip, note.startStep, note.startStep + note.lengthSteps)).coerceIn(0.05f, 1f)
                        result.add(NoteEvent(channelId, note.pitch, vel, note.slide, note.pan))
                    }
                }
            }
        }
        return result
    }

    fun notesStartingAt(globalStep: Int): List<Pair<Int, Int>> {
        return notesStartingAtEvents(globalStep).map { it.channelId to it.pitch }
    }

    fun notesEndingAt(globalStep: Int): List<Pair<Int, Int>> {
        val result = mutableListOf<Pair<Int, Int>>()
        _clips.forEach { clip ->
            val clipStartStep = floor(clip.startBar * 16f).toInt()
            val clipLengthSteps = ceil(clip.lengthBars * 16f).toInt()
            val clipEndStep = clipStartStep + clipLengthSteps
            val channelId = _tracks.indexOfFirst { it.id == clip.trackId }
            if (channelId < 0) return@forEach
            val loopSteps = clip.loopSteps
            clip.notes.forEach noteLoop@{ note ->
                val noteStartStep = floor(note.startStep).toInt()
                if (noteStartStep !in 0 until clipLengthSteps) return@noteLoop
                val noteLengthSteps = ceil(note.lengthSteps).toInt().coerceAtLeast(1)
                val noteEndStep = minOf(noteStartStep + noteLengthSteps, clipLengthSteps)
                if (loopSteps > 0 && noteEndStep <= loopSteps) {
                    var iter = 0
                    while (true) {
                        val offStep = clipStartStep + iter * loopSteps + noteEndStep
                        if (offStep >= clipEndStep) break
                        if (offStep == globalStep) result.add(channelId to note.pitch)
                        iter++
                    }
                } else if (clipStartStep + noteEndStep == globalStep) {
                    result.add(channelId to note.pitch)
                }
            }
            // Loop/güvenlik: klip sonunda tüm notaları kapat
            if (globalStep == clipEndStep) {
                clip.notes.forEach { result.add(channelId to it.pitch) }
            }
        }
        return result
    }

    fun notesActiveAt(globalStep: Int): Set<Pair<Int, Int>> {
        val result = mutableSetOf<Pair<Int, Int>>()
        _clips.forEach { clip ->
            if (clip.muted) return@forEach
            val clipStartStep = floor(clip.startBar * 16f).toInt()
            val clipLengthSteps = ceil(clip.lengthBars * 16f).toInt()
            val localStep = globalStep - clipStartStep
            if (localStep !in 0 until clipLengthSteps) return@forEach
            val channelId = _tracks.indexOfFirst { it.id == clip.trackId }
            if (channelId < 0) return@forEach
            val loopSteps = clip.loopSteps
            val effLocal = if (loopSteps > 0) localStep % loopSteps else localStep
            clip.notes.forEach noteLoop@{ note ->
                val noteStartStep = floor(note.startStep).toInt()
                if (noteStartStep !in 0 until clipLengthSteps) return@noteLoop
                val noteLengthSteps = ceil(note.lengthSteps).toInt().coerceAtLeast(1)
                val noteEndStep = minOf(noteStartStep + noteLengthSteps, clipLengthSteps)
                if (effLocal in noteStartStep until noteEndStep)
                    result.add(channelId to note.pitch)
            }
        }
        return result
    }

    fun clearAll() {
        _tracks.clear()
        _clips.clear()
        copiedClip = null
        nextTrackId = 1
        nextClipId = 1
        nextPluginInstanceId = 1
        _selectedTrackId = -1
        notifyTracksChanged()
        notifyClipsChanged()
        notifySelectionChanged()
        notifyPluginsChanged()
    }

    fun addTrackExplicit(
        id: Int,
        name: String,
        color: Int,
        gain: Float = 0.75f,
        pan: Float = 0f,
        mute: Boolean = false,
        solo: Boolean = false,
        armed: Boolean = false,
        isAudioTrack: Boolean = false
    ): Track? {
        if (_tracks.any { it.id == id }) return null
        val t = Track(id, name, color).apply {
            this.gain = gain
            this.pan = pan
            this.mute = mute
            this.solo = solo
            this.armed = armed
            this.isAudioTrack = isAudioTrack
        }
        _tracks.add(t)
        if (id >= nextTrackId) nextTrackId = id + 1
        notifyTracksChanged()
        return t
    }

    fun addClipExplicit(
        id: Int,
        trackId: Int,
        startBar: Float,
        lengthBars: Float,
        name: String,
        muted: Boolean = false,
        audioPath: String? = null,
        audioPeaks: FloatArray? = null,
        audioFrames: Int = 0,
        audioGain: Float = 1f,
        fadeInBars: Float = 0f,
        fadeOutBars: Float = 0f,
        loopBars: Float = 0f,
        pitchSemitones: Float = 0f,
        fineTuneCents: Float = 0f,
        timeStretch: Float = 1f
    ): Clip? {
        if (_clips.any { it.id == id }) return null
        val c = Clip(
            id = id,
            trackId = trackId,
            startBar = startBar,
            lengthBars = lengthBars,
            name = name,
            muted = muted,
            audioPath = audioPath,
            audioPeaks = audioPeaks,
            audioFrames = audioFrames,
            audioGain = audioGain,
            fadeInBars = fadeInBars,
            fadeOutBars = fadeOutBars,
            loopBars = loopBars,
            pitchSemitones = pitchSemitones,
            fineTuneCents = fineTuneCents,
            timeStretch = timeStretch
        )
        _clips.add(c)
        if (id >= nextClipId) nextClipId = id + 1
        notifyClipsChanged()
        return c
    }

    fun setNextPluginInstanceId(id: Int) {
        if (id > nextPluginInstanceId) nextPluginInstanceId = id
    }
}