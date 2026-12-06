package com.studio.xmc

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.studio.xmc.audio.AudioEngine
import com.studio.xmc.audio.AudioRecorder
import com.studio.xmc.audio.WavFile
import com.studio.xmc.export.AudioExportFormat
import com.studio.xmc.export.WaveExporter
import com.studio.xmc.panel.DevicePanelView
import com.studio.xmc.panel.FilesBrowserView
import com.studio.xmc.panel.PluginBrowserView
import com.studio.xmc.panel.SampleBrowserView
import com.studio.xmc.plugin.PluginCategory
import com.studio.xmc.plugin.PluginRegistry
import com.studio.xmc.plugin.host.AapScanner
import com.studio.xmc.plugin.host.AapPluginHost
import com.studio.xmc.plugin.host.AapPluginParamPanel
import com.studio.xmc.plugin.host.AapPluginWindow
import com.studio.xmc.project.ProjectManager
import com.studio.xmc.project.ProjectStorage
import com.studio.xmc.sampler.SamplerLoader
import com.studio.xmc.sampler.SfzLoader
import com.studio.xmc.ui.RightPanel
import com.studio.xmc.ui.RightPanelToggleButton
import com.studio.xmc.undo.UndoManager
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DeviceProfile(private val ctx: android.content.Context) {
    private val metrics = ctx.resources.displayMetrics
    val screenWidthDp: Int = (metrics.widthPixels / metrics.density).toInt()
    val screenHeightDp: Int = (metrics.heightPixels / metrics.density).toInt()
    val transportHeightDp = 56
    val mixerHeightRatio = 0.30f
    val mixerMinDp = 160
    val mixerMaxRatio = 0.70f
    val pianoRollHeightRatio = 0.40f
    val pianoRollMinDp = 200
    val pianoRollMaxRatio = 0.80f
    val dragHandleHeightDp = 18
    val dragHandleGripWidthDp = 44
    val dragHandleGripHeightDp = 4
    val toggleButtonSizeDp = 36
    val toggleMarginDp = 6
    val fallbackWidthDp = 400
    val fallbackHeightDp = 200
}

class MainActivity : Activity() {

    companion object {
        private const val TAG = "XMC_MAIN"
        private const val REQUEST_IMPORT_SAMPLE = 2002
        private const val SF2_REQUEST_CODE = 2003
        private const val SFZ_REQUEST_CODE = 2004
    }

    private data class AapInstrumentSaveTarget(
        val trackId: Int,
        val trackName: String,
        val packageName: String?,
        val pluginId: String?,
        val pluginName: String?
    )

    private data class AapEffectSaveTarget(
        val trackId: Int,
        val slot: Int,
        val packageName: String,
        val pluginId: String,
        val pluginName: String
    )

    private val trackManager = TrackManager()
    private val audioEngine = AudioEngine()
    private val aapScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val aapPluginHosts = mutableMapOf<Int, AapPluginHost>()
    private val aapPluginWindows = mutableMapOf<Int, AapPluginWindow>()
    private val aapEffectHosts = mutableMapOf<Pair<Int, Int>, AapPluginHost>()
    private val aapEffectWindows = mutableMapOf<Pair<Int, Int>, AapPluginWindow>()
    private val aapPluginPanels = mutableMapOf<Int, AapPluginParamPanel>()
    private val aapEffectPanels = mutableMapOf<Pair<Int, Int>, AapPluginParamPanel>()
    private lateinit var projectManager: ProjectManager
    private lateinit var undoManager: UndoManager
    private lateinit var profile: DeviceProfile
    private lateinit var transport: Transport
    private lateinit var timeline: Timeline
    private lateinit var mixer: Mixer
    private lateinit var bottomPanel: BottomPanel
    private lateinit var rightPanel: RightPanel
    private lateinit var rightToggle: RightPanelToggleButton
    private lateinit var filesBrowser: FilesBrowserView
    private lateinit var sampleBrowser: SampleBrowserView
    private var pianoRoll: PianoRoll? = null

    private var pendingEffectSlot: Int = -1
    private var pendingSampleTrackId: Int = -1
    private var pendingSoundFontTrackId: Int = -1
    private var pendingSfzTrackId: Int = -1
    private val ui = Handler(Looper.getMainLooper())
    private val sfzLoadChecks = mutableMapOf<Int, Runnable>()
    private val autosaveRunnable = object : Runnable {
        override fun run() {
            try {
                if (::projectManager.isInitialized && projectManager.isDirty &&
                    projectManager.hasStoragePermission() && ::transport.isInitialized
                ) {
                    projectManager.save(
                        transport.getBpm(),
                        transport.getQuantizeStep(),
                        quantizeIndex = transport.getQuantizeSelection()
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Autosave failed", e)
            }
            ui.postDelayed(this, 30_000)
        }
    }
    private var mixerHeightPx = 0
    private val mixerMinPx by lazy { C.dp(this, profile.mixerMinDp) }
    private val mixerMaxPx by lazy { (resources.displayMetrics.heightPixels * profile.mixerMaxRatio).toInt() }
    private var pianoRollHeightPx = 0
    private lateinit var lowerContainer: LinearLayout
    // Alt paneli (mixer / piano roll) tamamen küçültme
    private var lowerCollapsed = false
    private var collapsedRestoreHeight = 0
    private lateinit var mixerChevron: TextView
    private var isPlaying = false
    private var playheadPosition = 0f
    private var lastStep = -1
    private var lastPlayTickAtMs = 0L
    private val activeNotes = mutableSetOf<Pair<Int, Int>>()
    private var isScrubbingSeek = false
    private var scrubMuted = false
    private var lastScheduledBeatStep = -1
    private var midiRecording = false
    private var editedClipId = -1
    private var sampleEditor: SampleEditorView? = null
    private var editorOverlay: android.widget.FrameLayout? = null
    private var editorPanelHeight = 0  // px; 0 = varsayılan
    private val pendingKeyNotes = mutableMapOf<Int, Pair<Float, Int>>()

    // ═══ SES KAYDI ═══
    private var audioRecorder: AudioRecorder? = null
    private var recordingTrackId = -1
    private var pendingRecordStart = false
    private val loadedAudioClipChannel = mutableMapOf<Int, Int>()

    private val meterTick = object : Runnable {
        override fun run() {
            mixer.tickAll()
            ui.postDelayed(this, 50)
        }
    }

    private val playTick = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            if (isScrubbingSeek) {
                lastPlayTickAtMs = SystemClock.uptimeMillis()
                ui.postDelayed(this, 5)
                return
            }
            val bpm = transport.getBpm().coerceAtLeast(20f)
            val barsPerSecond = bpm / 240f
            val now = SystemClock.uptimeMillis()
            val elapsedSeconds = if (lastPlayTickAtMs == 0L) 0f
            else ((now - lastPlayTickAtMs).coerceAtLeast(0L).toFloat() / 1000f)
            lastPlayTickAtMs = now
            var nextPosition = playheadPosition + barsPerSecond * elapsedSeconds
            if (transport.isLoopEnabled) {
                val loopEnd = trackManager.clips.maxOfOrNull { it.startBar + it.lengthBars }
                    ?.coerceAtLeast(1f) ?: 4f
                if (nextPosition >= loopEnd) {
                    activeNotes.toList().forEach { (channelId, pitch) ->
                        noteOffOnChannel(channelId, pitch)
                    }
                    activeNotes.clear()
                    synchronized(aapPluginHosts) { aapPluginHosts.values.toList() }
                        .forEach { it.allNotesOff() }
                    audioEngine.stopAllAudioClips()
                    nextPosition %= loopEnd
                    lastStep = -1
                }
            }
            playheadPosition = nextPosition
            val currentStep = (playheadPosition * 16f).toInt()
            metronomeTick()
            if (lastStep < 0 && currentStep > 2 || currentStep - lastStep > 2) {
                reconcileNotesAt(currentStep)
            } else {
                dispatchStepsThrough(currentStep)
            }
            timeline.setPlayheadBars(playheadPosition)
            transport.setPosition(playheadPosition)
            ui.postDelayed(this, 5)
        }
    }

    private fun metronomeTick() {
        if (!transport.isMetronomeEnabled || isScrubbingSeek) {
            lastScheduledBeatStep = -1
            return
        }
        val bpm = transport.getBpm().coerceAtLeast(20f)
        val barsPerSecond = bpm / 240f
        val stepPos = playheadPosition * 16f
        val nextBeatStep = (kotlin.math.ceil(stepPos / 4f) * 4f).toInt()
        if (nextBeatStep == lastScheduledBeatStep) return
        val beatBars = nextBeatStep / 16f
        val secondsUntil = (beatBars - playheadPosition) / barsPerSecond
        if (secondsUntil <= 0f || secondsUntil > 0.15f) return
        lastScheduledBeatStep = nextBeatStep
        val offsetFrames = (secondsUntil * 48000f).toLong().coerceAtLeast(0L)
        audioEngine.scheduleMetronomeClick(offsetFrames, nextBeatStep % 16 == 0)
    }

    private fun dispatchStepsThrough(targetStep: Int) {
        val firstStep = (lastStep + 1).coerceAtLeast(0)
        if (targetStep < firstStep) return
        for (step in firstStep..targetStep) {
            trackManager.audioClipsEndingAt(step).forEach { (channelId, clip) ->
                audioEngine.stopAudioClip(channelId, clip.id)
            }
            trackManager.notesEndingAt(step).forEach { (channelId, pitch) ->
                noteOffOnChannel(channelId, pitch)
                activeNotes.remove(channelId to pitch)
            }
            trackManager.audioClipsStartingAt(step).forEach { (channelId, clip) ->
                audioEngine.playAudioClip(channelId, clip.id)
            }
            trackManager.notesStartingAtEvents(step).forEach { ev ->
                noteOnOnChannel(ev.channelId, ev.pitch, ev.velocity, ev.slide, ev.pan)
                activeNotes.add(ev.channelId to ev.pitch)
            }
        }
        lastStep = targetStep
    }

    private fun reconcileNotesAt(targetStep: Int) {
        activeNotes.toList().forEach { (channelId, pitch) ->
            noteOffOnChannel(channelId, pitch)
        }
        activeNotes.clear()
        trackManager.notesActiveAt(targetStep).forEach { (channelId, pitch) ->
            noteOnOnChannel(channelId, pitch, 0.8f)
            activeNotes.add(channelId to pitch)
        }
        lastStep = targetStep
    }

    private fun seekTo(bars: Float) {
        playheadPosition = bars.coerceIn(0f, 128f)
        timeline.setPlayheadBars(playheadPosition)
        transport.setPosition(playheadPosition)
        lastStep = -1
        lastScheduledBeatStep = -1
    }

    private fun beginScrubMute() {
        isScrubbingSeek = true
        if (isPlaying && !scrubMuted) {
            scrubMuted = true
            audioEngine.setMasterGain(0f)
            activeNotes.toList().forEach { (channelId, pitch) ->
                noteOffOnChannel(channelId, pitch)
            }
            activeNotes.clear()
            audioEngine.allNotesOff()
            synchronized(aapPluginHosts) { aapPluginHosts.values.toList() }
                .forEach { it.allNotesOff() }
            audioEngine.stopAllAudioClips()
        }
    }

    private fun endScrubMute() {
        isScrubbingSeek = false
        if (scrubMuted) {
            scrubMuted = false
            audioEngine.setMasterGain(if (::mixer.isInitialized) mixer.getMasterGain() else 1f)
        }
        if (isPlaying) {
            reconcileNotesAt((playheadPosition * 16f).toInt())
            lastPlayTickAtMs = SystemClock.uptimeMillis()
        }
    }

    // ═══ NOTA ROUTING — AAP + Stock ═══
    private fun noteOnOnChannel(channelId: Int, pitch: Int, velocity: Float, slide: Float = -1f, pan: Float = 0f) {
        val track = trackManager.tracks.getOrNull(channelId)
        if (track?.hasAapPlugin == true) {
            synchronized(aapPluginHosts) { aapPluginHosts[track.id] }?.noteOn(pitch, velocity)
        } else if (slide >= 0f) {
            audioEngine.noteOnWithSlide(channelId, pitch, velocity, slide, pan)
        } else {
            audioEngine.noteOn(channelId, pitch, velocity, pan)
        }
    }

