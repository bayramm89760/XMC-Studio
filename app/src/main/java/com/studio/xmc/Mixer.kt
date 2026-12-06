package com.studio.xmc

import android.app.AlertDialog
import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.studio.xmc.audio.AudioEngine
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

class Mixer(
    context: Context,
    private val trackManager: TrackManager,
    private val audioEngine: AudioEngine
) : LinearLayout(context) {

    private val strips = mutableListOf<ChannelStrip>()
    private val master = MasterStrip(context, audioEngine)
    private val stripRow: LinearLayout
    private val addBtn: TextView

    fun getMasterGain(): Float = master.getFaderValue()

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgDark)

        val rowContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val hScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        stripRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(
                C.dp(context, 8), C.dp(context, 8),
                C.dp(context, 8), C.dp(context, 8)
            )
        }
        hScroll.addView(stripRow)
        rowContainer.addView(hScroll)

        addBtn = TextView(context).apply {
            text = "+"
            setTextColor(C.playGreen)
            textSize = 22f
            gravity = Gravity.CENTER
            background = roundRect(C.bgPanel, 6, C.divider, 1)
            layoutParams = LayoutParams(
                C.dp(context, 44), ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                marginEnd = C.dp(context, 6)
                topMargin = C.dp(context, 8)
                bottomMargin = C.dp(context, 8)
            }
            setOnClickListener {
                val t = trackManager.addTrack()
                if (t == null) {
                    Toast.makeText(
                        context,
                        "Maximum ${TrackManager.MAX_TRACKS} channels",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        rowContainer.addView(addBtn)

        val addAudioBtn = TextView(context).apply {
            text = "A+"
            setTextColor(C.recordRed)
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundRect(C.bgPanel, 6, C.divider, 1)
            layoutParams = LayoutParams(
                C.dp(context, 44), ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                marginEnd = C.dp(context, 6)
                topMargin = C.dp(context, 8)
                bottomMargin = C.dp(context, 8)
            }
            setOnClickListener {
                val t = trackManager.addTrack(isAudio = true)
                if (t == null) {
                    Toast.makeText(
                        context,
                        "Maximum ${TrackManager.MAX_TRACKS} channels",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        rowContainer.addView(addAudioBtn)

        rowContainer.addView(master)
        addView(rowContainer)

        trackManager.addTrackListener { rebuildStrips() }
        trackManager.addSelectionListener { refreshSelection() }

        rebuildStrips()
    }

    private fun rebuildStrips() {
        stripRow.removeAllViews()
        strips.clear()
        trackManager.tracks.forEachIndexed { idx, t ->
            val strip = ChannelStrip(
                context = context,
                displayIndex = idx + 1,
                trackId = t.id,
                trackManager = trackManager,
                audioEngine = audioEngine,
                channelIndex = idx,
                onRemove = { removedId -> trackManager.removeTrack(removedId) },
                onArmToggle = { id ->
                    if (trackManager.getTrack(id)?.armed == true) {
                        trackManager.clearArmedTrack()
                    } else {
                        trackManager.setArmedTrack(id)
                    }
                    strips.forEach { it.syncArmState() }
                }
            )
            strips.add(strip)
            stripRow.addView(strip)
        }
        refreshSelection()
    }

    private fun refreshSelection() {
        strips.forEach { it.setSelectedState(it.trackId == trackManager.selectedTrackId) }
    }

    fun tickAll() {
        strips.forEach { it.tickMeter() }
        master.tickMeter(audioEngine.getMasterLevelL(), audioEngine.getMasterLevelR())
    }

    private fun roundRect(
        fill: Int, radiusDp: Int,
        stroke: Int = Color.TRANSPARENT, sw: Int = 0
    ) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = C.dp(context, radiusDp).toFloat()
        if (sw > 0) setStroke(C.dp(context, sw), stroke)
    }
}

// ═══════════════════════════════════════════
//  CHANNEL STRIP
// ═══════════════════════════════════════════
class ChannelStrip(
    context: Context,
    private val displayIndex: Int,
    val trackId: Int,
    private val trackManager: TrackManager,
    private val audioEngine: AudioEngine,
    private val channelIndex: Int,
    private val onRemove: (Int) -> Unit,
    private val onArmToggle: (Int) -> Unit
) : LinearLayout(context) {

    private val fader: FaderView
    private val meterL: MeterView
    private val meterR: MeterView
    private val panner: PannerView
    private lateinit var panReadout: TextView
    private val dbText: TextView
    private val btnMute: TextView
    private val btnSolo: TextView
    private val btnRec: TextView

    private var muted = trackManager.getTrack(trackId)?.mute ?: false
    private var soloed = trackManager.getTrack(trackId)?.solo ?: false
    private var armed = trackManager.getTrack(trackId)?.armed ?: false
    private var selectedState = false

    val channelName: String = "CH $displayIndex"

    val level: Float
        get() = fader.value

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = roundRect(C.bgPanel, 6, C.divider, 1)
        layoutParams = LayoutParams(
            C.dp(context, 76), ViewGroup.LayoutParams.MATCH_PARENT
        ).apply { marginEnd = C.dp(context, 6) }
        setPadding(0, C.dp(context, 8), 0, C.dp(context, 8))

        // ═══ BAŞLIK ═══
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(C.dp(context, 6), 0, C.dp(context, 4), 0)
        }
        val title = TextView(context).apply {
            text = channelName
            setTextColor(C.textPrimary)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(title)

        val btnClose = TextView(context).apply {
            text = "×"
            setTextColor(C.textSecond)
            textSize = 16f
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(C.dp(context, 18), C.dp(context, 18))
            setOnClickListener { confirmRemove() }
        }
        headerRow.addView(btnClose)

        headerRow.setOnClickListener { trackManager.selectTrack(trackId) }
        headerRow.isClickable = true

        addView(headerRow)

        // ═══ PANNER ═══
        panReadout = TextView(context).apply {
            text = formatPan(trackManager.getTrack(trackId)?.pan ?: 0f)
            setTextColor(C.textSecond)
            textSize = 8f
            gravity = Gravity.CENTER
        }
        panner = PannerView(context).apply {
            layoutParams = LayoutParams(C.dp(context, 40), C.dp(context, 40)).apply {
                topMargin = C.dp(context, 6)
                bottomMargin = C.dp(context, 4)
            }
            value = trackManager.getTrack(trackId)?.pan ?: 0f
            onValueChanged = { v ->
                trackManager.getTrack(trackId)?.pan = v
                audioEngine.setChannelPan(channelIndex, v)
                panReadout.text = formatPan(v)
            }
        }
        addView(panner)
        addView(panReadout)

        // ═══ M / S / R ═══
        val btnRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, C.dp(context, 2), 0, C.dp(context, 6))
        }
        btnMute = smallBtn("M")
        btnSolo = smallBtn("S")
        btnRec = smallBtn("R")
        btnRow.addView(btnMute)
        btnRow.addView(btnSolo, LayoutParams(C.dp(context, 22), C.dp(context, 22)).apply {
            marginStart = C.dp(context, 3)
        })
        btnRow.addView(btnRec, LayoutParams(C.dp(context, 22), C.dp(context, 22)).apply {
            marginStart = C.dp(context, 3)
        })
        addView(btnRow)

        // ═══ FADER + METER ═══
        val faderRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f
            )
        }
        fader = FaderView(context).apply {
            layoutParams = LayoutParams(
                C.dp(context, 40), ViewGroup.LayoutParams.MATCH_PARENT
            )
            onValueChanged = { v ->
                trackManager.getTrack(trackId)?.gain = v
                audioEngine.setChannelGain(channelIndex, v)
                updateDbText()
            }
            setValue(trackManager.getTrack(trackId)?.gain ?: value)
            audioEngine.setChannelGain(channelIndex, value)
        }
        val meterColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(C.dp(context, 16), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginStart = C.dp(context, 4)
            }
        }
        meterColumn.addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 12))
            listOf("L", "R").forEach { label ->
                addView(TextView(context).apply {
                    text = label
                    setTextColor(C.textSecond)
                    textSize = 6f
                    gravity = Gravity.CENTER
                    layoutParams = LayoutParams(C.dp(context, 7), ViewGroup.LayoutParams.MATCH_PARENT)
                })
            }
        })
        val stereoMeters = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        meterL = MeterView(context).apply {
            layoutParams = LayoutParams(C.dp(context, 6), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        meterR = MeterView(context).apply {
            layoutParams = LayoutParams(C.dp(context, 6), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginStart = C.dp(context, 2)
            }
        }
        stereoMeters.addView(meterL)
        stereoMeters.addView(meterR)
        meterColumn.addView(stereoMeters)
        faderRow.addView(fader)
        faderRow.addView(meterColumn)
        addView(faderRow)

        // ═══ dB ═══
        dbText = TextView(context).apply {
            setTextColor(C.textSecond)
            textSize = 10f
            gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
            setPadding(0, C.dp(context, 4), 0, 0)
        }
        addView(dbText)
        updateDbText()

        // ═══ M / S / R DAVRANIŞ ═══
        btnMute.setOnClickListener {
            muted = !muted
            trackManager.getTrack(trackId)?.mute = muted
            audioEngine.setChannelMute(channelIndex, muted)
            btnMute.setBackgroundColor(if (muted) C.recordRed else C.btnBg)
            btnMute.setTextColor(if (muted) C.textPrimary else C.textSecond)
        }
        btnSolo.setOnClickListener {
            soloed = !soloed
            trackManager.getTrack(trackId)?.solo = soloed
            audioEngine.setChannelSolo(channelIndex, soloed)
            btnSolo.setBackgroundColor(if (soloed) C.soloYellow else C.btnBg)
            btnSolo.setTextColor(if (soloed) Color.BLACK else C.textSecond)
        }
        btnRec.setOnClickListener {
            onArmToggle(trackId)
            syncArmState()
        }
        if (muted) {
            btnMute.setBackgroundColor(C.recordRed)
            btnMute.setTextColor(C.textPrimary)
        }
        if (soloed) {
            btnSolo.setBackgroundColor(C.soloYellow)
            btnSolo.setTextColor(Color.BLACK)
        }
        if (armed) {
            btnRec.setBackgroundColor(C.recordRed)
            btnRec.setTextColor(C.textPrimary)
        }
        audioEngine.setChannelPan(channelIndex, panner.value)
        audioEngine.setChannelMute(channelIndex, muted)
        audioEngine.setChannelSolo(channelIndex, soloed)
    }

    fun syncArmState() {
        armed = trackManager.getTrack(trackId)?.armed ?: false
        btnRec.setBackgroundColor(if (armed) C.recordRed else C.btnBg)
        btnRec.setTextColor(if (armed) C.textPrimary else C.textSecond)
    }

    fun setSelectedState(selected: Boolean) {
        if (selectedState == selected) return
        selectedState = selected
        background = if (selected) {
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgPanel)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 2), C.accent)
            }
        } else {
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgPanel)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 1), C.divider)
            }
        }
    }

    private fun confirmRemove() {
        AlertDialog.Builder(context)
            .setTitle("Delete Channel")
            .setMessage("Delete $channelName?")
            .setPositiveButton("Delete") { _, _ -> onRemove(trackId) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateDbText() {
        val v = fader.value
        val db = if (v <= 0.001f) "-∞"
                 else String.format(java.util.Locale.US, "%+.1f", 20f * log10(v.toDouble()))
        dbText.text = "$db dB"
    }

    fun tickMeter() {
        meterL.push(audioEngine.getChannelLevelL(channelIndex).coerceIn(0f, 1f))
        meterR.push(audioEngine.getChannelLevelR(channelIndex).coerceIn(0f, 1f))
    }

    private fun formatPan(value: Float): String = when {
        value < -0.02f -> "L ${(-value * 100).toInt()}%"
        value > 0.02f -> "R ${(value * 100).toInt()}%"
        else -> "C"
    }

    private fun smallBtn(text: String): TextView = TextView(context).apply {
        this.text = text
        setTextColor(C.textSecond)
        textSize = 11f
        gravity = Gravity.CENTER
        background = roundRect(C.btnBg, 4)
        layoutParams = LayoutParams(C.dp(context, 22), C.dp(context, 22))
    }

    private fun roundRect(
        fill: Int, radiusDp: Int,
        stroke: Int = Color.TRANSPARENT, sw: Int = 0
    ) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = C.dp(context, radiusDp).toFloat()
        if (sw > 0) setStroke(C.dp(context, sw), stroke)
    }
}

