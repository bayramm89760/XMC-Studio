package com.studio.xmc.panel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.DragEvent
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.studio.xmc.C
import com.studio.xmc.TrackManager
import com.studio.xmc.audio.AudioEngine
import com.studio.xmc.panel.SampleBrowserView
import com.studio.xmc.plugin.ChannelPlugin
import com.studio.xmc.plugin.PluginCategory
import com.studio.xmc.plugin.PluginSource
import java.io.File
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow

class DevicePanelView(
    context: Context,
    private val trackManager: TrackManager,
    private val audioEngine: AudioEngine,
    private val onAddDevice: () -> Unit,
    private val onRemoveDevice: (instanceId: Int) -> Unit,
    private val onDeviceClicked: (ChannelPlugin) -> Unit,
    private val onAddEffectToSlot: ((slot: Int) -> Unit)? = null,
    private val onSamplerLoad: ((channelIdx: Int) -> Unit)? = null,
    private val onSamplerClear: ((channelIdx: Int) -> Unit)? = null,
    private val onSoundFontLoad: ((channelIdx: Int) -> Unit)? = null,
    private val onSoundFontPreset: ((channelIdx: Int) -> Unit)? = null,
    private val onSoundFontClear: ((channelIdx: Int) -> Unit)? = null,
    private val onSfzLoad: ((channelIdx: Int) -> Unit)? = null,
    private val onSfzPreset: ((channelIdx: Int) -> Unit)? = null,
    private val onSfzClear: ((channelIdx: Int) -> Unit)? = null,
    private val onAddAapPlugin: ((channelIdx: Int) -> Unit)? = null,
    private val onRemoveAapPlugin: (() -> Unit)? = null,
    private val onAapPluginClicked: ((packageName: String, serviceName: String) -> Unit)? = null,
    private val onAapEffectClicked: ((slot: Int, packageName: String, serviceName: String, pluginId: String) -> Unit)? = null,
    private val onRemoveAapEffect: ((slot: Int) -> Unit)? = null
) : LinearLayout(context) {

    /** Herhangi bir plugin parametresi değiştiğinde çağrılır (proje dirty işaretleme için). */
    var onParamsChanged: (() -> Unit)? = null

    companion object {
        private const val TAG = "DevicePanelView"
        private const val MAX_SLOTS = 8
    }

    private lateinit var deviceRow: LinearLayout
    private lateinit var channelLabel: TextView

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgPanel)
        setPadding(C.dp(context, 8), C.dp(context, 6), C.dp(context, 8), C.dp(context, 6))

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 24)
            )
        }

        channelLabel = TextView(context).apply {
            text = "No channel selected"
            setTextColor(C.accent)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(channelLabel)

        val btnAdd = TextView(context).apply {
            text = "+ ADD"
            setTextColor(C.playGreen)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(C.dp(context, 10), C.dp(context, 4), C.dp(context, 10), C.dp(context, 4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 4).toFloat()
                setStroke(C.dp(context, 1), C.divider)
            }
            setOnClickListener { onAddDevice() }
        }
        headerRow.addView(btnAdd)
        addView(headerRow)

        val hScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { topMargin = C.dp(context, 6) }
        }

        deviceRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hScroll.addView(deviceRow)
        addView(hScroll)

        trackManager.addSelectionListener { refresh() }
        trackManager.addPluginListener { refresh() }
        refresh()
    }

    private fun refresh() {
        deviceRow.removeAllViews()
        val trackId = trackManager.selectedTrackId
        val track = trackManager.getTrack(trackId)

        if (track == null) {
            channelLabel.text = "No channel selected"
            return
        }

        val channelIdx = trackManager.tracks.indexOfFirst { it.id == trackId }
        channelLabel.text = "CH ${channelIdx + 1} · ${track.name}"

        // ═══ 1. AAP / STOK ENSTRÜMAN (varsa) ═══
        if (track.hasAapPlugin) {
            val aapPkg = track.aapPackageName ?: ""
            val aapSvc = track.aapServiceName ?: ""
            val aapName = track.aapPluginName ?: aapSvc.substringAfterLast('.')
            deviceRow.addView(makeAapPluginBox(aapPkg, aapSvc, aapName, channelIdx))
        } else {
            val instrument = trackManager.getInstrumentPlugin(trackId)
            if (instrument != null) {
                deviceRow.addView(makeDeviceBox(instrument, channelIdx))
            } else {
                val isAudio = trackManager.getTrack(trackId)?.isAudioTrack == true
                deviceRow.addView(makeEmptyBox(if (isAudio) "Audio Track" else "No Instrument"))
            }
        }

        // ═══ 2. STOCK EFEKTLER ═══
        val effects = trackManager.getEffectPlugins(trackId)
        effects.forEach { eff ->
            deviceRow.addView(makeDeviceBox(eff, channelIdx))
        }

        // ═══ 3. EFEKT SLOTLARI (8 slot) ═══
        val effectMap = mutableMapOf<Int, TrackManager.AapEffect>()
        trackManager.getAapEffects(trackId).forEach { effectMap[it.slot] = it }

        if (effects.isNotEmpty() || effectMap.isNotEmpty()) {
            deviceRow.addView(makeSeparator())
        }

        for (slot in 0 until MAX_SLOTS) {
            val aapEffect = effectMap[slot]
            if (aapEffect != null) {
                deviceRow.addView(makeAapEffectBox(aapEffect))
            } else {
                deviceRow.addView(makeEmptyEffectSlot(slot))
            }
        }
    }

    private fun makeSeparator(): View {
        return View(context).apply {
            setBackgroundColor(C.divider)
            layoutParams = LayoutParams(C.dp(context, 1), C.dp(context, 80)).apply {
                marginStart = C.dp(context, 4)
                marginEnd = C.dp(context, 4)
            }
        }
    }

    private fun makeRemoveButton(onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = "×"
            setTextColor(C.textSecond)
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(C.dp(context, 10), C.dp(context, 4), C.dp(context, 10), C.dp(context, 4))
            isClickable = true
            isFocusable = true
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.alpha = 0.5f
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        v.alpha = 1.0f
                        v.performClick()
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        v.alpha = 1.0f
                        true
                    }
                    else -> true
                }
            }
            setOnClickListener {
                Log.d(TAG, "× remove button clicked")
                onClick()
            }
        }
    }

    private fun makeDrumRackBox(plugin: ChannelPlugin, channelIdx: Int): View {
        val trackId = trackManager.selectedTrackId
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(C.dp(context, 6), C.dp(context, 4), C.dp(context, 6), C.dp(context, 4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 2), C.playGreen)
            }
            layoutParams = LayoutParams(C.dp(context, 190), C.dp(context, 180)).apply {
                marginEnd = C.dp(context, 6)
            }
        }

        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(context).apply {
            text = "Drum Pads"
            setTextColor(C.textPrimary)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        titleRow.addView(makeRemoveButton { onRemoveDevice(plugin.instanceId) })
        box.addView(titleRow)

        val padSize = C.dp(context, 32)
        for (row in 0 until 4) {
            val rowLayout = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (col in 0 until 4) {
                val padIndex = row * 4 + col
                rowLayout.addView(makeRackPad(trackId, channelIdx, padIndex, padSize))
            }
            box.addView(rowLayout)
        }
        return box
    }

    private fun makeRackPad(trackId: Int, channelIdx: Int, padIndex: Int, sizePx: Int): TextView {
        val pad = TextView(context).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                setMargins(C.dp(context, 1), C.dp(context, 1), C.dp(context, 1), C.dp(context, 1))
            }
            setOnClickListener {
                if (trackManager.getRackPads(trackId).containsKey(padIndex)) {
                    audioEngine.triggerRackPad(channelIdx, padIndex, 1f)
                } else {
                    Toast.makeText(
                        context,
                        "Pad ${padIndex + 1} is empty — drag a sample from SAMPLES",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            setOnLongClickListener {
                confirmClearRackPad(trackId, channelIdx, padIndex, this)
                true
            }
            setOnDragListener { _, event ->
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED ->
                        event.clipDescription?.label?.toString() == SampleBrowserView.DRAG_LABEL
                    DragEvent.ACTION_DRAG_ENTERED -> {
                        styleRackPad(this, trackId, padIndex, highlight = true); true
                    }
                    DragEvent.ACTION_DRAG_EXITED -> {
                        styleRackPad(this, trackId, padIndex, highlight = false); true
                    }
                    DragEvent.ACTION_DROP -> {
                        val path = (event.localState as? String)
                            ?: event.clipData?.getItemAt(0)?.text?.toString()
                        if (path != null) assignRackPad(trackId, channelIdx, padIndex, path)
                        styleRackPad(this, trackId, padIndex, highlight = false)
                        true
                    }
                    DragEvent.ACTION_DRAG_ENDED -> {
                        styleRackPad(this, trackId, padIndex, highlight = false); true
                    }
                    else -> true
                }
            }
        }
        styleRackPad(pad, trackId, padIndex, highlight = false)
        return pad
    }

    private fun styleRackPad(pad: TextView, trackId: Int, padIndex: Int, highlight: Boolean) {
        val path = trackManager.getRackPads(trackId)[padIndex]
        val loaded = path != null
        pad.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = C.dp(context, 4).toFloat()
            setColor(
                when {
                    highlight -> 0xFF2E5A8A.toInt()
                    loaded -> C.bgBar
                    else -> C.bgPanel
                }
            )
            setStroke(
                C.dp(context, if (highlight) 2 else 1),
                if (loaded) C.playGreen else C.divider
            )
        }
        pad.setTextColor(
            when {
                highlight -> android.graphics.Color.WHITE
                loaded -> C.textPrimary
                else -> C.textSecond
            }
        )
        if (path != null) {
            pad.text = "${padIndex + 1}\n${File(path).nameWithoutExtension.take(7)}"
            pad.textSize = 6f
        } else {
            pad.text = "${padIndex + 1}"
            pad.textSize = 8f
        }
    }

    private fun assignRackPad(trackId: Int, channelIdx: Int, padIndex: Int, path: String) {
        val file = File(path)
        if (!file.isFile) {
            Toast.makeText(context, "File not found", Toast.LENGTH_SHORT).show()
            return
        }
        if (!audioEngine.loadRackPad(channelIdx, padIndex, file.absolutePath)) {
            Toast.makeText(context, "Failed to load WAV", Toast.LENGTH_SHORT).show()
            return
        }
        audioEngine.setRackEnabled(channelIdx, true)
        trackManager.setRackPad(trackId, padIndex, file.absolutePath)
        Toast.makeText(context, "Loaded ${file.name} into Pad ${padIndex + 1}", Toast.LENGTH_SHORT).show()
    }

    private fun confirmClearRackPad(trackId: Int, channelIdx: Int, padIndex: Int, pad: TextView) {
        if (!trackManager.getRackPads(trackId).containsKey(padIndex)) return
        android.app.AlertDialog.Builder(context)
            .setTitle("Pad ${padIndex + 1}")
            .setMessage("Remove the sample from this pad?")
            .setPositiveButton("Remove") { _, _ ->
                audioEngine.clearRackPad(channelIdx, padIndex)
                trackManager.clearRackPad(trackId, padIndex)
                styleRackPad(pad, trackId, padIndex, highlight = false)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun makeSamplerBox(plugin: ChannelPlugin, channelIdx: Int): View {
        val trackId = trackManager.selectedTrackId
        val sampleName = trackManager.getSampleFileName(trackId)
        val hasSample = !sampleName.isNullOrEmpty()

        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(C.dp(context, 8), C.dp(context, 6), C.dp(context, 8), C.dp(context, 6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 2), C.playGreen)
            }
            layoutParams = LayoutParams(C.dp(context, 220), C.dp(context, 180)).apply {
                marginEnd = C.dp(context, 6)
            }
        }

        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(context).apply {
            text = "Sampler"
            setTextColor(C.textPrimary)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        titleRow.addView(makeRemoveButton { onRemoveDevice(plugin.instanceId) })
        box.addView(titleRow)

        box.addView(TextView(context).apply {
            text = if (hasSample) "📁 $sampleName" else "📁 (no sample)"
            setTextColor(if (hasSample) C.textPrimary else C.textSecond)
            textSize = 9f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setPadding(0, C.dp(context, 4), 0, C.dp(context, 4))
        })

        val btnRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, C.dp(context, 4))
        }

        val btnLoad = TextView(context).apply {
            text = "LOAD"
            setTextColor(C.playGreen)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(C.dp(context, 12), C.dp(context, 4), C.dp(context, 12), C.dp(context, 4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgPanel)
                cornerRadius = C.dp(context, 3).toFloat()
                setStroke(C.dp(context, 1), C.playGreen)
            }
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = C.dp(context, 4)
            }
            setOnClickListener {
                Log.d(TAG, "LOAD clicked for ch$channelIdx")
                onSamplerLoad?.invoke(channelIdx)
            }
        }

        val btnClear = TextView(context).apply {
            text = "CLEAR"
            setTextColor(C.recordRed)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(C.dp(context, 12), C.dp(context, 4), C.dp(context, 12), C.dp(context, 4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgPanel)
                cornerRadius = C.dp(context, 3).toFloat()
                setStroke(C.dp(context, 1), C.recordRed)
            }
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                Log.d(TAG, "CLEAR clicked for ch$channelIdx")
                onSamplerClear?.invoke(channelIdx)
            }
        }

        btnRow.addView(btnLoad)
        btnRow.addView(btnClear)
        box.addView(btnRow)

        val adsrRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        val adsrDefs = listOf(
            Triple(AudioEngine.SAMPLER_ATTACK, "Att", 0.01f),
            Triple(AudioEngine.SAMPLER_DECAY, "Dec", 0.1f),
            Triple(AudioEngine.SAMPLER_SUSTAIN, "Sus", 1.0f),
            Triple(AudioEngine.SAMPLER_RELEASE, "Rel", 0.05f)
        )

        for ((paramId, label, default) in adsrDefs) {
            val col = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val currentValue = plugin.params[paramId] ?: default
            val knob = MiniKnobView(context) { v ->
                plugin.params[paramId] = v
                audioEngine.setSamplerParam(channelIdx, paramId, v)
                onParamsChanged?.invoke()
            }.apply {
                value = currentValue
                layoutParams = LayoutParams(C.dp(context, 26), C.dp(context, 26))
            }
            col.addView(knob)
            col.addView(TextView(context).apply {
                text = label
                setTextColor(C.textSecond)
                textSize = 7f
                gravity = Gravity.CENTER
            })
            col.addView(TextView(context).apply {
                text = formatSamplerValue(paramId, currentValue)
                setTextColor(C.textPrimary)
                textSize = 7f
                gravity = Gravity.CENTER
            })
            adsrRow.addView(col)
        }
        box.addView(adsrRow)
        return box
    }

    private fun makeSoundFontBox(plugin: ChannelPlugin, channelIdx: Int): View {
        val trackId = trackManager.selectedTrackId
        val sfPath = if (trackId >= 0) trackManager.getSoundFontPath(trackId) else null
        val sfName = sfPath?.substringAfterLast('/')
        val hasSf = !sfPath.isNullOrEmpty() && audioEngine.isSoundFontLoaded(channelIdx)
        val bank = if (trackId >= 0) trackManager.getSoundFontBank(trackId) else 0
        val prog = if (trackId >= 0) trackManager.getSoundFontProgram(trackId) else 0

        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(C.dp(context, 8), C.dp(context, 6), C.dp(context, 8), C.dp(context, 6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 2), C.playGreen)
            }
            layoutParams = LayoutParams(C.dp(context, 220), C.dp(context, 150)).apply {
                marginEnd = C.dp(context, 6)
            }
        }

        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(context).apply {
            text = "SoundFont"
            setTextColor(C.textPrimary)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        titleRow.addView(makeRemoveButton { onRemoveDevice(plugin.instanceId) })
        box.addView(titleRow)

        box.addView(TextView(context).apply {
            text = if (hasSf) "📁 $sfName" else "📁 (no soundfont)"
            setTextColor(if (hasSf) C.textPrimary else C.textSecond)
            textSize = 9f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setPadding(0, C.dp(context, 4), 0, C.dp(context, 4))
        })
        box.addView(TextView(context).apply {
            text = if (hasSf) "Preset: bank $bank, program $prog" else ""
            setTextColor(C.textSecond)
            textSize = 8f
            setPadding(0, 0, 0, C.dp(context, 4))
        })

        val btnRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, C.dp(context, 4))
        }
        fun makeBtn(label: String, color: Int, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                setTextColor(color)
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(C.dp(context, 10), C.dp(context, 4), C.dp(context, 10), C.dp(context, 4))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(C.bgPanel)
                    cornerRadius = C.dp(context, 3).toFloat()
                    setStroke(C.dp(context, 1), color)
                }
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = C.dp(context, 4)
                }
                setOnClickListener { onClick() }
            }

        btnRow.addView(makeBtn("LOAD", C.playGreen) { onSoundFontLoad?.invoke(channelIdx) })
        btnRow.addView(makeBtn("PRESET", C.accent) { onSoundFontPreset?.invoke(channelIdx) })
        btnRow.addView(makeBtn("CLEAR", C.recordRed) { onSoundFontClear?.invoke(channelIdx) })
        box.addView(btnRow)
        return box
    }

    private fun makeSfzBox(plugin: ChannelPlugin, channelIdx: Int): View {
        val trackId = trackManager.selectedTrackId
        val sfzPath = if (trackId >= 0) trackManager.getSfzPath(trackId) else null
        val sfzName = sfzPath?.substringAfterLast('/')
        val hasSfz = !sfzPath.isNullOrEmpty() && audioEngine.isSfzLoaded(channelIdx)

        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(C.dp(context, 8), C.dp(context, 6), C.dp(context, 8), C.dp(context, 6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 2), C.playGreen)
            }
            layoutParams = LayoutParams(C.dp(context, 220), C.dp(context, 110)).apply {
                marginEnd = C.dp(context, 6)
            }
        }

        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(context).apply {
            text = "SFZ Player"
            setTextColor(C.textPrimary)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        titleRow.addView(makeRemoveButton { onRemoveDevice(plugin.instanceId) })
        box.addView(titleRow)

        box.addView(TextView(context).apply {
            text = if (hasSfz) "📁 $sfzName" else "📁 (no sfz instrument)"
            setTextColor(if (hasSfz) C.textPrimary else C.textSecond)
            textSize = 9f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setPadding(0, C.dp(context, 4), 0, C.dp(context, 4))
        })

        val btnRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, C.dp(context, 4))
        }
        fun makeBtn(label: String, color: Int, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                setTextColor(color)
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(C.dp(context, 10), C.dp(context, 4), C.dp(context, 10), C.dp(context, 4))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(C.bgPanel)
                    cornerRadius = C.dp(context, 3).toFloat()
                    setStroke(C.dp(context, 1), color)
                }
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = C.dp(context, 4)
                }
                setOnClickListener { onClick() }
            }

        btnRow.addView(makeBtn("LOAD", C.playGreen) { onSfzLoad?.invoke(channelIdx) })
        btnRow.addView(makeBtn("PRESET", C.accent) { onSfzPreset?.invoke(channelIdx) })
        btnRow.addView(makeBtn("CLEAR", C.recordRed) { onSfzClear?.invoke(channelIdx) })
        box.addView(btnRow)
        return box
    }

    private fun formatSamplerValue(paramId: Int, v: Float): String {
        return when (paramId) {
            AudioEngine.SAMPLER_ATTACK,
            AudioEngine.SAMPLER_DECAY,
            AudioEngine.SAMPLER_RELEASE -> "%.2fs".format(v * 2f)
            AudioEngine.SAMPLER_SUSTAIN -> "${(v * 100).toInt()}%"
            else -> "${(v * 100).toInt()}%"
        }
    }

    /** Ableton stili cihaz kutusu: renkli başlık şeridi + gövde. */
    private fun makeAbletonBox(
        headerText: String,
        headerColor: Int,
        pluginName: String,
        footerText: String,
        onClick: () -> Unit,
        onRemove: () -> Unit
    ): View {
        val w = C.dp(context, 150)
        val h = C.dp(context, 64)
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 4).toFloat()
            }
            clipToOutline = true
            layoutParams = LayoutParams(w, h).apply { marginEnd = C.dp(context, 6) }
            setOnClickListener { onClick() }
        }

        // ── Header şeridi (Ableton device rengi) ──
        val header = FrameLayout(context).apply {
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 18))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(headerColor)
            }
        }
        header.addView(TextView(context).apply {
            text = headerText
            setTextColor(0xFF1A1A1A.toInt())
            textSize = 9f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(C.dp(context, 6), 0, C.dp(context, 6), 0)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        })
        box.addView(header)

        // ── Gövde: isim + footer + remove ──
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setPadding(C.dp(context, 6), C.dp(context, 3), C.dp(context, 6), C.dp(context, 3))
        }
        val nameRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(TextView(context).apply {
            text = pluginName
            setTextColor(C.textPrimary)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        nameRow.addView(makeRemoveButton(onRemove))
        body.addView(nameRow)
        body.addView(TextView(context).apply {
            text = footerText
            setTextColor(C.textSecond)
            textSize = 7f
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
        })
        box.addView(body)
        return box
    }

    // ═══ YENİ: AAP PLUGIN KUTUSU ═══
    private fun makeAapPluginBox(
        packageName: String,
        serviceName: String,
        pluginName: String,
        channelIdx: Int
    ): View {
        return makeAbletonBox(
            headerText = "AAP INSTRUMENT",
            headerColor = 0xFFFF9800.toInt(),
            pluginName = pluginName,
            footerText = "TAP: OPEN UI · FX ENABLED",
            onClick = { onAapPluginClicked?.invoke(packageName, serviceName) },
            onRemove = { onRemoveAapPlugin?.invoke() }
        )
    }

    private fun makeAapEffectBox(effect: TrackManager.AapEffect): View {
        return makeAbletonBox(
            headerText = "AAP FX${effect.slot + 1}",
            headerColor = 0xFFFF9800.toInt(),
            pluginName = effect.pluginName,
            footerText = "TAP TO OPEN",
            onClick = { onAapEffectClicked?.invoke(effect.slot, effect.packageName, effect.serviceName, effect.pluginId) },
            onRemove = { onRemoveAapEffect?.invoke(effect.slot) }
        )
    }

    private fun makeEmptyEffectSlot(slot: Int): View {
        val sizePx = C.dp(context, 100)
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(C.dp(context, 6), C.dp(context, 6), C.dp(context, 6), C.dp(context, 6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgPanel)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 1), C.divider)
            }
            layoutParams = LayoutParams(sizePx, sizePx).apply {
                marginEnd = C.dp(context, 6)
            }
            setOnClickListener {
                onAddEffectToSlot?.invoke(slot)
            }
        }
        box.addView(TextView(context).apply {
            text = "FX${slot + 1}"
            setTextColor(C.textSecond)
            textSize = 9f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        box.addView(TextView(context).apply {
            text = "+"
            setTextColor(C.textSecond)
            textSize = 28f
            gravity = Gravity.CENTER
            setPadding(0, C.dp(context, 4), 0, 0)
        })
        box.addView(TextView(context).apply {
            text = "TAP TO ADD"
            setTextColor(C.textSecond)
            textSize = 7f
            gravity = Gravity.CENTER
        })
        return box
    }

    private fun makeDeviceBox(plugin: ChannelPlugin, channelIdx: Int): View {
        val info = plugin.pluginInfo
        if (info.id == "stock.sampler") {
            return makeSamplerBox(plugin, channelIdx)
        }
        if (info.id == "stock.soundfont") {
            return makeSoundFontBox(plugin, channelIdx)
        }
        if (info.id == "stock.sfz") {
            return makeSfzBox(plugin, channelIdx)
        }
        if (info.id == "stock.drums.rack") {
            return makeDrumRackBox(plugin, channelIdx)
        }
        if (info.id == "stock.effect.eq") {
            return makeParametricEqBox(plugin, channelIdx)
        }

        val isInstrument = info.category == PluginCategory.INSTRUMENT
        val isSimpleSynth = info.id == "stock.synth.simple"
        val isAnalogSynth = info.id == "stock.synth.analog"
        val accentColor = if (isInstrument) C.accent else C.soloYellow
        val paramCount = getParameterCount(info.id)
        val widthPx = maxOf(
            C.dp(context, 110),
            C.dp(context, 30 + paramCount * 50)
        )

        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(C.dp(context, 8), C.dp(context, 6), C.dp(context, 8), C.dp(context, 6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 1), accentColor)
            }
            layoutParams = LayoutParams(
                widthPx,
                C.dp(context, when {
                    isSimpleSynth -> 280
                    isAnalogSynth -> 260
                    else -> 180
                })
            ).apply {
                marginEnd = C.dp(context, 6)
            }
            setOnClickListener { onDeviceClicked(plugin) }
        }

        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(context).apply {
            text = info.name
            setTextColor(C.textPrimary)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (info.id == "stock.effect.delay") {
            titleRow.addView(TextView(context).apply {
                text = if ((plugin.params[AudioEngine.P_DELAY_PING_PONG] ?: 0f) >= 0.5f) "P-P ON" else "P-P"
                setTextColor(if ((plugin.params[AudioEngine.P_DELAY_PING_PONG] ?: 0f) >= 0.5f) C.playGreen else C.textSecond)
                textSize = 7f
                gravity = Gravity.CENTER
                setPadding(C.dp(context, 4), 0, C.dp(context, 4), 0)
                setOnClickListener {
                    val enabled = (plugin.params[AudioEngine.P_DELAY_PING_PONG] ?: 0f) < 0.5f
                    val value = if (enabled) 1f else 0f
                    plugin.params[AudioEngine.P_DELAY_PING_PONG] = value
                    audioEngine.setChannelParam(channelIdx, AudioEngine.P_DELAY_PING_PONG, value)
                    onParamsChanged?.invoke()
                    text = if (enabled) "P-P ON" else "P-P"
                    setTextColor(if (enabled) C.playGreen else C.textSecond)
                }
            })
        }

        titleRow.addView(makeRemoveButton {
            onRemoveDevice(plugin.instanceId)
        })
        box.addView(titleRow)

        box.addView(TextView(context).apply {
            text = if (info.source == PluginSource.STOCK) "STOCK" else "ASV1"
            setTextColor(if (info.source == PluginSource.STOCK) accentColor else C.recordRed)
            textSize = 7f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, C.dp(context, 2))
        })

        if (isInstrument) {
            if (isSimpleSynth) {
                val morphValue = plugin.params[AudioEngine.P_SYNTH_WAVE_MORPH] ?: 0f
                box.addView(TextView(context).apply {
                    text = "WAVETABLE MORPH"
                    setTextColor(C.textSecond)
                    textSize = 7f
                    typeface = Typeface.DEFAULT_BOLD
                })
                box.addView(WaveMorphView(context, morphValue) { value ->
                    plugin.params[AudioEngine.P_SYNTH_WAVE_MORPH] = value
                    audioEngine.setChannelParam(channelIdx, AudioEngine.P_SYNTH_WAVE_MORPH, value)
                    onParamsChanged?.invoke()
                }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 42)))

                val controls = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER
                    layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 44))
                }
                controls.addView(makeSynthKnob(
                    plugin, channelIdx, AudioEngine.P_SYNTH_VIBRATO_DEPTH, "Vibrato",
                    0f, { "%.0fc".format(it * 34.7f) }
                ))
                controls.addView(makeSynthKnob(
                    plugin, channelIdx, AudioEngine.P_SYNTH_VIBRATO_RATE, "Rate",
                    0.726f, { "%.1fHz".format(0.5 * 24.0.pow(it.toDouble())) }
                ))
                box.addView(controls)
            } else if (isAnalogSynth) {
                val analogControls = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER
                    layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 52))
                }
                analogControls.addView(makeSynthKnob(
                    plugin, channelIdx, AudioEngine.P_ANALOG_DETUNE, "Tune",
                    8f / 30f, { "%.0fc".format(it * 30f) }
                ))
                analogControls.addView(makeSynthKnob(
                    plugin, channelIdx, AudioEngine.P_CUTOFF, "Cut",
                    (ln(9000.0 / 80.0) / ln(200.0)).toFloat(),
                    { formatFrequency(80.0 * 200.0.pow(it.toDouble())) }
                ))
                analogControls.addView(makeSynthKnob(
                    plugin, channelIdx, AudioEngine.P_RESONANCE, "Res",
                    0.15f / 0.95f, { "${(it * 95f).toInt()}%" }
                ))
                box.addView(analogControls)
            } else {
                val wfRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, C.dp(context, 2))
                }
                val wfValues = listOf(0f, 1f, 2f, 3f)
                val currentWf = plugin.params[AudioEngine.P_WAVEFORM] ?: 0f
                for ((idx, wf) in wfValues.withIndex()) {
                    val icon = WaveformIconView(context, idx).apply {
                        layoutParams = LayoutParams(C.dp(context, 20), C.dp(context, 16)).apply {
                            marginEnd = C.dp(context, 2)
                        }
                        iconSelected = currentWf.toInt() == idx
                        setOnClickListener {
                            plugin.params[AudioEngine.P_WAVEFORM] = wf
                            audioEngine.setChannelParam(channelIdx, AudioEngine.P_WAVEFORM, wf)
                            onParamsChanged?.invoke()
                            refresh()
                        }
                    }
                    wfRow.addView(icon)
                }
                box.addView(wfRow)
            }

            val isSynth = isInstrument && info.id != "stock.sampler" &&
                info.id != "stock.drums" && info.id != "stock.drums.rack"
            if (isSynth) {
                val monoRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER
                    layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 44))
                }
                monoRow.addView(makeSynthKnob(
                    plugin, channelIdx, AudioEngine.P_SYNTH_SLIDE, "Glide",
                    0f, { "%.2fs".format(it * 2f) }
                ))
                val mono = (plugin.params[AudioEngine.P_SYNTH_MONO] ?: 0f) >= 0.5f
                monoRow.addView(TextView(context).apply {
                    text = if (mono) "MONO ON" else "MONO"
                    setTextColor(if (mono) C.playGreen else C.textSecond)
                    textSize = 7f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    layoutParams = LayoutParams(0, C.dp(context, 38), 1f)
                    setOnClickListener {
                        val enabled = (plugin.params[AudioEngine.P_SYNTH_MONO] ?: 0f) < 0.5f
                        val value = if (enabled) 1f else 0f
                        plugin.params[AudioEngine.P_SYNTH_MONO] = value
                        audioEngine.setChannelParam(channelIdx, AudioEngine.P_SYNTH_MONO, value)
                        onParamsChanged?.invoke()
                        text = if (enabled) "MONO ON" else "MONO"
                        setTextColor(if (enabled) C.playGreen else C.textSecond)
                    }
                })
                box.addView(monoRow)
            }

            val adsrRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            val adsrDefs = listOf(
                Triple(AudioEngine.P_ATTACK, "Att", if (isAnalogSynth) 0.05f else 0.005f),
                Triple(AudioEngine.P_DECAY, "Dec", if (isAnalogSynth) 0.3f else 0.05f),
                Triple(AudioEngine.P_SUSTAIN, "Sus", if (isAnalogSynth) 0.6f else 0.7f),
                Triple(AudioEngine.P_RELEASE, "Rel", if (isAnalogSynth) 0.5f else 0.3f)
            )
            for ((paramId, label, default) in adsrDefs) {
                val col = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val currentValue = plugin.params[paramId] ?: default
                val knob = MiniKnobView(context) { v ->
                    plugin.params[paramId] = v
                    audioEngine.setChannelParam(channelIdx, paramId, v)
                    onParamsChanged?.invoke()
                }.apply {
                    value = currentValue
                    layoutParams = LayoutParams(C.dp(context, 26), C.dp(context, 26))
                }
                col.addView(knob)
                col.addView(TextView(context).apply {
                    text = label
                    setTextColor(C.textSecond)
                    textSize = 7f
                    gravity = Gravity.CENTER
                })
                col.addView(TextView(context).apply {
                    text = formatValue(paramId, currentValue)
                    setTextColor(C.textPrimary)
                    textSize = 7f
                    gravity = Gravity.CENTER
                })
                adsrRow.addView(col)
            }
            box.addView(adsrRow)

            if (isSimpleSynth || isAnalogSynth) {
                val modRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER
                    layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 44))
                }
                data class ModParam(val paramId: Int, val label: String, val default: Float, val fmt: (Float) -> String)
                val modDefs = listOf(
                    ModParam(AudioEngine.P_UNISON, "Unison", 0f) { v -> "${(v * 3f).toInt() + 1}x" },
                    ModParam(AudioEngine.P_UNISON_DETUNE, "Detune", 0f) { v -> "${(v * 100f).toInt()}c" },
                    ModParam(AudioEngine.P_LFO_FILTER, "LFO→Flt", 0f) { v -> "${(v * 100f).toInt()}%" },
                    ModParam(AudioEngine.P_LFO_AMP, "LFO→Amp", 0f) { v -> "${(v * 100f).toInt()}%" },
                    ModParam(AudioEngine.P_PWM, "PWM", 0.5f) { v -> "${(v * 100f).toInt()}%" },
                    ModParam(AudioEngine.P_FILTER_ENV, "FEnv", 0f) { v -> "${(v * 4f).toInt()}st" }
                )
                for (mod in modDefs) {
                    val paramId = mod.paramId
                    val label = mod.label
                    val default = mod.default
                    val fmt = mod.fmt
                    val col = LinearLayout(context).apply {
                        orientation = VERTICAL
                        gravity = Gravity.CENTER
                        layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val currentValue = plugin.params[paramId] ?: default
                    val valueText = TextView(context).apply {
                        text = fmt(currentValue)
                        setTextColor(C.textPrimary)
                        textSize = 6f
                        gravity = Gravity.CENTER
                    }
                    val knob = MiniKnobView(context) { v ->
                        plugin.params[paramId] = v
                        audioEngine.setChannelParam(channelIdx, paramId, v)
                        onParamsChanged?.invoke()
                        valueText.text = fmt(v)
                    }.apply {
                        value = currentValue
                        layoutParams = LayoutParams(C.dp(context, 22), C.dp(context, 22))
                    }
                    col.addView(knob)
                    col.addView(TextView(context).apply {
                        text = label
                        setTextColor(C.textSecond)
                        textSize = 6f
                        gravity = Gravity.CENTER
                    })
                    col.addView(valueText)
                    modRow.addView(col)
                }
                box.addView(modRow)
            }
        } else {
            val paramIds = getEffectParams(info.id)
            val paramNames = getEffectParamNames(info.id)
            if (paramIds.isNotEmpty()) {
                val knobRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER
                    layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                }
                for ((i, pid) in paramIds.withIndex()) {
                    val col = LinearLayout(context).apply {
                        orientation = VERTICAL
                        gravity = Gravity.CENTER
                        layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val currentValue = plugin.params[pid] ?: getEffectDefaultValue(pid)
                    val valueText = TextView(context).apply {
                        text = formatEffectValue(pid, currentValue)
                        setTextColor(C.textPrimary)
                        textSize = 7f
                        gravity = Gravity.CENTER
                    }
                    val knob = MiniKnobView(context) { v ->
                        plugin.params[pid] = v
                        audioEngine.setChannelParam(channelIdx, pid, v)
                        onParamsChanged?.invoke()
                        valueText.text = formatEffectValue(pid, v)
                    }.apply {
                        value = currentValue
                        layoutParams = LayoutParams(C.dp(context, 24), C.dp(context, 24))
                    }
                    col.addView(knob)
                    col.addView(TextView(context).apply {
                        text = paramNames.getOrNull(i) ?: "P$i"
                        setTextColor(C.textSecond)
                        textSize = 7f
                        gravity = Gravity.CENTER
                    })
                    col.addView(valueText)
                    knobRow.addView(col)
                }
                box.addView(knobRow)
            }
        }
        return box
    }

    private fun makeEmptyBox(text: String): View {
        return TextView(context).apply {
            this.text = text
            setTextColor(C.textSecond)
            textSize = 10f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 1), C.divider)
            }
            layoutParams = LayoutParams(C.dp(context, 110), C.dp(context, 110)).apply {
                marginEnd = C.dp(context, 6)
            }
        }
    }

    private fun formatValue(paramId: Int, v: Float): String {
        return when (paramId) {
            AudioEngine.P_ATTACK -> "%.2fs".format(v)
            AudioEngine.P_DECAY -> "%.2fs".format(v)
            AudioEngine.P_SUSTAIN -> "${(v * 100).toInt()}%"
            AudioEngine.P_RELEASE -> "%.2fs".format(v)
            else -> "${(v * 100).toInt()}%"
        }
    }

    private fun getParameterCount(pluginId: String): Int {
        return when (pluginId) {
            "stock.synth.simple", "stock.synth.analog" -> 7
            "stock.synth.bass", "stock.synth.pad" -> 5
            "stock.effect.reverb" -> 4
            "stock.effect.delay" -> 4
            "stock.effect.eq" -> 3
            "stock.effect.compressor" -> 6
            "stock.effect.distortion" -> 3
            "stock.effect.chorus" -> 4
            "stock.effect.flanger" -> 5
            else -> 0
        }
    }

    private fun getEffectParams(pluginId: String): List<Int> {
        return when (pluginId) {
            "stock.effect.reverb" -> listOf(
                AudioEngine.P_REVERB_MIX, AudioEngine.P_REVERB_SIZE,
                AudioEngine.P_REVERB_DAMPING, AudioEngine.P_REVERB_PRE_DELAY
            )
            "stock.effect.delay" -> listOf(
                AudioEngine.P_DELAY_TIME, AudioEngine.P_DELAY_FEEDBACK,
                AudioEngine.P_DELAY_MIX, AudioEngine.P_DELAY_TONE
            )
            "stock.effect.eq" -> listOf(AudioEngine.P_EQ_LOW, AudioEngine.P_EQ_MID, AudioEngine.P_EQ_HIGH)
            "stock.effect.compressor" -> listOf(
                AudioEngine.P_COMP_THRESHOLD, AudioEngine.P_COMP_RATIO,
                AudioEngine.P_COMP_ATTACK, AudioEngine.P_COMP_RELEASE,
                AudioEngine.P_COMP_KNEE, AudioEngine.P_COMP_MAKEUP
            )
            "stock.effect.distortion" -> listOf(
                AudioEngine.P_DISTORTION_DRIVE, AudioEngine.P_DISTORTION_MIX,
                AudioEngine.P_DISTORTION_TONE
            )
            "stock.effect.chorus" -> listOf(
                AudioEngine.P_CHORUS_RATE, AudioEngine.P_CHORUS_DEPTH,
                AudioEngine.P_CHORUS_MIX, AudioEngine.P_CHORUS_FEEDBACK
            )
            "stock.effect.flanger" -> listOf(
                AudioEngine.P_CHORUS_RATE, AudioEngine.P_CHORUS_DEPTH,
                AudioEngine.P_CHORUS_MIX, AudioEngine.P_CHORUS_FEEDBACK,
                AudioEngine.P_CHORUS_TYPE
            )
            else -> emptyList()
        }
    }

    private fun getEffectParamNames(pluginId: String): List<String> {
        return when (pluginId) {
            "stock.effect.reverb" -> listOf("Mix", "Size", "Damp", "Pre")
            "stock.effect.delay" -> listOf("Time", "Fdbk", "Mix", "Tone")
            "stock.effect.eq" -> listOf("Bass", "Mid", "Treble")
            "stock.effect.compressor" -> listOf("Thresh", "Ratio", "Atk", "Rel", "Knee", "Makeup")
            "stock.effect.distortion" -> listOf("Drive", "Mix", "Tone")
            "stock.effect.chorus" -> listOf("Rate", "Depth", "Mix", "Fdbk")
            "stock.effect.flanger" -> listOf("Rate", "Depth", "Mix", "Fdbk", "Type")
            else -> emptyList()
        }
    }

    private fun getEffectDefaultValue(paramId: Int): Float = when (paramId) {
        AudioEngine.P_REVERB_MIX -> 0.3f
        AudioEngine.P_REVERB_SIZE -> 0.65f
        AudioEngine.P_REVERB_DAMPING -> 0.35f
        AudioEngine.P_REVERB_PRE_DELAY -> 0.2f
        AudioEngine.P_DELAY_TIME -> 0.56f
        AudioEngine.P_DELAY_FEEDBACK -> 0.4f
        AudioEngine.P_DELAY_MIX -> 0.3f
        AudioEngine.P_DELAY_TONE -> (ln(12.0) / ln(18.0)).toFloat()
        AudioEngine.P_COMP_THRESHOLD -> 0.7f
        AudioEngine.P_COMP_RATIO -> 3f / 19f
        AudioEngine.P_COMP_ATTACK -> 2f / 3f
        AudioEngine.P_COMP_RELEASE -> 0.5f
        AudioEngine.P_COMP_KNEE -> 0.5f
        AudioEngine.P_COMP_MAKEUP -> 0f
        AudioEngine.P_DISTORTION_DRIVE -> 0.45f
        AudioEngine.P_DISTORTION_MIX -> 1f
        AudioEngine.P_DISTORTION_TONE -> 0.5f
        AudioEngine.P_CHORUS_RATE -> 0.5f
        AudioEngine.P_CHORUS_DEPTH -> 0.4f
        AudioEngine.P_CHORUS_MIX -> 0.5f
        AudioEngine.P_CHORUS_FEEDBACK -> 0.2f
        AudioEngine.P_CHORUS_TYPE -> 1f
        else -> 0.5f
    }

    private fun formatEffectValue(paramId: Int, value: Float): String = when (paramId) {
        AudioEngine.P_REVERB_PRE_DELAY -> "%.0fms".format(value * 100f)
        AudioEngine.P_DELAY_TIME -> "%.0fms".format(30.0 * (2000.0 / 30.0).pow(value.toDouble()))
        AudioEngine.P_DELAY_TONE -> {
            val hz = 1000.0 * 18.0.pow(value.toDouble())
            if (hz >= 10000.0) "%.0fk".format(hz / 1000.0) else "%.1fk".format(hz / 1000.0)
        }
        AudioEngine.P_COMP_THRESHOLD -> "%.1fdB".format(-36f + value * 36f)
        AudioEngine.P_COMP_RATIO -> "%.1f:1".format(1f + value * 19f)
        AudioEngine.P_COMP_ATTACK -> "%.1fms".format(0.1 * 1000.0.pow(value.toDouble()))
        AudioEngine.P_COMP_RELEASE -> "%.0fms".format(5.0 * 400.0.pow(value.toDouble()))
        AudioEngine.P_COMP_KNEE -> "%.1fdB".format(value * 12f)
        AudioEngine.P_COMP_MAKEUP -> "%.1fdB".format(value * 18f)
        AudioEngine.P_DISTORTION_DRIVE -> "%.1fx".format(1f + value * 19f)
        AudioEngine.P_DISTORTION_MIX -> "${(value * 100f).toInt()}%"
        AudioEngine.P_DISTORTION_TONE -> {
            val hz = 800.0 * 22.5.pow(value.toDouble())
            if (hz >= 10000.0) "%.0fk".format(hz / 1000.0) else "%.1fk".format(hz / 1000.0)
        }
        AudioEngine.P_CHORUS_RATE -> "%.1fHz".format(0.1 * 100.0.pow(value.toDouble()))
        AudioEngine.P_CHORUS_DEPTH -> "%.1fms".format(value * 10f)
        AudioEngine.P_CHORUS_MIX -> "${(value * 100f).toInt()}%"
        AudioEngine.P_CHORUS_FEEDBACK -> "${(value * 100f).toInt()}%"
        AudioEngine.P_CHORUS_TYPE -> if (value >= 0.5f) "Flanger" else "Chorus"
        else -> "${(value * 100f).toInt()}%"
    }

    private fun makeParametricEqBox(plugin: ChannelPlugin, channelIdx: Int): View {
        val defaults = floatArrayOf(40f, 100f, 250f, 600f, 1500f, 4000f, 10000f)
        val bandFrequencies = FloatArray(7) { i ->
            plugin.params[AudioEngine.P_EQ_BAND_FREQ_BASE + i]?.let {
                20f * 1000f.pow(it)
            } ?: defaults[i]
        }
        val bandGains = FloatArray(7) { i ->
            val normalized = plugin.params[AudioEngine.P_EQ_BAND_GAIN_BASE + i]
                ?: when (i) {
                    0 -> plugin.params[AudioEngine.P_EQ_LOW]
                    3 -> plugin.params[AudioEngine.P_EQ_MID]
                    6 -> plugin.params[AudioEngine.P_EQ_HIGH]
                    else -> null
                }
                ?: 0.5f
            normalized * 36f - 18f
        }
        val bandQs = FloatArray(7) { i ->
            0.2f * 60f.pow(plugin.params[AudioEngine.P_EQ_BAND_Q_BASE + i] ?: 0.4f)
        }

        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(C.dp(context, 6), C.dp(context, 4), C.dp(context, 6), C.dp(context, 4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 1), C.soloYellow)
            }
            layoutParams = LayoutParams(C.dp(context, 280), C.dp(context, 180)).apply {
                marginEnd = C.dp(context, 6)
            }
        }
        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(context).apply {
            text = plugin.pluginInfo.name
            setTextColor(C.textPrimary)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        titleRow.addView(makeRemoveButton { onRemoveDevice(plugin.instanceId) })
        box.addView(titleRow)

        val graph = EqGraphView(context, bandFrequencies, bandGains).apply {
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 66))
            lowCutEnabled = (plugin.params[AudioEngine.P_EQ_LOW_CUT_ENABLED] ?: 0f) >= 0.5f
            highCutEnabled = (plugin.params[AudioEngine.P_EQ_HIGH_CUT_ENABLED] ?: 0f) >= 0.5f
            lowCutFrequency = 20f * 100f.pow(plugin.params[AudioEngine.P_EQ_LOW_CUT_FREQ] ?: 0.12f)
            highCutFrequency = 1000f * 20f.pow(plugin.params[AudioEngine.P_EQ_HIGH_CUT_FREQ] ?: 0.96f)
            qValues = bandQs
            onBandChanged = { band, frequency, gain ->
                bandFrequencies[band] = frequency
                bandGains[band] = gain
                val fNorm = (ln((frequency / 20f).toDouble()) / ln(1000.0)).toFloat()
                val gNorm = ((gain + 18f) / 36f).coerceIn(0f, 1f)
                plugin.params[AudioEngine.P_EQ_BAND_FREQ_BASE + band] = fNorm
                plugin.params[AudioEngine.P_EQ_BAND_GAIN_BASE + band] = gNorm
                audioEngine.setChannelParam(channelIdx, AudioEngine.P_EQ_BAND_FREQ_BASE + band, fNorm)
                audioEngine.setChannelParam(channelIdx, AudioEngine.P_EQ_BAND_GAIN_BASE + band, gNorm)
                onParamsChanged?.invoke()
            }
        }
        box.addView(graph)

        lateinit var qKnob: com.studio.xmc.panel.MiniKnobView
        val bandButtons = mutableListOf<TextView>()
        val selector = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 22))
        }
        repeat(7) { index ->
            val selected = index == graph.selectedBand
            val button = TextView(context).apply {
                text = (index + 1).toString()
                textSize = 8f
                gravity = Gravity.CENTER
                setTextColor(if (selected) C.bgDark else C.textSecond)
                background = eqButtonBackground(selected)
                layoutParams = LayoutParams(C.dp(context, 22), C.dp(context, 20)).apply {
                    marginEnd = C.dp(context, 2)
                }
                setOnClickListener {
                    graph.selectedBand = index
                }
            }
            bandButtons.add(button)
            selector.addView(button)
        }
        box.addView(selector)

        val controls = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        qKnob = com.studio.xmc.panel.MiniKnobView(context) { value ->
            val band = graph.selectedBand
            bandQs[band] = 0.2f * 60f.pow(value)
            graph.qValues = bandQs
            plugin.params[AudioEngine.P_EQ_BAND_Q_BASE + band] = value
            audioEngine.setChannelParam(channelIdx, AudioEngine.P_EQ_BAND_Q_BASE + band, value)
            onParamsChanged?.invoke()
        }.apply {
            value = plugin.params[AudioEngine.P_EQ_BAND_Q_BASE + graph.selectedBand] ?: 0.4f
            layoutParams = LayoutParams(C.dp(context, 24), C.dp(context, 24))
        }
        graph.onBandSelected = { index ->
            qKnob.value = plugin.params[AudioEngine.P_EQ_BAND_Q_BASE + index] ?: 0.4f
            bandButtons.forEachIndexed { buttonIndex, item ->
                val isSelected = buttonIndex == index
                item.background = eqButtonBackground(isSelected)
                item.setTextColor(if (isSelected) C.bgDark else C.textSecond)
            }
        }
        controls.addView(makeEqKnobColumn("Q", qKnob))

        val lowCutKnob = com.studio.xmc.panel.MiniKnobView(context) { value ->
            graph.lowCutFrequency = 20f * 100f.pow(value)
            plugin.params[AudioEngine.P_EQ_LOW_CUT_FREQ] = value
            audioEngine.setChannelParam(channelIdx, AudioEngine.P_EQ_LOW_CUT_FREQ, value)
            onParamsChanged?.invoke()
        }.apply {
            value = plugin.params[AudioEngine.P_EQ_LOW_CUT_FREQ] ?: 0.12f
            layoutParams = LayoutParams(C.dp(context, 24), C.dp(context, 24))
        }
        controls.addView(makeEqKnobColumn("LC FREQ", lowCutKnob))

        val highCutKnob = com.studio.xmc.panel.MiniKnobView(context) { value ->
            graph.highCutFrequency = 1000f * 20f.pow(value)
            plugin.params[AudioEngine.P_EQ_HIGH_CUT_FREQ] = value
            audioEngine.setChannelParam(channelIdx, AudioEngine.P_EQ_HIGH_CUT_FREQ, value)
            onParamsChanged?.invoke()
        }.apply {
            value = plugin.params[AudioEngine.P_EQ_HIGH_CUT_FREQ] ?: 0.96f
            layoutParams = LayoutParams(C.dp(context, 24), C.dp(context, 24))
        }
        controls.addView(makeEqKnobColumn("HC FREQ", highCutKnob))
        box.addView(controls)

        val cuts = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf(
            Triple("LOW CUT", AudioEngine.P_EQ_LOW_CUT_ENABLED, graph.lowCutEnabled),
            Triple("HIGH CUT", AudioEngine.P_EQ_HIGH_CUT_ENABLED, graph.highCutEnabled)
        ).forEach { (label, paramId, initial) ->
            val enabledValue = if (initial) 1f else 0f
            plugin.params.putIfAbsent(paramId, enabledValue)
            cuts.addView(TextView(context).apply {
                text = if (initial) "$label ON" else label
                textSize = 8f
                gravity = Gravity.CENTER
                setTextColor(if (initial) C.playGreen else C.textSecond)
                setPadding(C.dp(context, 12), C.dp(context, 2), C.dp(context, 12), C.dp(context, 2))
                setOnClickListener {
                    val enabled = (plugin.params[paramId] ?: 0f) < 0.5f
                    val value = if (enabled) 1f else 0f
                    plugin.params[paramId] = value
                    audioEngine.setChannelParam(channelIdx, paramId, value)
                    onParamsChanged?.invoke()
                    if (paramId == AudioEngine.P_EQ_LOW_CUT_ENABLED) graph.lowCutEnabled = enabled
                    else graph.highCutEnabled = enabled
                    text = if (enabled) "$label ON" else label
                    setTextColor(if (enabled) C.playGreen else C.textSecond)
                    graph.invalidate()
                }
            })
        }
        box.addView(cuts)
        return box
    }

    private fun makeEqKnobColumn(label: String, knob: View): View = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        addView(knob)
        addView(TextView(context).apply {
            text = label
            setTextColor(C.textSecond)
            textSize = 7f
            gravity = Gravity.CENTER
        })
    }

    private fun eqButtonBackground(selected: Boolean) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(if (selected) C.playGreen else C.btnBg)
        cornerRadius = C.dp(context, 3).toFloat()
    }

    private fun makeSynthKnob(
        plugin: ChannelPlugin,
        channelIdx: Int,
        paramId: Int,
        label: String,
        defaultValue: Float,
        format: (Float) -> String
    ): View {
        val column = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = C.dp(context, 4)
            }
        }
        val value = plugin.params[paramId] ?: defaultValue
        val valueText = TextView(context).apply {
            text = format(value)
            setTextColor(C.textPrimary)
            textSize = 7f
            gravity = Gravity.CENTER
        }
        column.addView(MiniKnobView(context) { next ->
            plugin.params[paramId] = next
            audioEngine.setChannelParam(channelIdx, paramId, next)
            onParamsChanged?.invoke()
            valueText.text = format(next)
        }.apply {
            this.value = value
            layoutParams = LayoutParams(C.dp(context, 26), C.dp(context, 26))
        })
        column.addView(TextView(context).apply {
            text = label
            setTextColor(C.textSecond)
            textSize = 7f
            gravity = Gravity.CENTER
        })
        column.addView(valueText)
        return column
    }

    private fun formatFrequency(frequency: Double): String =
        if (frequency >= 1000.0) "%.1fk".format(frequency / 1000.0) else "%.0f".format(frequency)
}

