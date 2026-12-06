package com.studio.xmc

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.*

class Transport(context: Context) : LinearLayout(context) {

    var onPlay: (() -> Unit)? = null
    var onStop: (() -> Unit)? = null
    var onRewind: (() -> Unit)? = null
    var onRecord: (() -> Unit)? = null
    var onLoopChanged: ((Boolean) -> Unit)? = null
    var onQuantizeChanged: ((Int) -> Unit)? = null
    var onUndo: (() -> Unit)? = null
    var onRedo: (() -> Unit)? = null
    var onMetronomeChanged: ((Boolean) -> Unit)? = null

    private val btnPlay: ImageButton
    private val btnStop: ImageButton
    private val btnRecord: ImageButton
    private val btnLoop: TextView
    private val btnMetronome: TextView
    var isMetronomeEnabled: Boolean = false
        private set
    private val etBpm: EditText
    private val spQuant: Spinner
    private var suppressQuantizeCallback = false
    private val tvPos: TextView
    var isLoopEnabled: Boolean = false
        private set
    private var lastStopClickAtMs = 0L

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(C.bgBar)
        setPadding(C.dp(context, 12), 0, C.dp(context, 12), 0)
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, C.dp(context, 56)
        )

        btnPlay = makeBtn(PlayIcon())
        btnStop = makeBtn(StopIcon()).apply {
            layoutParams = LayoutParams(C.dp(context, 44), C.dp(context, 44)).apply {
                marginStart = C.dp(context, 6)
            }
        }
        btnRecord = makeBtn(RecordIcon()).apply {
            layoutParams = LayoutParams(C.dp(context, 44), C.dp(context, 44)).apply {
                marginStart = C.dp(context, 6)
            }
        }
        btnLoop = TextView(context).apply {
            text = "↻"
            textSize = 21f
            gravity = Gravity.CENTER
            contentDescription = "Arrangement loop off"
            layoutParams = LayoutParams(C.dp(context, 36), C.dp(context, 36)).apply {
                marginStart = C.dp(context, 6)
            }
            background = roundRect(C.bgPanel, 6, C.divider, 1)
            setOnClickListener {
                isLoopEnabled = !isLoopEnabled
                contentDescription = if (isLoopEnabled) "Arrangement loop on" else "Arrangement loop off"
                setTextColor(if (isLoopEnabled) C.playGreen else C.textSecond)
                onLoopChanged?.invoke(isLoopEnabled)
            }
            setTextColor(C.textSecond)
        }

        btnMetronome = TextView(context).apply {
            text = "MET"
            setTextColor(C.textSecond)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            contentDescription = "Metronome off"
            layoutParams = LayoutParams(C.dp(context, 40), C.dp(context, 36)).apply {
                marginStart = C.dp(context, 6)
            }
            background = roundRect(C.bgPanel, 6, C.divider, 1)
            setOnClickListener {
                setMetronomeEnabled(!isMetronomeEnabled)
            }
        }

        addView(btnPlay)
        addView(btnStop)
        addView(btnRecord)
        addView(btnLoop)
        addView(btnMetronome)

        // ═══ UNDO / REDO ═══
        val btnUndo = TextView(context).apply {
            text = "↶"
            setTextColor(C.textPrimary)
            textSize = 18f
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(C.dp(context, 36), C.dp(context, 36)).apply {
                marginStart = C.dp(context, 6)
            }
            background = roundRect(C.bgPanel, 6, C.divider, 1)
            setOnClickListener { onUndo?.invoke() }
        }
        addView(btnUndo)

        val btnRedo = TextView(context).apply {
            text = "↷"
            setTextColor(C.textPrimary)
            textSize = 18f
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(C.dp(context, 36), C.dp(context, 36)).apply {
                marginStart = C.dp(context, 4)
            }
            background = roundRect(C.bgPanel, 6, C.divider, 1)
            setOnClickListener { onRedo?.invoke() }
        }
        addView(btnRedo)

        addView(divider())

        addView(label("BPM"))
        etBpm = EditText(context).apply {
            setText("120.0")
            setTextColor(C.textPrimary)
            textSize = 14f
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            filters = arrayOf(InputFilter.LengthFilter(6))
            background = roundRect(C.bgPanel, 6, C.divider, 1)
            layoutParams = LayoutParams(C.dp(context, 64), C.dp(context, 36)).apply {
                marginStart = C.dp(context, 6)
            }
            isSingleLine = true
            setPadding(0, 0, 0, 0)
        }
        addView(etBpm)

        addView(divider())
        addView(label("QUANT"))

        spQuant = Spinner(context).apply {
            background = roundRect(C.bgPanel, 6, C.divider, 1)
            layoutParams = LayoutParams(C.dp(context, 88), C.dp(context, 36)).apply {
                marginStart = C.dp(context, 6)
            }
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Off", "1/1", "1/2", "1/4", "1/8", "1/16", "1/32", "1/4T", "1/8T", "1/16T")
            )
            setSelection(3)
        }
        addView(spQuant)

        addView(Space(context).apply {
            layoutParams = LayoutParams(0, 1, 1f)
        })

        tvPos = TextView(context).apply {
            text = "001.1.000"
            setTextColor(C.textPrimary)
            textSize = 14f
            typeface = Typeface.MONOSPACE
        }
        addView(tvPos)

        btnPlay.setOnClickListener { onPlay?.invoke() }
        btnStop.setOnClickListener {
            onStop?.invoke()
            val now = SystemClock.uptimeMillis()
            if (now - lastStopClickAtMs <= ViewConfiguration.getDoubleTapTimeout()) {
                lastStopClickAtMs = 0L
                onRewind?.invoke()
            } else {
                lastStopClickAtMs = now
            }
        }
        btnRecord.setOnClickListener { onRecord?.invoke() }

        spQuant.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?, view: View?, position: Int, id: Long
            ) {
                if (!suppressQuantizeCallback) onQuantizeChanged?.invoke(getQuantizeStep())
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    fun getBpm(): Float =
        etBpm.text.toString().toFloatOrNull() ?: 120f

    fun setBpm(bpm: Float) {
        etBpm.setText(String.format(java.util.Locale.US, "%.1f", bpm))
    }

    private var lastPosText = ""
    private var posUpdatePending = false
    private val posUpdater = Runnable {
        posUpdatePending = false
        if (tvPos.text.toString() != lastPosText) tvPos.text = lastPosText
    }

    fun setPosition(bars: Float) {
        val safe = bars.coerceAtLeast(0f)
        val bar = safe.toInt() + 1
        val beatF = (safe - safe.toInt()) * 4f
        val beat = beatF.toInt() + 1
        val tick = ((beatF - beatF.toInt()) * 100f).toInt()
        lastPosText = String.format(java.util.Locale.US, "%03d.%d.%03d", bar, beat, tick)
        // metin her 5ms'de değişiyor; setText'i ~33Hz'e indirip layout yükünü azalt
        if (!posUpdatePending) {
            posUpdatePending = true
            postDelayed(posUpdater, 30)
        }
    }

    fun setLoopEnabled(enabled: Boolean) {
        if (isLoopEnabled == enabled) return
        isLoopEnabled = enabled
        btnLoop.contentDescription = if (enabled) "Arrangement loop on" else "Arrangement loop off"
        btnLoop.setTextColor(if (enabled) C.playGreen else C.textSecond)
        onLoopChanged?.invoke(enabled)
    }

    fun setMetronomeEnabled(enabled: Boolean) {
        if (isMetronomeEnabled == enabled) return
        isMetronomeEnabled = enabled
        btnMetronome.contentDescription = if (enabled) "Metronome on" else "Metronome off"
        btnMetronome.setTextColor(if (enabled) C.playGreen else C.textSecond)
        btnMetronome.background = if (enabled)
            roundRect(C.playGreen, 6) else roundRect(C.bgPanel, 6, C.divider, 1)
        onMetronomeChanged?.invoke(enabled)
    }

    /** Kayıt sürerken record tuşunu kırmızı gösterir. */
    fun setRecordingActive(active: Boolean) {
        btnRecord.background = if (active) roundRect(C.recordRed, 8) else roundRect(C.btnBg, 8)
    }

    fun getQuantizeStep(): Int {
        return when (spQuant.selectedItemPosition) {
            0 -> 0
            1 -> 16
            2 -> 8
            3 -> 4
            4 -> 2
            5 -> 1
            6 -> 1
            7 -> 6
            8 -> 3
            9 -> 1
            else -> 1
        }
    }

    fun getQuantizeSelection(): Int = spQuant.selectedItemPosition

    fun getQuantizeGridStep(): Float {
        return when (spQuant.selectedItemPosition) {
            0 -> 0f
            1 -> 16f
            2 -> 8f
            3 -> 4f
            4 -> 2f
            5 -> 1f
            6 -> 0.5f
            7 -> 16f / 6f
            8 -> 16f / 12f
            else -> 16f / 24f
        }
    }

    fun setQuantizeStep(step: Int) {
        val position = when (step) {
            0 -> 0
            16 -> 1
            8 -> 2
            4 -> 3
            2 -> 4
            1 -> 5
            6 -> 7
            3 -> 8
            else -> 9
        }
        setQuantizeSelection(position)
    }

    fun setQuantizeSelection(position: Int) {
        suppressQuantizeCallback = true
        spQuant.setSelection(position.coerceIn(0, 9))
        suppressQuantizeCallback = false
    }

    private fun makeBtn(icon: Drawable): ImageButton = ImageButton(context).apply {
        val s = C.dp(context, 44)
        layoutParams = LayoutParams(s, s)
        background = roundRect(C.btnBg, 8)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageDrawable(icon)
    }

    private fun divider(): View = View(context).apply {
        setBackgroundColor(C.divider)
        layoutParams = LayoutParams(C.dp(context, 1), C.dp(context, 28)).apply {
            marginStart = C.dp(context, 14)
            marginEnd = C.dp(context, 14)
        }
    }

    private fun label(text: String): TextView = TextView(context).apply {
        this.text = text
        setTextColor(C.textSecond)
        textSize = 11f
    }

    private fun roundRect(fill: Int, radiusDp: Int, stroke: Int = Color.TRANSPARENT, sw: Int = 0) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fill)
            cornerRadius = C.dp(context, radiusDp).toFloat()
            if (sw > 0) setStroke(C.dp(context, sw), stroke)
        }
}