// ═══════════════════════════════════════════
//  PANNER
// ═══════════════════════════════════════════
class PannerView(context: Context) : View(context) {

    var value: Float = 0f
        set(v) { field = v; invalidate() }

    var onValueChanged: ((Float) -> Unit)? = null

    private val paintBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.btnBg; style = Paint.Style.FILL
    }
    private val paintRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.divider
        strokeWidth = C.dp(context, 1).toFloat()
        style = Paint.Style.STROKE
    }
    private val paintPointer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.playGreen
        strokeWidth = C.dp(context, 2).toFloat()
        strokeCap = Paint.Cap.ROUND
    }
    private val paintCenter = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.textSecond }
    private val paintLabels = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.textSecond
        textSize = C.dp(context, 6).toFloat()
        textAlign = Paint.Align.CENTER
    }

    private var startX = 0f
    private var startValue = 0f

    init { isClickable = true }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val radius = minOf(w, h) / 2f - C.dp(context, 3)

        canvas.drawCircle(cx, cy, radius, paintBg)
        canvas.drawCircle(cx, cy, radius, paintRing)
        canvas.drawText("L", cx - radius * 0.72f, cy + radius * 0.55f, paintLabels)
        canvas.drawText("R", cx + radius * 0.72f, cy + radius * 0.55f, paintLabels)

        val angleDeg = 180f + (value + 1f) * 90f
        val angleRad = Math.toRadians(angleDeg.toDouble())
        val startR = radius * 0.5f
        val endR = radius * 0.85f
        val sx = cx + (cos(angleRad).toFloat() * startR)
        val sy = cy + (sin(angleRad).toFloat() * startR)
        val ex = cx + (cos(angleRad).toFloat() * endR)
        val ey = cy + (sin(angleRad).toFloat() * endR)
        canvas.drawLine(sx, sy, ex, ey, paintPointer)

        canvas.drawCircle(cx, cy, C.dp(context, 2).toFloat(), paintCenter)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startValue = value
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - startX
                val delta = dx / width.toFloat() * 2f
                value = (startValue + delta).coerceIn(-1f, 1f)
                onValueChanged?.invoke(value)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

