package com.studio.xmc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.studio.xmc.audio.AudioEngine
import com.studio.xmc.panel.MiniKnobView
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Audio clip sample editor shown in the bottom-panel EDIT tab.
 * Pitch, fine tune, time stretch, fades, and gain changes are applied to
 * the clip model and native engine immediately.
 */
class SampleEditorView(context: Context) : LinearLayout(context) {

    // Bağlantılar MainActivity tarafından verilir
    var clipProvider: () -> TrackManager.Clip? = { null }
    var channelProvider: () -> Int = { -1 }
    var audioEngine: AudioEngine? = null
    var onChanged: () -> Unit = {}
    var onClose: (() -> Unit)? = null

    private lateinit var titleLabel: TextView
    private lateinit var waveform: WaveformView
    private val rows = mutableListOf<Row>()

    private inner class Row(
        val label: String,
        val min: Int, val max: Int,
        val toValue: (Int) -> Float,
        val toProgress: (Float) -> Int,
        val format: (Float) -> String,
        val apply: (TrackManager.Clip, Float) -> Unit,
        val engineParam: Int,          // -1 = engine'e gönderme (sadece model)
        val engineScale: Float = 1f    // model değeri → engine değeri çarpanı
    ) {
        lateinit var valueLabel: TextView
        lateinit var knob: MiniKnobView
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgPanel)
        setPadding(C.dp(context, 10), C.dp(context, 8), C.dp(context, 10), C.dp(context, 8))

