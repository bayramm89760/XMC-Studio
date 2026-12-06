package com.studio.xmc

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

class BottomPanel(context: Context) : LinearLayout(context) {

    private val toggleBar: LinearLayout
    private val toggleButton: TextView
    private val content: FrameLayout
    private var pluginView: View? = null
    private var keysView: View? = null
    private var currentTab = 0
    private lateinit var tabPlugins: TextView
    private lateinit var tabKeys: TextView

    private val barHeightPx = C.dp(context, 32)
    private val contentHeightPx = C.dp(context, 320)

    private var isOpen = false

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgPanel)
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        // ─── TOGGLE BAR ───────────────────────
        toggleBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(C.bgBar)
            setPadding(C.dp(context, 12), 0, C.dp(context, 12), 0)
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, barHeightPx
            )
        }

        toggleButton = TextView(context).apply {
            text = "▲"
            setTextColor(C.textSecond)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(C.dp(context, 8), 0, C.dp(context, 8), 0)
            setOnClickListener { toggle() }
        }
        toggleBar.addView(toggleButton)

        val title = TextView(context).apply {
            text = "PLUGINS"
            setTextColor(C.textSecond)
            textSize = 11f
            letterSpacing = 0.1f
            setPadding(C.dp(context, 8), 0, 0, 0)
        }
        toggleBar.addView(title)

        fun tabBtn(label: String) = TextView(context).apply {
            text = label
            textSize = 10f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(C.dp(context, 10), 0, C.dp(context, 10), 0)
            layoutParams = LayoutParams(C.dp(context, 52), C.dp(context, 24)).apply {
                marginStart = C.dp(context, 6)
            }
        }
        tabPlugins = tabBtn("PLUG").apply {
            setOnClickListener { selectTab(0) }
        }
        tabKeys = tabBtn("INS").apply {
            setOnClickListener { selectTab(1) }
        }
        toggleBar.addView(tabPlugins)
        toggleBar.addView(tabKeys)

        addView(toggleBar)

        // ─── İÇERİK ──────────────────────────
        content = FrameLayout(context).apply {
            setBackgroundColor(C.bgPanel)
            foreground = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setStroke(C.dp(context, 1), C.divider)
            }
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0
            )
        }
        addView(content)
        selectTab(0)
    }

    fun toggle() {
        isOpen = !isOpen
        val lp = content.layoutParams
        lp.height = if (isOpen) contentHeightPx else 0
        content.layoutParams = lp
        toggleButton.text = if (isOpen) "▼" else "▲"
    }

    fun setContent(view: View) {
        pluginView = view
        attachContent()
    }

    fun setKeysContent(view: View) {
        keysView = view
        attachContent()
    }

    fun selectTab(tab: Int) {
        currentTab = tab
        tabPlugins.setTextColor(if (tab == 0) C.accent else C.textSecond)
        tabKeys.setTextColor(if (tab == 1) C.accent else C.textSecond)
        attachContent()
    }

    private fun attachContent() {
        content.removeAllViews()
        val view = if (currentTab == 0) pluginView else keysView ?: pluginView
        view?.let {
            content.addView(it, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
    }

    fun isPanelOpen(): Boolean = isOpen
}