// ═══════════════════════════════════════════
//  FADER
// ═══════════════════════════════════════════
class FaderView(context: Context) : View(context) {

    var value: Float = 0.75f
        private set
    var onValueChanged: ((Float) -> Unit)? = null

    fun setValue(newValue: Float) {
        value = newValue.coerceIn(0f, 1f)
        invalidate()
    }

    private val paintRail = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.faderRail }
    private val paintKnob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.faderKnob }
    private val paintKnobLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.bgDark; strokeWidth = 2f; style = Paint.Style.STROKE
    }
    private val paintActive = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.playGreen }

    private val knobH = C.dp(context, 20)
    private val knobW = C.dp(context, 34)

    init { isClickable = true }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val railX = w / 2f
        val railTop = knobH / 2f
        val railBot = h - knobH / 2f
        val railW = C.dp(context, 4).toFloat()

        canvas.drawRoundRect(
            RectF(railX - railW / 2, railTop, railX + railW / 2, railBot),
            railW / 2, railW / 2, paintRail
        )

        val knobY = railTop + (1 - value) * (railBot - railTop)
        canvas.drawRoundRect(
            RectF(railX - railW / 2, knobY, railX + railW / 2, railBot),
            railW / 2, railW / 2, paintActive
        )

        val knobLeft = railX - knobW / 2f
        val knobTop = knobY - knobH / 2f
        canvas.drawRoundRect(
            RectF(knobLeft, knobTop, knobLeft + knobW, knobTop + knobH),
            4f, 4f, paintKnob
        )
        val lineY = knobTop + knobH / 2f
        canvas.drawLine(knobLeft + 4f, lineY, knobLeft + knobW - 4f, lineY, paintKnobLine)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val railTop = knobH / 2f
                val railBot = height - knobH / 2f
                if (railBot <= railTop) return true
                val y = event.y.coerceIn(railTop, railBot)
                value = 1f - ((y - railTop) / (railBot - railTop))
                onValueChanged?.invoke(value)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