class PlayIcon : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.playGreen; style = Paint.Style.FILL
    }
    private val path = Path()
    override fun draw(canvas: Canvas) {
        val b = bounds; val w = b.width().toFloat(); val h = b.height().toFloat()
        path.reset()
        path.moveTo(w * 0.28f, h * 0.18f)
        path.lineTo(w * 0.28f, h * 0.82f)
        path.lineTo(w * 0.80f, h * 0.50f)
        path.close()
        canvas.drawPath(path, paint)
    }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}

class StopIcon : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.stopGray; style = Paint.Style.FILL
    }
    override fun draw(canvas: Canvas) {
        val b = bounds; val w = b.width().toFloat(); val h = b.height().toFloat()
        val s = minOf(w, h) * 0.55f
        val l = (w - s) / 2f; val t = (h - s) / 2f; val r = s * 0.15f
        canvas.drawRoundRect(RectF(l, t, l + s, t + s), r, r, paint)
    }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}

class RecordIcon : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.recordRed; style = Paint.Style.FILL
    }
    override fun draw(canvas: Canvas) {
        val b = bounds; val w = b.width().toFloat(); val h = b.height().toFloat()
        val r = minOf(w, h) * 0.30f
        canvas.drawCircle(w / 2f, h / 2f, r, paint)
    }
    override fun setAlpha(a: Int) { paint.alpha = a }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
}