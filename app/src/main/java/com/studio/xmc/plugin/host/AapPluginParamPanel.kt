package com.studio.xmc.plugin.host

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import org.androidaudioplugin.ParameterInformation
import org.androidaudioplugin.PluginInformation
import org.androidaudioplugin.hosting.InstanceState
import org.androidaudioplugin.hosting.NativeRemotePluginInstance
import org.androidaudioplugin.hosting.UmpHelper
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Host tarafında çizilen AAP parametre yüzeyi (preset + jenerik kontroller).
 * Cross-process gömülü UI (SurfaceControlViewHost) API 30 gerektirdiği için
 * Android 10'da tek başına dialog olarak, Android 11+'da gömülü plugin
 * UI'ının altında birleşik panelin parçası olarak kullanılır.
 */
class AapParamPanelContent(
    private val activity: Activity,
    private val instance: NativeRemotePluginInstance
) {
    private val umpBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder())
    private var detached = false

    private val textDim = Color.rgb(170, 170, 178)

    val view: View = buildContent()

    fun detach() {
        detached = true
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private fun buildContent(): View {
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }

        if (!isInstanceAlive()) {
            content.addView(TextView(activity).apply {
                text = "Plugin instance is no longer available."
                setTextColor(textDim)
            })
        } else {
            buildPresetRow()?.let(content::addView)
            val paramCount = runCatching { instance.getParameterCount() }.getOrDefault(0)
            if (paramCount == 0) {
                content.addView(TextView(activity).apply {
                    text = "This plugin does not expose editable parameters."
                    setTextColor(textDim)
                })
            }
            for (index in 0 until paramCount) {
                val info = runCatching { instance.getParameter(index) }.getOrNull() ?: continue
                content.addView(
                    if (info.enumerations.isNotEmpty()) buildEnumRow(index, info)
                    else buildSliderRow(index, info)
                )
            }
        }

        return ScrollView(activity).apply {
            addView(content)
        }
    }

    private fun buildPresetRow(): View? {
        val presetCount = runCatching { instance.getPresetCount() }.getOrDefault(0)
        if (presetCount <= 0) return null
        val names = (0 until presetCount).map { index ->
            runCatching { instance.getPresetName(index) }.getOrNull() ?: "Preset ${index + 1}"
        }
        return rowShell("Preset").apply {
            addView(Spinner(activity).apply {
                adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, names)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                        if (!isInstanceAlive()) return
                        runCatching { instance.setCurrentPresetIndex(position) }
                    }
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                }
            })
        }
    }

    private fun buildSliderRow(parameterIndex: Int, info: ParameterInformation): View {
        val lo = info.minimumValue
        val hi = info.maximumValue
        val current = runCatching { instance.getParameterValue(parameterIndex) }.getOrDefault(info.defaultValue)
        val valueLabel = TextView(activity).apply {
            setTextColor(textDim)
            textSize = 11f
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT)
            text = formatValue(current)
        }
        val seek = SeekBar(activity).apply {
            max = 1000
            progress = normalize(current, lo, hi)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val value = lo + (hi - lo) * (progress / 1000.0)
                    valueLabel.text = formatValue(value)
                    sendParameter(info, value)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        return rowShell(info.name).apply {
            addView(valueLabel)
            addView(seek)
        }
    }

    private fun buildEnumRow(parameterIndex: Int, info: ParameterInformation): View {
        val enums = info.enumerations
        val current = runCatching { instance.getParameterValue(parameterIndex) }.getOrDefault(info.defaultValue)
        val selected = enums.indexOfFirst { kotlin.math.abs(it.value - current) < 1e-9 }
            .let { if (it >= 0) it else enums.indices.minByOrNull { kotlin.math.abs(enums[it].value - current) } ?: 0 }
        return rowShell(info.name).apply {
            addView(Spinner(activity).apply {
                adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, enums.map { it.name })
                setSelection(selected)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                        sendParameter(info, enums[position].value)
                    }
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                }
            })
        }
    }

    private fun rowShell(label: String) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(3), 0, dp(3))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        addView(TextView(activity).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 12f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(dp(140), ViewGroup.LayoutParams.WRAP_CONTENT)
        })
    }

    private fun sendParameter(info: ParameterInformation, value: Double) {
        if (!isInstanceAlive()) return
        runCatching {
            val ump = UmpHelper.aapUmpSysex8ParameterPlain(
                info.id.toUInt(), info.minimumValue, info.maximumValue, value
            )
            umpBuffer.clear()
            umpBuffer.asIntBuffer().put(ump.toIntArray())
            instance.addEventUmpInput(umpBuffer, ump.size * 4)
        }
    }

    private fun isInstanceAlive(): Boolean {
        if (detached) return false
        val state = runCatching { instance.state }.getOrNull() ?: return false
        return state != InstanceState.DESTROYED && state != InstanceState.ERROR
    }

    private fun normalize(value: Double, min: Double, max: Double): Int {
        if (max <= min) return 0
        return (((value - min) / (max - min)) * 1000).toInt().coerceIn(0, 1000)
    }

    private fun formatValue(value: Double): String =
        if (kotlin.math.abs(value) >= 100) "%.0f".format(value) else "%.2f".format(value)
}

/**
 * Centered parameter dialog used when embedded AAP surfaces are unavailable.
 */
class AapPluginParamPanel(
    private val activity: Activity,
    private val plugin: PluginInformation,
    instance: NativeRemotePluginInstance,
    private val onClose: () -> Unit
) : AutoCloseable {

    private val dialog = Dialog(activity, com.studio.xmc.R.style.AapBottomPanelDialog)
    private val content = AapParamPanelContent(activity, instance)
    private var closed = false
    private var panelWidth = 0
    private var panelHeight = 0

    private val bgDark = Color.rgb(26, 26, 29)
    private val bgBar = Color.rgb(42, 42, 46)
    private val border = Color.rgb(72, 72, 82)

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    init {
        val root = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(bgDark)
                setStroke(dp(1), border)
            }
            clipToOutline = true
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        body.addView(buildTitleBar())

        content.view.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        )
        body.addView(content.view)
        root.addView(body, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val metrics = activity.resources.displayMetrics
        panelWidth = minOf((metrics.widthPixels * 0.9f).toInt(), dp(760))
        panelHeight = minOf((metrics.heightPixels * 0.76f).toInt(), dp(760))

        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(panelWidth, panelHeight)
            setGravity(Gravity.CENTER)
            setDimAmount(0.42f)
            clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        dialog.setOnDismissListener {
            if (!closed) {
                closed = true
                content.detach()
                onClose()
            }
        }
    }

    private fun buildTitleBar(): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(8), 0)
        setBackgroundColor(bgBar)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(52)
        )
        val title = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            addView(TextView(activity).apply {
                text = plugin.displayName
                setTextColor(Color.WHITE)
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
            })
            addView(TextView(activity).apply {
                text = "AAP  \u00B7  PARAMETERS"
                setTextColor(Color.rgb(155, 155, 165))
                textSize = 9f
                letterSpacing = 0.08f
            })
        }
        addView(title)
        addView(TextView(activity).apply {
            text = "\u2715"
            setTextColor(Color.rgb(220, 220, 225))
            textSize = 18f
            gravity = Gravity.CENTER
            contentDescription = "Close plugin parameters"
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Color.argb(45, 255, 255, 255)),
                null,
                null
            )
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { close() }
        })
    }

    fun show() {
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(panelWidth, panelHeight)
            setGravity(Gravity.CENTER)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        content.detach()
        runCatching { dialog.dismiss() }
        onClose()
    }
}
