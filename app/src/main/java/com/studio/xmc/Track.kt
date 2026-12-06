package com.studio.xmc

import android.content.Context
import android.graphics.*
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

// ═══════════════════════════════════════════
//  TIMELINE
// ═══════════════════════════════════════════
class Timeline(
    context: Context,
    private val trackManager: TrackManager
) : LinearLayout(context) {

    var onClipDoubleClick: ((TrackManager.Clip) -> Unit)? = null
    var onClipSelected: ((TrackManager.Clip) -> Unit)? = null
    var onMultiClipSelected: ((Set<Int>) -> Unit)? = null
    /** Sample panelinden timeline'a bırakılan WAV: (trackIndex, startBar, path) */
    var onAudioSampleDropped: ((trackIndex: Int, startBar: Float, path: String) -> Unit)? = null
    /** Audio klipte "Sample Editor" seçildi */
    var onSampleEditor: ((TrackManager.Clip) -> Unit)? = null
    /** Playhead parmakla sürüklendiğinde yeni bar pozisyonu */
    var onPlayheadScrub: ((bars: Float) -> Unit)? = null
    /** Scrub başladı (parmak bastı) — ses susturma için */
    var onPlayheadScrubBegin: (() -> Unit)? = null
    /** Scrub bitti (parmak kalktı) — sesin devam etmesi için */
    var onPlayheadScrubEnd: (() -> Unit)? = null

    /** 1/4 bar default */
    var quantizeStepBars: Float = 0.25f

    private val trackHeaderWidthPx = C.dp(context, 90)
    private val trackHeightPx = C.dp(context, 48)
    private val rulerHeightPx = C.dp(context, 26)
    private val minBarWidthPx = C.dp(context, 20).toFloat()
    private val maxBarWidthPx = C.dp(context, 400).toFloat()
    private var zoomedBarWidthPx = C.dp(context, 80).toFloat()
    var barWidthPx = zoomedBarWidthPx.roundToInt()
        private set
    private val beatsPerBar = 4
    private val totalBars = 128
    private val trackCountMax = TrackManager.MAX_TRACKS

    private var multiTouchGesture = false
    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val previousSpan = detector.previousSpanX
                if (previousSpan < C.dp(context, 8)) return false
                zoomBy(detector.currentSpanX / previousSpan, detector.focusX - trackHeaderWidthPx)
                return true
            }
        }
    ).apply { isQuickScaleEnabled = false }

    private lateinit var rulerScroll: HorizontalScrollView
    private lateinit var rulerView: RulerView
    private lateinit var contentFrame: FrameLayout
    private lateinit var gridView: GridView
    private lateinit var clipLayer: FrameLayout
    private lateinit var playheadView: PlayheadView
    private lateinit var gridScrollH: HorizontalScrollView
    private lateinit var gridHScrollBar: GridHScrollBarView
    private lateinit var gridScrollV: ScrollView
    private lateinit var trackHeaderScrollV: ScrollView
    private lateinit var headerList: LinearLayout

    private var selectedClipIds: MutableSet<Int> = mutableSetOf()
    private var playheadBars: Float = 0f
    private var isScrubbing = false
    private val playheadWidthPx = C.dp(context, 24)
    private var playheadScrubAnchorWorldX = 0f
    private var playheadScrubAnchorX = 0f

    // Bir clip şu an parmakla sürükleniyor/uzatılıyor mu? True iken model
    // değişikliklerinin tetiklediği rebuildClips() bastırılır — çünkü o rebuild
    // clipLayer.removeAllViews() yapıp az önce dokunulan ClipBlockView'i yok
    // ediyordu, bu da touch stream'i (ACTION_MOVE/UP) ortasında kesiyordu.
    // Bu tek satır, taşıma/uzatma/çift-tık'ın hiç çalışmamasının kök sebebiydi.
    private var isDraggingClip = false

    // Selection box for multi-select
    private var isSelecting = false
    private var selectStartX = 0f
    private var selectStartY = 0f
    private var selectCurrentX = 0f
    private var selectCurrentY = 0f
    private val selectionBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#404A9EFF")
        style = Paint.Style.FILL
    }
    private val selectionBoxBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF4A9EFF")
        style = Paint.Style.STROKE
        strokeWidth = 2f
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 4f), 0f)
    }

    private val clipViews = mutableMapOf<Int, ClipBlockView>()

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgDark)

        // ─── ÜST: RULER ───
        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, rulerHeightPx
            )
        }
        val corner = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setBackgroundColor(C.bgBar)
            layoutParams = LayoutParams(trackHeaderWidthPx, rulerHeightPx)
        }
        listOf("−" to 1f / 1.25f, "+" to 1.25f).forEach { (symbol, factor) ->
            corner.addView(TextView(context).apply {
                text = symbol
                setTextColor(C.textPrimary)
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                contentDescription = if (factor > 1f) "Zoom in" else "Zoom out"
                setOnClickListener { zoomBy(factor) }
            }, LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        topRow.addView(corner)

        rulerScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(0, rulerHeightPx, 1f)
        }
        rulerView = RulerView(context, barWidthPx, totalBars, rulerHeightPx)
        rulerView.layoutParams = LayoutParams(barWidthPx * totalBars, rulerHeightPx)
        rulerView.onScrubBegin = { beginPlayheadScrub() }
        rulerView.onScrub = { x -> scrubToWorldX(x) }
        rulerView.onScrubEnd = { endPlayheadScrub() }
        rulerScroll.addView(rulerView)
        topRow.addView(rulerScroll)
        addView(topRow)

        // ─── ALT: HEADER + GRID ───
        val bodyRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        trackHeaderScrollV = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LayoutParams(
                trackHeaderWidthPx, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        headerList = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        trackHeaderScrollV.addView(headerList)
        bodyRow.addView(trackHeaderScrollV)

        val gridContainer = FrameLayout(context).apply {
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }

        gridScrollH = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        gridScrollV = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val safeTrackCount = trackCountMax.coerceAtLeast(1)
        contentFrame = FrameLayout(context).apply {
            layoutParams = LayoutParams(
                barWidthPx * totalBars, trackHeightPx * safeTrackCount
            )
        }

        gridView = GridView(
            context, barWidthPx, totalBars, safeTrackCount, trackHeightPx, beatsPerBar
        )
        gridView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        )

        gridView.onLongPress = { bar, trackIndex ->
            val tracks = trackManager.tracks
            if (trackIndex in tracks.indices) {
                val t = tracks[trackIndex]
                val rawBar = bar.toFloat()
                val qBar = if (quantizeStepBars > 0f)
                    kotlin.math.floor(rawBar / quantizeStepBars) * quantizeStepBars
                else rawBar
val options = when {
                trackManager.hasCopiedClips() -> arrayOf("Paste (Multi)", "Paste (Single)", "New Clip")
                trackManager.hasCopiedClip() -> arrayOf("Paste", "New Clip")
                else -> arrayOf("New Clip")
            }
            android.app.AlertDialog.Builder(context)
                .setTitle("Create Clip")
                .setItems(options) { _, which ->
                    when (options[which]) {
                        "Paste (Multi)" -> {
                            val created = trackManager.pasteClips(t.id, qBar)
                            if (created.isEmpty()) {
                                android.widget.Toast.makeText(context, "Cannot paste: collision or no clips", android.widget.Toast.LENGTH_SHORT).show()
                            } else {
                                android.widget.Toast.makeText(context, "${created.size} clips pasted", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                        "Paste (Single)", "Paste" -> {
                            trackManager.pasteClip(t.id, qBar)
                                ?: android.widget.Toast.makeText(context, "A clip already exists there", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        else -> {
                            trackManager.addClip(t.id, qBar, 4f)
                                ?: android.widget.Toast.makeText(context, "A clip already exists there", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .show()
            }
        }

        gridView.onScrubBegin = { beginPlayheadScrub() }
        gridView.onScrub = { x -> scrubToWorldX(x) }
        gridView.onScrubEnd = { endPlayheadScrub() }

        gridView.onSelectionBoxStart = { x, y ->
            isSelecting = true
            selectStartX = x
            selectStartY = y
            selectCurrentX = x
            selectCurrentY = y
            clipLayer.invalidate()
        }
        gridView.onSelectionBoxMove = { x, y ->
            selectCurrentX = x
            selectCurrentY = y
            clipLayer.invalidate()
        }
        gridView.onSelectionBoxEnd = {
            // Finalize selection
            val left = minOf(selectStartX, selectCurrentX)
            val right = maxOf(selectStartX, selectCurrentX)
            val top = minOf(selectStartY, selectCurrentY)
            val bottom = maxOf(selectStartY, selectCurrentY)

            val startBar = left / barWidthPx
            val endBar = right / barWidthPx
            val startTrack = (top / trackHeightPx).toInt().coerceIn(0, trackManager.tracks.size - 1)
            val endTrack = (bottom / trackHeightPx).toInt().coerceIn(0, trackManager.tracks.size - 1)

            val tracks = trackManager.tracks
            selectedClipIds.clear()
            trackManager.clips.forEach { clip ->
                val trackIdx = tracks.indexOfFirst { it.id == clip.trackId }
                if (trackIdx in startTrack..endTrack) {
                    val clipStartBar = clip.startBar
                    val clipEndBar = clip.startBar + clip.lengthBars
                    if (clipEndBar >= startBar && clipStartBar <= endBar) {
                        selectedClipIds.add(clip.id)
                    }
                }
            }
            updateClipSelection()
            isSelecting = false
            clipLayer.invalidate()
        }

        contentFrame.addView(gridView)

        // Custom FrameLayout that draws selection box
        clipLayer = object : FrameLayout(context) {
            private val selectionBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#404A9EFF")
                style = Paint.Style.FILL
            }
            private val selectionBoxBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#FF4A9EFF")
                style = Paint.Style.STROKE
                strokeWidth = 2f
                pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 4f), 0f)
            }

            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                // Boş alanda hiçbir clip child'ı dokunuşu almıyorsa false
                // dönmek gerekiyor; aksi halde bu overlay touch'ı yutar ve
                // alttaki GridView uzun basma / scrub / selection alamaz.
                return super.dispatchTouchEvent(ev)
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                if (isSelecting) {
                    val left = minOf(selectStartX, selectCurrentX)
                    val right = maxOf(selectStartX, selectCurrentX)
                    val top = minOf(selectStartY, selectCurrentY)
                    val bottom = maxOf(selectStartY, selectCurrentY)
                    if (right - left > 10f && bottom - top > 10f) {
                        val rect = android.graphics.RectF(left, top, right, bottom)
                        canvas.drawRect(rect, selectionBoxPaint)
                        canvas.drawRect(rect, selectionBoxBorderPaint)
                    }
                }
            }
        }.apply {
            // Seçim kutusu kendi onDraw()'ında çiziliyor; ViewGroup varsayılan
            // olarak çizim yapmadığı için bunu açıkça istiyoruz.
            setWillNotDraw(false)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            )
            setOnDragListener { _, event ->
                when (event.action) {
                    android.view.DragEvent.ACTION_DRAG_STARTED ->
                        event.clipDescription?.label?.toString() == "xmc/sample"
                    android.view.DragEvent.ACTION_DROP -> {
                        val path = (event.localState as? String)
                            ?: event.clipData?.getItemAt(0)?.text?.toString()
                        if (path != null) {
                            val trackIndex = (event.y / trackHeightPx).toInt()
                            if (trackIndex in trackManager.tracks.indices) {
                                var bar = event.x / barWidthPx
                                if (quantizeStepBars > 0f) {
                                    bar = kotlin.math.floor(bar / quantizeStepBars) * quantizeStepBars
                                }
                                onAudioSampleDropped?.invoke(
                                    trackIndex,
                                    bar.coerceAtLeast(0f),
                                    path
                                )
                            }
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        contentFrame.addView(clipLayer)

        gridScrollV.addView(contentFrame)
        gridScrollH.addView(gridScrollV)
        gridContainer.addView(gridScrollH)

        playheadView = PlayheadView(context)
        playheadView.layoutParams = FrameLayout.LayoutParams(
            playheadWidthPx, FrameLayout.LayoutParams.MATCH_PARENT
        )
        playheadView.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    beginPlayheadScrub()
                    playheadScrubAnchorWorldX = playheadBars * barWidthPx
                    // rawX: ekran koordinatı. event.x view'a göredir ve sürükleme
                    // sırasında view kaydığı için her MOVE'da geri besleme yapıp
                    // playhead'ı titretiyordu.
                    playheadScrubAnchorX = event.rawX
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    scrubToWorldX(playheadScrubAnchorWorldX + (event.rawX - playheadScrubAnchorX))
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    endPlayheadScrub()
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }
        gridContainer.addView(playheadView)

        gridHScrollBar = GridHScrollBarView(context)
        gridHScrollBar.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, C.dp(context, 24)
        ).apply { gravity = Gravity.BOTTOM }
        gridHScrollBar.setOnClickListener { }
        gridContainer.addView(gridHScrollBar)

        bodyRow.addView(gridContainer)
        addView(bodyRow)

        // ─── SENKRON ───
        rulerScroll.setOnScrollChangeListener { _, sx, _, _, _ ->
            gridScrollH.scrollTo(sx, gridScrollH.scrollY)
        }
        gridScrollH.setOnScrollChangeListener { _, sx, _, _, _ ->
            rulerScroll.scrollTo(sx, 0)
            updatePlayheadView()
            if (::gridHScrollBar.isInitialized) gridHScrollBar.invalidate()
        }
        trackHeaderScrollV.setOnScrollChangeListener { _, _, sy, _, _ ->
            gridScrollV.scrollTo(0, sy)
        }
        gridScrollV.setOnScrollChangeListener { _, _, sy, _, _ ->
            trackHeaderScrollV.scrollTo(0, sy)
        }

        trackManager.addTrackListener {
            rebuildHeaders()
            rebuildClips()
        }
        trackManager.addClipListener {
            // Sürükleme/uzatma sırasında rebuild yapma — ClipBlockView zaten
            // kendi pozisyonunu anlık günceller. post{} ile bir sonraki frame'e
            // erteliyoruz: touch event'in tetiklediği bir measure/layout geçişi
            // hâlâ sürüyor olabilir, removeAllViews()'i o sırada senkron
            // çağırmak "getVisibility() on a null object" crash'ine yol açıyordu.
            if (!isDraggingClip) post { rebuildClips() }
        }

        rebuildHeaders()
        rebuildClips()
        setPlayheadBars(0f)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) multiTouchGesture = false
        scaleDetector.onTouchEvent(ev)
        if (!multiTouchGesture && ev.pointerCount > 1) {
            multiTouchGesture = true
            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
        }
        return if (multiTouchGesture) true else super.dispatchTouchEvent(ev)
    }

    /** Grid'i yatayda yakınlaştırır; [focusX] grid görünümüne göre sabit kalacak nokta. */
    fun zoomBy(factor: Float, focusX: Float = gridScrollH.width / 2f) {
        if (factor <= 0f || !factor.isFinite()) return
        zoomedBarWidthPx = (zoomedBarWidthPx * factor).coerceIn(minBarWidthPx, maxBarWidthPx)
        val newWidth = zoomedBarWidthPx.roundToInt()
        if (newWidth == barWidthPx) return

        val focusBars = (gridScrollH.scrollX + focusX) / barWidthPx
        barWidthPx = newWidth
        val contentWidth = newWidth * totalBars
        rulerView.barWidthPx = newWidth
        rulerView.layoutParams = rulerView.layoutParams.apply { width = contentWidth }
        gridView.barWidthPx = newWidth
        contentFrame.layoutParams = contentFrame.layoutParams.apply { width = contentWidth }
        if (!isDraggingClip) rebuildClips()

        val targetScrollX = (focusBars * newWidth - focusX).roundToInt().coerceAtLeast(0)
        val applyScroll = {
            gridScrollH.scrollTo(targetScrollX, gridScrollH.scrollY)
            rulerScroll.scrollTo(targetScrollX, 0)
            updatePlayheadView()
        }
        applyScroll()
        gridScrollH.post(applyScroll)
    }

    private fun rebuildClips() {
        clipLayer.removeAllViews()
        clipViews.clear()

        val tracks = trackManager.tracks
        trackManager.clips.forEach { clip ->
            val trackIndex = tracks.indexOfFirst { it.id == clip.trackId }
            if (trackIndex < 0) return@forEach

            val track = tracks[trackIndex]
            val xPx = (clip.startBar * barWidthPx).toInt()
            val yPx = trackIndex * trackHeightPx
            val wPx = (clip.lengthBars * barWidthPx).toInt()
                .coerceAtLeast(C.dp(context, 20))
            val hPx = trackHeightPx

            val view = ClipBlockView(
                context = context,
                clip = clip,
                trackColor = track.color,
                barWidthPx = barWidthPx,
                trackHeightPx = trackHeightPx,
                quantizeStepBars = quantizeStepBars,
                onClick = { view ->
                    handleClipClick(clip.id, view)
                },
                onDoubleClick = { onClipDoubleClick?.invoke(clip) },
                onMove = { newTrackId, newStartBar ->
                    val deltaBars = newStartBar - clip.startBar
                    if (selectedClipIds.size > 1 && clip.id in selectedClipIds) {
                        selectedClipIds.forEach { id ->
                            if (id == clip.id) return@forEach
                            val other = trackManager.getClip(id) ?: return@forEach
                            val targetTrack = if (newTrackId != clip.trackId) newTrackId else other.trackId
                            trackManager.moveClip(id, targetTrack, (other.startBar + deltaBars).coerceAtLeast(0f))
                        }
                    }
                    trackManager.moveClip(clip.id, newTrackId, newStartBar)
                },
                onResize = { newStartBar, newLengthBars ->
                    trackManager.resizeClip(clip.id, newStartBar, newLengthBars)
                },
                onCopy = {
                    if (selectedClipIds.size > 1) {
                        trackManager.copyClips(selectedClipIds)
                        android.widget.Toast.makeText(context, "${selectedClipIds.size} clips copied", android.widget.Toast.LENGTH_SHORT).show()
                    } else if (trackManager.copyClip(clip.id)) {
                        android.widget.Toast.makeText(context, "Clip copied", android.widget.Toast.LENGTH_SHORT).show()
                    }
                },
                onToggleMute = { trackManager.setClipMuted(clip.id, !clip.muted) },
                onDelete = {
                    if (selectedClipIds.size > 1) {
                        val count = trackManager.removeClips(selectedClipIds)
                        selectedClipIds.clear()
                        onMultiClipSelected?.invoke(selectedClipIds)
                        android.widget.Toast.makeText(context, "$count clips deleted", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        trackManager.removeClip(clip.id)
                    }
                },
                onEdit = {
                    trackManager.notifyClipsChanged()
                }
            ).apply {
                clipSelected = clip.id in selectedClipIds
                trackCountProvider = { trackManager.tracks.size }
                trackIdProvider = { idx -> trackManager.tracks.getOrNull(idx)?.id ?: -1 }
                onSampleEditor = { view -> this@Timeline.onSampleEditor?.invoke(view.clip) }
                onDragStateChanged = { dragging ->
                    isDraggingClip = dragging
                    if (!dragging) {
                        // Sürükleme bitti: model zaten güncel. rebuildClips()'i
                        // post{} ile erteliyoruz — bu callback hâlâ ACTION_UP'ın
                        // touch/layout dispatch zincirinin içinde çalışıyor;
                        // removeAllViews()'i burada senkron çağırmak devam eden
                        // measure/layout geçişini bozup crash'e yol açıyordu.
                        post { rebuildClips() }
                    }
                }
            }

            val lp = FrameLayout.LayoutParams(wPx, hPx).apply {
                leftMargin = xPx
                topMargin = yPx
            }
            clipLayer.addView(view, lp)
            clipViews[clip.id] = view
        }
        // Draw selection box on top
        clipLayer.invalidate()
    }

    private fun rebuildHeaders() {
        headerList.removeAllViews()
        trackManager.tracks.forEach { t ->
            headerList.addView(TrackHeaderView(context, t.name, t.color, trackHeightPx))
        }
    }

    fun setPlayheadBars(bars: Float) {
        playheadBars = bars.coerceAtLeast(0f)
        val worldX = (playheadBars * barWidthPx).toInt()
        val viewportWidth = gridScrollH.width
        if (!isScrubbing && viewportWidth > 0) {
            val viewportLeft = gridScrollH.scrollX
            val viewportRight = viewportLeft + viewportWidth
            if (worldX < viewportLeft || worldX >= viewportRight) {
                val targetX = (worldX - viewportWidth * 0.8f).toInt().coerceAtLeast(0)
                gridScrollH.scrollTo(targetX, gridScrollH.scrollY)
            }
        }
        updatePlayheadView()
    }

    private fun scrubToWorldX(worldX: Float) {
        val bars = (worldX / barWidthPx).coerceIn(0f, totalBars.toFloat())
        playheadBars = bars
        updatePlayheadView()
        onPlayheadScrub?.invoke(bars)
    }

    private fun beginPlayheadScrub() {
        if (isScrubbing) return
        isScrubbing = true
        onPlayheadScrubBegin?.invoke()
    }

    private fun endPlayheadScrub() {
        if (!isScrubbing) return
        isScrubbing = false
        onPlayheadScrubEnd?.invoke()
    }

    private fun updatePlayheadView() {
        val worldX = playheadBars * barWidthPx
        playheadView.translationX = worldX - gridScrollH.scrollX - playheadWidthPx / 2f
    }

    private fun updateClipSelection() {
        val validIds = trackManager.clips.mapTo(HashSet()) { it.id }
        selectedClipIds.retainAll(validIds)
        clipViews.forEach { (id, v) ->
            v.clipSelected = (id in selectedClipIds)
        }
        onMultiClipSelected?.invoke(selectedClipIds)
    }

    private fun handleClipClick(clipId: Int, view: ClipBlockView) {
        // Çoklu seçimdeki bir klibe dokunmak seçimi bozmasın.
        if (selectedClipIds.size > 1 && clipId in selectedClipIds) {
            updateClipSelection()
            return
        }
        selectedClipIds.clear()
        selectedClipIds.add(clipId)
        updateClipSelection()
        onClipSelected?.invoke(view.clip)
    }

    fun selectClip(clipId: Int) {
        selectedClipIds.clear()
        selectedClipIds.add(clipId)
        updateClipSelection()
    }

    fun clearSelection() {
        selectedClipIds.clear()
        updateClipSelection()
    }

    // Sürüklenebilir yatay scroll bar — gridScrollH ile senkron
    inner class GridHScrollBarView(context: Context) : View(context) {

        private val paintTrack = Paint().apply { color = Color.parseColor("#0B0B0F") }
        private val paintThumb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#5A5A66")
        }
        private val paintThumbActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = C.accent
        }
        private var dragging = false
        private var dragOffset = 0f
        private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f

        init {
            setWillNotDraw(false)
            isClickable = true
        }

        private fun metrics(): Triple<Float, Float, Float>? {
            val content = gridScrollH.getChildAt(0) ?: return null
            val contentW = content.width.toFloat()
            val viewW = gridScrollH.width.toFloat()
            if (contentW <= viewW || viewW <= 0f) return null
            val w = width.toFloat()
            if (w <= 0f) return null
            val thumbW = (viewW / contentW * w).coerceIn(24f, w)
            val maxScroll = contentW - viewW
            return Triple(thumbW, maxScroll, w)
        }

        private fun thumbX(thumbW: Float, maxScroll: Float, w: Float): Float {
            if (maxScroll <= 0f) return 0f
            return (gridScrollH.scrollX / maxScroll) * (w - thumbW)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawRect(0f, 0f, w, h, paintTrack)
            val m = metrics() ?: return
            val (thumbW, maxScroll, _) = m
            val tx = thumbX(thumbW, maxScroll, w)
            canvas.drawRoundRect(
                android.graphics.RectF(tx + 1f, 1.5f, tx + thumbW - 1f, h - 1.5f),
                3f, 3f, if (dragging) paintThumbActive else paintThumb
            )
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val m = metrics() ?: return false
            val (thumbW, maxScroll, w) = m
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val tx = thumbX(thumbW, maxScroll, w)
                    downX = event.x
                    dragging = true
                    dragOffset = if (event.x in tx..tx + thumbW) event.x - tx else thumbW / 2f
                    if (event.x !in tx..tx + thumbW) {
                        val newScroll = ((event.x - thumbW / 2f) / (w - thumbW) * maxScroll)
                            .toInt().coerceIn(0, maxScroll.toInt())
                        gridScrollH.scrollTo(newScroll, gridScrollH.scrollY)
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) {
                        if (kotlin.math.abs(event.x - downX) < touchSlop) return true
                        val newScroll = ((event.x - dragOffset) / (w - thumbW) * maxScroll)
                            .toInt().coerceIn(0, maxScroll.toInt())
                        gridScrollH.scrollTo(newScroll, gridScrollH.scrollY)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}

// ═══════════════════════════════════════════
//  TRACK HEADER
// ═══════════════════════════════════════════
class TrackHeaderView(
    context: Context,
    name: String,
    trackColor: Int,
    heightPx: Int
) : LinearLayout(context) {

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(C.bgPanel)
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, heightPx
        )

        val colorStrip = View(context).apply {
            setBackgroundColor(trackColor)
            layoutParams = LayoutParams(C.dp(context, 4), heightPx)
        }
        addView(colorStrip)

        val tv = TextView(context).apply {
            text = name
            setTextColor(C.textPrimary)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(C.dp(context, 10), 0, C.dp(context, 8), 0)
        }
        addView(tv, LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))

        foreground = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            setStroke(C.dp(context, 1), C.divider)
        }
    }
}

// ═══════════════════════════════════════════
//  RULER
// ═══════════════════════════════════════════
class RulerView(
    context: Context,
    barWidthPx: Int,
    private val totalBars: Int,
    private val rulerHeightPx: Int
) : View(context) {

    var barWidthPx: Int = barWidthPx
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
            invalidate()
        }

    private val paintBg = Paint().apply { color = Color.parseColor("#26262E") }
    private val paintBarText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = C.dp(context, 11).toFloat()
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.LEFT
    }
    private val paintBarLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8A8A96")
        strokeWidth = C.dp(context, 1).toFloat()
    }

    var onScrubBegin: (() -> Unit)? = null
    var onScrub: ((x: Float) -> Unit)? = null
    var onScrubEnd: (() -> Unit)? = null

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                onScrubBegin?.invoke()
                onScrub?.invoke(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                onScrub?.invoke(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                onScrubEnd?.invoke()
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(barWidthPx * totalBars, rulerHeightPx)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, width.toFloat(), h, paintBg)

        val minLabelSpacingPx = C.dp(context, 36)
        var labelEvery = 1
        while (labelEvery * barWidthPx < minLabelSpacingPx) labelEvery *= 2
        for (bar in 1..totalBars) {
            val x = ((bar - 1) * barWidthPx).toFloat()
            canvas.drawLine(x, 0f, x, h, paintBarLine)
            if ((bar - 1) % labelEvery == 0) canvas.drawText(
                "$bar",
                x + C.dp(context, 6),
                h - C.dp(context, 8),
                paintBarText
            )
        }
    }
}

