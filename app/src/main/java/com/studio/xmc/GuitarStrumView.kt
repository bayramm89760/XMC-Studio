package com.studio.xmc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * GarageBand tarzı gitar görünümü.
 * - STRUM modu: parmakları perdeye bas, tellere dikey swipe ile akor çal.
 * - GLIDE modu: perdeye dokun-sürükle, nota parmakla birlikte kayar (glissando).
 */
class GuitarStrumView(context: Context) : LinearLayout(context) {

    companion object {
        private const val MODE_STRUM = 0
        private const val MODE_GLIDE = 1
    }

    /** Strum çalındığında çağrılır. notes: strum sırasına göre MIDI notaları. */
    var onStrum: ((List<Int>) -> Unit)? = null
    /** Glide modunda nota basılı/çekildiğinde çağrılır. */
    var onNoteOn: ((Int) -> Unit)? = null
    var onNoteOff: ((Int) -> Unit)? = null

    // Standart akort: low E2 A2 D3 G3 B3 e4
    private val openMidi = intArrayOf(40, 45, 50, 55, 59, 64)
    private val fretCount = 12

    private var mode = MODE_STRUM
    private lateinit var fretboard: FretboardView
    private lateinit var strumBtn: TextView
    private lateinit var glideBtn: TextView
    private lateinit var noteDisplay: TextView

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgDark)

        // ─── Mod barı ───
        val modeBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(C.dp(context, 8), C.dp(context, 4), C.dp(context, 8), C.dp(context, 4))
        }
        fun modeBtn(label: String) = TextView(context).apply {
            text = label
            textSize = 10f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setPadding(C.dp(context, 16), 0, C.dp(context, 16), 0)
            layoutParams = LayoutParams(C.dp(context, 72), C.dp(context, 24)).apply {
                marginEnd = C.dp(context, 6)
            }
        }
        strumBtn = modeBtn("STRUM")
        glideBtn = modeBtn("GLIDE")
        strumBtn.setOnClickListener { setMode(MODE_STRUM) }
        glideBtn.setOnClickListener { setMode(MODE_GLIDE) }
        modeBar.addView(strumBtn)
        modeBar.addView(glideBtn)
        addView(modeBar)

        // ─── Nota göstergesi ───
        noteDisplay = TextView(context).apply {
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(C.textSecond)
            gravity = android.view.Gravity.CENTER
            setPadding(0, C.dp(context, 2), 0, C.dp(context, 2))
        }
        addView(noteDisplay, LayoutParams(LayoutParams.MATCH_PARENT, C.dp(context, 22)))

        // ─── Perde tahtası ───
        fretboard = FretboardView(context)
        fretboard.onStateChanged = { refreshNoteDisplay() }
        addView(fretboard, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        setMode(MODE_STRUM)
    }

    private fun setMode(newMode: Int) {
        mode = newMode
        strumBtn.setTextColor(if (mode == MODE_STRUM) C.bgDark else C.textSecond)
        strumBtn.setBackgroundColor(if (mode == MODE_STRUM) C.accent else C.bgPanel)
        glideBtn.setTextColor(if (mode == MODE_GLIDE) C.bgDark else C.textSecond)
        glideBtn.setBackgroundColor(if (mode == MODE_GLIDE) C.accent else C.bgPanel)
        fretboard.mode = mode
        fretboard.invalidate()
        refreshNoteDisplay()
    }

    private fun noteFor(stringIndex: Int, fret: Int): Int = openMidi[stringIndex] + fret

    /** STRUM: parmaklanan telleri strum sırasına göre döndürür. downStrum=true → kalın→ince. Parmak yoksa açık teller. */
    private fun strumNotes(downStrum: Boolean): List<Int> {
        val fingers = fretboard.fingers
        if (fingers.isEmpty()) {
            // Parmak konmadıysa açık telleri çal (GarageBand tarzı)
            return (0 until 6).map { openMidi[it] }
        }
        // stringIndex 0 = low E (en kalın) → down strum'da önce çalar
        val sorted = fingers.sortedBy { it.first }
        val ordered = if (downStrum) sorted else sorted.asReversed()
        return ordered.map { noteFor(it.first, it.second) }
    }

    private fun midiName(pitch: Int): String {
        val names = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        return "${names[pitch % 12]}${pitch / 12 - 1}"
    }

    private fun refreshNoteDisplay() {
        val notes = when (mode) {
            MODE_STRUM -> fretboard.fingers.sortedBy { it.first }.map { noteFor(it.first, it.second) }
            else -> fretboard.glidePointers.values.map { it.second }.sorted()
        }
        noteDisplay.text = if (notes.isEmpty()) "" else notes.joinToString("  ") { midiName(it) }
    }

    private data class Touch(val string: Int, val fret: Int, var consumed: Boolean, var startY: Float)

    private inner class FretboardView(context: Context) : View(context) {

        var mode: Int = MODE_STRUM

        // STRUM modu: basılı parmaklar (stringIndex, fret)
        val fingers = mutableSetOf<Pair<Int, Int>>()

        // Glide modu: pointerId -> (baseNote, currentNote, startY)
        val glidePointers = mutableMapOf<Int, Triple<Int, Int, Float>>()
        // Glide parmak konumları (görsel için): pointerId -> (x, y)
        private val glidePositions = mutableMapOf<Int, Pair<Float, Float>>()
        // Glide'da hangi tel: pointerId -> stringIndex (animasyon için)
        private val glideStrings = mutableMapOf<Int, Int>()

        // Titreşim animasyonu: stringIndex -> başlangıç zamanı (ms)
        private val vibrating = mutableMapOf<Int, Long>()
        private val vibrDurationMs = 1600L
        private val vibrMaxAmpPx get() = C.dp(context, 4).toFloat()

        // Strum gesture takibi
        private val touches = mutableMapOf<Int, Touch>()

        /** Parmak/nota durumu değiştiğinde çağrılır (nota göstergesi için). */
        var onStateChanged: (() -> Unit)? = null

        private val paintNut = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#8A8A96") }
        private val paintFret = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3A3A44"); strokeWidth = 1f
        }
        private val paintString = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#C8C8D0"); strokeCap = Paint.Cap.ROUND
        }
        private val paintFinger = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = C.accent; style = Paint.Style.FILL
        }
        private val paintFingerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = C.bgDark; style = Paint.Style.STROKE; strokeWidth = 2f
        }
        private val paintLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#66666E"); textSize = C.dp(context, 9).toFloat()
            textAlign = Paint.Align.CENTER
        }
        private val paintHint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#55555E"); textSize = C.dp(context, 10).toFloat()
            textAlign = Paint.Align.CENTER
        }

        private val stringWidths = floatArrayOf(6f, 5f, 4f, 3f, 2f, 1.5f)
        private val stringNames = arrayOf("E", "A", "D", "G", "B", "e")

        init {
            setWillNotDraw(false)
            isClickable = true
        }

        private fun nutX(): Float = C.dp(context, 30).toFloat()
        private fun boardRight(): Float = width - C.dp(context, 8).toFloat()
        private fun fretX(fret: Int): Float {
            // fret 0 = nut, fret N = N. perde teli
            return nutX() + (boardRight() - nutX()) * fret / (fretCount + 1)
        }
        private fun stringY(index: Int): Float {
            val top = topY()
            val bottom = bottomY()
            val usable = (bottom - top).coerceAtLeast(1f)
            // index 0 = low E (en alt), 5 = high e (en üst)
            return bottom - (index + 0.5f) / 6f * usable
        }
        private fun topY() = C.dp(context, 16).toFloat()
        private fun bottomY() = height - C.dp(context, 22).toFloat()

        /** Dokunma noktasını (stringIndex, fret) hücresine çevirir. */
        private fun cellAt(x: Float, y: Float): Pair<Int, Int>? {
            if (x < nutX() || x > boardRight()) return null
            val stringIndex = ((bottomY() - y) / (bottomY() - topY()) * 6).toInt()
                .coerceIn(0, 5)
            // En yakın perde telini bul
            var bestFret = 0
            var bestDist = Float.MAX_VALUE
            for (f in 0..fretCount) {
                val d = kotlin.math.abs(x - fretX(f))
                if (d < bestDist) { bestDist = d; bestFret = f }
            }
            return stringIndex to bestFret
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val top = topY()
            val bottom = bottomY()

            // Perde telleri
            for (f in 1..fretCount) {
                val fx = fretX(f)
                canvas.drawLine(fx, top, fx, bottom, paintFret)
            }
            // Nut
            canvas.drawLine(nutX(), top, nutX(), bottom, paintNut)

            // Teller (titreyen teller dalgalı çizilir)
            val now = System.currentTimeMillis()
            for (i in 0 until 6) {
                val y = stringY(i)
                paintString.strokeWidth = C.dp(context, stringWidths[i].toInt().coerceAtLeast(1)).toFloat()
                val start = vibrating[i]
                if (start != null) {
                    val age = now - start
                    if (age < vibrDurationMs) {
                        drawVibratingString(canvas, i, y, age)
                    } else {
                        vibrating.remove(i)
                        canvas.drawLine(nutX(), y, boardRight(), y, paintString)
                    }
                } else {
                    canvas.drawLine(nutX(), y, boardRight(), y, paintString)
                }
                canvas.drawText(stringNames[i], C.dp(context, 14).toFloat(), y + C.dp(context, 3).toFloat(), paintLabel)
            }
            // Animasyon devam ediyorsa sonraki frame'i planla
            if (vibrating.isNotEmpty()) postInvalidateDelayed(16)

            // STRUM: parmak noktaları
            if (mode == MODE_STRUM) {
                for ((s, f) in fingers) {
                    val cx = if (f == 0) nutX() - C.dp(context, 8).toFloat() else (fretX(f - 1) + fretX(f)) / 2f
                    val cy = stringY(s)
                    canvas.drawCircle(cx, cy, C.dp(context, 7).toFloat(), paintFinger)
                    canvas.drawCircle(cx, cy, C.dp(context, 7).toFloat(), paintFingerRing)
                }
            }

            // GLIDE: aktif parmak pozisyonları
            if (mode == MODE_GLIDE) {
                for ((_, pos) in glidePositions) {
                    canvas.drawCircle(pos.first, pos.second, C.dp(context, 9).toFloat(), paintFinger)
                }
            }

            // İpucu
            val hint = if (mode == MODE_STRUM) "TAP FRETS TO PLACE FINGERS · SWIPE TO STRUM"
                       else "TOUCH A NOTE · DRAG UP/DOWN TO BEND"
            canvas.drawText(hint, width / 2f, height - C.dp(context, 4).toFloat(), paintHint)
        }

        /** Tel titreşimini başlatır (genlik sınırlı: komşu tellere değmez). */
        private fun triggerVibration(stringIndex: Int) {
            vibrating[stringIndex] = System.currentTimeMillis()
            invalidate()
        }

        /** Titreşen telin dalga formunu çizer; genlik zamanla sönümlenir ve sınırlıdır. */
        private fun drawVibratingString(canvas: Canvas, stringIndex: Int, baseY: Float, ageMs: Long) {
            val decay = kotlin.math.exp(-ageMs / 500.0).toFloat()
            val amp = vibrMaxAmpPx * decay
            // Genlik sınırı: tel aralığının %30'unu geçemez
            val maxAllowed = (bottomY() - topY()) / 6f * 0.3f
            val clampedAmp = minOf(amp, maxAllowed)
            val phase = ageMs * 0.045f
            val left = nutX()
            val right = boardRight()
            val step = C.dp(context, 6).toFloat()
            val path = android.graphics.Path()
            var px = left
            path.moveTo(px, baseY + kotlin.math.sin(px * 0.045f + phase) * clampedAmp)
            while (px <= right) {
                px += step
                val py = baseY + kotlin.math.sin(px * 0.045f + phase) * clampedAmp
                path.lineTo(px, py)
            }
            canvas.drawPath(path, paintString)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (mode) {
                MODE_STRUM -> handleStrumTouch(event)
                MODE_GLIDE -> handleGlideTouch(event)
            }
            return true
        }

        // ─── STRUM modu ───
        private fun handleStrumTouch(event: MotionEvent) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val idx = event.actionIndex
                    val pid = event.getPointerId(idx)
                    val cell = cellAt(event.getX(idx), event.getY(idx))
                    touches[pid] = Touch(cell?.first ?: -1, cell?.second ?: -1, false, event.getY(idx))
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val idx = event.actionIndex
                    val pid = event.getPointerId(idx)
                    val cell = cellAt(event.getX(idx), event.getY(idx))
                    touches[pid] = Touch(cell?.first ?: -1, cell?.second ?: -1, false, event.getY(idx))
                }
                MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until event.pointerCount) {
                        val pid = event.getPointerId(i)
                        val t = touches[pid] ?: continue
                        if (!t.consumed && kotlin.math.abs(event.getY(i) - t.startY) > C.dp(context, 24).toFloat()) {
                            t.consumed = true
                            val downStrum = event.getY(i) > t.startY
                            val notes = strumNotes(downStrum)
                            if (notes.isNotEmpty()) {
                                onStrum?.invoke(notes)
                                // Çalınan telleri titreştir
                                if (fingers.isEmpty()) (0 until 6).forEach { triggerVibration(it) }
                                else fingers.forEach { triggerVibration(it.first) }
                            }
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // Kısa dokunuş = parmak toggle
                    for (i in 0 until event.pointerCount) {
                        val pid = event.getPointerId(i)
                        val t = touches.remove(pid) ?: continue
                        if (!t.consumed && t.string >= 0) {
                            val cell = t.string to t.fret
                            if (fingers.contains(cell)) fingers.remove(cell) else fingers.add(cell)
                            invalidate()
                            onStateChanged?.invoke()
                        }
                    }
                    if (touches.isEmpty()) parent?.requestDisallowInterceptTouchEvent(false)
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val idx = event.actionIndex
                    val pid = event.getPointerId(idx)
                    val t = touches.remove(pid)
                    if (t != null && !t.consumed && t.string >= 0) {
                        val cell = t.string to t.fret
                        if (fingers.contains(cell)) fingers.remove(cell) else fingers.add(cell)
                        invalidate()
                        onStateChanged?.invoke()
                    }
                }
            }
        }

        // ─── GLIDE modu ───
        private fun handleGlideTouch(event: MotionEvent) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val idx = event.actionIndex
                    val pid = event.getPointerId(idx)
                    val cell = cellAt(event.getX(idx), event.getY(idx))
                    if (cell != null) {
                        val note = noteFor(cell.first, cell.second)
                        glidePointers[pid] = Triple(note, note, event.getY(idx))
                        glidePositions[pid] = event.getX(idx) to event.getY(idx)
                        glideStrings[pid] = cell.first
                        onNoteOn?.invoke(note)
                        triggerVibration(cell.first)
                        invalidate()
                        onStateChanged?.invoke()
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val idx = event.actionIndex
                    val pid = event.getPointerId(idx)
                    val cell = cellAt(event.getX(idx), event.getY(idx))
                    if (cell != null) {
                        val note = noteFor(cell.first, cell.second)
                        glidePointers[pid] = Triple(note, note, event.getY(idx))
                        glidePositions[pid] = event.getX(idx) to event.getY(idx)
                        glideStrings[pid] = cell.first
                        onNoteOn?.invoke(note)
                        triggerVibration(cell.first)
                        invalidate()
                        onStateChanged?.invoke()
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until event.pointerCount) {
                        val pid = event.getPointerId(i)
                        val cur = glidePointers[pid] ?: continue
                        // Gerçekçi bend: yukarı hareket = tiz, aşağı = pes (±2 yarım ton)
                        val bend = ((cur.third - event.getY(i)) / C.dp(context, 40).toFloat())
                            .coerceIn(-2f, 2f)
                        val newNote = cur.first + kotlin.math.round(bend).toInt()
                        if (newNote != cur.second) {
                            onNoteOff?.invoke(cur.second)
                            glidePointers[pid] = Triple(cur.first, newNote, cur.third)
                            glidePositions[pid] = event.getX(i) to event.getY(i)
                            onNoteOn?.invoke(newNote)
                            glideStrings[pid]?.let { triggerVibration(it) }
                            invalidate()
                            onStateChanged?.invoke()
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    for (i in 0 until event.pointerCount) {
                        val pid = event.getPointerId(i)
                        glidePointers.remove(pid)?.let { onNoteOff?.invoke(it.second) }
                        glidePositions.remove(pid)
                        glideStrings.remove(pid)
                    }
                    glidePointers.clear()
                    glidePositions.clear()
                    glideStrings.clear()
                    invalidate()
                    onStateChanged?.invoke()
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val idx = event.actionIndex
                    val pid = event.getPointerId(idx)
                    glidePointers.remove(pid)?.let { onNoteOff?.invoke(it.second) }
                    glidePositions.remove(pid)
                    glideStrings.remove(pid)
                    invalidate()
                    onStateChanged?.invoke()
                }
            }
        }
    }
}