private class WaveMorphView(
    context: Context,
    initialValue: Float,
    private val onValueChanged: (Float) -> Unit
) : View(context) {
    private var value = initialValue.coerceIn(0f, 1f)
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.btnBg }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.divider
        strokeWidth = C.dp(context, 1).toFloat()
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.accent
        strokeWidth = C.dp(context, 2).toFloat()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.playGreen
        strokeWidth = C.dp(context, 2).toFloat()
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.textSecond
        textSize = C.dp(context, 7).toFloat()
        textAlign = Paint.Align.CENTER
    }
    private val wavePath = Path()

    init {
        isClickable = true
        contentDescription = "Wavetable morph control"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = C.dp(context, 4).toFloat()
        val right = width - C.dp(context, 4).toFloat()
        val top = C.dp(context, 3).toFloat()
        val bottom = height - C.dp(context, 13).toFloat()
        canvas.drawRoundRect(left, top, right, height.toFloat(), C.dp(context, 3).toFloat(), C.dp(context, 3).toFloat(), backgroundPaint)
        canvas.drawLine(left, (top + bottom) * 0.5f, right, (top + bottom) * 0.5f, gridPaint)

        val tablePosition = value * 3f
        val firstWave = tablePosition.toInt().coerceIn(0, 3)
        val secondWave = (firstWave + 1).coerceAtMost(3)
        val blend = tablePosition - firstWave
        wavePath.reset()
        val samples = 100
        for (index in 0..samples) {
            val phase = index.toFloat() / samples * 2f
            val phaseCycle = phase - kotlin.math.floor(phase)
            val a = waveValue(firstWave, phaseCycle)
            val b = waveValue(secondWave, phaseCycle)
            val sample = a + (b - a) * blend
            val x = left + (right - left) * index / samples
            val y = (top + bottom) * 0.5f - sample * (bottom - top) * 0.42f
            if (index == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }
        canvas.drawPath(wavePath, wavePaint)

        val markerX = left + (right - left) * value
        canvas.drawLine(markerX, bottom, markerX, height.toFloat(), markerPaint)
        val labels = arrayOf("SINE", "SQUARE", "SAW", "TRI")
        for (index in labels.indices) {
            val x = left + (right - left) * index / (labels.size - 1)
            canvas.drawText(labels[index], x, height - C.dp(context, 2).toFloat(), labelPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                value = (event.x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                onValueChanged(value)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun waveValue(wave: Int, phase: Float): Float = when (wave) {
        0 -> kotlin.math.sin(phase * 2f * Math.PI).toFloat()
        1 -> if (phase < 0.5f) 1f else -1f
        2 -> 2f * (phase - kotlin.math.floor(phase + 0.5f))
        else -> 2f * kotlin.math.abs(2f * (phase - kotlin.math.floor(phase + 0.5f))) - 1f
    }
}

private class EqGraphView(
    context: Context,
    frequencies: FloatArray,
    gains: FloatArray
) : View(context) {
    private val bandFrequencies = frequencies.copyOf()
    private val bandGains = gains.copyOf()
    var qValues = FloatArray(7) { 1f }
        set(value) {
            field = value.copyOf()
            invalidate()
        }
    var selectedBand = 3
        set(value) {
        val selected = value.coerceIn(0, 6)
        if (field != selected) {
            field = selected
            invalidate()
            onBandSelected?.invoke(selected)
        }
        }
    var lowCutEnabled = false
        set(value) { field = value; invalidate() }
    var highCutEnabled = false
        set(value) { field = value; invalidate() }
    var lowCutFrequency = 35f
        set(value) { field = value; invalidate() }
    var highCutFrequency = 18000f
        set(value) { field = value; invalidate() }
    var onBandChanged: ((Int, Float, Float) -> Unit)? = null
    var onBandSelected: ((Int) -> Unit)? = null

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.divider
        strokeWidth = C.dp(context, 1).toFloat()
    }
    private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.playGreen
        style = Paint.Style.STROKE
        strokeWidth = C.dp(context, 2).toFloat()
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.textSecond
        textSize = C.dp(context, 7).toFloat()
    }
    private val curve = Path()
    private var graphLeft = 0f
    private var graphTop = 0f
    private var graphRight = 0f
    private var graphBottom = 0f
    private var dragging = false

    init {
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val labelHeight = C.dp(context, 10).toFloat()
        graphLeft = C.dp(context, 8).toFloat()
        graphTop = C.dp(context, 3).toFloat()
        graphRight = width - C.dp(context, 8).toFloat()
        graphBottom = height - labelHeight
        if (graphRight <= graphLeft || graphBottom <= graphTop) return

        canvas.drawRect(graphLeft, graphTop, graphRight, graphBottom, gridPaint.apply {
            style = Paint.Style.STROKE
        })
        val frequencies = floatArrayOf(20f, 100f, 1000f, 10000f, 20000f)
        val labels = arrayOf("20", "100", "1k", "10k", "20k")
        frequencies.forEachIndexed { index, frequency ->
            val x = frequencyToX(frequency)
            canvas.drawLine(x, graphTop, x, graphBottom, gridPaint)
            canvas.drawText(labels[index], x - C.dp(context, 7), height - C.dp(context, 1).toFloat(), textPaint)
        }
        for (db in intArrayOf(-18, -9, 0, 9, 18)) {
            val y = gainToY(db.toFloat())
            canvas.drawLine(graphLeft, y, graphRight, y, gridPaint)
        }

        curve.reset()
        val sampleCount = 100
        for (i in 0..sampleCount) {
            val x = graphLeft + (graphRight - graphLeft) * i / sampleCount
            val frequency = 20f * (1000f.pow((x - graphLeft) / (graphRight - graphLeft)))
            val db = responseAt(frequency).coerceIn(-18f, 18f)
            val y = gainToY(db)
            if (i == 0) curve.moveTo(x, y) else curve.lineTo(x, y)
        }
        canvas.drawPath(curve, curvePaint)

        for (i in bandFrequencies.indices) {
            val x = frequencyToX(bandFrequencies[i])
            val y = gainToY(bandGains[i])
            nodePaint.color = if (i == selectedBand) C.soloYellow else C.accent
            canvas.drawCircle(x, y, C.dp(context, if (i == selectedBand) 5 else 4).toFloat(), nodePaint)
        }
    }

    private fun responseAt(frequency: Float): Float {
        var db = 0f
        for (i in bandFrequencies.indices) {
            val width = 0.7f / qValues[i].coerceAtLeast(0.2f)
            val octaveDistance = ln(frequency / bandFrequencies[i])
            db += bandGains[i] * exp(-0.5f * (octaveDistance / width) * (octaveDistance / width))
        }
        if (lowCutEnabled) {
            val ratio = lowCutFrequency / frequency
            db -= 10f * log10(1f + ratio * ratio * ratio * ratio)
        }
        if (highCutEnabled) {
            val ratio = frequency / highCutFrequency
            db -= 10f * log10(1f + ratio * ratio * ratio * ratio)
        }
        return db
    }

    private fun frequencyToX(frequency: Float): Float {
        val normalized = (ln((frequency.coerceIn(20f, 20000f) / 20f)) / ln(1000f)).coerceIn(0f, 1f)
        return graphLeft + normalized * (graphRight - graphLeft)
    }

    private fun gainToY(gain: Float): Float {
        val normalized = ((gain.coerceIn(-18f, 18f) + 18f) / 36f)
        return graphBottom - normalized * (graphBottom - graphTop)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                selectedBand = bandFrequencies.indices.minByOrNull { index ->
                    val dx = frequencyToX(bandFrequencies[index]) - event.x
                    val dy = gainToY(bandGains[index]) - event.y
                    dx * dx + dy * dy
                } ?: 0
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                updateBand(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) updateBand(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateBand(x: Float, y: Float) {
        val normalized = ((x.coerceIn(graphLeft, graphRight) - graphLeft) / (graphRight - graphLeft)).coerceIn(0f, 1f)
        bandFrequencies[selectedBand] = 20f * 1000f.pow(normalized)
        val gainNorm = ((graphBottom - y.coerceIn(graphTop, graphBottom)) / (graphBottom - graphTop)).coerceIn(0f, 1f)
        bandGains[selectedBand] = gainNorm * 36f - 18f
        invalidate()
        onBandChanged?.invoke(selectedBand, bandFrequencies[selectedBand], bandGains[selectedBand])
    }
}

// ═══════════════════════════════════════════
//  WAVEFORM İKONU
// ═══════════════════════════════════════════
class WaveformIconView(context: Context, private val type: Int) : View(context) {
    var iconSelected: Boolean = false
        set(v) { field = v; invalidate() }

    private val paintBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val paintLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = C.dp(context, 1.5f.toInt()).toFloat().coerceAtLeast(2f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    init { setWillNotDraw(false) }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        paintBg.color = if (iconSelected) C.accent else C.bgPanel
        canvas.drawRoundRect(
            RectF(0f, 0f, w, h),
            C.dp(context, 3).toFloat(),
            C.dp(context, 3).toFloat(),
            paintBg
        )

        paintLine.color = if (iconSelected) C.textPrimary else C.textSecond
        val pad = C.dp(context, 2).toFloat()
        val cy = h / 2f
        val left = pad
        val right = w - pad
        val amp = (h - pad * 2) / 2f

        path.reset()
        when (type) {
            0 -> {
                path.moveTo(left, cy)
                val steps = 8
                for (i in 1..steps) {
                    val x = left + (right - left) * i / steps
                    val y = cy - amp * kotlin.math.sin(2.0 * Math.PI * i / steps).toFloat()
                    path.lineTo(x, y)
                }
            }
            1 -> {
                path.moveTo(left, cy - amp)
                path.lineTo(left + (right - left) * 0.25f, cy - amp)
                path.lineTo(left + (right - left) * 0.25f, cy + amp)
                path.lineTo(left + (right - left) * 0.5f, cy + amp)
                path.lineTo(left + (right - left) * 0.5f, cy - amp)
                path.lineTo(left + (right - left) * 0.75f, cy - amp)
                path.lineTo(left + (right - left) * 0.75f, cy + amp)
                path.lineTo(right, cy + amp)
            }
            2 -> {
                path.moveTo(left, cy + amp)
                path.lineTo(left + (right - left) * 0.5f, cy - amp)
                path.lineTo(left + (right - left) * 0.5f, cy + amp)
                path.lineTo(right, cy - amp)
            }
            3 -> {
                path.moveTo(left, cy)
                path.lineTo(left + (right - left) * 0.25f, cy - amp)
                path.lineTo(left + (right - left) * 0.5f, cy)
                path.lineTo(left + (right - left) * 0.75f, cy + amp)
                path.lineTo(right, cy)
            }
        }
        canvas.drawPath(path, paintLine)
    }
}