    private fun recordKeyNote(channelIdx: Int, pitch: Int, startBars: Float, endBars: Float) {
        val track = trackManager.tracks.getOrNull(channelIdx) ?: return
        if (track.isAudioTrack) return
        val trackId = track.id
        var clip = trackManager.clipsForTrack(trackId).firstOrNull {
            startBars >= it.startBar && startBars < it.startBar + it.lengthBars
        }
        if (clip == null) {
            val startBar = kotlin.math.floor(startBars)
            clip = trackManager.addClip(trackId, startBar, 4f)
                ?: trackManager.clipsForTrack(trackId).firstOrNull {
                    kotlin.math.abs(it.startBar - startBar) < 0.01f
                }
        }
        clip ?: return
        val neededEnd = endBars + 0.25f
        if (clip.startBar + clip.lengthBars < neededEnd) {
            clip.lengthBars = neededEnd - clip.startBar
        }
        val startStep = (startBars - clip.startBar) * 16f
        val lenSteps = ((endBars - startBars) * 16f).coerceAtLeast(1f)
        clip.notes.add(TrackManager.ClipNote(
            pitch = pitch, startStep = startStep, lengthSteps = lenSteps,
            velocity = 0.9f, slide = -1f, pan = 0f
        ))
        trackManager.notifyClipsChanged()
        projectManager.markDirty()
    }

    private fun noteOffOnChannel(channelId: Int, pitch: Int) {
        val track = trackManager.tracks.getOrNull(channelId)
        if (track?.hasAapPlugin == true) {
            synchronized(aapPluginHosts) { aapPluginHosts[track.id] }?.noteOff(pitch)
        } else {
            audioEngine.noteOff(channelId, pitch)
        }
    }

