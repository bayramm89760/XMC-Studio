package com.studio.xmc.panel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import com.studio.xmc.C
import kotlin.math.cos
import kotlin.math.sin

/**
 * İşlevsel mini knob — dikey sürükleme ile değer değiştirir.
 */
class MiniKnobView(
    context: Context,
    private val onValueChanged: (Float) -> Unit
) : View(context) {

    var value: Float = 0.5f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    private var startY = 0f
    private var startValue = 0f

    private val paintBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.btnBg
        style = Paint.Style.FILL
    }
    private val paintRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.divider
        strokeWidth = C.dp(context, 1).toFloat()
        style = Paint.Style.STROKE
    }
    private val paintPointer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.playGreen
        strokeWidth = C.dp(context, 1.5f.toInt()).toFloat().coerceAtLeast(2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val paintCenter = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.textSecond
    }

    init {
        setWillNotDraw(false)
        isClickable = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f
        val radius = minOf(w, h) / 2f - C.dp(context, 2)

        canvas.drawCircle(cx, cy, radius, paintBg)
        canvas.drawCircle(cx, cy, radius, paintRing)

        // Pointer — -135° (sol alt) ile +135° (sağ alt) arası
        val angleDeg = value * 270f - 135f
        val angleRad = Math.toRadians((angleDeg - 90).toDouble())
        val startR = radius * 0.4f
        val endR = radius * 0.85f
        val sx = cx + (cos(angleRad).toFloat() * startR)
        val sy = cy + (sin(angleRad).toFloat() * startR)
        val ex = cx + (cos(angleRad).toFloat() * endR)
        val ey = cy + (sin(angleRad).toFloat() * endR)
        canvas.drawLine(sx, sy, ex, ey, paintPointer)

        canvas.drawCircle(cx, cy, C.dp(context, 1).toFloat(), paintCenter)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = event.y
                startValue = value
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = startY - event.y
                val delta = dy / height.toFloat() * 1.5f
                value = (startValue + delta).coerceIn(0f, 1f)
                onValueChanged(value)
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