package com.studio.xmc

import android.content.Context
import android.graphics.Color

object C {
    val bgDark      = Color.parseColor("#1A1A1D")
    val bgPanel     = Color.parseColor("#232326")
    val bgBar       = Color.parseColor("#2A2A2E")
    val divider     = Color.parseColor("#3A3A3F")
    val textPrimary = Color.parseColor("#E8E8EA")
    val textSecond  = Color.parseColor("#8A8A90")
    val recordRed   = Color.parseColor("#E5484D")
    val playGreen   = Color.parseColor("#3DD68C")
    val soloYellow  = Color.parseColor("#E5C07B")
    val stopGray    = Color.parseColor("#B0B0B8")
    val btnBg       = Color.parseColor("#2E2E33")
    val faderRail   = Color.parseColor("#0F0F11")
    val faderKnob   = Color.parseColor("#E8E8EA")
    val meterBg     = Color.parseColor("#0A0A0C")
    val accent      = Color.parseColor("#4A9EFF")

    fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).toInt()
}