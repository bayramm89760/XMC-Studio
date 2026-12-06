package com.studio.xmc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

// 4x4 drum pad grid — pad index 0..15 → MIDI note 36+pad
class DrumPadView(context: Context) : View(context) {

    // pad index -> örnek yolu (canlı okuma için provider)
    var padMapProvider: () -> Map<Int, String> = { emptyMap() }

    var onPadDown: ((Int) -> Unit)? = null
    var onPadUp: ((Int) -> Unit)? = null

    private val cols = 4
    private val rows = 4
    private val padCount = 16

    private val paintBg = Paint().apply { color = Color.parseColor("#101014") }
    private val paintPad = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#23232B")
    }
    private val paintPadLoaded = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E3A4A")
    }
    private val paintPadDown = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.accent
    }
    private val paintBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3A3A44"); strokeWidth = 2f; style = Paint.Style.STROKE
    }
    private val paintLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C8C8D2"); textSize = C.dp(context, 13).toFloat()
        typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }
    private val paintName = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8A8A96"); textSize = C.dp(context, 9).toFloat()
        textAlign = Paint.Align.CENTER
    }
    private val paintEmpty = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#55555F"); textSize = C.dp(context, 16).toFloat()
        typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
    }

    private val pointerPads = mutableMapOf<Int, Int>()

    init {
        setWillNotDraw(false)
        isClickable = true
    }

    private fun padAt(x: Float, y: Float): Int? {
        val cw = width / cols.toFloat()
        val ch = height / rows.toFloat()
        if (cw <= 0 || ch <= 0) return null
        val col = (x / cw).toInt()
        val row = (y / ch).toInt()
        if (col !in 0 until cols || row !in 0 until rows) return null
        return row * cols + col
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paintBg)
        val cw = width / cols.toFloat()
        val ch = height / rows.toFloat()
        val padMap = padMapProvider()
        val down = pointerPads.values.toSet()
        for (i in 0 until padCount) {
            val col = i % cols
            val row = i / cols
            val left = col * cw + 3f
            val top = row * ch + 3f
            val right = (col + 1) * cw - 3f
            val bottom = (row + 1) * ch - 3f
            val loaded = padMap.containsKey(i)
            val isDown = i in down
            val paint = when {
                isDown -> paintPadDown
                loaded -> paintPadLoaded
                else -> paintPad
            }
            canvas.drawRoundRect(RectF(left, top, right, bottom), 8f, 8f, paint)
            canvas.drawRoundRect(RectF(left, top, right, bottom), 8f, 8f, paintBorder)

            val cx = (left + right) / 2f
            val cy = (top + bottom) / 2f
            if (!loaded && !isDown) {
                canvas.drawText("+", cx, cy + 6f, paintEmpty)
            } else {
                canvas.drawText("P${i + 1}", cx, cy - 2f, paintLabel)
                val name = padMap[i]?.substringAfterLast('/')?.substringBeforeLast('.') ?: ""
                if (name.isNotEmpty()) {
                    canvas.drawText(name.take(10), cx, cy + 14f, paintName)
                }
            }
        }
    }

    private fun downForPointer(pointerId: Int, x: Float, y: Float) {
        val pad = padAt(x, y) ?: return
        val old = pointerPads[pointerId]
        if (old == pad) return
        if (old != null) onPadUp?.invoke(old)
        pointerPads[pointerId] = pad
        onPadDown?.invoke(pad)
        invalidate()
    }

    private fun upForPointer(pointerId: Int) {
        val old = pointerPads.remove(pointerId) ?: return
        onPadUp?.invoke(old)
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val actionIndex = event.actionIndex
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                downForPointer(event.getPointerId(actionIndex), event.getX(actionIndex), event.getY(actionIndex))
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                downForPointer(event.getPointerId(actionIndex), event.getX(actionIndex), event.getY(actionIndex))
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pid = event.getPointerId(i)
                    if (pid in pointerPads) {
                        downForPointer(pid, event.getX(i), event.getY(i))
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                upForPointer(event.getPointerId(actionIndex))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pointerPads.keys.toList().forEach { upForPointer(it) }
                pointerPads.clear()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