// ═══════════════════════════════════════════
//  METER
// ═══════════════════════════════════════════
class MeterView(context: Context) : View(context) {

    private var current = 0f
    private var peak = 0f
    private var peakDecay = 0f

    private val paintBg = Paint().apply { color = C.meterBg }
    private val paintGreen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.playGreen }
    private val paintYellow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.soloYellow }
    private val paintRed = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.recordRed }
    private val paintPeak = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.textPrimary }

    fun push(target: Float) {
        val dbLevel = if (target <= 0.001f) 0f
        else ((20f * log10(target.toDouble()).toFloat() + 54f) / 54f).coerceIn(0f, 1f)
        current = if (dbLevel > current) {
            current + (dbLevel - current) * 0.6f
        } else {
            current + (dbLevel - current) * 0.15f
        }

        if (current > peak) {
            peak = current
            peakDecay = 0f
        } else {
            peakDecay += 0.02f
            if (peakDecay > 1f) peak = (peak - 0.02f).coerceAtLeast(0f)
        }

        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        canvas.drawRect(0f, 0f, w, h, paintBg)

        val top = h - h * current
        val greenTop = h * 0.30f
        val yellowTop = h * 0.10f

        if (top < h) {
            val yTop = maxOf(top, greenTop)
            if (yTop < h) canvas.drawRect(0f, yTop, w, h, paintGreen)
        }
        if (top < greenTop) {
            val yTop = maxOf(top, yellowTop)
            canvas.drawRect(0f, yTop, w, greenTop, paintYellow)
        }
        if (top < yellowTop) {
            canvas.drawRect(0f, top, w, yellowTop, paintRed)
        }

        if (peak > 0.01f) {
            val peakY = h - h * peak
            canvas.drawRect(0f, peakY - 1f, w, peakY + 1f, paintPeak)
        }
    }
}

