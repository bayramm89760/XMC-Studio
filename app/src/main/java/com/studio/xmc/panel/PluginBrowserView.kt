package com.studio.xmc.panel

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.EditText
import com.studio.xmc.C
import com.studio.xmc.TrackManager
import com.studio.xmc.plugin.PluginCategory
import com.studio.xmc.plugin.PluginInfo
import com.studio.xmc.plugin.PluginRegistry
import com.studio.xmc.plugin.host.AapScanner

class PluginBrowserView(
    context: Context,
    private val trackManager: TrackManager,
    private val onInstrumentChanged: (channelId: Int, instrumentId: String) -> Unit,
    private val onEffectChanged: (channelId: Int, effectId: String, enabled: Boolean) -> Unit,
    private val onAapPluginClicked: ((AapScanner.AapPluginInfo) -> Unit)? = null,
    private val onAapEffectClicked: ((AapScanner.AapPluginInfo) -> Unit)? = null
) : LinearLayout(context) {

    private enum class Tab { INSTRUMENT, EFFECT, AAP }
    private var currentTab: Tab = Tab.INSTRUMENT

    private lateinit var categoryList: LinearLayout
    private lateinit var pluginList: LinearLayout

    private var aapPlugins: List<AapScanner.AapPluginInfo> = emptyList()
    private var searchQuery = ""

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgPanel)

        val libraryRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        val leftCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(C.dp(context, 110), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        leftCol.addView(TextView(context).apply {
            text = "CATEGORY"
            setTextColor(C.textSecond)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(C.dp(context, 8), C.dp(context, 4), 0, C.dp(context, 8))
        })
        categoryList = LinearLayout(context).apply { orientation = VERTICAL }
        leftCol.addView(categoryList)
        libraryRow.addView(leftCol)

        libraryRow.addView(View(context).apply {
            setBackgroundColor(C.divider)
            layoutParams = LayoutParams(C.dp(context, 1), ViewGroup.LayoutParams.MATCH_PARENT)
        })

        val rightCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val search = EditText(context).apply {
            hint = "Search plugins"
            setTextColor(C.textPrimary)
            setHintTextColor(C.textSecond)
            textSize = 12f
            setSingleLine(true)
            setPadding(C.dp(context, 10), 0, C.dp(context, 10), 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 5).toFloat()
                setStroke(C.dp(context, 1), C.divider)
            }
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 38)).apply {
                setMargins(C.dp(context, 8), C.dp(context, 4), C.dp(context, 8), C.dp(context, 6))
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchQuery = s?.toString()?.trim().orEmpty()
                    buildPluginList()
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
        }
        rightCol.addView(search)
        val listScroll = ScrollView(context).apply {
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        pluginList = LinearLayout(context).apply { orientation = VERTICAL }
        listScroll.addView(pluginList)
        rightCol.addView(listScroll)
        libraryRow.addView(rightCol)

        addView(libraryRow)
        buildCategories()
        buildPluginList()
    }

    fun refreshAap() {
        aapPlugins = AapScanner.scanAapPlugins(context)
        if (currentTab == Tab.AAP || currentTab == Tab.EFFECT) buildPluginList()
    }

    private fun buildCategories() {
        categoryList.removeAllViews()
        categoryList.addView(makeCategoryButton("Instruments", Tab.INSTRUMENT))
        categoryList.addView(makeCategoryButton("Effects", Tab.EFFECT))
        categoryList.addView(makeCategoryButton("AAP", Tab.AAP))
    }

    private fun makeCategoryButton(name: String, tab: Tab): View {
        val isSelected = tab == currentTab
        return TextView(context).apply {
            text = name
            setTextColor(if (isSelected) C.textPrimary else C.textSecond)
            textSize = 12f
            typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setPadding(C.dp(context, 8), C.dp(context, 8), C.dp(context, 8), C.dp(context, 8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(if (isSelected) C.btnBg else Color.TRANSPARENT)
                cornerRadius = C.dp(context, 4).toFloat()
            }
            setOnClickListener {
                currentTab = tab
                if (tab == Tab.AAP || tab == Tab.EFFECT) aapPlugins = AapScanner.scanAapPlugins(context)

                buildCategories()
                buildPluginList()
            }
        }
    }

    private fun buildPluginList() {
        pluginList.removeAllViews()
        when (currentTab) {
            Tab.INSTRUMENT -> {
                val plugins = PluginRegistry.getByCategory(PluginCategory.INSTRUMENT)
                    .filter { matchesSearch(it.name, it.vendor, it.description) }
                if (plugins.isEmpty()) pluginList.addView(makeEmptyMessage("No stock instruments."))
                else plugins.forEach { pluginList.addView(makeStockPluginRow(it)) }
            }
            Tab.EFFECT -> {
                val plugins = PluginRegistry.getByCategory(PluginCategory.EFFECT)
                    .filter { matchesSearch(it.name, it.vendor, it.description) }
                if (plugins.isEmpty()) pluginList.addView(makeEmptyMessage("No stock effects."))
                else plugins.forEach { pluginList.addView(makeStockPluginRow(it)) }
                val aapEffects = aapPlugins.filter {
                    it.pluginInfo.category.equals("Effect", ignoreCase = true)
                        && matchesSearch(it.pluginInfo.displayName, it.appName, it.packageName)
                }
                if (aapEffects.isNotEmpty()) {
                    pluginList.addView(makeAapSectionLabel("AAP EFFECTS · ADD TO CHANNEL"))
                    aapEffects.forEach { pluginList.addView(makeAapPluginRow(it, true)) }
                }
            }
            Tab.AAP -> {
                val visiblePlugins = aapPlugins.filter {
                    matchesSearch(it.pluginInfo.displayName, it.appName, it.packageName, it.pluginInfo.category.orEmpty())
                }
                if (visiblePlugins.isEmpty()) {
                    val message = if (aapPlugins.isEmpty()) {
                        "No AAP plugins found.\nInstall an AAP plugin APK (e.g., Sinfonion)."
                    } else {
                        "No plugins match this search."
                    }
                    pluginList.addView(makeEmptyMessage(message))
                } else {
                    val instruments = visiblePlugins.filter { isAapInstrument(it) }
                    val effects = visiblePlugins.filter { it.pluginInfo.category.equals("Effect", ignoreCase = true) }
                    val other = visiblePlugins.filter { !isAapInstrument(it) && it !in effects }
                    if (instruments.isNotEmpty()) {
                        pluginList.addView(makeAapSectionLabel("AAP INSTRUMENTS"))
                        instruments.forEach { pluginList.addView(makeAapPluginRow(it, true)) }
                    }
                    if (other.isNotEmpty()) {
                        pluginList.addView(makeAapSectionLabel("UNCATEGORIZED AAP"))
                        other.forEach { pluginList.addView(makeAapPluginRow(it, false)) }
                    }
                    if (effects.isNotEmpty())
                        pluginList.addView(makeAapSectionLabel("AAP EFFECTS"))
                    effects.forEach { pluginList.addView(makeAapPluginRow(it, true)) }
                }
            }
        }
    }

    private fun matchesSearch(vararg values: String): Boolean =
        searchQuery.isBlank() || values.any { it.contains(searchQuery, ignoreCase = true) }

    private fun makeStockPluginRow(plugin: PluginInfo): View {
        val row = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(C.dp(context, 12), C.dp(context, 8), C.dp(context, 12), C.dp(context, 8))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = C.dp(context, 4) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 6).toFloat()
                setStroke(C.dp(context, 1), C.divider)
            }
            setOnClickListener { addStockToSelectedTrack(plugin) }
        }
        val nameRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        nameRow.addView(TextView(context).apply { text = plugin.name; setTextColor(C.textPrimary); textSize = 12f; typeface = Typeface.DEFAULT_BOLD; layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        nameRow.addView(TextView(context).apply { text = "STOCK"; setTextColor(C.accent); textSize = 9f; typeface = Typeface.DEFAULT_BOLD; setPadding(C.dp(context, 6), C.dp(context, 2), C.dp(context, 6), C.dp(context, 2)); background = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; setColor(C.bgPanel); cornerRadius = C.dp(context, 3).toFloat() } })
        nameRow.addView(TextView(context).apply {
            text = "ADD"
            setTextColor(C.playGreen)
            textSize = 9f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(C.dp(context, 7), C.dp(context, 3), C.dp(context, 7), C.dp(context, 3))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = C.dp(context, 8)
            }
        })
        row.addView(nameRow)
        row.addView(TextView(context).apply { text = "${plugin.vendor} · ${plugin.description}"; setTextColor(C.textSecond); textSize = 10f; setPadding(0, C.dp(context, 2), 0, 0) })
        return row
    }

    // ✅ YENİ: AAP Plugin Satırı
    private fun isAapInstrument(plugin: AapScanner.AapPluginInfo): Boolean =
        plugin.pluginInfo.category.equals("Instrument", ignoreCase = true)

    private fun makeAapSectionLabel(title: String) = TextView(context).apply {
        text = title
        setTextColor(C.textSecond)
        textSize = 9f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(C.dp(context, 12), C.dp(context, 10), C.dp(context, 12), C.dp(context, 4))
    }

    private fun makeAapPluginRow(plugin: AapScanner.AapPluginInfo, assignable: Boolean): View {
        val row = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(C.dp(context, 12), C.dp(context, 8), C.dp(context, 12), C.dp(context, 8))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = C.dp(context, 4) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 4).toFloat()
                setStroke(C.dp(context, 1), Color.parseColor("#FF9800")) // Turuncu AAP için
            }
            alpha = if (assignable) 1f else 0.65f
            setOnClickListener {
                if (assignable) {
                    when {
                        isAapInstrument(plugin) -> onAapPluginClicked?.invoke(plugin)
                        plugin.pluginInfo.category.equals("Effect", ignoreCase = true) ->
                            onAapEffectClicked?.invoke(plugin)
                    }
                } else {
                    Toast.makeText(context, "This AAP plugin category is not supported on channels.", Toast.LENGTH_LONG).show()
                }
            }
        }

        val nameRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        nameRow.addView(TextView(context).apply {
            text = plugin.pluginInfo.displayName
            setTextColor(C.textPrimary)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        nameRow.addView(TextView(context).apply {
            text = "AAP"
            setTextColor(Color.parseColor("#FF9800"))
            textSize = 9f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(C.dp(context, 6), C.dp(context, 2), C.dp(context, 6), C.dp(context, 2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgPanel)
                cornerRadius = C.dp(context, 3).toFloat()
                setStroke(C.dp(context, 1), Color.parseColor("#FF9800"))
            }
        })
        row.addView(nameRow)
        row.addView(TextView(context).apply {
            text = "${plugin.appName} · ${plugin.pluginInfo.category ?: "AAP"}"
            setTextColor(C.textSecond)
            textSize = 10f
            setPadding(0, C.dp(context, 2), 0, 0)
        })
        row.addView(TextView(context).apply {
            text = plugin.packageName
            setTextColor(C.textSecond)
            textSize = 10f
            setPadding(0, C.dp(context, 2), 0, 0)
        })
        return row
    }

    private fun makeEmptyMessage(message: String): View {
        return TextView(context).apply {
            text = message
            setTextColor(C.textSecond)
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(C.dp(context, 20), C.dp(context, 40), C.dp(context, 20), C.dp(context, 20))
        }

    }

    private fun addStockToSelectedTrack(plugin: PluginInfo) {
        val trackId = trackManager.selectedTrackId
        if (trackId < 0) {
            Toast.makeText(context, "Select a channel first", Toast.LENGTH_SHORT).show()
            return
        }
        val channelIdx = trackManager.tracks.indexOfFirst { it.id == trackId }
        if (plugin.category == PluginCategory.INSTRUMENT &&
            trackManager.getTrack(trackId)?.isAudioTrack == true) {
            Toast.makeText(context, "Audio tracks can't have instruments — effects only", Toast.LENGTH_SHORT).show()
            return
        }
        if (plugin.category == PluginCategory.EFFECT &&
            trackManager.getEffectPlugins(trackId).any { it.pluginInfo.id == plugin.id }) {
            Toast.makeText(context, "${plugin.name} is already on this channel", Toast.LENGTH_SHORT).show()
            return
        }
        if (channelIdx >= 0) {
            trackManager.addPluginToTrack(trackId, plugin)
            when (plugin.category) {
                PluginCategory.INSTRUMENT -> onInstrumentChanged(channelIdx, plugin.id)
                PluginCategory.EFFECT -> onEffectChanged(channelIdx, plugin.id, true)
                else -> {}
            }
            Toast.makeText(context, "${plugin.name} → CH ${channelIdx + 1}", Toast.LENGTH_SHORT).show()
        }
    }
}