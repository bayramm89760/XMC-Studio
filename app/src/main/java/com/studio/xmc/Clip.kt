package com.studio.xmc

import android.app.AlertDialog
import android.content.Context
import android.graphics.*
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

class ClipBlockView(
    context: Context,
    val clip: TrackManager.Clip,
    private val trackColor: Int,
    private val barWidthPx: Int,
    private val trackHeightPx: Int,
    private val quantizeStepBars: Float,
    private val onClick: (ClipBlockView) -> Unit,
    private val onDoubleClick: (ClipBlockView) -> Unit,
    private val onMove: (newTrackId: Int, newStartBar: Float) -> Unit,
    private val onResize: (newStartBar: Float, newLengthBars: Float) -> Unit,
    private val onCopy: () -> Unit,
    private val onToggleMute: () -> Unit,
    private val onDelete: () -> Unit,
    private val onEdit: () -> Unit = {}
) : FrameLayout(context) {

    var clipSelected: Boolean = false
        set(value) { field = value; invalidate() }

    private val fillColor = trackColor
    private val fillColorDark = ColorUtils.darken(trackColor, 0.55f)
    private val borderNormal = ColorUtils.darken(trackColor, 0.35f)
    private val borderSelected = Color.WHITE
    private val previewColor = ColorUtils.lighten(trackColor, 1.8f)

    private val paintFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
    private val paintHeader = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColorDark }
    private val paintBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = C.dp(context, 1).toFloat()
    }
    private val paintNote = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = previewColor }
    private val paintWave = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = previewColor }
    private val paintResizeHint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val rect = RectF()
    private val cornerR = C.dp(context, 4).toFloat()
    private val edgeW = C.dp(context, 16).toFloat()

    private var mode = MODE_NONE
    private var downRawX = 0f
    private var downRawY = 0f
    private var downTime = 0L
    private var lastClickTime = 0L
    private var movedEnough = false

    private var origStartBar = 0f
    private var origLengthBars = 0f
    private var origTrackIdx = 0

    var trackCountProvider: (() -> Int)? = null
    var trackIdProvider: ((Int) -> Int)? = null

    /** Sürükleme/uzatma başladığında true, bittiğinde false ile çağrılır.
     *  Parent (Timeline) bunu, drag sırasında bu view'ı yok edip yeniden
     *  yaratacak bir rebuild tetiklememek için kullanmalı. */
    var onDragStateChanged: ((Boolean) -> Unit)? = null

    /** Audio kliplerde "Sample Editor" menü öğesi */
    var onSampleEditor: ((ClipBlockView) -> Unit)? = null

    private val label: TextView

    companion object {
        private const val MODE_NONE = 0
        private const val MODE_MOVE = 1
        private const val MODE_RESIZE_LEFT = 2
        private const val MODE_RESIZE_RIGHT = 3
    }

    init {
        isClickable = true
        isFocusable = true
        setWillNotDraw(false)

        label = TextView(context).apply {
            text = if (clip.muted) "${clip.name} (Muted)" else clip.name
            setTextColor(if (clip.muted) Color.LTGRAY else Color.WHITE)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.TOP or Gravity.START
            setPadding(C.dp(context, 8), C.dp(context, 4), C.dp(context, 6), C.dp(context, 4))
            isClickable = false
            isFocusable = false
            isEnabled = false     // ← dokunma engeli
        }
        addView(label, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    /** Tüm dokunmalar buraya gelsin — child'lar yemesin */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        onTouchEvent(ev)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val headerH = C.dp(context, 18).toFloat()

        paintFill.alpha = if (clip.muted) 120 else 255
        paintHeader.alpha = if (clip.muted) 120 else 255
        paintNote.alpha = if (clip.muted) 100 else 255
        paintWave.alpha = if (clip.muted) 100 else 220
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, cornerR, cornerR, paintFill)

        canvas.save()
        canvas.clipRect(0f, 0f, w, headerH)
        canvas.drawRect(0f, 0f, w, headerH, paintHeader)
        canvas.restore()

        if (clip.isAudio) drawWaveform(canvas, w, h, headerH)
        else drawNotePreview(canvas, w, h, headerH)

        paintBorder.color = if (clipSelected) borderSelected else borderNormal
        paintBorder.strokeWidth = if (clipSelected) C.dp(context, 2).toFloat() else C.dp(context, 1).toFloat()
        canvas.drawRoundRect(rect, cornerR, cornerR, paintBorder)

        if (clipSelected) {
            val hintW = C.dp(context, 2).toFloat()
            canvas.drawRect(0f, headerH, hintW, h, paintResizeHint)
            // DÜZELTİLDİ: sağdaki resize-hint çubuğunun alt sınırı yanlışlıkla
            // width (w) idi, height (h) olmalı — çubuk yanlış boyda çiziliyordu.
            canvas.drawRect(w - hintW, headerH, w, h, paintResizeHint)
        }
    }

    private fun drawNotePreview(canvas: Canvas, w: Float, h: Float, headerH: Float) {
        val clipNotes = clip.notes
        if (clipNotes.isEmpty()) return
        val top = headerH + C.dp(context, 3)
        val bot = h - C.dp(context, 3)
        val areaH = bot - top
        if (areaH <= 0f) return

        val minPitch = clipNotes.minOf { it.pitch }
        val maxPitch = clipNotes.maxOf { it.pitch }
        val pitchRange = (maxPitch - minPitch).coerceAtLeast(1)

        val totalSteps = (clip.lengthBars * 16f).coerceAtLeast(1f)
        val stepW = w / totalSteps
        val noteH = C.dp(context, 4).toFloat().coerceAtLeast(3f)

        clipNotes.forEach { n ->
            val x = n.startStep * stepW
            val nw = (n.lengthSteps * stepW).coerceAtLeast(3f)
            val norm = if (pitchRange == 0) 0.5f else (n.pitch - minPitch).toFloat() / pitchRange
            val y = bot - norm * (areaH - noteH) - noteH
            canvas.drawRect(x + 1f, y, x + nw - 1f, y + noteH, paintNote)
        }
    }

    private fun drawWaveform(canvas: Canvas, w: Float, h: Float, headerH: Float) {
        val peaks = clip.audioPeaks ?: return
        if (peaks.size < 4) return
        val top = headerH + C.dp(context, 3)
        val bot = h - C.dp(context, 3)
        val mid = (top + bot) * 0.5f
        val amp = (bot - top) * 0.5f
        if (amp <= 1f) return
        val count = peaks.size / 2
        val barW = w / count
        for (i in 0 until count) {
            val lo = peaks[i * 2].coerceIn(-1f, 1f)
            val hi = peaks[i * 2 + 1].coerceIn(-1f, 1f)
            val y1 = mid - hi * amp
            val y2 = mid - lo * amp
            val x = i * barW
            canvas.drawRect(x, y1, x + barW.coerceAtLeast(1f), y2.coerceAtLeast(y1 + 1f), paintWave)
        }
    }

    private fun quantizeBar(raw: Float): Float {
        if (quantizeStepBars <= 0f) return raw
        return floor(raw / quantizeStepBars) * quantizeStepBars
    }

    private fun quantizeLength(raw: Float): Float {
        if (quantizeStepBars <= 0f) return raw.coerceAtLeast(0.0625f)
        val q = floor(raw / quantizeStepBars) * quantizeStepBars
        return if (q < quantizeStepBars) quantizeStepBars else q
    }

    /** Sürükleme/uzatma sırasında view'ı KENDİ üzerinde anında taşır/yeniden boyutlandırır —
     *  dışarıdaki callback'in state'i güncelleyip yeniden çizmesini beklemeden. */
    private fun applyFrame(leftPx: Int? = null, topPx: Int? = null, widthPx: Int? = null) {
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return
        leftPx?.let { lp.leftMargin = it }
        topPx?.let { lp.topMargin = it }
        widthPx?.let { lp.width = it.coerceAtLeast(1) }
        layoutParams = lp
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                downTime = System.currentTimeMillis()
                movedEnough = false
                origStartBar = clip.startBar
                origLengthBars = clip.lengthBars
                origTrackIdx = getTrackIndex()

                val w = width.toFloat()
                mode = when {
                    event.x < edgeW -> MODE_RESIZE_LEFT
                    event.x > w - edgeW -> MODE_RESIZE_RIGHT
                    else -> MODE_MOVE
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == MODE_NONE) return true
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY

                if (!movedEnough) {
                    if (abs(dx) > C.dp(context, 6) || abs(dy) > C.dp(context, 6)) {
                        movedEnough = true
                        // Gerçek bir sürükleme az önce başladı — parent'a haber ver
                        // (rebuild'i sürükleme bitene kadar bastırsın).
                        onDragStateChanged?.invoke(true)
                    } else {
                        // Eşik altı titreme: taşıma/uzatma olarak sayma. Bunu model'e
                        // yansıtırsak (onMove/onResize) sıradan bir tek-tık sırasında bile
                        // rebuild tetiklenip lastClickTime'ı sıfırlayabilir, çift tık bozulur.
                        return true
                    }
                }

                when (mode) {
                    MODE_MOVE -> {
                        val qBar = quantizeBar(origStartBar + dx / barWidthPx).coerceAtLeast(0f)
                        val trackDelta = (dy / trackHeightPx).roundToInt()
                        val newTrackIdx = (origTrackIdx + trackDelta)
                            .coerceIn(0, (trackCountProvider?.invoke() ?: 1) - 1)
                        val newTrackId = trackIdProvider?.invoke(newTrackIdx) ?: clip.trackId

                        applyFrame(
                            leftPx = (qBar * barWidthPx).roundToInt(),
                            topPx = newTrackIdx * trackHeightPx
                        )
                        onMove(newTrackId, qBar)
                    }
                    MODE_RESIZE_RIGHT -> {
                        val qLen = quantizeLength(origLengthBars + dx / barWidthPx)
                            .coerceAtLeast(quantizeStepBars)

                        applyFrame(widthPx = (qLen * barWidthPx).roundToInt())
                        onResize(clip.startBar, qLen)
                    }
                    MODE_RESIZE_LEFT -> {
                        var qStart = quantizeBar(origStartBar + dx / barWidthPx).coerceAtLeast(0f)
                        val rightEdge = origStartBar + origLengthBars
                        var newLen = rightEdge - qStart
                        if (newLen < quantizeStepBars) {
                            newLen = quantizeStepBars
                            qStart = rightEdge - newLen
                        }

                        applyFrame(
                            leftPx = (qStart * barWidthPx).roundToInt(),
                            widthPx = (newLen * barWidthPx).roundToInt()
                        )
                        onResize(qStart, newLen)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val elapsed = System.currentTimeMillis() - downTime
                parent?.requestDisallowInterceptTouchEvent(false)

                if (!movedEnough) {
                    if (elapsed >= 600) showClipMenu()
                    else {
                        val now = System.currentTimeMillis()
                        val gap = now - lastClickTime
                        android.util.Log.d("CLIP_DBG", "ACTION_UP tap, gap=${gap}ms (clip=${clip.name})")
                        if (gap < 300) {
                            android.util.Log.d("CLIP_DBG", "→ DOUBLE TAP detected, calling onDoubleClick")
                            onDoubleClick(this)
                        } else {
                            onClick(this)
                        }
                        lastClickTime = now
                    }
                } else {
                    // Gerçek bir sürükleme/uzatma bitti — parent artık rebuild edebilir.
                    onDragStateChanged?.invoke(false)
                }
                mode = MODE_NONE
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (movedEnough) onDragStateChanged?.invoke(false)
                mode = MODE_NONE
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun getTrackIndex(): Int {
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return 0
        return lp.topMargin / trackHeightPx
    }

    private fun showClipMenu() {
        PopupMenu(context, this).apply {
            menu.add("Copy").setOnMenuItemClickListener { onCopy(); true }
            menu.add(if (clip.muted) "Unmute" else "Mute")
                .setOnMenuItemClickListener { onToggleMute(); true }
            fun cycleBar(value: Float): Float = when {
                value <= 0f -> 1f
                value < 1.5f -> 2f
                value < 3f -> 4f
                else -> 0f
            }
            menu.add("Fade In: ${if (clip.fadeInBars > 0f) "${clip.fadeInBars.toInt()}b" else "off"}")
                .setOnMenuItemClickListener {
                    clip.fadeInBars = cycleBar(clip.fadeInBars); onEdit(); true
                }
            menu.add("Fade Out: ${if (clip.fadeOutBars > 0f) "${clip.fadeOutBars.toInt()}b" else "off"}")
                .setOnMenuItemClickListener {
                    clip.fadeOutBars = cycleBar(clip.fadeOutBars); onEdit(); true
                }
            menu.add("Loop: ${if (clip.loopBars > 0f) "${clip.loopBars.toInt()}b" else "off"}")
                .setOnMenuItemClickListener {
                    clip.loopBars = cycleBar(clip.loopBars); onEdit(); true
                }
            if (clip.isAudio) {
                menu.add("Sample Editor")
                    .setOnMenuItemClickListener {
                        onSampleEditor?.invoke(this@ClipBlockView); true
                    }
            }
            menu.add("Delete").setOnMenuItemClickListener {
                AlertDialog.Builder(context)
                    .setTitle("Delete Clip")
                    .setMessage("Delete ${clip.name}?")
                    .setPositiveButton("Delete") { _, _ -> onDelete() }
                    .setNegativeButton("Cancel", null)
                    .show()
                true
            }
            show()
        }
    }
}

object ColorUtils {
    fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    fun darken(color: Int, factor: Float): Int {
        val f = factor.coerceIn(0f, 1f)
        val r = ((color shr 16) and 0xFF) * f
        val g = ((color shr 8) and 0xFF) * f
        val b = (color and 0xFF) * f
        return (0xFF shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
    }

    fun lighten(color: Int, factor: Float): Int {
        val f = factor.coerceAtLeast(1f)
        val r = (((color shr 16) and 0xFF) * f).toInt().coerceIn(0, 255)
        val g = (((color shr 8) and 0xFF) * f).toInt().coerceIn(0, 255)
        val b = ((color and 0xFF) * f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
