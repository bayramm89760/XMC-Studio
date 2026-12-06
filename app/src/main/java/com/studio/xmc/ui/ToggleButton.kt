package com.studio.xmc.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.studio.xmc.C

/**
 * Sağ üstte duran, RightPanel'i aç/kapa yapan buton.
 */
class RightPanelToggleButton(
    context: Context,
    private val onToggle: () -> Unit
) : FrameLayout(context) {

    private val button: TextView

    init {
        layoutParams = LayoutParams(
            C.dp(context, 36), C.dp(context, 36)
        )

        button = TextView(context).apply {
            text = "☰"
            setTextColor(C.textPrimary)
            textSize = 18f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgBar)
                cornerRadius = C.dp(context, 4).toFloat()
                setStroke(C.dp(context, 1), C.divider)
            }
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnClickListener { onToggle() }
        }
        addView(button)
    }

    fun setOpen(open: Boolean) {
        button.text = if (open) "▶" else "◀"
    }
}