// ═══════════════════════════════════════════
//  GRID
// ═══════════════════════════════════════════
class GridView(
    context: Context,
    barWidthPx: Int,
    private val totalBars: Int,
    private val trackCount: Int,
    private val trackHeightPx: Int,
    private val beatsPerBar: Int = 4
) : View(context) {

    var barWidthPx: Int = barWidthPx
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
            invalidate()
        }

    var onLongPress: ((bar: Int, trackIndex: Int) -> Unit)? = null
    var onScrubBegin: (() -> Unit)? = null
    var onScrub: ((x: Float) -> Unit)? = null
    var onScrubEnd: (() -> Unit)? = null
    var onSelectionBoxStart: ((x: Float, y: Float) -> Unit)? = null
    var onSelectionBoxMove: ((x: Float, y: Float) -> Unit)? = null
    var onSelectionBoxEnd: (() -> Unit)? = null

    private val paintBg = Paint().apply { color = Color.parseColor("#15151A") }
    private val paintBarGroupShade = Paint().apply { color = Color.parseColor("#1E1E26") }
    private val paintBarLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6E6E78")
        strokeWidth = C.dp(context, 2).toFloat()
    }
    private val paintBeatLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#42424C")
        strokeWidth = C.dp(context, 1).toFloat()
    }
    private val paintTrackLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#3A3A44")
        strokeWidth = C.dp(context, 1).toFloat()
    }

    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var longPressFired = false
    private var scrubbing = false
    private var selecting = false

    init {
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(barWidthPx * totalBars, trackHeightPx * trackCount)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        canvas.drawRect(0f, 0f, w, h, paintBg)

        var bar = 0
        while (bar < totalBars) {
            if ((bar / 4) % 2 == 1) {
                val left = bar * barWidthPx.toFloat()
                val right = minOf((bar + 4) * barWidthPx.toFloat(), w)
                canvas.drawRect(left, 0f, right, h, paintBarGroupShade)
            }
            bar += 4
        }

        if (beatsPerBar > 1) {
            val beatWidthPx = barWidthPx / beatsPerBar
            for (b in 0 until totalBars) {
                for (beat in 1 until beatsPerBar) {
                    val x = (b * barWidthPx + beat * beatWidthPx).toFloat()
                    canvas.drawLine(x, 0f, x, h, paintBeatLine)
                }
            }
        }

        for (i in 0..totalBars) {
            val x = i * barWidthPx.toFloat()
            canvas.drawLine(x, 0f, x, h, paintBarLine)
        }

        for (t in 0..trackCount) {
            val y = (t * trackHeightPx).toFloat()
            canvas.drawLine(0f, y, w, y, paintTrackLine)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downTime = System.currentTimeMillis()
                downX = event.x
                downY = event.y
                longPressFired = false
                scrubbing = false
                selecting = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                if (scrubbing) {
                    onScrub?.invoke(event.x)
                    return true
                }
                if (dx > C.dp(context, 10) && dx > dy && onScrub != null) {
                    scrubbing = true
                    longPressFired = true
                    onScrubBegin?.invoke()
                    onScrub?.invoke(event.x)
                    return true
                }
                // Selection box: drag with two fingers OR long press then drag on empty space
                if (!selecting && !scrubbing && !longPressFired && event.pointerCount == 1 && (dx > C.dp(context, 8) || dy > C.dp(context, 8))) {
                    // Check if we're over a clip - if so, don't start selection box
                    // We'll let the clip handle its own drag
                    // For now, start selection box on empty space drag
                    selecting = true
                    longPressFired = true
                    onSelectionBoxStart?.invoke(downX, downY)
                    return true
                }
                if (selecting) {
                    onSelectionBoxMove?.invoke(event.x, event.y)
                    return true
                }
                if (dx > C.dp(context, 10) || dy > C.dp(context, 10)) {
                    longPressFired = true
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (scrubbing) {
                    scrubbing = false
                    onScrubEnd?.invoke()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                if (selecting) {
                    selecting = false
                    onSelectionBoxEnd?.invoke()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                val elapsed = System.currentTimeMillis() - downTime
                val dx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                if (!longPressFired && elapsed >= 500 &&
                    dx < C.dp(context, 10) && dy < C.dp(context, 10)
                ) {
                    val bar = (downX / barWidthPx).toInt().coerceAtLeast(0)
                    val trackIdx = (downY / trackHeightPx).toInt().coerceAtLeast(0)
                    onLongPress?.invoke(bar, trackIdx)
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (scrubbing) {
                    scrubbing = false
                    onScrubEnd?.invoke()
                }
                if (selecting) {
                    selecting = false
                    onSelectionBoxEnd?.invoke()
                }
                longPressFired = true
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Second finger down - could start selection box
                if (event.pointerCount >= 2 && !scrubbing && !selecting) {
                    selecting = true
                    longPressFired = true
                    onSelectionBoxStart?.invoke(event.x, event.y)
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (selecting && event.pointerCount <= 2) {
                    selecting = false
                    onSelectionBoxEnd?.invoke()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

// ═══════════════════════════════════════════
//  PLAYHEAD
// ═══════════════════════════════════════════
class PlayheadView(context: Context) : View(context) {

    private val paintLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.recordRed
        strokeWidth = C.dp(context, 2).toFloat()
    }
    private val paintHead = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = C.recordRed
        style = Paint.Style.FILL
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f

        canvas.drawLine(cx, 0f, cx, h, paintLine)

        path.reset()
        path.moveTo(0f, 0f)
        path.lineTo(w, 0f)
        path.lineTo(cx, C.dp(context, 10).toFloat())
        path.close()
        canvas.drawPath(path, paintHead)
    }
}