        // Başlık + kapat
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleLabel = TextView(context).apply {
            text = "SAMPLE EDITOR"
            setTextColor(C.textSecond)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.1f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(titleLabel)
        header.addView(TextView(context).apply {
            text = "✕"
            setTextColor(C.textSecond)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(C.dp(context, 10), 0, C.dp(context, 4), 0)
            setOnClickListener { onClose?.invoke() }
        })
        addView(header)

        // Wavetable
        waveform = WaveformView(context)
        addView(waveform, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 80)
        ).apply { topMargin = C.dp(context, 4); bottomMargin = C.dp(context, 2) })

        addRow(Row("PITCH", -120, 120, { it / 10f }, { (it * 10f).roundToInt() },
            { fmt(it, 1) + " st" },
            { c, v -> c.pitchSemitones = v }, 1))
        addRow(Row("FINE", -100, 100, { it.toFloat() }, { it.roundToInt() },
            { "${it.roundToInt()} ct" },
            { c, v -> c.fineTuneCents = v }, 2))
        addRow(Row("T-STRETCH", 25, 400, { it / 100f }, { (it * 100f).roundToInt() },
            { fmt(it, 2) + "x" },
            { c, v -> c.timeStretch = v.coerceAtLeast(0.1f) }, 3))
        addRow(Row("GAIN", 0, 150, { it / 100f }, { (it * 100f).roundToInt() },
            { fmt(it, 2) },
            { c, v -> c.audioGain = v }, 0))
        addRow(Row("FADE IN", 0, 500, { it / 100f }, { (it * 100f).roundToInt() },
            { fmt(it, 2) + "s" },
            { c, v -> c.fadeInBars = secondsToBars(v) }, 4))
        addRow(Row("FADE OUT", 0, 500, { it / 100f }, { (it * 100f).roundToInt() },
            { fmt(it, 2) + "s" },
            { c, v -> c.fadeOutBars = secondsToBars(v) }, 5))
    }

    private fun fmt(v: Float, digits: Int): String =
        String.format(Locale.US, "%.${digits}f", v)

    private var bpmProvider: () -> Float = { 120f }
    fun setBpmProvider(p: () -> Float) { bpmProvider = p }

    private fun secondsToBars(sec: Float): Float {
        val bpm = bpmProvider().coerceAtLeast(20f)
        return sec * bpm / 240f
    }
    private fun barsToSeconds(bars: Float): Float {
        val bpm = bpmProvider().coerceAtLeast(20f)
        return bars * 240f / bpm
    }

    private fun addRow(row: Row) {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, C.dp(context, 8), 0, C.dp(context, 8))
        }
        container.addView(TextView(context).apply {
            text = row.label
            setTextColor(C.textPrimary)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(C.dp(context, 72), ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        val knob = MiniKnobView(context, knobCb@{ norm ->
            val clip = clipProvider() ?: return@knobCb
            val progress = row.min + (norm * (row.max - row.min)).roundToInt()
            val value = row.toValue(progress)
            row.apply(clip, value)
            row.valueLabel.text = row.format(value)
            waveform.invalidate()
            val ch = channelProvider()
            if (ch >= 0) {
                // Tüm satırlarda `value` engine'in beklediği birimde
                // (fade satırları saniye üretir, engine de saniye ister)
                audioEngine?.setAudioClipParam(ch, clip.id, row.engineParam, value)
            }
            onChanged()
        }).apply {
            layoutParams = LinearLayout.LayoutParams(C.dp(context, 48), C.dp(context, 48))
        }
        row.knob = knob
        container.addView(knob)
        val vl = TextView(context).apply {
            setTextColor(C.accent)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(C.dp(context, 8), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(C.dp(context, 52), ViewGroup.LayoutParams.WRAP_CONTENT)
            gravity = Gravity.END
        }
        row.valueLabel = vl
        container.addView(vl)
        addView(container)
        rows.add(row)
    }

    /** Mevcut clip'in değerlerini kontrollere yansıtır. */
    fun bind() {
        waveform.invalidate()
        val clip = clipProvider() ?: run {
            titleLabel.text = "SAMPLE EDITOR — no clip selected"
            return
        }
        titleLabel.text = "SAMPLE EDITOR — ${clip.name}"
        rows.forEach { row ->
            val raw = when (row.engineParam) {
                1 -> clip.pitchSemitones
                2 -> clip.fineTuneCents
                3 -> clip.timeStretch
                0 -> clip.audioGain
                4 -> barsToSeconds(clip.fadeInBars)
                5 -> barsToSeconds(clip.fadeOutBars)
                else -> 0f
            }
            val progress = row.toProgress(raw).coerceIn(row.min, row.max)
            row.knob.value = (progress - row.min).toFloat() / (row.max - row.min)
            row.valueLabel.text = row.format(raw)
        }
    }

    /** Clip'in audioPeaks verisini wavetable olarak çizer. */
    private inner class WaveformView(context: Context) : View(context) {

        private val paintBg = Paint().apply { color = Color.parseColor("#0B0B0F") }
        private val paintWave = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = C.accent; strokeWidth = 1.5f
        }
        private val paintCenter = Paint().apply {
            color = Color.parseColor("#3A3A44"); strokeWidth = 1f
        }
        private val paintFade = Paint().apply { color = Color.parseColor("#AA000000") }

        init {
            setWillNotDraw(false)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#14141A"))
                cornerRadius = C.dp(context, 4).toFloat()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawRect(0f, 0f, w, h, paintBg)
            val mid = h / 2f
            canvas.drawLine(0f, mid, w, mid, paintCenter)

            val clip = clipProvider()
            val peaks = clip?.audioPeaks
            if (peaks == null || peaks.size < 4) {
                canvas.drawText("no waveform", w / 2f - 40f, mid + 4f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.textSecond; textSize = 22f })
                return
            }
            // Timestretch: hız çarpanı kadar dalga formunu yatayda sıkıştır/genişlet
            val stretch = (clip?.timeStretch ?: 1f).coerceAtLeast(0.1f)
            val drawW = w / stretch
            val x0 = (w - drawW) / 2f
            val buckets = peaks.size / 2
            val maxAmp = h * 0.44f
            for (i in 0 until buckets) {
                val minV = peaks[i * 2]
                val maxV = peaks[i * 2 + 1]
                val x = x0 + (i + 0.5f) * drawW / buckets
                val yTop = mid - maxV * maxAmp
                val yBot = mid - minV * maxAmp
                canvas.drawLine(x, yTop, x, yBot.coerceAtLeast(yTop + 1f), paintWave)
            }
            // Fade in/out bölgelerini karart
            if (clip != null && clip.lengthBars > 0f) {
                val fi = (clip.fadeInBars / clip.lengthBars).coerceIn(0f, 1f) * drawW
                val fo = (clip.fadeOutBars / clip.lengthBars).coerceIn(0f, 1f) * drawW
                if (fi > 0f) canvas.drawRect(x0, 0f, x0 + fi, h, paintFade)
                if (fo > 0f) canvas.drawRect(x0 + drawW - fo, 0f, x0 + drawW, h, paintFade)
            }
        }
    }
}
