package com.studio.xmc.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.studio.xmc.C

/**
 * Sağ tarafta tam yükseklik panel.
 * Tabs: Plugins | Samples | Files
 */
class RightPanel(context: Context) : LinearLayout(context) {

    companion object {
        const val TAB_PLUGINS = 0
        const val TAB_SAMPLES = 1
        const val TAB_FILES = 2
    }

    private val panelWidthPx = C.dp(context, 280)
    private val tabHeightPx = C.dp(context, 34)

    private val tabRow: LinearLayout
    private val contentFrame: FrameLayout

    private val tabViews = mutableListOf<TextView>()
    private var selectedTab = TAB_PLUGINS
    private var isOpen = false

    /** Sekme değiştiğinde çağrılır */
    var onTabChanged: ((Int) -> Unit)? = null

    /** Sekme içerikleri — dışarıdan set edilir */
    private val tabContents = mutableMapOf<Int, View>()

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgPanel)

        layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)

        // ═══ SEKME ÇUBUĞU ═══
        tabRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(C.bgBar)
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, tabHeightPx
            )
        }

        addTab("PLUGINS", TAB_PLUGINS)
        addTab("SAMPLES", TAB_SAMPLES)
        addTab("FILES", TAB_FILES)

        addView(tabRow)

        // ═══ İÇERİK ═══
        contentFrame = FrameLayout(context).apply {
            setBackgroundColor(C.bgPanel)
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        addView(contentFrame)

        updateTabVisuals()
    }

    private fun addTab(name: String, index: Int) {
        val tab = TextView(context).apply {
            text = name
            setTextColor(C.textSecond)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, tabHeightPx, 1f)
            setOnClickListener { selectTab(index) }
        }
        tabViews.add(tab)
        tabRow.addView(tab)
    }

    fun selectTab(index: Int) {
        selectedTab = index
        updateTabVisuals()
        showTabContent(index)
        onTabChanged?.invoke(index)
    }

    private fun updateTabVisuals() {
        tabViews.forEachIndexed { i, tv ->
            tv.setTextColor(if (i == selectedTab) C.accent else C.textSecond)
            tv.background = if (i == selectedTab) {
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(C.bgPanel)
                }
            } else null
        }
    }

    private fun showTabContent(index: Int) {
        contentFrame.removeAllViews()
        val content = tabContents[index]
        if (content != null) {
            contentFrame.addView(content, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
    }

    /** Sekme içeriğini kaydet */
    fun setTabContent(index: Int, view: View) {
        tabContents[index] = view
        if (index == selectedTab) showTabContent(index)
    }

    /** Geriye uyumluluk: PLUGINS sekmesi içeriği */
    fun setContent(view: View) {
        setTabContent(TAB_PLUGINS, view)
    }

    /** Panel açık mı? */
    fun isPanelOpen(): Boolean = isOpen

    /** Aç/kapa */
    fun toggle() {
        isOpen = !isOpen
        val lp = layoutParams
        lp.width = if (isOpen) panelWidthPx else 0
        layoutParams = lp
    }

    fun open() {
        if (!isOpen) toggle()
    }

    fun close() {
        if (isOpen) toggle()
    }
}