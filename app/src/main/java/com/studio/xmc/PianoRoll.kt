package com.studio.xmc

import android.content.Context
import android.graphics.*
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.studio.xmc.audio.AudioEngine
import kotlin.math.abs
import kotlin.math.floor

data class Note(
    val id: Int,
    var pitch: Int,
    var startStep: Float,
    var lengthSteps: Float,
    var velocity: Float = 0.8f,
    var slide: Float = -1f,
    var pan: Float = 0f
)

class PianoRoll(
    context: Context,
    private val clip: TrackManager.Clip,
    private val trackColor: Int,
    private var quantizeStep: Float,
    private val audioEngine: AudioEngine,
    private val channelId: Int,
    private val onClose: () -> Unit,
    private val onResize: (Int) -> Unit,
    private val onNotesChanged: () -> Unit,
    private val onPreviewNoteOn: (Int, Float) -> Unit,
    private val onPreviewNoteOff: (Int) -> Unit,
    private val isDrumRack: Boolean = false,
    private val rackPads: Map<Int, String> = emptyMap()
) : LinearLayout(context) {

    private val handleHeightPx = C.dp(context, 18)
    private val headerHeightPx = C.dp(context, 28)
    private val keyWidthPx = C.dp(context, 56)
    private val velLaneHeightPx = C.dp(context, 30)
    private val panLaneHeightPx = C.dp(context, 26)
    private val laneHeightPx = velLaneHeightPx + panLaneHeightPx

    private val minPitch = 24
    private val maxPitch = 120
    private val totalPitches = maxPitch - minPitch + 1

    private var keyHeightPx = C.dp(context, 18)
    private var stepWidthPx = C.dp(context, 24)
    private val minStepW = C.dp(context, 8)
    private val maxStepW = C.dp(context, 80)

    private val totalSteps: Int = (clip.lengthBars * 16f).toInt().coerceAtLeast(1)

    private val notes = mutableListOf<Note>()
    private var nextNoteId = 1

    private var editMode = 0 // 0=move, 1=velocity, 2=slide
    private lateinit var notesView: NotesCanvasView
    private lateinit var laneView: LaneView
    private lateinit var keysView: KeysView
    private lateinit var notesScrollV: ScrollView
    private lateinit var notesScrollH: HorizontalScrollView
    private lateinit var keysScrollV: ScrollView
    private lateinit var zoomLabel: TextView
    private lateinit var quantizeLabelView: TextView

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgPanel)

        addView(buildHandle())
        addView(buildHeader())
        addView(buildBody())

        clip.notes.forEach { cn ->
            notes.add(Note(nextNoteId++, cn.pitch, cn.startStep, cn.lengthSteps, cn.velocity, cn.slide, cn.pan))
        }

        postDelayed({ safeUpdateSizes() }, 150)
        if (isDrumRack) {
            postDelayed({
                // Scroll to drum rack range (notes 36-51, centered on C1=36)
                val targetY = pitchToY(36) - (resources.displayMetrics.heightPixels / 4)
                keysScrollV.smoothScrollTo(0, targetY.coerceAtLeast(0))
                notesScrollV.smoothScrollTo(0, targetY.coerceAtLeast(0))
            }, 200)
        }
    }

    fun setQuantizeStep(newStep: Float) {
        quantizeStep = newStep
        if (::quantizeLabelView.isInitialized) {
            quantizeLabelView.text = getQuantizeLabelText()
        }
        if (::notesView.isInitialized) notesView.invalidate()
    }

    private fun getQuantizeLabelText(): String = when {
        quantizeStep <= 0f -> "OFF"
        kotlin.math.abs(quantizeStep - 16f) < 0.01f -> "1/1"
        kotlin.math.abs(quantizeStep - 8f) < 0.01f -> "1/2"
        kotlin.math.abs(quantizeStep - 4f) < 0.01f -> "1/4"
        kotlin.math.abs(quantizeStep - 2f) < 0.01f -> "1/8"
        kotlin.math.abs(quantizeStep - 1f) < 0.01f -> "1/16"
        kotlin.math.abs(quantizeStep - 0.5f) < 0.01f -> "1/32"
        kotlin.math.abs(quantizeStep - 16f / 6f) < 0.01f -> "1/4T"
        kotlin.math.abs(quantizeStep - 16f / 12f) < 0.01f -> "1/8T"
        else -> "1/16T"
    }

    private fun syncToClip() {
        clip.notes.clear()
        notes.forEach { n ->
            clip.notes.add(TrackManager.ClipNote(n.pitch, n.startStep, n.lengthSteps, n.velocity, n.slide, n.pan))
        }
        onNotesChanged()
    }

    private fun quantize(rawStep: Float): Float {
        if (quantizeStep <= 0f) return rawStep
        val q = quantizeStep
        return floor(rawStep / q + 0.5f) * q
    }

    private fun quantizeLength(rawLength: Float): Float {
        if (quantizeStep <= 0f) return rawLength.coerceAtLeast(0.25f)
        val q = quantizeStep
        val quantized = floor(rawLength / q + 0.5f) * q
        return if (quantized < q) q else quantized
    }

    private fun buildHandle(): View {
        val handle = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(C.bgBar)
            isClickable = true
            isFocusable = true
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, handleHeightPx
            )
        }
        val grip = View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                setColor(C.textSecond)
                cornerRadius = C.dp(context, 2).toFloat()
            }
            layoutParams = LayoutParams(C.dp(context, 44), C.dp(context, 4))
        }
        handle.addView(grip)

        var startRawY = 0f
        var startHeight = 0
        handle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawY = event.rawY
                    startHeight = height
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = startRawY - event.rawY
                    val newH = (startHeight + dy).toInt().coerceIn(
                        C.dp(context, 200),
                        (resources.displayMetrics.heightPixels * 0.80f).toInt()
                    )
                    onResize(newH)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }
        return handle
    }

    private fun buildHeader(): View {
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(C.bgBar)
            setPadding(C.dp(context, 12), 0, C.dp(context, 6), 0)
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, headerHeightPx
            )
        }

        val title = TextView(context).apply {
            text = if (isDrumRack) "🥁 ${clip.name} (Drum Rack)" else clip.name
            setTextColor(if (isDrumRack) Color.parseColor("#FF9800") else trackColor)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(title)

        quantizeLabelView = TextView(context).apply {
            text = getQuantizeLabelText()
            setTextColor(C.textSecond)
            textSize = 10f
            setPadding(C.dp(context, 8), 0, C.dp(context, 8), 0)
        }
        header.addView(quantizeLabelView)

        zoomLabel = TextView(context).apply {
            text = "x1.0"
            setTextColor(C.textSecond)
            textSize = 10f
            setPadding(C.dp(context, 8), 0, C.dp(context, 8), 0)
        }
        header.addView(zoomLabel)

        fun headerBtn(label: String, onClick: () -> Unit) = TextView(context).apply {
            text = label
            setTextColor(C.textSecond)
            textSize = 9f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(C.dp(context, 6), 0, C.dp(context, 6), 0)
            setOnClickListener { onClick() }
        }
        header.addView(headerBtn("−") { zoomBy(1f / 1.25f) })
        header.addView(headerBtn("+") { zoomBy(1.25f) })
        header.addView(headerBtn("Copy") { notesView.copySelected() })
        header.addView(headerBtn("Paste") { notesView.pasteClipboard() })
        header.addView(headerBtn("Del") { notesView.deleteSelected() })
        header.addView(headerBtn("QNT") { notesView.quantizeSelected() })

        val modeBtns = mutableListOf<Pair<TextView, Int>>()
        fun modeBtn(label: String, mode: Int) = TextView(context).apply {
            text = label
            setTextColor(C.textSecond)
            textSize = 9f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(C.dp(context, 6), 0, C.dp(context, 6), 0)
            setOnClickListener {
                editMode = if (editMode == mode) 0 else mode
                modeBtns.forEach { (tv, m) -> tv.setTextColor(if (editMode == m) C.accent else C.textSecond) }
            }
            modeBtns.add(this to mode)
        }
        header.addView(modeBtn("VEL", 1))

        val closeBtn = TextView(context).apply {
            text = "×"
            setTextColor(C.textPrimary)
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(C.dp(context, 8), 0, C.dp(context, 8), 0)
            setOnClickListener {
                syncToClip()
                onClose()
            }
        }
        header.addView(closeBtn)

        return header
    }

    private fun buildBody(): View {
        val bodyRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        keysScrollV = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LayoutParams(
                keyWidthPx, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        keysView = KeysView(context)
        keysScrollV.addView(keysView)
        bodyRow.addView(keysScrollV)

        val notesContainer = FrameLayout(context).apply {
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        notesScrollH = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = true
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        notesScrollV = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        notesView = NotesCanvasView(context)
        notesScrollV.addView(notesView)

        laneView = LaneView(context)
        val notesColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        notesScrollV.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        notesColumn.addView(notesScrollV)
        notesColumn.addView(laneView)
        notesScrollH.addView(notesColumn)
        notesContainer.addView(notesScrollH)
        bodyRow.addView(notesContainer)

        keysScrollV.setOnScrollChangeListener { _, _, sy, _, _ ->
            notesScrollV.scrollTo(0, sy)
        }
        notesScrollV.setOnScrollChangeListener { _, _, sy, _, _ ->
            keysScrollV.scrollTo(0, sy)
        }

        return bodyRow
    }

    private fun safeUpdateSizes() {
        if (!::keysView.isInitialized) return
        if (!::notesView.isInitialized) return
        if (keyHeightPx <= 0 || stepWidthPx <= 0) return
        if (totalPitches <= 0 || totalSteps <= 0) return

        try {
            val keysH = totalPitches * keyHeightPx
            val notesW = totalSteps * stepWidthPx
            val notesH = totalPitches * keyHeightPx

            keysView.layoutParams = FrameLayout.LayoutParams(keyWidthPx, keysH)
            keysView.requestLayout()
            keysView.invalidate()

            notesView.layoutParams = FrameLayout.LayoutParams(notesW, notesH)
            notesView.requestLayout()
            notesView.invalidate()

            if (::laneView.isInitialized) {
                laneView.layoutParams = LinearLayout.LayoutParams(notesW, laneHeightPx)
                laneView.requestLayout()
                laneView.invalidate()
            }

            if (::zoomLabel.isInitialized) {
                val zoom = stepWidthPx.toFloat() / C.dp(context, 24).toFloat()
                zoomLabel.text = "x%.1f".format(zoom)
            }
        } catch (e: Exception) {
            android.util.Log.e("PIANO", "updateSizes error: ${e.message}")
        }
    }

    private fun zoomBy(factor: Float) {
        if (!::notesScrollH.isInitialized || !::notesView.isInitialized) return
        val oldW = stepWidthPx
        val newW = (oldW * factor).toInt().coerceIn(minStepW, maxStepW)
        if (newW == oldW) return
        val anchorX = notesScrollH.scrollX + notesScrollH.width / 2f
        val anchorStep = anchorX / oldW
        stepWidthPx = newW
        safeUpdateSizes()
        val delta = anchorStep * newW - anchorX
        notesScrollH.scrollTo(
            (notesScrollH.scrollX + delta).toInt().coerceAtLeast(0),
            notesScrollH.scrollY
        )
    }

    private fun pitchToY(pitch: Int): Int = (maxPitch - pitch) * keyHeightPx
    private fun yToPitch(y: Float): Int = maxPitch - (y / keyHeightPx).toInt()

    private fun isBlackKey(pitch: Int): Boolean {
        val n = pitch % 12
        return n == 1 || n == 3 || n == 6 || n == 8 || n == 10
    }

    inner class KeysView(context: Context) : View(context) {
        private val paintWhite = Paint().apply { color = Color.WHITE }
        private val paintBlack = Paint().apply { color = Color.parseColor("#1A1A20") }
        private val paintC = Paint().apply { color = Color.parseColor("#E5C07B") }
        private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = C.dp(context, 10).toFloat()
            typeface = Typeface.DEFAULT_BOLD
        }
        private val paintBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4A4A50")
            strokeWidth = 1f
            style = Paint.Style.STROKE
        }

        init {
            setWillNotDraw(false)
            layoutParams = FrameLayout.LayoutParams(
                keyWidthPx, totalPitches * keyHeightPx
            )
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                keyWidthPx.coerceAtLeast(1),
                (totalPitches * keyHeightPx).coerceAtLeast(1)
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            for (pitch in minPitch..maxPitch) {
                val y = pitchToY(pitch).toFloat()
                val isBlack = isBlackKey(pitch)
                val isC = (pitch % 12) == 0
                val bg = when {
                    isBlack -> paintBlack
                    isC -> paintC
                    else -> paintWhite
                }
                canvas.drawRect(0f, y, w, y + keyHeightPx, bg)
                
                if (isDrumRack) {
                    // Drum rack: pads 0-15 map to MIDI notes 36-51 (C1 to D#2)
                    val padIndex = pitch - 36
                    if (padIndex in 0..15) {
                        val padPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.WHITE
                            textSize = C.dp(context, 9).toFloat()
                            typeface = Typeface.DEFAULT_BOLD
                            isFakeBoldText = true
                        }
                        val padNum = padIndex + 1
                        val sampleName = rackPads[padIndex]?.substringAfterLast('/')?.substringBeforeLast('.')?.take(8) ?: ""
                        val label = if (sampleName.isNotEmpty()) "P$padNum\n$sampleName" else "P$padNum"
                        val bounds = android.graphics.Rect()
                        padPaint.getTextBounds(label, 0, label.length, bounds)
                        val textX = (w - bounds.width()) / 2f
                        val textY = y + keyHeightPx / 2f + bounds.height() / 2f
                        canvas.drawText(label, textX, textY, padPaint)
                    }
                } else if (isC) {
                    val octave = pitch / 12 - 1
                    canvas.drawText("C$octave", C.dp(context, 6).toFloat(),
                        y + keyHeightPx * 0.72f, paintText)
                }
                canvas.drawRect(0f, y, w, y + 1f, paintBorder)
            }
            canvas.drawLine(w - 1f, 0f, w - 1f, height.toFloat(), paintBorder)
        }
    }

    inner class NotesCanvasView(context: Context) : View(context) {

        private val paintBg = Paint().apply { color = Color.parseColor("#15151A") }
        private val paintBlackRow = Paint().apply { color = Color.parseColor("#1A1A20") }
        private val paintBarLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#6E6E78")
            strokeWidth = C.dp(context, 2).toFloat()
        }
        private val paintBeatLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#42424C")
            strokeWidth = C.dp(context, 1).toFloat()
        }
        private val paintStepLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2A2A32")
            strokeWidth = 1f
        }
        private val paintQuantizeLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8A8A96")
            strokeWidth = C.dp(context, 1).toFloat()
        }
        private val paintRowLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2A2A32")
            strokeWidth = 1f
        }
        private val paintNoteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor }
        private val paintNoteBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.darken(trackColor, 0.4f)
            style = Paint.Style.STROKE
            strokeWidth = C.dp(context, 1).toFloat()
        }
        private val paintNoteSelected = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = C.dp(context, 2).toFloat()
        }
        private val paintResizeHandle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

        val selectedNoteIds = mutableSetOf<Int>()
        private var dragMode = 0 // 1=move, 2=resize, 3=group move
        private var dragNote: Note? = null
        private var dragStartX = 0f
        private var dragStartY = 0f
        private var dragOrigPitch = 0
        private var dragOrigStep = 0f
        private var dragOrigLength = 0f
        private var dragOrigVel = 0.8f
        private var dragGroupOrigVel: MutableMap<Int, Float>? = null
        private var dragGroupOrig: MutableMap<Int, Pair<Int, Float>>? = null
        private var downNote: Note? = null
        private var downX = 0f
        private var downY = 0f
        private var touchMoved = false
        private var longPressFired = false
        private var longPressRunnable: Runnable? = null
        private val noteClipboard = mutableListOf<TrackManager.ClipNote>()
        private var selectingBox = false
        private var boxStartX = 0f
        private var boxStartY = 0f
        private var boxCurX = 0f
        private var boxCurY = 0f
        private val paintBoxFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#404A9EFF")
            style = Paint.Style.FILL
        }
        private val paintBoxBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF4A9EFF")
            style = Paint.Style.STROKE
            strokeWidth = C.dp(context, 2).toFloat()
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 4f), 0f)
        }

        private val gestureDetector = GestureDetector(context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    handleDoubleTap(e.x, e.y)
                    return true
                }
            })

        private val scaleDetector = ScaleGestureDetector(context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (selectingBox) {
                        selectingBox = false
                        invalidate()
                    }
                    val scale = detector.scaleFactor
                    val oldW = stepWidthPx
                    val newW = (oldW * scale).toInt().coerceIn(minStepW, maxStepW)
                    if (newW != oldW) {
                        val focusX = detector.focusX.coerceIn(0f, width.toFloat())
                        val anchorStep = focusX / oldW
                        stepWidthPx = newW
                        safeUpdateSizes()
                        val delta = anchorStep * newW - focusX
                        notesScrollH.scrollTo(
                            (notesScrollH.scrollX + delta).toInt().coerceAtLeast(0),
                            notesScrollH.scrollY
                        )
                    }
                    return true
                }
            })

        init {
            setWillNotDraw(false)
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                totalSteps * stepWidthPx, totalPitches * keyHeightPx
            )
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                (totalSteps * stepWidthPx).coerceAtLeast(1),
                (totalPitches * keyHeightPx).coerceAtLeast(1)
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()

            canvas.drawRect(0f, 0f, w, h, paintBg)

            // Highlight drum rack range (notes 36-51 = C1 to D#2)
            if (isDrumRack) {
                val rackPaint = Paint().apply { color = Color.parseColor("#1A3A5A") }
                val yTop = pitchToY(51).toFloat()
                val yBottom = pitchToY(36).toFloat() + keyHeightPx
                canvas.drawRect(0f, yTop, w, yBottom, rackPaint)
            }

            for (pitch in minPitch..maxPitch) {
                if (isBlackKey(pitch)) {
                    val y = pitchToY(pitch).toFloat()
                    canvas.drawRect(0f, y, w, y + keyHeightPx, paintBlackRow)
                }
            }

            for (pitch in minPitch..maxPitch) {
                val y = pitchToY(pitch).toFloat()
                canvas.drawLine(0f, y, w, y, paintRowLine)
            }

            for (s in 0..totalSteps) {
                val x = (s * stepWidthPx).toFloat()
                when {
                    s % 16 == 0 -> {}
                    s % 4 == 0 -> canvas.drawLine(x, 0f, x, h, paintBeatLine)
                    else -> canvas.drawLine(x, 0f, x, h, paintStepLine)
                }
            }

            if (quantizeStep > 0f) {
                var s = 0f
                while (s <= totalSteps) {
                    if (s % 16f > 0.001f) {
                        val x = (s * stepWidthPx)
                        canvas.drawLine(x, 0f, x, h, paintQuantizeLine)
                    }
                    s += quantizeStep
                }
            }

            for (b in 0..clip.lengthBars.toInt()) {
                val x = (b * 16 * stepWidthPx).toFloat()
                canvas.drawLine(x, 0f, x, h, paintBarLine)
            }

            if (selectingBox) {
                val left = minOf(boxStartX, boxCurX)
                val right = maxOf(boxStartX, boxCurX)
                val top = minOf(boxStartY, boxCurY)
                val bottom = maxOf(boxStartY, boxCurY)
                if (right - left > 10f && bottom - top > 10f) {
                    val rect = RectF(left, top, right, bottom)
                    canvas.drawRect(rect, paintBoxFill)
                    canvas.drawRect(rect, paintBoxBorder)
                }
            }

            notes.forEach { note ->
                drawNote(canvas, note, note.id in selectedNoteIds)
            }
        }

        private fun drawNote(canvas: Canvas, note: Note, selected: Boolean) {
            val x = note.startStep * stepWidthPx
            val y = pitchToY(note.pitch).toFloat()
            val w = note.lengthSteps * stepWidthPx
            val h = keyHeightPx.toFloat()
            val rect = RectF(x + 1f, y + 1f, x + w - 1f, y + h - 1f)
            val r = C.dp(context, 3).toFloat()
            paintNoteFill.alpha = (70 + 185 * note.velocity.coerceIn(0f, 1f)).toInt()
            canvas.drawRoundRect(rect, r, r, paintNoteFill)
            paintNoteFill.alpha = 255
            canvas.drawRoundRect(rect, r, r, paintNoteBorder)
            if (selected) {
                canvas.drawRoundRect(rect, r, r, paintNoteSelected)
                if (selectedNoteIds.size == 1) {
                    val handleW = C.dp(context, 3).toFloat()
                    canvas.drawRect(x + w - handleW - 1f, y + 1f, x + w - 1f, y + h - 1f, paintResizeHandle)
                }
            }
        }

        private fun findNoteAt(x: Float, y: Float): Note? {
            for (note in notes.reversed()) {
                val nx = note.startStep * stepWidthPx
                val ny = pitchToY(note.pitch).toFloat()
                val nw = note.lengthSteps * stepWidthPx
                val nh = keyHeightPx.toFloat()
                if (x in nx..(nx + nw) && y in ny..(ny + nh)) return note
            }
            return null
        }

        private fun isOnRightEdge(note: Note, x: Float): Boolean {
            val nx = note.startStep * stepWidthPx
            val nw = note.lengthSteps * stepWidthPx
            return abs(x - (nx + nw)) < C.dp(context, 16)
        }

        private fun handleDoubleTap(x: Float, y: Float) {
            val hit = findNoteAt(x, y)
            if (hit != null) {
                // Nota SİL — gerçek pitch ile sustur
                android.util.Log.d("PIANO_TEST", "Delete: ch=$channelId pitch=${hit.pitch}")
                onPreviewNoteOff(hit.pitch)
                notes.remove(hit)
                selectedNoteIds.remove(hit.id)
            } else {
                // Nota EKLE
                val rawStep = (x / stepWidthPx).coerceIn(0f, totalSteps - 1f)
                val step = quantize(rawStep)
                val pitch = yToPitch(y).coerceIn(minPitch, maxPitch)
                val defaultLen = if (quantizeStep > 0f) quantizeStep else 1f
                val n = Note(nextNoteId++, pitch, step, defaultLen)
                notes.add(n)
                selectedNoteIds.clear()
                selectedNoteIds.add(n.id)

                // 🎵 PREVIEW — gerçek pitch, doğru kanal
                android.util.Log.d("PIANO_TEST", "Add: ch=$channelId pitch=$pitch")
                audioEngine.start()
                onPreviewNoteOn(pitch, 0.9f)
                postDelayed({ onPreviewNoteOff(pitch) }, 500)
            }
            syncToClip()
            invalidate()
        }

        fun laneSelect(noteId: Int) {
            selectedNoteIds.clear()
            selectedNoteIds.add(noteId)
            invalidate()
        }

        fun copySelected() {
            val sel = notes.filter { it.id in selectedNoteIds }
            if (sel.isEmpty()) return
            noteClipboard.clear()
            sel.forEach { noteClipboard.add(TrackManager.ClipNote(it.pitch, it.startStep, it.lengthSteps, it.velocity, it.slide, it.pan)) }
        }

        fun pasteClipboard() {
            if (noteClipboard.isEmpty()) return
            val offset = if (quantizeStep > 0f) quantizeStep else 4f
            selectedNoteIds.clear()
            noteClipboard.forEach { cn ->
                val maxStart = (totalSteps - cn.lengthSteps).coerceAtLeast(0f)
                val ns = (cn.startStep + offset).coerceIn(0f, maxStart)
                val n = Note(nextNoteId++, cn.pitch, ns, cn.lengthSteps, cn.velocity, cn.slide, cn.pan)
                notes.add(n)
                selectedNoteIds.add(n.id)
            }
            syncToClip()
            invalidate()
        }

        fun deleteSelected() {
            if (selectedNoteIds.isEmpty()) return
            notes.removeAll { it.id in selectedNoteIds }
            selectedNoteIds.clear()
            syncToClip()
            invalidate()
        }

        fun quantizeSelected() {
            if (quantizeStep <= 0f) return
            val q = quantizeStep
            val targets = if (selectedNoteIds.isEmpty()) notes.toList()
                          else notes.filter { it.id in selectedNoteIds }
            if (targets.isEmpty()) return
            targets.forEach { n ->
                n.startStep = floor(n.startStep / q + 0.5f) * q
                n.lengthSteps = floor(n.lengthSteps / q + 0.5f) * q
                if (n.lengthSteps < q) n.lengthSteps = q
                n.startStep = n.startStep.coerceIn(0f, totalSteps - n.lengthSteps)
            }
            syncToClip()
            invalidate()
        }

        private fun findNoteByX(x: Float): Note? {
            val stepPos = x / stepWidthPx
            for (note in notes.reversed()) {
                if (stepPos >= note.startStep && stepPos < note.startStep + note.lengthSteps) return note
            }
            return null
        }

        private fun scheduleLongPress() {
            cancelNoteLongPress()
            val r = Runnable {
                if (!touchMoved) {
                    longPressFired = true
                    val hit = downNote
                    if (hit != null) {
                        if (hit.id in selectedNoteIds) selectedNoteIds.remove(hit.id)
                        else selectedNoteIds.add(hit.id)
                        invalidate()
                    } else {
                        selectingBox = true
                        boxStartX = downX
                        boxStartY = downY
                        boxCurX = downX
                        boxCurY = downY
                        parent?.requestDisallowInterceptTouchEvent(true)
                        invalidate()
                    }
                }
            }
            longPressRunnable = r
            postDelayed(r, 500)
        }

        private fun cancelNoteLongPress() {
            longPressRunnable?.let { removeCallbacks(it) }
            longPressRunnable = null
        }

        private fun finalizeSelectionBox() {
            if (!selectingBox) return
            selectingBox = false
            val left = minOf(boxStartX, boxCurX)
            val right = maxOf(boxStartX, boxCurX)
            val top = minOf(boxStartY, boxCurY)
            val bottom = maxOf(boxStartY, boxCurY)
            if (right - left > 10f && bottom - top > 10f) {
                selectedNoteIds.clear()
                notes.forEach { note ->
                    val nx = note.startStep * stepWidthPx
                    val ny = pitchToY(note.pitch).toFloat()
                    val nw = note.lengthSteps * stepWidthPx
                    val nh = keyHeightPx.toFloat()
                    if (nx < right && nx + nw > left && ny < bottom && ny + nh > top) {
                        selectedNoteIds.add(note.id)
                    }
                }
            }
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)

            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount >= 2) {
                cancelNoteLongPress()
                selectingBox = true
                boxStartX = event.getX(0)
                boxStartY = event.getY(0)
                boxCurX = boxStartX
                boxCurY = boxStartY
                dragMode = 0
                dragNote = null
                dragGroupOrig = null
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            if (selectingBox && event.pointerCount >= 2) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        boxCurX = event.getX(0)
                        boxCurY = event.getY(0)
                        invalidate()
                        return true
                    }
                    MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        finalizeSelectionBox()
                        parent?.requestDisallowInterceptTouchEvent(false)
                        return true
                    }
                }
            }
            if (event.pointerCount >= 2) return true

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelNoteLongPress()
                    longPressFired = false
                    touchMoved = false
                    downX = event.x
                    downY = event.y
                    val hit = findNoteAt(event.x, event.y)
                    downNote = hit
                    dragStartX = event.x
                    dragStartY = event.y
                    dragMode = 0
                    dragNote = null
                    dragGroupOrig = null
                    if (hit != null) {
                        dragOrigPitch = hit.pitch
                        dragOrigStep = hit.startStep
                        dragOrigLength = hit.lengthSteps
                        dragOrigVel = hit.velocity
                    }
                    scheduleLongPress()
                    if (hit != null) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    invalidate()
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (selectingBox && event.pointerCount == 1) {
                        boxCurX = event.x
                        boxCurY = event.y
                        invalidate()
                        return true
                    }
                    val dx = event.x - downX
                    val dy = event.y - downY
                    val slop = C.dp(context, 8).toFloat()
                    if (!touchMoved && (abs(dx) > slop || abs(dy) > slop)) {
                        touchMoved = true
                        cancelNoteLongPress()
                        val hit = downNote
                        if (hit != null && !longPressFired) {
                            if (hit.id in selectedNoteIds && selectedNoteIds.size > 1) {
                                dragMode = 3
                                dragGroupOrig = selectedNoteIds.mapNotNull { id ->
                                    notes.find { it.id == id }?.let { id to (it.pitch to it.startStep) }
                                }.toMap().toMutableMap()
                                dragNote = hit
                            } else {
                                selectedNoteIds.clear()
                                selectedNoteIds.add(hit.id)
                                dragNote = hit
                                dragMode = when {
                                    editMode == 1 -> 4
                                    isOnRightEdge(hit, downX) -> 2
                                    else -> 1
                                }
                                if (dragMode >= 4 && selectedNoteIds.size > 1) {
                                    dragGroupOrigVel = selectedNoteIds.mapNotNull { id ->
                                        notes.find { it.id == id }?.let { id to it.velocity }
                                    }.toMap().toMutableMap()
                                }
                            }
                            invalidate()
                        }
                    }
                    if (dragNote != null && dragMode > 0) {
                        val mdx = event.x - dragStartX
                        val mdy = event.y - dragStartY
                        if (dragMode == 1) {
                            val stepDelta = mdx / stepWidthPx
                            val pitchDelta = -(mdy / keyHeightPx).toInt()
                            val rawStep = dragOrigStep + stepDelta
                            val qStep = quantize(rawStep)
                            dragNote!!.startStep = qStep.coerceIn(0f, totalSteps - dragNote!!.lengthSteps)
                            dragNote!!.pitch = (dragOrigPitch + pitchDelta).coerceIn(minPitch, maxPitch)
                        } else if (dragMode == 2) {
                            val stepDelta = mdx / stepWidthPx
                            val rawLen = dragOrigLength + stepDelta
                            val qLen = quantizeLength(rawLen)
                            dragNote!!.lengthSteps = qLen.coerceIn(0.25f, totalSteps - dragNote!!.startStep)
                        } else if (dragMode == 3) {
                            val stepDelta = mdx / stepWidthPx
                            val pitchDelta = -(mdy / keyHeightPx).toInt()
                            val orig = dragGroupOrig
                            if (orig != null) {
                                selectedNoteIds.forEach { id ->
                                    val n = notes.find { it.id == id } ?: return@forEach
                                    val o = orig[id] ?: return@forEach
                                    val rawStep = o.second + stepDelta
                                    n.startStep = quantize(rawStep).coerceIn(0f, totalSteps - n.lengthSteps)
                                    n.pitch = (o.first + pitchDelta).coerceIn(minPitch, maxPitch)
                                }
                            }
                        } else if (dragMode == 4) {
                            val dv = -mdy / (keyHeightPx * 4f)
                            val targets = if (selectedNoteIds.size > 1 && dragNote!!.id in selectedNoteIds) selectedNoteIds else setOf(dragNote!!.id)
                            targets.forEach { id ->
                                val n = notes.find { it.id == id } ?: return@forEach
                                val base = dragGroupOrigVel?.get(id) ?: dragOrigVel
                                n.velocity = (base + dv).coerceIn(0.05f, 1f)
                            }
                        }
                        invalidate()
                        return true
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelNoteLongPress()
                    if (selectingBox && event.pointerCount == 1) {
                        finalizeSelectionBox()
                        parent?.requestDisallowInterceptTouchEvent(false)
                        dragMode = 0
                        dragNote = null
                        dragGroupOrig = null
                        downNote = null
                        return true
                    }
                    if (dragNote != null && dragMode > 0) syncToClip()
                    if (!touchMoved && !longPressFired) {
                        val hit = downNote
                        if (hit != null) {
                            if (!(hit.id in selectedNoteIds && selectedNoteIds.size > 1)) {
                                selectedNoteIds.clear()
                                selectedNoteIds.add(hit.id)
                            }
                        } else if (selectedNoteIds.isNotEmpty()) {
                            selectedNoteIds.clear()
                        }
                        invalidate()
                    }
                    dragMode = 0
                    dragNote = null
                    dragGroupOrig = null
                    dragGroupOrigVel = null
                    downNote = null
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    inner class LaneView(context: Context) : View(context) {

        private val paintBg = Paint().apply { color = Color.parseColor("#15151A") }
        private val paintSep = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#6E6E78"); strokeWidth = 1f
        }
        private val paintCenter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#42424C"); strokeWidth = 1f
        }
        private val paintBar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val paintDot = Paint(Paint.ANTI_ALIAS_FLAG)

        private var dragNote: Note? = null
        private var dragMode = 0 // 1=velocity, 2=pan

        init {
            setWillNotDraw(false)
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(
                totalSteps * stepWidthPx, laneHeightPx
            )
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                (totalSteps * stepWidthPx).coerceAtLeast(1), laneHeightPx
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawRect(0f, 0f, w, h, paintBg)

            val velH = velLaneHeightPx.toFloat()
            canvas.drawLine(0f, velH, w, velH, paintSep)

            val panTop = velH
            val panH = panLaneHeightPx.toFloat()
            val panMid = panTop + panH / 2f
            canvas.drawLine(0f, panMid, w, panMid, paintCenter)

            notes.forEach { note ->
                val x = note.startStep * stepWidthPx
                val bw = (note.lengthSteps * stepWidthPx).coerceAtLeast(4f)
                val selected = note.id in notesView.selectedNoteIds
                paintBar.color = if (selected) C.accent else trackColor
                paintBar.alpha = 220

                // Velocity bar (bottom of vel lane)
                val vh = note.velocity.coerceIn(0f, 1f) * (velH - 4f)
                canvas.drawRoundRect(
                    RectF(x + 1f, velH - 2f - vh, x + bw - 1f, velH - 2f),
                    2f, 2f, paintBar
                )

                // Pan indicator (center of pan lane)
                val cx = x + bw / 2f
                val px = cx + note.pan.coerceIn(-1f, 1f) * (bw / 2f - 4f)
                paintBar.alpha = 255
                canvas.drawLine(cx, panMid, px, panMid, paintBar)
                paintDot.color = if (selected) C.accent else trackColor
                canvas.drawCircle(px, panMid, 3f, paintDot)
            }
        }

        private fun findNoteByX(x: Float): Note? {
            val stepPos = x / stepWidthPx
            for (note in notes.reversed()) {
                if (stepPos >= note.startStep && stepPos < note.startStep + note.lengthSteps) return note
            }
            return null
        }

        private fun applyDrag(y: Float) {
            val n = dragNote ?: return
            if (dragMode == 1) {
                n.velocity = (1f - (y - 2f) / (velLaneHeightPx - 4f)).coerceIn(0.05f, 1f)
            } else {
                val panTop = velLaneHeightPx.toFloat()
                val panH = panLaneHeightPx.toFloat()
                n.pan = ((y - panTop - panH / 2f) / (panH / 2f - 2f)).coerceIn(-1f, 1f)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val note = findNoteByX(event.x) ?: return false
                    dragNote = note
                    dragMode = if (event.y < velLaneHeightPx) 1 else 2
                    notesView.laneSelect(note.id)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    applyDrag(event.y)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragNote != null) {
                        applyDrag(event.y)
                        invalidate()
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragNote != null) {
                        syncToClip()
                        notesView.invalidate()
                        dragNote = null
                        parent?.requestDisallowInterceptTouchEvent(false)
                        return true
                    }
                }
            }
            return super.onTouchEvent(event)
        }
    }

    fun getNotes(): List<Note> = notes.toList()
}