// ═══════════════════════════════════════════
//  MASTER STRIP
// ═══════════════════════════════════════════
class MasterStrip(
    context: Context,
    private val audioEngine: AudioEngine
) : LinearLayout(context) {

    private val fader: FaderView
    private val meterL: MeterView
    private val meterR: MeterView
    private val dbText: TextView

    fun getFaderValue(): Float = fader.value

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = roundRect(C.bgPanel, 6, C.divider, 1)
        layoutParams = LayoutParams(
            C.dp(context, 96), ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            marginEnd = C.dp(context, 8)
            topMargin = C.dp(context, 8)
            bottomMargin = C.dp(context, 8)
        }
        setPadding(0, C.dp(context, 10), 0, C.dp(context, 10))

        val title = TextView(context).apply {
            text = "MASTER"
            setTextColor(C.accent)
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        addView(title)

        addView(View(context).apply {
            layoutParams = LayoutParams(1, C.dp(context, 20))
        })

        val faderRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f
            )
        }
        fader = FaderView(context).apply {
            layoutParams = LayoutParams(
                C.dp(context, 48), ViewGroup.LayoutParams.MATCH_PARENT
            )
            onValueChanged = { v ->
                audioEngine.setMasterGain(v)
                updateDb()
            }
            audioEngine.setMasterGain(value)
        }
        meterL = MeterView(context).apply {
            layoutParams = LayoutParams(
                C.dp(context, 8), ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { marginStart = C.dp(context, 6) }
        }
        meterR = MeterView(context).apply {
            layoutParams = LayoutParams(
                C.dp(context, 8), ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { marginStart = C.dp(context, 2) }
        }
        faderRow.addView(fader)
        faderRow.addView(meterL)
        faderRow.addView(meterR)
        addView(faderRow)

        dbText = TextView(context).apply {
            setTextColor(C.textSecond)
            textSize = 11f
            gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
            setPadding(0, C.dp(context, 6), 0, 0)
        }
        addView(dbText)
        updateDb()
    }

    private fun updateDb() {
        val v = fader.value
        val db = if (v <= 0.001f) "-∞"
                 else String.format(java.util.Locale.US, "%+.1f", 20f * log10(v.toDouble()))
        dbText.text = "$db dB"
    }

    fun tickMeter(levelL: Float, levelR: Float) {
        meterL.push(levelL.coerceIn(0f, 1f))
        meterR.push(levelR.coerceIn(0f, 1f))
    }

    private fun roundRect(
        fill: Int, radiusDp: Int,
        stroke: Int = Color.TRANSPARENT, sw: Int = 0
    ) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = C.dp(context, radiusDp).toFloat()
        if (sw > 0) setStroke(C.dp(context, sw), stroke)
    }
}