    // ═══════════════════════════════════════════
    //  SES KAYDI
    // ═══════════════════════════════════════════
    private fun startRecording() {
        if (audioRecorder?.isRecording == true) return

        val armedTrack = trackManager.armedTrack()
        if (armedTrack == null) {
            Toast.makeText(this, "Arm a mixer channel with R before recording.", Toast.LENGTH_LONG).show()
            return
        }
        if (!armedTrack.isAudioTrack) {
            // Enstrüman track: klavye notalarını clibe kaydet
            midiRecording = !midiRecording
            transport.setRecordingActive(midiRecording)
            if (midiRecording && !isPlaying) {
                if (audioEngine.start()) {
                    isPlaying = true
                    lastStep = -1
                    lastPlayTickAtMs = 0L
                    ui.post(playTick)
                } else {
                    midiRecording = false
                    transport.setRecordingActive(false)
                    Toast.makeText(this, "Audio output could not start.", Toast.LENGTH_LONG).show()
                    return
                }
            }
            Toast.makeText(
                this,
                if (midiRecording) "Note recording: ${armedTrack.name}" else "Note recording off",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        if (isPlaying) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingRecordStart = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1002)
            return
        }

        transport.setLoopEnabled(false)
        val recorder = AudioRecorder(applicationContext)
        if (!recorder.start()) {
            Toast.makeText(
                this,
                "Could not start recording. The microphone may be in use by another app.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        audioRecorder = recorder
        recordingTrackId = armedTrack.id
        transport.setRecordingActive(true)

        if (audioEngine.start()) {
            isPlaying = true
            playheadPosition = 0f
            timeline.setPlayheadBars(0f)
            lastStep = -1
            lastPlayTickAtMs = 0L
            audioEngine.stopAllAudioClips()
            ui.post(playTick)
            Toast.makeText(this, "Recording: ${armedTrack.name}", Toast.LENGTH_SHORT).show()
        } else {
            finishRecording()
            Toast.makeText(this, "Audio output could not start; recording cancelled.", Toast.LENGTH_LONG).show()
        }
    }

    private fun finishRecording() {
        val recorder = audioRecorder ?: return
        audioRecorder = null
        transport.setRecordingActive(false)

        val result = recorder.stop()
        val trackId = recordingTrackId
        recordingTrackId = -1
        if (result == null || trackId < 0) return
        if (trackManager.getTrack(trackId) == null) return

        val channelId = trackManager.tracks.indexOfFirst { it.id == trackId }
        val bpm = transport.getBpm().coerceAtLeast(20f)
        val bars = result.durationSeconds * bpm / 240f
        val index = trackManager.clipsForTrack(trackId).size + 1
        val clip = trackManager.addAudioClip(
            trackId = trackId,
            startBar = 0f,
            lengthBars = bars,
            name = "Rec $index",
            audioPath = result.file.absolutePath,
            audioPeaks = result.peaks,
            audioFrames = result.frames
        ) ?: return

        if (channelId >= 0 && loadedAudioClipChannel[clip.id] == null &&
            audioEngine.loadAudioClip(channelId, clip.id, result.file.absolutePath)) {
            loadedAudioClipChannel[clip.id] = channelId
        }
        projectManager.markDirty()
        Toast.makeText(
            this,
            "Recording added: ${String.format(java.util.Locale.US, "%.1f", result.durationSeconds)} sec",
            Toast.LENGTH_SHORT
        ).show()
    }

    /** Timeline'a bırakılan WAV'ı audio clip olarak ekler. */
    private fun importSampleToTimeline(trackIndex: Int, startBar: Float, path: String) {
        val track = trackManager.tracks.getOrNull(trackIndex)
        if (track == null) {
            Toast.makeText(this, "Channel not found", Toast.LENGTH_SHORT).show()
            return
        }
        if (trackManager.getInstrumentPlugin(track.id) != null) {
            Toast.makeText(this, "Instrument channels can't take samples", Toast.LENGTH_SHORT).show()
            return
        }
        val file = File(path)
        if (!file.isFile) {
            Toast.makeText(this, "File not found", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Reading sample…", Toast.LENGTH_SHORT).show()
        Thread {
            val info = WavFile.analyze(file.absolutePath)
            ui.post {
                if (info == null) {
                    Toast.makeText(this, "Could not read WAV (16/32-bit PCM required)", Toast.LENGTH_LONG).show()
                    return@post
                }
                val bpm = transport.getBpm().coerceAtLeast(20f)
                val bars = (info.durationSeconds * bpm / 240f).coerceAtLeast(0.0625f)
                val name = file.nameWithoutExtension.take(24)
                val clip = trackManager.addAudioClip(
                    trackId = track.id,
                    startBar = startBar.coerceAtLeast(0f),
                    lengthBars = bars,
                    name = name,
                    audioPath = file.absolutePath,
                    audioPeaks = info.peaks,
                    audioFrames = info.frames
                ) ?: return@post
                val channelIdx = trackManager.tracks.indexOfFirst { it.id == track.id }
                if (channelIdx >= 0 && loadedAudioClipChannel[clip.id] == null &&
                    audioEngine.loadAudioClip(channelIdx, clip.id, file.absolutePath)
                ) {
                    loadedAudioClipChannel[clip.id] = channelIdx
                    pushAudioClipParams(clip)
                }
                projectManager.markDirty()
                Toast.makeText(this, "Audio clip added: $name", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    /** Sample editor'ı alttan açılan ayrı panel olarak gösterir. */
    private fun showSampleEditor(clip: TrackManager.Clip) {
        val editor = sampleEditor ?: return
        editedClipId = clip.id
        timeline.selectClip(clip.id)
        hideSampleEditor()

        val overlay = android.widget.FrameLayout(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
            // Arka plan karartılmıyor; panel dışı dokunuşlar alta geçer,
            // kapatma sadece ✕ butonuyla.
        }
        val minH = C.dp(this, 220)
        val maxH = resources.displayMetrics.heightPixels - C.dp(this, 120)
        if (editorPanelHeight == 0) editorPanelHeight = C.dp(this, 380)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.bgPanel)
            isClickable = true
        }
        val panelLp = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            editorPanelHeight
        ).apply { gravity = Gravity.BOTTOM }
        panel.layoutParams = panelLp

        // Üstte sürüklenebilir resize handle
        val handle = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, C.dp(this@MainActivity, 22)
            )
            setBackgroundColor(C.divider)
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.tag = Pair(ev.rawY.toInt(), editorPanelHeight)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val (startY, startH) = (v.tag as? Pair<*, *>)
                            ?.let { it.first as Int to it.second as Int }
                            ?: return@setOnTouchListener false
                        // Yukarı sürükle = büyüt (panel alta sabit)
                        val newH = (startH + (startY - ev.rawY.toInt()))
                            .coerceIn(minH, maxH)
                        if (newH != editorPanelHeight) {
                            editorPanelHeight = newH
                            panelLp.height = newH
                            panel.requestLayout()
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        panel.addView(handle)

        editor.parent?.let { (it as? ViewGroup)?.removeView(editor) }
        val scroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0, 1f
            )
        }
        scroll.addView(editor, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        panel.addView(scroll)
        overlay.addView(panel)
        findViewById<android.widget.FrameLayout>(android.R.id.content).addView(overlay)
        editorOverlay = overlay
        editor.bind()
    }

    private fun hideSampleEditor() {
        editorOverlay?.let { findViewById<android.widget.FrameLayout>(android.R.id.content).removeView(it) }
        editorOverlay = null
    }

    /** Clip'in sample editor parametrelerini native motora uygular. */
    private fun pushAudioClipParams(clip: TrackManager.Clip) {
        val ch = trackManager.tracks.indexOfFirst { it.id == clip.trackId }
        if (ch < 0) return
        val bpm = transport.getBpm().coerceAtLeast(20f)
        audioEngine.setAudioClipParam(ch, clip.id, 0, clip.audioGain)
        audioEngine.setAudioClipParam(ch, clip.id, 1, clip.pitchSemitones)
        audioEngine.setAudioClipParam(ch, clip.id, 2, clip.fineTuneCents)
        audioEngine.setAudioClipParam(ch, clip.id, 3, clip.timeStretch)
        audioEngine.setAudioClipParam(ch, clip.id, 4, clip.fadeInBars * 240f / bpm)
        audioEngine.setAudioClipParam(ch, clip.id, 5, clip.fadeOutBars * 240f / bpm)
    }

    /** Modeldeki ses kliplerini native motora yükler; taşınan/silinenleri temizler. */
    private fun syncAudioClipsToEngine() {
        val expected = mutableMapOf<Int, Int>()
        trackManager.clips.forEach { clip ->
            if (!clip.isAudio) return@forEach
            val channelId = trackManager.tracks.indexOfFirst { it.id == clip.trackId }
            if (channelId >= 0) expected[clip.id] = channelId
        }
        loadedAudioClipChannel.keys.filter { it !in expected.keys }.forEach { clipId ->
            loadedAudioClipChannel[clipId]?.let { channel -> audioEngine.unloadAudioClip(channel, clipId) }
            loadedAudioClipChannel.remove(clipId)
        }
        expected.forEach { (clipId, channelId) ->
            val clip = trackManager.getClip(clipId) ?: return@forEach
            val path = clip.audioPath ?: return@forEach
            if (loadedAudioClipChannel[clipId] == channelId) return@forEach
            if (!File(path).isFile) return@forEach
            if (audioEngine.loadAudioClip(channelId, clipId, path)) {
                loadedAudioClipChannel[clipId] = channelId
                trackManager.getClip(clipId)?.let { pushAudioClipParams(it) }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        profile = DeviceProfile(this)
        Log.d(TAG, "screen=${profile.screenWidthDp}x${profile.screenHeightDp}dp density=${resources.displayMetrics.density}")
        window.statusBarColor = C.bgBar
        window.navigationBarColor = C.bgBar

        audioEngine.start()
        Log.d(TAG, "Engine preloaded in onCreate")

        if (!hasStoragePermission()) requestStoragePermission()

        mixerHeightPx = maxOf(
            mixerMinPx,
            (resources.displayMetrics.heightPixels * profile.mixerHeightRatio).toInt()
        ).coerceAtMost(mixerMaxPx)
        pianoRollHeightPx = (resources.displayMetrics.heightPixels * profile.pianoRollHeightRatio).toInt()

        projectManager = ProjectManager(this, trackManager, audioEngine)
        undoManager = UndoManager(trackManager, audioEngine, maxSteps = 50)
        ui.postDelayed(autosaveRunnable, 30_000)
        trackManager.addClipListener { syncAudioClipsToEngine() }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.bgDark)
        }

        transport = Transport(this).apply {
            onPlay = {
                if (!isPlaying) {
                    if (audioEngine.start()) {
                        isPlaying = true
                        lastStep = -1
                        lastPlayTickAtMs = 0L
                        ui.post(playTick)
                    } else {
                        Toast.makeText(this@MainActivity, "Audio output unavailable. Check the device's output route and try again.", Toast.LENGTH_LONG).show()
                    }
                }
            }
            onStop = {
                isPlaying = false
                finishRecording()
                audioEngine.stopAllAudioClips()
                activeNotes.toList().forEach { (channelId, pitch) ->
                    noteOffOnChannel(channelId, pitch)
                }
                synchronized(aapPluginHosts) { aapPluginHosts.values.toList() }
                    .forEach { it.allNotesOff() }
                audioEngine.allNotesOff()
                activeNotes.clear()
                lastStep = -1
                lastPlayTickAtMs = 0L
                midiRecording = false
                transport.setRecordingActive(false)
                pendingKeyNotes.clear()
                ui.removeCallbacks(playTick)
            }
            onRewind = { seekTo(0f) }
            onRecord = {
                startRecording()
            }
            onLoopChanged = { enabled ->
                Toast.makeText(
                    this@MainActivity,
                    if (enabled) "Arrangement loop: bar 1 to last clip" else "Arrangement loop off",
                    Toast.LENGTH_SHORT
                ).show()
            }
            onQuantizeChanged = { _ ->
                val gridStep = transport.getQuantizeGridStep()
                pianoRoll?.setQuantizeStep(gridStep)
                if (::timeline.isInitialized) {
                    timeline.quantizeStepBars = if (gridStep > 0f) gridStep / 16f else 0f
                    timeline.invalidate()
                }
                projectManager.markDirty()
                if (::filesBrowser.isInitialized) filesBrowser.refresh()
            }
            onUndo = {
                val snap = undoManager.undo(transport.getBpm(), transport.getQuantizeStep(), projectManager.currentProjectName)
                if (snap != null) {
                    transport.setBpm(snap.bpm)
                    mixer.invalidate()
                    timeline.invalidate()
                    projectManager.markDirty()
                    Toast.makeText(this@MainActivity, "Undo", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Nothing to undo", Toast.LENGTH_SHORT).show()
                }
            }
            onRedo = {
                val snap = undoManager.redo(transport.getBpm(), transport.getQuantizeStep(), projectManager.currentProjectName)
                if (snap != null) {
                    transport.setBpm(snap.bpm)
                    mixer.invalidate()
                    timeline.invalidate()
                    projectManager.markDirty()
                    Toast.makeText(this@MainActivity, "Redo", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Nothing to redo", Toast.LENGTH_SHORT).show()
                }
            }
        }
        root.addView(transport)

        val topContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val horizontalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }

        timeline = Timeline(this, trackManager).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            onClipDoubleClick = { clip -> openPianoRoll(clip) }
            onClipSelected = { clip -> timeline.selectClip(clip.id) }
            onAudioSampleDropped = { trackIndex, startBar, path ->
                importSampleToTimeline(trackIndex, startBar, path)
            }
            onSampleEditor = { clip -> showSampleEditor(clip) }
            onPlayheadScrub = { bars -> seekTo(bars) }
            onPlayheadScrubBegin = { beginScrubMute() }
            onPlayheadScrubEnd = { endScrubMute() }
        }
        timeline.quantizeStepBars = transport.getQuantizeGridStep() / 16f
        horizontalRow.addView(timeline)

        rightPanel = RightPanel(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT)
        }
        horizontalRow.addView(rightPanel)
        topContainer.addView(horizontalRow)

        rightToggle = RightPanelToggleButton(this) {
            rightPanel.toggle()
            rightToggle.setOpen(rightPanel.isPanelOpen())
        }
        val toggleLp = FrameLayout.LayoutParams(
            C.dp(this, profile.toggleButtonSizeDp),
            C.dp(this, profile.toggleButtonSizeDp),
            Gravity.TOP or Gravity.END
        ).apply {
            topMargin = C.dp(this@MainActivity, profile.toggleMarginDp)
            marginEnd = C.dp(this@MainActivity, profile.toggleMarginDp)
        }
        topContainer.addView(rightToggle, toggleLp)
        root.addView(topContainer)

        root.addView(buildDragHandle())

        lowerContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, mixerHeightPx)
        }
        root.addView(lowerContainer)

        bottomPanel = BottomPanel(this)
        root.addView(bottomPanel)

        setContentView(root)

        mixer = Mixer(this, trackManager, audioEngine)
        lowerContainer.addView(mixer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))

        val pluginBrowser = PluginBrowserView(
            this, trackManager,
            onInstrumentChanged = { channelId, instrumentId ->
                audioEngine.setChannelInstrument(channelId, instrumentId)
                if (instrumentId == "stock.sampler") {
                    pendingSampleTrackId = trackIdForChannel(channelId)
                    try {
                        startActivityForResult(SamplerLoader.createPickerIntent(), SamplerLoader.REQUEST_CODE)
                        Log.d("XMC_SAMPLER", "File picker opened for ch$channelId")
                    } catch (e: Throwable) {
                        Log.e("XMC_SAMPLER", "File picker failed", e)
                        Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show()
                    }
                } else if (instrumentId == "stock.soundfont") {
                    pendingSoundFontTrackId = trackIdForChannel(channelId)
                    try {
                        startActivityForResult(createSoundFontPickerIntent(), SF2_REQUEST_CODE)
                    } catch (e: Throwable) {
                        Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show()
                    }
                } else if (instrumentId == "stock.sfz") {
                    pickSfzInstrument(channelId)
                }
            },
            onEffectChanged = { channelId, effectId, enabled ->
                when (effectId) {
                    "stock.effect.reverb" -> audioEngine.setChannelReverb(channelId, enabled)
                    "stock.effect.delay" -> audioEngine.setChannelDelay(channelId, enabled)
                    "stock.effect.eq" -> audioEngine.setChannelEQEnabled(channelId, enabled)
                    "stock.effect.compressor" -> audioEngine.setChannelCompressor(channelId, enabled)
                    "stock.effect.distortion" -> audioEngine.setChannelDistortion(channelId, enabled)
                    "stock.effect.chorus", "stock.effect.flanger" -> applyChorusEffect(channelId, effectId, enabled)
                }
            },
            onAapPluginClicked = { aapPlugin ->
                hostAapPlugin(aapPlugin)
            },
            onAapEffectClicked = { aapPlugin ->
                val trackId = trackManager.selectedTrackId
                if (trackId < 0) {
                    Toast.makeText(this, "Select a channel before adding an AAP effect", Toast.LENGTH_SHORT).show()
                } else {
                    val slot = pendingEffectSlot.takeIf { it >= 0 }
                        ?: trackManager.findFreeEffectSlot(trackId)
                    pendingEffectSlot = -1
                    if (slot < 0) {
                        Toast.makeText(this, "No free effect slots on this channel", Toast.LENGTH_SHORT).show()
                    } else {
                        addAapEffect(aapPlugin, trackId, slot)
                    }
                }
            }
        )
        rightPanel.setTabContent(RightPanel.TAB_PLUGINS, pluginBrowser)

        filesBrowser = FilesBrowserView(
            this, projectManager,
            onProjectLoaded = {
                mixer.invalidate()
                timeline.invalidate()
                sampleBrowser.refreshSamples()
                Toast.makeText(this, "Project loaded", Toast.LENGTH_SHORT).show()
            },
            onSave = { name, onComplete ->
                if (!hasStoragePermission()) {
                    requestStoragePermission()
                    onComplete(false)
                    ui.post {
                        Toast.makeText(this, "Storage permission required", Toast.LENGTH_LONG).show()
                    }
                } else {
                    val instrumentTargets = trackManager.tracks.mapNotNull { track ->
                        if (!track.hasAapPlugin) null else AapInstrumentSaveTarget(
                            track.id,
                            track.name,
                            track.aapPackageName,
                            track.aapPluginId,
                            track.aapPluginName
                        )
                    }
                    val effectTargets = trackManager.tracks.flatMap { track ->
                        track.aapEffects.map { effect ->
                            AapEffectSaveTarget(
                                track.id,
                                effect.slot,
                                effect.packageName,
                                effect.pluginId,
                                effect.pluginName
                            )
                        }
                    }
                    val bpm = transport.getBpm()
                    val quantize = transport.getQuantizeStep()
                    val quantizeIndex = transport.getQuantizeSelection()
                    aapScope.launch {
                        try {
                            val stateSnapshot = withContext(Dispatchers.IO) {
                                val instruments = mutableMapOf<Int, ByteArray>()
                                val effects = mutableMapOf<Pair<Int, Int>, ByteArray>()
                                val withoutStateExtension = mutableListOf<String>()
                                instrumentTargets.forEach { target ->
                                    val host = synchronized(aapPluginHosts) { aapPluginHosts[target.trackId] }
                                    if (host != null) {
                                        check(host.currentPluginId != null) {
                                            "AAP instrument ${target.pluginName ?: target.pluginId} is still connecting"
                                        }
                                        if (target.pluginId != null) {
                                            check(host.currentPluginId == target.pluginId) {
                                                "AAP instrument on ${target.trackName} does not match the saved project"
                                            }
                                        }
                                        check(host.currentPackageName == target.packageName) {
                                            "AAP instrument on ${target.trackName} does not match the saved project"
                                        }
                                        val state = host.captureState()
                                        if (state == null) {
                                            withoutStateExtension.add(target.pluginName ?: target.trackName)
                                        } else {
                                            instruments[target.trackId] = state
                                        }
                                    }
                                }
                                effectTargets.forEach { target ->
                                    val host = synchronized(aapEffectHosts) { aapEffectHosts[target.trackId to target.slot] }
                                    if (host != null) {
                                        check(host.currentPluginId != null) {
                                            "AAP effect ${target.pluginName} is still connecting"
                                        }
                                        check(host.currentPluginId == target.pluginId) {
                                            "AAP effect ${target.pluginName} does not match the saved project"
                                        }
                                        check(host.currentPackageName == target.packageName) {
                                            "AAP effect ${target.pluginName} does not match the saved project"
                                        }
                                        val state = host.captureState()
                                        if (state == null) {
                                            withoutStateExtension.add(target.pluginName)
                                        } else {
                                            effects[target.trackId to target.slot] = state
                                        }
                                    }
                                }
                                Triple(instruments, effects, withoutStateExtension)
                            }
                            instrumentTargets.forEach { target ->
                                val track = trackManager.getTrack(target.trackId)
                                check(
                                    track != null &&
                                        track.aapPackageName == target.packageName &&
                                        track.aapPluginId == target.pluginId
                                ) { "AAP instrument assignment changed while saving; please save again" }
                            }
                            effectTargets.forEach { target ->
                                val effect = trackManager.getAapEffectAtSlot(target.trackId, target.slot)
                                check(
                                    effect != null &&
                                        effect.packageName == target.packageName &&
                                        effect.pluginId == target.pluginId
                                ) { "AAP effect assignment changed while saving; please save again" }
                            }
                            val saved = projectManager.save(
                                bpm,
                                quantize,
                                name,
                                stateSnapshot.first,
                                stateSnapshot.second,
                                quantizeIndex
                            )
                            onComplete(saved)
                            if (saved && stateSnapshot.third.isNotEmpty()) {
                                ui.post {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Saved, but these AAP plugins do not support state saving: ${stateSnapshot.third.joinToString()}",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to save project including AAP state", e)
                            onComplete(false)
                            ui.post {
                                Toast.makeText(
                                    this@MainActivity,
                                    "Could not save AAP state: ${e.message}",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
            },
            onExport = { showExportDialog() }
        )
        rightPanel.setTabContent(RightPanel.TAB_FILES, filesBrowser)
        sampleBrowser = SampleBrowserView(
            this,
            onImportRequested = {
                startActivityForResult(SamplerLoader.createPickerIntent(), REQUEST_IMPORT_SAMPLE)
            },
            onDeleteRequested = { sampleFile ->
                val canonicalPath = runCatching { sampleFile.canonicalPath }.getOrDefault(sampleFile.absolutePath)
                fun isSameFile(path: String?): Boolean = path != null &&
                    runCatching { File(path).canonicalPath == canonicalPath }.getOrDefault(false)
                val referenced = trackManager.tracks.any { track ->
                    isSameFile(track.samplePath) || track.rackPads.values.any(::isSameFile)
                } || trackManager.clips.any { clip ->
                    isSameFile(clip.audioPath)
                }
                !referenced &&
                    !ProjectStorage.isSampleReferenced(this, canonicalPath) &&
                    sampleFile.delete()
            }
        )
        rightPanel.setTabContent(RightPanel.TAB_SAMPLES, sampleBrowser)
        rightPanel.onTabChanged = { tabIndex ->
            if (tabIndex == RightPanel.TAB_FILES) filesBrowser.refresh()
            if (tabIndex == RightPanel.TAB_SAMPLES) {
                sampleBrowser.refreshSamples()
            }
            if (tabIndex == RightPanel.TAB_PLUGINS) {
                pluginBrowser.refreshAap()
            }
        }

        val devicePanel = DevicePanelView(
            this, trackManager, audioEngine,
            onAddDevice = {
                pendingEffectSlot = -1
                rightPanel.selectTab(RightPanel.TAB_PLUGINS)
                rightPanel.open()
                rightToggle.setOpen(true)
            },
            onRemoveDevice = { instanceId ->
                val trackId = trackManager.selectedTrackId
                if (trackId >= 0) {
                    val channelIdx = trackManager.tracks.indexOfFirst { it.id == trackId }
                    val track = trackManager.getTrack(trackId)
                    val plugin = track?.plugins?.find { it.instanceId == instanceId }
                    if (plugin != null) {
                        when (plugin.pluginInfo.category) {
                            PluginCategory.INSTRUMENT -> {
                                trackManager.removeInstrumentFromTrack(trackId)
                                audioEngine.setChannelInstrument(channelIdx, "stock.synth.simple")
                                trackManager.clearSamplePath(trackId)
                                audioEngine.clearSample(channelIdx)
                                // Drum Pads kaldırıldıysa pad atamalarını da temizle.
                                trackManager.getRackPads(trackId).keys.forEach { pad ->
                                    audioEngine.clearRackPad(channelIdx, pad)
                                }
                                trackManager.clearAllRackPads(trackId)
                            }
                            PluginCategory.EFFECT -> {
                                when (plugin.pluginInfo.id) {
                                    "stock.effect.reverb" -> audioEngine.setChannelReverb(channelIdx, false)
                                    "stock.effect.delay" -> audioEngine.setChannelDelay(channelIdx, false)
                                    "stock.effect.eq" -> audioEngine.setChannelEQEnabled(channelIdx, false)
                                    "stock.effect.compressor" -> audioEngine.setChannelCompressor(channelIdx, false)
                                    "stock.effect.distortion" -> audioEngine.setChannelDistortion(channelIdx, false)
                                    "stock.effect.chorus", "stock.effect.flanger" -> applyChorusEffect(channelIdx, plugin.pluginInfo.id, false)
                                }
                                trackManager.removePluginFromTrack(trackId, instanceId)
                            }
                            else -> {}
                        }
                        projectManager.markDirty()
                    }
                }
            },
            onDeviceClicked = { plugin -> Toast.makeText(this, plugin.pluginInfo.name, Toast.LENGTH_SHORT).show() },
            onAddEffectToSlot = { slot ->
                val trackId = trackManager.selectedTrackId
                if (trackId >= 0) {
                    pendingEffectSlot = slot
                    rightPanel.selectTab(RightPanel.TAB_PLUGINS)
                    rightPanel.open()
                    rightToggle.setOpen(true)
                }
            },
            onSamplerLoad = { channelIdx ->
                pendingSampleTrackId = trackIdForChannel(channelIdx)
                try {
                    startActivityForResult(SamplerLoader.createPickerIntent(), SamplerLoader.REQUEST_CODE)
                } catch (e: Throwable) {
                    Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show()
                }
            },
            onSamplerClear = { channelIdx ->
                audioEngine.clearSample(channelIdx)
                val trackId = trackIdForChannel(channelIdx)
                if (trackId >= 0) {
                    trackManager.clearSamplePath(trackId)
                    projectManager.markDirty()
                }
                Toast.makeText(this, "Sample cleared", Toast.LENGTH_SHORT).show()
            },
            onSoundFontLoad = { channelIdx ->
                pendingSoundFontTrackId = trackIdForChannel(channelIdx)
                try {
                    startActivityForResult(createSoundFontPickerIntent(), SF2_REQUEST_CODE)
                } catch (e: Throwable) {
                    Toast.makeText(this, "No file picker available", Toast.LENGTH_SHORT).show()
                }
            },
            onSoundFontPreset = { channelIdx ->
                if (audioEngine.isSoundFontLoaded(channelIdx)) {
                    showSoundFontPresetDialog(channelIdx, trackIdForChannel(channelIdx))
                } else {
                    Toast.makeText(this, "Load a soundfont first", Toast.LENGTH_SHORT).show()
                }
            },
            onSoundFontClear = { channelIdx ->
                audioEngine.unloadSoundFont(channelIdx)
                val trackId = trackIdForChannel(channelIdx)
                if (trackId >= 0) {
                    trackManager.setSoundFont(trackId, null)
                    projectManager.markDirty()
                }
                Toast.makeText(this, "SoundFont cleared", Toast.LENGTH_SHORT).show()
            },
            onSfzLoad = { channelIdx ->
                pickSfzInstrument(channelIdx)
            },
            onSfzPreset = { channelIdx ->
                pickSfzPreset(channelIdx)
            },
            onSfzClear = { channelIdx ->
                audioEngine.unloadSfz(channelIdx)
                val trackId = trackIdForChannel(channelIdx)
                if (trackId >= 0) {
                    trackManager.setSfz(trackId, null)
                    projectManager.markDirty()
                }
                Toast.makeText(this, "SFZ cleared", Toast.LENGTH_SHORT).show()
            },
            // ═══ AAP CALLBACK'LERİ ═══
            onAddAapPlugin = {
                showAapPluginSelector()
            },
            onRemoveAapPlugin = {
                val trackId = trackManager.selectedTrackId
                if (trackId >= 0) {
                    trackManager.clearAapPlugin(trackId)
                    closeAapPluginWindow(trackId)
                    closeAapPluginHost(trackId)
                    projectManager.markDirty()
                    Toast.makeText(this, "AAP Plugin removed", Toast.LENGTH_SHORT).show()
                }
            },
            onAapPluginClicked = { packageName, serviceName ->
                handleAapPluginClicked(packageName, serviceName)
            },
            onAapEffectClicked = { slot, packageName, serviceName, pluginId ->
                handleAapEffectClicked(
                    trackManager.selectedTrackId,
                    slot,
                    packageName,
                    serviceName,
                    pluginId
                )
            },
            onRemoveAapEffect = { slot ->
                val trackId = trackManager.selectedTrackId
                if (trackId >= 0 && trackManager.removeAapEffect(trackId, slot)) {
                    closeAapEffectHost(trackId, slot)
                    projectManager.markDirty()
                    Toast.makeText(this, "AAP effect removed", Toast.LENGTH_SHORT).show()
                }
            }
        )
        devicePanel.onParamsChanged = { projectManager.markDirty() }
        bottomPanel.setContent(devicePanel)

        fun keyNoteOn(pitch: Int, velocity: Float) {
            val idx = trackManager.tracks.indexOfFirst { it.id == trackManager.selectedTrackId }.coerceAtLeast(0)
            val track = trackManager.tracks.getOrNull(idx)
            if (track?.isAudioTrack != true) {
                noteOnOnChannel(idx, pitch, velocity)
                if (isPlaying && midiRecording) {
                    // Aynı nota tekrar basılırsa önceki bekleyen notayı hemen kaydet (kayıp olmasın)
                    val existing = pendingKeyNotes.remove(pitch)
                    if (existing != null) {
                        recordKeyNote(existing.second, pitch, existing.first, playheadPosition)
                    }
                    pendingKeyNotes[pitch] = playheadPosition to idx
                }
            }
        }
        fun keyNoteOff(pitch: Int) {
            val idx = trackManager.tracks.indexOfFirst { it.id == trackManager.selectedTrackId }.coerceAtLeast(0)
            val track = trackManager.tracks.getOrNull(idx)
            if (track?.isAudioTrack != true) {
                noteOffOnChannel(idx, pitch)
                val pending = pendingKeyNotes.remove(pitch)
                if (pending != null && isPlaying && midiRecording) {
                    recordKeyNote(pending.second, pitch, pending.first, playheadPosition)
                }
            }
        }

        val keyboard = PianoKeyboardView(this)
        keyboard.onNoteOn = { keyNoteOn(it, 0.9f) }
        keyboard.onNoteOff = { keyNoteOff(it) }
        val keysScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true
            setScrollbarFadingEnabled(false)
            isFillViewport = true
            addView(keyboard)
        }
        val pitchBendView = PitchBendView(this).apply {
            layoutParams = LinearLayout.LayoutParams(C.dp(this@MainActivity, 42), LinearLayout.LayoutParams.MATCH_PARENT)
            onValueChanged = { semitones ->
                val channel = trackManager.tracks.indexOfFirst { it.id == trackManager.selectedTrackId }
                if (channel >= 0) {
                    val track = trackManager.tracks.getOrNull(channel)
                    if (track?.hasAapPlugin == true) {
                        synchronized(aapPluginHosts) { aapPluginHosts[track.id] }?.pitchBend(semitones)
                    } else {
                        audioEngine.setChannelPitchBend(channel, semitones)
                    }
                }
            }
        }
        val keyboardRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pitchBendView)
            addView(keysScroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        }

        // ─── Gitar strum (GarageBand tarzı) ───
        val guitarView = GuitarStrumView(this)
        val guitarHandler = android.os.Handler(android.os.Looper.getMainLooper())
        // Her pitch için strum nesli: eski strum'un noteOff'u yenisini kesmesin
        val strumTokens = mutableMapOf<Int, Int>()
        guitarView.onStrum = { notes ->
            notes.forEachIndexed { i, pitch ->
                val token = (strumTokens[pitch] ?: 0) + 1
                strumTokens[pitch] = token
                val onDelay = (i * 35).toLong()
                guitarHandler.postDelayed({ keyNoteOn(pitch, 0.95f) }, onDelay)
                guitarHandler.postDelayed({
                    if (strumTokens[pitch] == token) keyNoteOff(pitch)
                }, onDelay + 1800)
            }
        }
        guitarView.onNoteOn = { keyNoteOn(it, 0.95f) }
        guitarView.onNoteOff = { keyNoteOff(it) }

        // INS tab içeriği: KEYS / GUITAR alt-sekmesi
        val insContent = android.widget.FrameLayout(this)
        insContent.addView(keyboardRow, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        insContent.addView(guitarView, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        guitarView.visibility = android.view.View.GONE
        val insSubBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(C.dp(this@MainActivity, 8), 0, C.dp(this@MainActivity, 8), 0)
        }
        fun insSubBtn(label: String) = TextView(this).apply {
            text = label
            textSize = 10f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setPadding(C.dp(this@MainActivity, 14), 0, C.dp(this@MainActivity, 14), 0)
            layoutParams = LinearLayout.LayoutParams(C.dp(this@MainActivity, 64), C.dp(this@MainActivity, 24)).apply {
                marginEnd = C.dp(this@MainActivity, 6)
            }
        }
        val keysSubBtn = insSubBtn("KEYS")
        val guitarSubBtn = insSubBtn("GUITAR")
        var insSubMode = 0 // 0=keys, 1=guitar
        var lastInsTrackId = Int.MIN_VALUE
        var lastPitchChannelIndex = -1

        fun isGuitarTrack(): Boolean {
            val track = trackManager.selectedTrackId.let { id -> trackManager.tracks.find { it.id == id } }
                ?: trackManager.selectedTrack ?: return false
            val inst = trackManager.getInstrumentPlugin(track.id)
            val instId = inst?.pluginInfo?.id
            val instName = inst?.pluginInfo?.name.orEmpty()
            if (instId == "stock.synth.fender") return true
            if (instName.contains("guitar", ignoreCase = true)) return true
            // Dosya yolları (SFZ/SF2/WAV fark etmez)
            val paths = listOfNotNull(track.sfzPath, track.samplePath, track.soundFontPath)
            if (paths.any { it.contains("guitar", ignoreCase = true) }) return true
            // SF2 preset adı (bank/program eşleşmesi)
            if (instId == "stock.soundfont" && track.soundFontPath != null) {
                val chIdx = trackManager.tracks.indexOf(track).coerceAtLeast(0)
                if (audioEngine.isSoundFontLoaded(chIdx)) {
                    val count = audioEngine.soundFontPresetCount(chIdx)
                    for (i in 0 until count) {
                        val info = audioEngine.soundFontPresetInfo(chIdx, i).split("|")
                        if (info.size >= 3 &&
                            info[0].toIntOrNull() == track.soundFontBank &&
                            info[1].toIntOrNull() == track.soundFontProgram &&
                            info[2].contains("guitar", ignoreCase = true)) return true
                    }
                }
            }
            return false
        }

        fun refreshInsSub() {
            val guitarOk = isGuitarTrack()
            insSubBar.visibility = if (guitarOk) android.view.View.VISIBLE else android.view.View.GONE
            if (!guitarOk) insSubMode = 0
            keysSubBtn.setTextColor(if (insSubMode == 0) C.bgDark else C.textSecond)
            keysSubBtn.setBackgroundColor(if (insSubMode == 0) C.accent else C.bgPanel)
            guitarSubBtn.setTextColor(if (insSubMode == 1) C.bgDark else C.textSecond)
            guitarSubBtn.setBackgroundColor(if (insSubMode == 1) C.accent else C.bgPanel)
            keysScroll.visibility = if (insSubMode == 0) android.view.View.VISIBLE else android.view.View.GONE
            guitarView.visibility = if (insSubMode == 1) android.view.View.VISIBLE else android.view.View.GONE
        }
        keysSubBtn.setOnClickListener { insSubMode = 0; refreshInsSub() }
        guitarSubBtn.setOnClickListener { insSubMode = 1; refreshInsSub() }
        insSubBar.addView(keysSubBtn)
        insSubBar.addView(guitarSubBtn)
        val insRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(insSubBar)
            addView(insContent, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        refreshInsSub()

        val drumPads = DrumPadView(this)
        drumPads.padMapProvider = {
            val tid = trackManager.selectedTrackId
            if (tid >= 0) trackManager.rackPadsLive(tid) else emptyMap()
        }
        drumPads.onPadDown = { pad -> keyNoteOn(36 + pad, 1f) }
        drumPads.onPadUp = { pad -> keyNoteOff(36 + pad) }

        val editor = SampleEditorView(this)
        editor.audioEngine = audioEngine
        editor.setBpmProvider { transport.getBpm() }
        editor.clipProvider = { trackManager.getClip(editedClipId) }
        editor.channelProvider = channelProvider@{
            val clip = trackManager.getClip(editedClipId) ?: return@channelProvider -1
            trackManager.tracks.indexOfFirst { it.id == clip.trackId }
        }
        editor.onChanged = {
            projectManager.markDirty()
            trackManager.getClip(editedClipId)?.let { pushAudioClipParams(it) }
        }
        editor.onClose = { hideSampleEditor() }
        sampleEditor = editor

        fun refreshKeysTab() {
            val track = trackManager.selectedTrack
            val isRack = track != null && trackManager.hasDrumRack(track.id)
            bottomPanel.setKeysContent(if (isRack) drumPads else insRoot)
            if (isRack) drumPads.invalidate()
            val channelIndex = track?.let { selected -> trackManager.tracks.indexOfFirst { it.id == selected.id } } ?: -1
            if (lastPitchChannelIndex >= 0 && lastPitchChannelIndex != channelIndex) {
                audioEngine.setChannelPitchBend(lastPitchChannelIndex, 0f)
            }
            lastPitchChannelIndex = channelIndex
            pitchBendView.reset()
            // Track değiştiyse gitar enstrümanına göre varsayılan modu ayarla
            val tid = track?.id ?: Int.MIN_VALUE
            if (tid != lastInsTrackId) {
                lastInsTrackId = tid
                insSubMode = if (!isRack && isGuitarTrack()) 1 else 0
            }
            refreshInsSub()
        }
        trackManager.addSelectionListener { refreshKeysTab() }
        refreshKeysTab()

        // Ağır işleri (undo snapshot = tam proje serileştirme, dosya taraması,
        // AAP senkronu) 400ms debounce ile birleştir — nota kaydı/clip
        // değişikliği sırasında UI thread'i bloklamasın.
        var syncRunnable: Runnable? = null
        fun scheduleProjectSync(includeAap: Boolean) {
            syncRunnable?.let { ui.removeCallbacks(it) }
            val r = Runnable {
                undoManager.push(transport.getBpm(), transport.getQuantizeStep(), projectManager.currentProjectName)
                if (::filesBrowser.isInitialized) filesBrowser.refresh()
                if (includeAap) {
                    syncAapEffectHosts()
                    syncAapPluginHosts()
                }
            }
            syncRunnable = r
            ui.postDelayed(r, 400)
        }
        trackManager.addTrackListener {
            projectManager.markDirty()
            scheduleProjectSync(includeAap = true)
        }
        trackManager.addClipListener {
            projectManager.markDirty()
            scheduleProjectSync(includeAap = false)
        }
        trackManager.addPluginListener {
            projectManager.markDirty()
            scheduleProjectSync(includeAap = true)
            refreshKeysTab()
        }

        if (hasStoragePermission()) {
            projectManager.loadLastOrCreateDefault()
            applyLoadedProjectTiming()
            undoManager.push(transport.getBpm(), transport.getQuantizeStep(), projectManager.currentProjectName)
        } else {
            repeat(4) { trackManager.addTrack() }
            trackManager.tracks.firstOrNull()?.let { trackManager.selectTrack(it.id) }
        }

        mixer.invalidate()
        timeline.invalidate()
        ui.post(meterTick)
    }

    // ═══════════════════════════════════════════
    //  AAP PLUGIN MANAGEMENT
    // ═══════════════════════════════════════════

    private fun showAapPluginSelector() {
        val aapPlugins = AapScanner.scanAapPlugins(this)
            .filter { it.pluginInfo.category.equals("Instrument", ignoreCase = true) }
        if (aapPlugins.isEmpty()) {
            Toast.makeText(this, "No AAP instrument plugins found. AAP effects cannot be assigned as instruments.", Toast.LENGTH_LONG).show()
            return
        }
        val pluginNames = aapPlugins.map { "${it.pluginInfo.displayName} · ${it.appName}" }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Select AAP Plugin")
            .setItems(pluginNames) { _, which ->
                hostAapPlugin(aapPlugins[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun handleAapPluginClicked(packageName: String, serviceName: String) {
        val track = trackManager.selectedTrack
            ?: trackManager.tracks.firstOrNull { it.aapPackageName == packageName && it.aapServiceName == serviceName }
        if (track == null) {
            Toast.makeText(this, "Select a channel before opening an AAP plugin", Toast.LENGTH_SHORT).show()
            return
        }
        val plugin = AapScanner.scanAapPlugins(this).firstOrNull {
            it.packageName == packageName &&
                it.serviceName == serviceName &&
                (track.aapPluginId.isNullOrBlank() || it.pluginInfo.pluginId == track.aapPluginId)
        }
        if (plugin == null) {
            Toast.makeText(this, "AAP plugin metadata is no longer available", Toast.LENGTH_LONG).show()
            return
        }
        hostAapPlugin(plugin, track.id)
    }

    private fun applyChorusEffect(channelIdx: Int, pluginId: String, enabled: Boolean) {
        val trackId = trackManager.selectedTrackId
        val params = trackManager.getEffectPlugins(trackId)
            .find { it.pluginInfo.id == pluginId }?.params
        val rate = (0.1 * Math.pow(100.0, (params?.get(AudioEngine.P_CHORUS_RATE) ?: 0.5f).toDouble())).toFloat()
        val depth = (params?.get(AudioEngine.P_CHORUS_DEPTH) ?: 0.4f) * 10f
        val mix = params?.get(AudioEngine.P_CHORUS_MIX) ?: 0.5f
        val feedback = (params?.get(AudioEngine.P_CHORUS_FEEDBACK) ?: 0.2f) * 0.9f
        val typeParam = params?.get(AudioEngine.P_CHORUS_TYPE)
        val flanger = typeParam?.let { it >= 0.5f } ?: (pluginId == "stock.effect.flanger")
        audioEngine.setChannelChorus(channelIdx, enabled, rate, depth, mix, feedback, flanger)
    }

    private fun hostAapPlugin(plugin: AapScanner.AapPluginInfo) {
        val track = trackManager.selectedTrack ?: trackManager.tracks.firstOrNull()
        if (track == null) {
            Toast.makeText(this, "Add a channel before adding an AAP plugin", Toast.LENGTH_LONG).show()
            return
        }
        hostAapPlugin(plugin, track.id)
    }

    private fun hostAapPlugin(plugin: AapScanner.AapPluginInfo, trackId: Int) {
        if (!plugin.pluginInfo.category.equals("Instrument", ignoreCase = true)) {
            Toast.makeText(this, "AAP effect plugins cannot be assigned to an instrument channel yet.", Toast.LENGTH_LONG).show()
            return
        }
        if (trackManager.getTrack(trackId)?.isAudioTrack == true) {
            Toast.makeText(this, "Audio tracks can't have instruments — effects only", Toast.LENGTH_SHORT).show()
            return
        }
        val track = trackManager.getTrack(trackId)
        if (track == null) {
            Toast.makeText(this, "The selected channel no longer exists", Toast.LENGTH_LONG).show()
            return
        }

        aapScope.launch {
            try {
                val host = withContext(Dispatchers.IO) {
                    val channelHost = synchronized(aapPluginHosts) {
                        aapPluginHosts.getOrPut(trackId) {
                            val channelIndex = trackManager.tracks.indexOfFirst { it.id == trackId }
                            createAapPluginHost(channelIndex)
                        }
                    }
                    channelHost.instantiate(plugin.pluginInfo)
                    channelHost
                }
                trackManager.setAapPlugin(
                    trackId,
                    plugin.packageName,
                    plugin.serviceName,
                    plugin.pluginInfo.pluginId,
                    plugin.pluginInfo.displayName
                )
                val channelIndex = trackManager.tracks.indexOfFirst { it.id == trackId }
                if (channelIndex >= 0) {
                    for (pitch in 0..127) audioEngine.noteOff(channelIndex, pitch)
                }
                projectManager.markDirty()

                showAapPluginWindow(plugin, trackId, host)

                Toast.makeText(
                    this@MainActivity,
                    "${plugin.pluginInfo.displayName} added to ${track.name}. Channel gain, pan, and effects now process its audio.",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to host AAP plugin ${plugin.packageName}/${plugin.serviceName}", e)
                Toast.makeText(this@MainActivity, "Failed to connect to AAP plugin: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun addAapEffect(plugin: AapScanner.AapPluginInfo, trackId: Int, slot: Int) {
        val track = trackManager.getTrack(trackId)
        if (track == null) {
            Toast.makeText(this, "The selected channel no longer exists", Toast.LENGTH_SHORT).show()
            return
        }
        if (trackManager.getAapEffectAtSlot(trackId, slot) != null) {
            Toast.makeText(this, "That effect slot is already occupied", Toast.LENGTH_SHORT).show()
            return
        }
        val channelIndex = trackManager.tracks.indexOfFirst { it.id == trackId }
        if (channelIndex < 0) return
        val host = createAapEffectHost(channelIndex, slot)
        val key = trackId to slot
        synchronized(aapEffectHosts) {
            val existing = aapEffectHosts[key]
            if (existing != null) {
                aapScope.launch(Dispatchers.IO) { host.close() }
                Toast.makeText(this, "An AAP effect is already connecting on this slot", Toast.LENGTH_SHORT).show()
                return
            }
            aapEffectHosts[key] = host
        }

        aapScope.launch {
            try {
                withContext(Dispatchers.IO) { host.instantiate(plugin.pluginInfo) }
                val effect = TrackManager.AapEffect(
                    slot = slot,
                    packageName = plugin.packageName,
                    serviceName = plugin.serviceName,
                    pluginId = checkNotNull(plugin.pluginInfo.pluginId),
                    pluginName = plugin.pluginInfo.displayName
                )
                check(trackManager.addAapEffect(trackId, effect)) { "Could not assign the AAP effect to the selected slot" }
                projectManager.markDirty()
                Toast.makeText(this@MainActivity, "${plugin.pluginInfo.displayName} added to ${track.name}", Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                synchronized(aapEffectHosts) {
                    if (aapEffectHosts[key] === host) aapEffectHosts.remove(key)
                }
                withContext(Dispatchers.IO) { host.close() }
                Log.e(TAG, "Failed to host AAP effect ${plugin.packageName}/${plugin.serviceName}", e)
                Toast.makeText(this@MainActivity, "Could not add AAP effect: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun createAapPluginHost(channelIndex: Int): AapPluginHost =
        AapPluginHost(
            applicationContext,
            audioEngine = audioEngine,
            channelIndex = channelIndex,
            onAudioError = { error ->
                runOnUiThread {
                    Toast.makeText(this, "AAP audio stopped: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        )

    private fun createAapEffectHost(channelIndex: Int, slot: Int): AapPluginHost =
        AapPluginHost(
            applicationContext,
            audioEngine = audioEngine,
            channelIndex = channelIndex,
            isEffect = true,
            effectSlot = slot,
            onAudioError = { error ->
                runOnUiThread {
                    Toast.makeText(this, "AAP effect stopped: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        )

    private fun syncAapPluginHosts() {
        if (!::projectManager.isInitialized) return
        val desired = trackManager.tracks.filter { it.hasAapPlugin }
        val desiredById = desired.associateBy { it.id }
        val staleHosts = synchronized(aapPluginHosts) {
            aapPluginHosts.filter { (trackId, host) ->
                val track = desiredById[trackId]
                track == null || (
                    host.currentPluginId != null &&
                        ((track.aapPluginId != null && host.currentPluginId != track.aapPluginId) ||
                            host.currentPackageName != track.aapPackageName)
                    )
            }.map { it.key to it.value }.also { stale ->
                stale.forEach { (trackId, host) ->
                    if (aapPluginHosts[trackId] === host) aapPluginHosts.remove(trackId)
                }
            }
        }
        staleHosts.forEach { (trackId, host) ->
            closeAapPluginWindow(trackId)
            aapScope.launch(Dispatchers.IO) { host.close() }
        }

        desired.forEach { track ->
            val existing = synchronized(aapPluginHosts) { aapPluginHosts[track.id] }
            if (existing != null) return@forEach

            val plugin = AapScanner.scanAapPlugins(this).firstOrNull {
                it.packageName == track.aapPackageName &&
                    it.serviceName == track.aapServiceName &&
                    (track.aapPluginId == null || it.pluginInfo.pluginId == track.aapPluginId) &&
                    (track.aapPluginName == null || it.pluginInfo.displayName == track.aapPluginName) &&
                    it.pluginInfo.category.equals("Instrument", ignoreCase = true)
            }
            if (plugin == null) {
                Log.w(TAG, "Saved AAP instrument is not installed: ${track.aapPackageName}/${track.aapPluginId}")
                return@forEach
            }
            val channelIndex = trackManager.tracks.indexOfFirst { it.id == track.id }
            if (channelIndex < 0) return@forEach
            val host = createAapPluginHost(channelIndex)
            val registered = synchronized(aapPluginHosts) {
                if (aapPluginHosts[track.id] == null) {
                    aapPluginHosts[track.id] = host
                    true
                } else false
            }
            if (!registered) {
                aapScope.launch(Dispatchers.IO) { host.close() }
                return@forEach
            }
            aapScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        host.instantiate(plugin.pluginInfo, track.aapState?.copyOf())
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    synchronized(aapPluginHosts) {
                        if (aapPluginHosts[track.id] === host) aapPluginHosts.remove(track.id)
                    }
                    withContext(Dispatchers.IO) { host.close() }
                    Log.e(TAG, "Failed to restore AAP instrument ${track.aapPluginName}", e)
                    Toast.makeText(
                        this@MainActivity,
                        "Could not restore AAP instrument ${track.aapPluginName}: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun syncAapEffectHosts() {
        if (!::projectManager.isInitialized) return
        val desired = trackManager.tracks.flatMap { track ->
            track.aapEffects.map { effect -> Triple(track, effect, track.id to effect.slot) }
        }
        val desiredByKey = desired.associateBy { it.third }
        val staleHosts = synchronized(aapEffectHosts) {
            aapEffectHosts.filter { (key, host) ->
                val entry = desiredByKey[key]
                entry == null || (host.currentPluginId != null && host.currentPluginId != entry.second.pluginId)
            }.map { it.key to it.value }.also { stale ->
                stale.forEach { (key, host) ->
                    if (aapEffectHosts[key] === host) aapEffectHosts.remove(key)
                }
            }
        }
        staleHosts.forEach { (key, host) ->
            closeAapEffectWindow(key.first, key.second)
            aapScope.launch(Dispatchers.IO) { host.close() }
        }

        desired.forEach { (track, effect, key) ->
            val existing = synchronized(aapEffectHosts) { aapEffectHosts[key] }
            if (existing != null) return@forEach

            val plugin = AapScanner.scanAapPlugins(this).firstOrNull {
                it.packageName == effect.packageName &&
                    it.serviceName == effect.serviceName &&
                    it.pluginInfo.pluginId == effect.pluginId &&
                    it.pluginInfo.category.equals("Effect", ignoreCase = true)
            }
            if (plugin == null) {
                Log.w(TAG, "Saved AAP effect is not installed: ${effect.packageName}/${effect.pluginId}")
                return@forEach
            }
            val channelIndex = trackManager.tracks.indexOfFirst { it.id == track.id }
            if (channelIndex < 0) return@forEach
            val host = createAapEffectHost(channelIndex, effect.slot)
            val registered = synchronized(aapEffectHosts) {
                if (aapEffectHosts[key] == null) {
                    aapEffectHosts[key] = host
                    true
                } else false
            }
            if (!registered) {
                aapScope.launch(Dispatchers.IO) { host.close() }
                return@forEach
            }
            aapScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        host.instantiate(plugin.pluginInfo, effect.state?.copyOf())
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    synchronized(aapEffectHosts) {
                        if (aapEffectHosts[key] === host) aapEffectHosts.remove(key)
                    }
                    withContext(Dispatchers.IO) { host.close() }
                    Log.e(TAG, "Failed to restore AAP effect ${effect.pluginName}", e)
                    Toast.makeText(this@MainActivity, "Could not restore AAP effect ${effect.pluginName}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun handleAapEffectClicked(
        trackId: Int,
        slot: Int,
        packageName: String,
        serviceName: String,
        pluginId: String
    ) {
        val effect = trackManager.getAapEffectAtSlot(trackId, slot)
        if (effect == null || effect.packageName != packageName || effect.pluginId != pluginId) {
            Toast.makeText(this, "AAP effect metadata is no longer available", Toast.LENGTH_LONG).show()
            return
        }
        val plugin = AapScanner.scanAapPlugins(this).firstOrNull {
            it.packageName == packageName && it.serviceName == serviceName && it.pluginInfo.pluginId == pluginId
        }
        val host = synchronized(aapEffectHosts) { aapEffectHosts[trackId to slot] }
        if (plugin == null || host?.currentInstanceId == null) {
            Toast.makeText(this, "AAP effect is still connecting or is no longer installed", Toast.LENGTH_SHORT).show()
            return
        }
        showAapEffectWindow(plugin, trackId, slot, host)
    }

    private fun showAapEffectWindow(plugin: AapScanner.AapPluginInfo, trackId: Int, slot: Int, host: AapPluginHost) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || plugin.pluginInfo.uiViewFactory.isNullOrBlank()) {
            showAapEffectParamPanel(plugin, trackId, slot, host)
            return
        }
        val instanceId = host.currentInstanceId ?: return
        closeAapEffectWindow(trackId, slot)
        val key = trackId to slot
        lateinit var window: AapPluginWindow
        window = AapPluginWindow(
            activity = this,
            plugin = plugin.pluginInfo,
            instanceId = instanceId,
            scope = aapScope,
            onClose = {
                synchronized(aapEffectWindows) {
                    if (aapEffectWindows[key] === window) aapEffectWindows.remove(key)
                }
            },
            onError = { error ->
                Toast.makeText(this, "AAP effect UI connection failed: ${error.message}", Toast.LENGTH_LONG).show()
            }
        )
        synchronized(aapEffectWindows) { aapEffectWindows[key] = window }
        window.show()
    }

    private fun closeAapEffectWindow(trackId: Int, slot: Int) {
        val window = synchronized(aapEffectWindows) { aapEffectWindows.remove(trackId to slot) }
        window?.close()
        closeAapEffectParamPanel(trackId, slot)
    }

    private fun closeAapEffectHost(trackId: Int, slot: Int) {
        closeAapEffectWindow(trackId, slot)
        val host = synchronized(aapEffectHosts) { aapEffectHosts.remove(trackId to slot) } ?: return
        aapScope.launch(Dispatchers.IO) { host.close() }
    }

    private fun showAapParamPanel(plugin: AapScanner.AapPluginInfo, trackId: Int, host: AapPluginHost) {
        val instance = host.snapshotInstance()
        if (instance == null) {
            Toast.makeText(this, "AAP plugin instance is not available", Toast.LENGTH_SHORT).show()
            return
        }
        closeAapParamPanel(trackId)
        lateinit var panel: AapPluginParamPanel
        panel = AapPluginParamPanel(
            activity = this,
            plugin = plugin.pluginInfo,
            instance = instance,
            onClose = {
                synchronized(aapPluginPanels) {
                    if (aapPluginPanels[trackId] === panel) aapPluginPanels.remove(trackId)
                }
            }
        )
        synchronized(aapPluginPanels) { aapPluginPanels[trackId] = panel }
        panel.show()
    }

    private fun closeAapParamPanel(trackId: Int) {
        val panel = synchronized(aapPluginPanels) { aapPluginPanels.remove(trackId) } ?: return
        panel.close()
    }

    private fun showAapEffectParamPanel(plugin: AapScanner.AapPluginInfo, trackId: Int, slot: Int, host: AapPluginHost) {
        val instance = host.snapshotInstance()
        if (instance == null) {
            Toast.makeText(this, "AAP plugin instance is not available", Toast.LENGTH_SHORT).show()
            return
        }
        closeAapEffectParamPanel(trackId, slot)
        val key = trackId to slot
        lateinit var panel: AapPluginParamPanel
        panel = AapPluginParamPanel(
            activity = this,
            plugin = plugin.pluginInfo,
            instance = instance,
            onClose = {
                synchronized(aapEffectPanels) {
                    if (aapEffectPanels[key] === panel) aapEffectPanels.remove(key)
                }
            }
        )
        synchronized(aapEffectPanels) { aapEffectPanels[key] = panel }
        panel.show()
    }

    private fun closeAapEffectParamPanel(trackId: Int, slot: Int) {
        val panel = synchronized(aapEffectPanels) { aapEffectPanels.remove(trackId to slot) } ?: return
        panel.close()
    }

    private fun closeAapPluginHost(trackId: Int) {
        closeAapPluginWindow(trackId)
        val host = synchronized(aapPluginHosts) { aapPluginHosts.remove(trackId) } ?: return
        aapScope.launch(Dispatchers.IO) { host.close() }
    }

    private fun showAapPluginWindow(
        plugin: AapScanner.AapPluginInfo,
        trackId: Int,
        host: AapPluginHost
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || plugin.pluginInfo.uiViewFactory.isNullOrBlank()) {
            showAapParamPanel(plugin, trackId, host)
            return
        }
        val instanceId = host.currentInstanceId
        if (instanceId == null) {
            Toast.makeText(this, "AAP plugin instance is not available", Toast.LENGTH_LONG).show()
            return
        }

        closeAapPluginWindow(trackId)
        lateinit var window: AapPluginWindow
        window = AapPluginWindow(
            activity = this,
            plugin = plugin.pluginInfo,
            instanceId = instanceId,
            scope = aapScope,
            onClose = {
                synchronized(aapPluginWindows) {
                    if (aapPluginWindows[trackId] === window) aapPluginWindows.remove(trackId)
                }
            },
            onError = { error ->
                Toast.makeText(this, "AAP UI connection failed: ${error.message}", Toast.LENGTH_LONG).show()
            }
        )
        synchronized(aapPluginWindows) { aapPluginWindows[trackId] = window }
        window.show()
    }

    private fun closeAapPluginWindow(trackId: Int) {
        val window = synchronized(aapPluginWindows) { aapPluginWindows.remove(trackId) }
        window?.close()
        closeAapParamPanel(trackId)
    }

    // ═══════════════════════════════════════════
    //  SAMPLER FILE PICKER RESULT
    // ═══════════════════════════════════════════
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_IMPORT_SAMPLE) {
            if (resultCode == RESULT_OK) {
                val uri = data?.data ?: return
                Thread {
                    val path = SamplerLoader.copyToStorage(this, uri)
                    ui.post {
                        if (path == null) {
                            Toast.makeText(this, "Sample import failed", Toast.LENGTH_SHORT).show()
                        } else {
                            sampleBrowser.refreshSamples()
                            Toast.makeText(this, "Sample added: ${File(path).name}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }.start()
            }
            return
        }
        if (requestCode == SamplerLoader.REQUEST_CODE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val trackId = pendingSampleTrackId
            pendingSampleTrackId = -1
            if (channelForTrackId(trackId) < 0) {
                Toast.makeText(this, "The target channel is no longer available", Toast.LENGTH_SHORT).show()
                return
            }
            Thread {
                val path = SamplerLoader.copyToStorage(this, uri)
                if (path == null) {
                    ui.post { Toast.makeText(this, "Failed to load sample", Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                val ch = channelForTrackId(trackId)
                if (ch < 0) {
                    ui.post { Toast.makeText(this, "The target channel is no longer available", Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                val ok = audioEngine.loadSample(ch, path)
                ui.post {
                    if (ok) {
                        if (channelForTrackId(trackId) == ch) {
                            trackManager.setSamplePath(trackId, path)
                            projectManager.markDirty()
                            Toast.makeText(this, "Sample loaded", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Channel changed before the sample finished loading", Toast.LENGTH_LONG).show()
                        }
                    } else {
                        Toast.makeText(this, "Failed to load WAV", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }
        if (requestCode == SF2_REQUEST_CODE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val trackId = pendingSoundFontTrackId
            pendingSoundFontTrackId = -1
            if (channelForTrackId(trackId) < 0) {
                Toast.makeText(this, "The target channel is no longer available", Toast.LENGTH_SHORT).show()
                return
            }
            Thread {
                val path = SamplerLoader.copyToStorage(this, uri)
                if (path == null) {
                    ui.post { Toast.makeText(this, "Failed to load soundfont", Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                if (!File(path).extension.equals("sf2", ignoreCase = true)) {
                    File(path).delete()
                    ui.post { Toast.makeText(this, "Choose a valid .sf2 SoundFont file", Toast.LENGTH_LONG).show() }
                    return@Thread
                }
                val ch = channelForTrackId(trackId)
                if (ch < 0) {
                    ui.post { Toast.makeText(this, "The target channel is no longer available", Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                val ok = audioEngine.loadSoundFont(ch, path)
                ui.post {
                    if (ok) {
                        if (channelForTrackId(trackId) == ch) {
                            trackManager.setSoundFont(trackId, path)
                            projectManager.markDirty()
                            Toast.makeText(this, "SoundFont loaded", Toast.LENGTH_SHORT).show()
                            showSoundFontPresetDialog(ch, trackId)
                        } else {
                            Toast.makeText(this, "Channel changed before the SoundFont finished loading", Toast.LENGTH_LONG).show()
                        }
                    } else {
                        Toast.makeText(this, "Failed to load .sf2", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }
        if (requestCode == SFZ_REQUEST_CODE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            SfzLoader.takePersistablePermission(this, uri)
            val trackId = pendingSfzTrackId
            pendingSfzTrackId = -1
            val ch = channelForTrackId(trackId)
            if (ch < 0) {
                Toast.makeText(this, "The target channel is no longer available", Toast.LENGTH_SHORT).show()
                return
            }
            Thread {
                val path = SfzLoader.copyInstrumentToStorage(this, uri)
                finishSfzLoad(trackId, path)
            }.start()
        }
    }

    /** SFZ enstrüman klasörünü SAF üzerinden seç; tam dosya erişim izni gerekmez. */
    private fun pickSfzInstrument(channelId: Int) {
        pendingSfzTrackId = trackIdForChannel(channelId)
        try {
            startActivityForResult(SfzLoader.createPickerIntent(), SFZ_REQUEST_CODE)
        } catch (e: Exception) {
            pendingSfzTrackId = -1
            Log.e(TAG, "SFZ folder picker failed", e)
            Toast.makeText(this, "No folder picker available", Toast.LENGTH_LONG).show()
        }
    }

    /** Yüklü SFZ'in klasöründeki preset'leri listeler (yeniden kopyalamadan). */
    private fun pickSfzPreset(channelIdx: Int) {
        val trackId = trackIdForChannel(channelIdx)
        val sfzPath = if (trackId >= 0) trackManager.getSfzPath(trackId) else null
        if (sfzPath.isNullOrEmpty()) {
            Toast.makeText(this, "Load an SFZ instrument first", Toast.LENGTH_SHORT).show()
            return
        }
        val parent = File(sfzPath).parentFile ?: run {
            Toast.makeText(this, "The saved SFZ path is invalid", Toast.LENGTH_SHORT).show()
            return
        }
        val sfzFiles = SfzLoader.findAllSfz(parent)
        if (sfzFiles.isEmpty()) {
            Toast.makeText(this, "No presets found", Toast.LENGTH_SHORT).show()
            return
        }
        if (sfzFiles.size == 1) {
            loadSfzFile(trackId, sfzFiles[0])
        } else {
            showSfzPresetDialog(trackId, sfzFiles)
        }
    }

    private fun finishSfzLoad(trackId: Int, destDirPath: String?) {
        ui.post {
            if (destDirPath == null) {
                Toast.makeText(this, "Failed to load SFZ instrument", Toast.LENGTH_SHORT).show()
                return@post
            }
            if (channelForTrackId(trackId) < 0) {
                Toast.makeText(this, "The target channel is no longer available", Toast.LENGTH_SHORT).show()
                return@post
            }
            val sfzFiles = SfzLoader.findAllSfz(File(destDirPath))
            if (sfzFiles.isEmpty()) {
                Toast.makeText(this, "No .sfz file found", Toast.LENGTH_SHORT).show()
                return@post
            }
            if (sfzFiles.size == 1) {
                loadSfzFile(trackId, sfzFiles[0])
            } else {
                showSfzPresetDialog(trackId, sfzFiles)
            }
        }
    }

    private fun showSfzPresetDialog(trackId: Int, sfzFiles: List<File>) {
        val names = sfzFiles.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select SFZ preset")
            .setItems(names) { _, which -> loadSfzFile(trackId, sfzFiles[which]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun loadSfzFile(trackId: Int, file: File) {
        val ch = channelForTrackId(trackId)
        if (ch < 0) {
            Toast.makeText(this, "The target channel is no longer available", Toast.LENGTH_SHORT).show()
            return
        }
        sfzLoadChecks.remove(trackId)?.let(ui::removeCallbacks)
        if (!audioEngine.isRunning && !audioEngine.start()) {
            Toast.makeText(this, "Audio engine could not start; SFZ load cancelled", Toast.LENGTH_LONG).show()
            return
        }
        val ok = audioEngine.loadSfz(ch, file.absolutePath)
        if (ok) {
            Toast.makeText(this, "Loading SFZ: ${file.name}", Toast.LENGTH_SHORT).show()
            val check = object : Runnable {
                override fun run() {
                    if (sfzLoadChecks[trackId] !== this) return
                    if (channelForTrackId(trackId) != ch) {
                        sfzLoadChecks.remove(trackId)
                        Toast.makeText(
                            this@MainActivity,
                            "SFZ load cancelled because the track changed",
                            Toast.LENGTH_LONG
                        ).show()
                    } else if (audioEngine.isSfzLoaded(ch)) {
                        sfzLoadChecks.remove(trackId)
                        trackManager.setSfz(trackId, file.absolutePath)
                        projectManager.markDirty()
                        Toast.makeText(this@MainActivity, "SFZ loaded: ${file.name}", Toast.LENGTH_SHORT).show()
                    } else if (audioEngine.isSfzLoadFailed(ch)) {
                        sfzLoadChecks.remove(trackId)
                        Toast.makeText(
                            this@MainActivity,
                            "SFZ load failed. Check that the SFZ and all referenced samples are valid.",
                            Toast.LENGTH_LONG
                        ).show()
                        Log.e(TAG, "SFZ load failed: ${file.absolutePath}")
                    } else {
                        ui.postDelayed(this, 500)
                    }
                }
            }
            sfzLoadChecks[trackId] = check
            ui.postDelayed(check, 500)
        } else {
            Toast.makeText(this, "Failed to load .sfz", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createSoundFontPickerIntent(): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "*/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
    }

    private fun trackIdForChannel(channelIdx: Int): Int =
        trackManager.tracks.getOrNull(channelIdx)?.id ?: -1

    private fun channelForTrackId(trackId: Int): Int =
        trackManager.tracks.indexOfFirst { it.id == trackId }

    private fun applyLoadedProjectTiming() {
        transport.setBpm(projectManager.loadedBpm)
        projectManager.loadedQuantizeIndex?.let(transport::setQuantizeSelection)
            ?: transport.setQuantizeStep(projectManager.loadedQuantize)
        val gridStep = transport.getQuantizeGridStep()
        timeline.quantizeStepBars = if (gridStep > 0f) gridStep / 16f else 0f
        timeline.invalidate()
        projectManager.markClean()
    }

    /** Yüklenen soundfont'un preset'lerini listeleyip seçim yaptırır. */
    private fun showSoundFontPresetDialog(channelId: Int, trackId: Int = trackIdForChannel(channelId)) {
        val count = audioEngine.soundFontPresetCount(channelId)
        if (count <= 0) {
            Toast.makeText(this, "No presets found", Toast.LENGTH_SHORT).show()
            return
        }
        val names = (0 until count).map { i ->
            val info = audioEngine.soundFontPresetInfo(channelId, i)
            val parts = info.split("|")
            if (parts.size >= 3) "${parts[2]}  (bank ${parts[0]}, prog ${parts[1]})" else info
        }.toTypedArray()
        val banks = IntArray(count); val progs = IntArray(count)
        for (i in 0 until count) {
            val parts = audioEngine.soundFontPresetInfo(channelId, i).split("|")
            banks[i] = parts.getOrNull(0)?.toIntOrNull() ?: 0
            progs[i] = parts.getOrNull(1)?.toIntOrNull() ?: 0
        }
        AlertDialog.Builder(this)
            .setTitle("Select Preset")
            .setItems(names) { _, which ->
                val currentChannel = channelForTrackId(trackId)
                val ok = currentChannel >= 0 &&
                    audioEngine.setSoundFontPreset(currentChannel, banks[which], progs[which])
                if (ok) {
                    trackManager.setSoundFont(
                        trackId,
                        trackManager.getSoundFontPath(trackId),
                        banks[which], progs[which]
                    )
                    projectManager.markDirty()
                } else {
                    Toast.makeText(this, "Could not select the SoundFont preset", Toast.LENGTH_LONG).show()
                }
                Toast.makeText(this, "Preset: ${names[which]}", Toast.LENGTH_SHORT).show()
            }
            .show()
    }


    // ═══════════════════════════════════════════
    //  PERMISSIONS
    // ═══════════════════════════════════════════
    private fun hasStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply { data = Uri.parse("package:$packageName") }) }
            catch (e: Exception) { try { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (_: Exception) {} }
        } else {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE), 1001)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                projectManager.loadLastOrCreateDefault()
                applyLoadedProjectTiming()
                mixer.invalidate(); timeline.invalidate()
                syncAudioClipsToEngine()
            } else {
                repeat(4) { trackManager.addTrack() }
                trackManager.tracks.firstOrNull()?.let { trackManager.selectTrack(it.id) }
            }
        } else if (requestCode == 1002) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (granted && pendingRecordStart) {
                pendingRecordStart = false
                startRecording()
            } else {
                pendingRecordStart = false
                Toast.makeText(this, "Microphone permission is required to record audio.", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (hasStoragePermission() && trackManager.tracks.isEmpty()) {
            projectManager.loadLastOrCreateDefault()
            applyLoadedProjectTiming()
            mixer.invalidate(); timeline.invalidate()
        }
    }

    override fun onDestroy() {
        ui.removeCallbacks(autosaveRunnable)
        audioRecorder?.cancel()
        audioRecorder = null
        val windows = synchronized(aapPluginWindows) {
            aapPluginWindows.values.toList().also { aapPluginWindows.clear() }
        }
        windows.forEach { it.close() }
        val effectWindows = synchronized(aapEffectWindows) {
            aapEffectWindows.values.toList().also { aapEffectWindows.clear() }
        }
        effectWindows.forEach { it.close() }
        val panels = synchronized(aapPluginPanels) {
            aapPluginPanels.values.toList().also { aapPluginPanels.clear() }
        }
        panels.forEach { it.close() }
        val effectPanels = synchronized(aapEffectPanels) {
            aapEffectPanels.values.toList().also { aapEffectPanels.clear() }
        }
        effectPanels.forEach { it.close() }
        aapScope.cancel()
        sfzLoadChecks.values.forEach(ui::removeCallbacks)
        sfzLoadChecks.clear()
        val instrumentHosts = synchronized(aapPluginHosts) {
            aapPluginHosts.values.toList().also { aapPluginHosts.clear() }
        }
        val effectHosts = synchronized(aapEffectHosts) {
            aapEffectHosts.values.toList().also { aapEffectHosts.clear() }
        }
        instrumentHosts.forEach { it.allNotesOff() }
        audioEngine.allNotesOff()
        super.onDestroy()
        val hosts = instrumentHosts + effectHosts
        if (hosts.isNotEmpty()) {
            Thread({
                hosts.forEach { host ->
                    try {
                        host.close()
                    } catch (e: Exception) {
                        Log.e(TAG, "AAP host cleanup failed", e)
                    }
                }
                audioEngine.release()
            }, "AAP host cleanup").start()
        } else {
            audioEngine.release()
        }
        ui.removeCallbacks(meterTick)
        ui.removeCallbacks(playTick)
    }

    // ═══════════════════════════════════════════
    //  EXPORT
    // ═══════════════════════════════════════════
    private fun showExportDialog() {
        val suggestedSec = WaveExporter.estimateDuration(trackManager, transport.getBpm())
        val input = EditText(this).apply {
            setText(String.format(java.util.Locale.US, "%.1f", suggestedSec))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val formats = AudioExportFormat.values()
        val formatPicker = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                formats.map { it.name }
            )
        }
        val dialogContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(C.dp(this@MainActivity, 20), C.dp(this@MainActivity, 8), C.dp(this@MainActivity, 20), 0)
            addView(TextView(this@MainActivity).apply {
                text = "Format"
                setTextColor(C.textPrimary)
            })
            addView(formatPicker)
            addView(TextView(this@MainActivity).apply {
                text = "Duration (seconds)"
                setTextColor(C.textPrimary)
                setPadding(0, C.dp(this@MainActivity, 12), 0, 0)
            })
            addView(input)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Export Audio")
            .setView(dialogContent)
            .setPositiveButton("Export") { _, _ ->
                val duration = input.text.toString().replace(',', '.').toFloatOrNull() ?: suggestedSec
                startExport(duration, formats[formatPicker.selectedItemPosition])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startExport(durationSec: Float, format: AudioExportFormat) {
        val tracks = trackManager.tracks
        val instrumentHosts = synchronized(aapPluginHosts) { aapPluginHosts.toMap() }
        val effectHosts = synchronized(aapEffectHosts) { aapEffectHosts.toMap() }
        val missingInstrument = tracks.firstOrNull { track ->
            track.hasAapPlugin && (
                instrumentHosts[track.id]?.currentPluginId != track.aapPluginId ||
                    instrumentHosts[track.id]?.isAudioProcessing != true
                )
        }
        val missingEffect = tracks.flatMap { track ->
            track.aapEffects.map { effect -> track to effect }
        }.firstOrNull { (track, effect) ->
            val host = effectHosts[track.id to effect.slot]
            host == null || host.currentPluginId != effect.pluginId || !host.isAudioProcessing
        }
        if (missingInstrument != null || missingEffect != null) {
            val name = missingInstrument?.aapPluginName ?: missingEffect?.second?.pluginName
            Toast.makeText(
                this,
                "AAP plugin${name?.let { " $it" } ?: ""} is not connected yet. Reconnect it before exporting.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val resumePlayback = isPlaying
        if (resumePlayback) {
            isPlaying = false
            ui.removeCallbacks(playTick)
            activeNotes.toList().forEach { (channelId, pitch) -> noteOffOnChannel(channelId, pitch) }
            activeNotes.clear()
            lastStep = -1
        }
        instrumentHosts.values.forEach { it.allNotesOff() }

        val progressDialog = ProgressDialog(this).apply {
            setTitle("Exporting ${format.name}"); setMessage("Rendering...")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL); max = 100; setCancelable(false); show()
        }
        Thread {
            var result: com.studio.xmc.export.ExportResult? = null
            var error: String? = null
            try {
                result = WaveExporter.export(
                    context = this, trackManager = trackManager, audioEngine = audioEngine,
                    bpm = transport.getBpm(), durationSeconds = durationSec, format = format,
                    progress = { p -> ui.post { progressDialog.progress = (p * 100).toInt() } },
                    noteOn = { channelId, pitch, velocity ->
                        val track = tracks.getOrNull(channelId)
                        when {
                            track?.hasAapPlugin == true ->
                                (instrumentHosts[track.id]
                                    ?: error("AAP instrument ${track.aapPluginName} is unavailable"))
                                    .noteOn(pitch, velocity)
                            else -> audioEngine.noteOnOffline(channelId, pitch, velocity)
                        }
                    },
                    noteOff = { channelId, pitch ->
                        val track = tracks.getOrNull(channelId)
                        when {
                            track?.hasAapPlugin == true ->
                                (instrumentHosts[track.id]
                                    ?: error("AAP instrument ${track.aapPluginName} is unavailable"))
                                    .noteOff(pitch)
                            else -> audioEngine.noteOffOffline(channelId, pitch)
                        }
                    }
                )
            } catch (e: Exception) {
                Log.e(TAG, "Audio export failed", e)
                error = e.message ?: "Audio export failed."
            }
            instrumentHosts.values.forEach { it.allNotesOff() }
            ui.post {
                progressDialog.dismiss()
                val exported = result
                if (exported != null) {
                    Toast.makeText(this, "Saved to Music/XMC Studio/Exports: ${exported.displayName}", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, error ?: "Audio export failed.", Toast.LENGTH_LONG).show()
                }
                if (resumePlayback && !isFinishing) {
                    if (audioEngine.start()) {
                        isPlaying = true
                        lastStep = (playheadPosition * 16f).toInt()
                        lastPlayTickAtMs = 0L
                        ui.post(playTick)
                    } else {
                        isPlaying = false
                        Toast.makeText(
                            this,
                            "Audio output unavailable after export. Check the device's output route.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }.start()
    }

    // ═══════════════════════════════════════════
    //  PIANO ROLL
    // ═══════════════════════════════════════════
    private fun openPianoRoll(clip: TrackManager.Clip) {
        val track = trackManager.getTrack(clip.trackId) ?: return
        if (lowerCollapsed) setLowerCollapsed(false)
        closePianoRollSilently()
        mixer.visibility = View.GONE
        if (pianoRollHeightPx <= 0) pianoRollHeightPx = (resources.displayMetrics.heightPixels * profile.pianoRollHeightRatio).toInt()
        val channelIdx = trackManager.tracks.indexOfFirst { it.id == clip.trackId }.coerceAtLeast(0)
        val isDrumRack = trackManager.hasDrumRack(clip.trackId)
        val rackPads = if (isDrumRack) trackManager.getRackPads(clip.trackId) else emptyMap()
        val pr = PianoRoll(
            context = this, clip = clip, trackColor = track.color,
            quantizeStep = transport.getQuantizeGridStep(), audioEngine = audioEngine, channelId = channelIdx,
            onClose = { closePianoRoll() },
            onResize = { newHeight ->
                pianoRollHeightPx = newHeight
                lowerContainer.layoutParams = lowerContainer.layoutParams.apply { height = newHeight }
                lowerContainer.requestLayout()
            },
            onNotesChanged = { trackManager.notifyClipsChanged(); projectManager.markDirty() },
            onPreviewNoteOn = { pitch, velocity -> noteOnOnChannel(channelIdx, pitch, velocity) },
            onPreviewNoteOff = { pitch -> noteOffOnChannel(channelIdx, pitch) },
            isDrumRack = isDrumRack,
            rackPads = rackPads
        )
        lowerContainer.addView(pr, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
        lowerContainer.layoutParams = lowerContainer.layoutParams.apply { height = pianoRollHeightPx }
        lowerContainer.requestLayout()
        pianoRoll = pr
    }

    private fun closePianoRoll() {
        closePianoRollSilently()
        if (lowerCollapsed) setLowerCollapsed(false)
        mixer.visibility = View.VISIBLE
        lowerContainer.layoutParams = lowerContainer.layoutParams.apply { height = mixerHeightPx }
        lowerContainer.requestLayout()
        timeline.clearSelection()
    }

    private fun closePianoRollSilently() {
        pianoRoll?.let { pr -> lowerContainer.removeView(pr) }
        pianoRoll = null
    }

    // ═══════════════════════════════════════════
    //  DRAG HANDLE
    // ═══════════════════════════════════════════
    private fun buildDragHandle(): View {
        val handle = FrameLayout(this).apply {
            setBackgroundColor(C.bgBar)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                C.dp(this@MainActivity, profile.dragHandleHeightDp)
            )
        }
        val grip = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.textSecond)
                cornerRadius = C.dp(this@MainActivity, 2).toFloat()
            }
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                C.dp(this@MainActivity, profile.dragHandleGripWidthDp),
                C.dp(this@MainActivity, profile.dragHandleGripHeightDp),
                Gravity.CENTER
            )
        }
        handle.addView(grip)

        mixerChevron = TextView(this).apply {
            text = "▾"
            setTextColor(C.textSecond)
            textSize = 12f
            gravity = Gravity.CENTER
            contentDescription = "Collapse mixer"
            layoutParams = FrameLayout.LayoutParams(
                C.dp(this@MainActivity, 30),
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            ).apply { marginEnd = C.dp(this@MainActivity, 8) }
            setOnClickListener { setLowerCollapsed(!lowerCollapsed) }
        }
        handle.addView(mixerChevron)

        var startRawY = 0f
        var startHeight = 0
        handle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (lowerCollapsed) setLowerCollapsed(false)
                    startRawY = event.rawY
                    startHeight = if (pianoRoll != null) pianoRollHeightPx else mixerHeightPx
                    v.parent?.requestDisallowInterceptTouchEvent(true); true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = startRawY - event.rawY
                    var newHeight = (startHeight + dy).toInt()
                    if (pianoRoll != null) {
                        newHeight = newHeight.coerceIn(
                            C.dp(this@MainActivity, profile.pianoRollMinDp),
                            (resources.displayMetrics.heightPixels * profile.pianoRollMaxRatio).toInt()
                        )
                        pianoRollHeightPx = newHeight
                    } else {
                        newHeight = newHeight.coerceIn(mixerMinPx, mixerMaxPx)
                        mixerHeightPx = newHeight
                    }
                    lowerContainer.layoutParams = lowerContainer.layoutParams.apply { height = newHeight }
                    lowerContainer.requestLayout(); true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false); true
                }
                else -> false
            }
        }
        return handle
    }

    /** Alt paneli tamamen gizler (mixer veya piano roll) veya geri açar. */
    private fun setLowerCollapsed(collapsed: Boolean) {
        if (lowerCollapsed == collapsed) {
            updateMixerChevron()
            return
        }
        if (collapsed) {
            collapsedRestoreHeight = lowerContainer.layoutParams.height
                .coerceAtLeast(C.dp(this, profile.mixerMinDp))
            lowerCollapsed = true
            lowerContainer.visibility = View.GONE
            lowerContainer.layoutParams = lowerContainer.layoutParams.apply { height = 0 }
        } else {
            lowerCollapsed = false
            val restored = collapsedRestoreHeight.coerceAtLeast(C.dp(this, profile.mixerMinDp))
            if (pianoRoll != null) pianoRollHeightPx = restored else mixerHeightPx = restored
            lowerContainer.visibility = View.VISIBLE
            lowerContainer.layoutParams = lowerContainer.layoutParams.apply { height = restored }
        }
        updateMixerChevron()
        lowerContainer.requestLayout()
    }

    private fun updateMixerChevron() {
        if (!::mixerChevron.isInitialized) return
        mixerChevron.text = if (lowerCollapsed) "▴" else "▾"
        mixerChevron.contentDescription =
            if (lowerCollapsed) "Expand mixer" else "Collapse mixer"
    }
}
