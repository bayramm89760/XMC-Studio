package com.studio.xmc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

class PitchBendView(context: Context) : View(context) {
    var onValueChanged: ((Float) -> Unit)? = null
    private var bend = 0f
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.textSecond
        textSize = C.dp(context, 8).toFloat()
        textAlign = Paint.Align.CENTER
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.bgDark
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.divider
        strokeWidth = C.dp(context, 1).toFloat()
    }
    private val bendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.accent
    }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.textPrimary
    }

    init {
        contentDescription = "Pitch bend, plus or minus two semitones"
        isClickable = true
    }

    fun reset() {
        setBend(0f)
    }

    private fun setBend(value: Float) {
        bend = value.coerceIn(-1f, 1f)
        invalidate()
        onValueChanged?.invoke(bend)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val top = C.dp(context, 25).toFloat()
        val bottom = height - C.dp(context, 25).toFloat()
        val halfTrackWidth = C.dp(context, 7).toFloat()
        val centerY = (top + bottom) / 2f
        val knobY = centerY - bend * (bottom - top) / 2f

        canvas.drawText("+2", cx, C.dp(context, 14).toFloat(), labelPaint)
        canvas.drawText("−2", cx, height - C.dp(context, 8).toFloat(), labelPaint)
        canvas.drawRoundRect(
            RectF(cx - halfTrackWidth, top, cx + halfTrackWidth, bottom),
            halfTrackWidth,
            halfTrackWidth,
            trackPaint
        )
        canvas.drawLine(cx - halfTrackWidth - C.dp(context, 5), centerY,
            cx + halfTrackWidth + C.dp(context, 5), centerY, centerPaint)
        canvas.drawRoundRect(
            RectF(cx - halfTrackWidth, minOf(centerY, knobY), cx + halfTrackWidth,
                maxOf(centerY, knobY)),
            halfTrackWidth,
            halfTrackWidth,
            bendPaint
        )
        canvas.drawRoundRect(
            RectF(cx - C.dp(context, 10), knobY - C.dp(context, 8),
                cx + C.dp(context, 10), knobY + C.dp(context, 8)),
            C.dp(context, 4).toFloat(),
            C.dp(context, 4).toFloat(),
            knobPaint
        )
        if (abs(bend) < 0.01f) canvas.drawCircle(cx, centerY, C.dp(context, 2).toFloat(), bendPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val top = C.dp(context, 25).toFloat()
        val bottom = (height - C.dp(context, 25)).toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (bottom <= top) return false
                val value = 1f - 2f * ((event.y - top) / (bottom - top)).coerceIn(0f, 1f)
                setBend(value)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                reset()
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }
}
