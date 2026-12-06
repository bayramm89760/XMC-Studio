package com.studio.xmc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.HorizontalScrollView
import kotlin.math.abs

class PianoKeyboardView(context: Context) : View(context) {

    var onNoteOn: ((Int) -> Unit)? = null
    var onNoteOff: ((Int) -> Unit)? = null

    private val noteRange = 24..120
    private var whiteKeyW = C.dp(context, 30).toFloat()
    private var blackKeyW = whiteKeyW * 0.66f
    private val minKeyW = C.dp(context, 14).toFloat()
    private val maxKeyW = C.dp(context, 60).toFloat()
    private var rowHeight = C.dp(context, 145)

    private data class Key(val pitch: Int, val isBlack: Boolean, val left: Float, val top: Float, val right: Float, val bottom: Float)

    private val keys = mutableListOf<Key>()
    private var contentWidth = 0

    private val paintWhite = Paint().apply { color = Color.WHITE }
    private val paintBlack = Paint().apply { color = Color.parseColor("#14141A") }
    private val paintWhiteDown = Paint().apply { color = Color.parseColor("#9ECFFF") }
    private val paintBlackDown = Paint().apply { color = Color.parseColor("#3A6EA5") }
    private val paintBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4A4A50"); strokeWidth = 1f; style = Paint.Style.STROKE
    }
    private val paintLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66666E"); textSize = C.dp(context, 9).toFloat()
    }
    private val paintLabelBlack = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8A8A96"); textSize = C.dp(context, 9).toFloat()
    }

    // pointerId -> çalınan nota (çoklu dokunuş)
    private val pointerNotes = mutableMapOf<Int, Int>()

    private val scaleDetector = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val oldW = whiteKeyW
                val newW = (oldW * detector.scaleFactor).coerceIn(minKeyW, maxKeyW)
                if (newW != oldW) {
                    whiteKeyW = newW
                    blackKeyW = newW * 0.66f
                    buildKeys()
                    requestLayout()
                    invalidate()
                    (parent as? HorizontalScrollView)?.let { hsv ->
                        val anchorStep = (hsv.scrollX + detector.focusX) / oldW
                        val newScroll = (anchorStep * newW - detector.focusX).toInt()
                        hsv.scrollTo(newScroll.coerceAtLeast(0), hsv.scrollY)
                    }
                }
                return true
            }
        })

    init {
        setWillNotDraw(false)
        isClickable = true
    }

    private fun isBlackKey(pitch: Int): Boolean {
        val n = pitch % 12
        return n == 1 || n == 3 || n == 6 || n == 8 || n == 10
    }

    private fun buildKeys() {
        keys.clear()
        var maxW = 0
        val top = 0f
        val bottom = rowHeight.toFloat()
        var x = 0f
        val whiteRight = HashMap<Int, Float>()
        var p = noteRange.first
        while (p <= noteRange.last) {
            if (!isBlackKey(p)) {
                keys.add(Key(p, false, x, top, x + whiteKeyW, bottom))
                whiteRight[p] = x + whiteKeyW
                x += whiteKeyW
            }
            p++
        }
        // Siyah tuşlar kendinden önceki beyaz tuşun sağ kenarına biner
        p = noteRange.first
        while (p <= noteRange.last) {
            if (isBlackKey(p)) {
                val right = whiteRight[p - 1]
                if (right != null) {
                    val cx = right - blackKeyW / 2f
                    keys.add(Key(p, true, cx, top, cx + blackKeyW, top + rowHeight * 0.62f))
                }
            }
            p++
        }
        contentWidth = x.toInt()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (keys.isEmpty()) buildKeys()
        val w = resolveSize(contentWidth, widthMeasureSpec)
        val preferredHeight = C.dp(context, 145)
        val requestedHeight = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            MeasureSpec.AT_MOST -> minOf(preferredHeight, MeasureSpec.getSize(heightMeasureSpec))
            else -> preferredHeight
        }.coerceAtLeast(1)
        rowHeight = requestedHeight
        buildKeys()
        val h = resolveSize(requestedHeight, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (keys.isEmpty()) buildKeys()
        val down = pointerNotes.values.toSet()
        // Önce beyazlar
        keys.filter { !it.isBlack }.forEach { k ->
            val isDown = k.pitch in down
            canvas.drawRect(k.left, k.top, k.right, k.bottom, if (isDown) paintWhiteDown else paintWhite)
            canvas.drawRect(k.left, k.top, k.right, k.bottom, paintBorder)
            if (k.pitch % 12 == 0) {
                val octave = k.pitch / 12 - 1
                canvas.drawText("C$octave", k.left + 3f, k.bottom - 4f, paintLabel)
            }
        }
        // Sonra siyahlar
        keys.filter { it.isBlack }.forEach { k ->
            val isDown = k.pitch in down
            val r = RectF(k.left, k.top, k.right, k.bottom)
            canvas.drawRoundRect(r, 2f, 2f, if (isDown) paintBlackDown else paintBlack)
            canvas.drawRoundRect(r, 2f, 2f, paintBorder)
        }
    }

    private fun keyAt(x: Float, y: Float): Key? {
        // Siyah tuşlar önce (üstte)
        for (k in keys.asReversed()) {
            if (k.isBlack && x in k.left..k.right && y in k.top..k.bottom) return k
        }
        for (k in keys.asReversed()) {
            if (!k.isBlack && x in k.left..k.right && y in k.top..k.bottom) return k
        }
        return null
    }

    private fun noteOnForPointer(pointerId: Int, x: Float, y: Float) {
        val k = keyAt(x, y) ?: return
        val old = pointerNotes[pointerId]
        if (old == k.pitch) return
        if (old != null) onNoteOff?.invoke(old)
        pointerNotes[pointerId] = k.pitch
        onNoteOn?.invoke(k.pitch)
        invalidate()
    }

    private fun noteOffForPointer(pointerId: Int) {
        val old = pointerNotes.remove(pointerId) ?: return
        onNoteOff?.invoke(old)
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        val action = event.actionMasked
        val actionIndex = event.actionIndex
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (keyAt(event.getX(actionIndex), event.getY(actionIndex)) == null) {
                    return false
                }
                noteOnForPointer(event.getPointerId(actionIndex), event.getX(actionIndex), event.getY(actionIndex))
                // Tuş üstündeyse parent scroll'u engelle → tek parmak glissando çalışsın.
                // Tuşsuz alan (alt label şeridi) sürüklenirse HSV normal scroll yapar.
                if (pointerNotes.isNotEmpty()) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                noteOnForPointer(event.getPointerId(actionIndex), event.getX(actionIndex), event.getY(actionIndex))
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pid = event.getPointerId(i)
                    if (pid in pointerNotes) {
                        noteOnForPointer(pid, event.getX(i), event.getY(i))
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                noteOffForPointer(event.getPointerId(actionIndex))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pointerNotes.keys.toList().forEach { noteOffForPointer(it) }
                pointerNotes.clear()
                invalidate()
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
