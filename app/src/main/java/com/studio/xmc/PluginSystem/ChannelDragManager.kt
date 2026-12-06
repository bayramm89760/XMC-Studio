package com.studio.xmc.ui

import android.annotation.SuppressLint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.studio.xmc.C

// Singleton drag manager — view referansları drag bitince temizlenir;
// Activity recreate durumunda init() ile yeni overlay verilir.
@SuppressLint("StaticFieldLeak")
object ChannelDragManager {

    var onDrop: ((channelId: Int, channelName: String, pluginId: String, pluginName: String) -> Unit)? = null

    private var rootOverlay: FrameLayout? = null
    private var ghostView: View? = null

    private var draggingChannelId: Int = -1
    private var draggingChannelName: String = ""

    private val dropTargets = mutableListOf<DropTarget>()

    data class DropTarget(
        val view: View,
        val pluginId: String,
        val pluginName: String,
        val onEnter: () -> Unit,
        val onExit: () -> Unit
    )

    /** Activity'de bir kez çağrılır — root overlay'i kaydeder */
    fun init(overlay: FrameLayout) {
        this.rootOverlay = overlay
    }

    fun registerDropTarget(
        view: View,
        pluginId: String,
        pluginName: String,
        onEnter: () -> Unit,
        onExit: () -> Unit
    ) {
        dropTargets.removeAll { it.view == view }
        dropTargets.add(DropTarget(view, pluginId, pluginName, onEnter, onExit))
    }

    fun clearTargets() {
        dropTargets.clear()
    }

    /** Ghost'u oluştur ve root overlay'e ekle */
    fun startDrag(channelId: Int, channelName: String, sourceView: View) {
        val overlay = rootOverlay ?: return
        if (ghostView != null) return

        draggingChannelId = channelId
        draggingChannelName = channelName

        val ctx = sourceView.context
        val ghost = TextView(ctx).apply {
            text = channelName
            setTextColor(C.textPrimary)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(C.dp(ctx, 14), C.dp(ctx, 8), C.dp(ctx, 14), C.dp(ctx, 8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.accent)
                cornerRadius = C.dp(ctx, 6).toFloat()
                setStroke(C.dp(ctx, 2), C.textPrimary)
            }
            alpha = 0.9f
            // Başlangıçta görünmez yap (layout için ölçüm sonrası pozisyonlanacak)
            visibility = View.VISIBLE
        }

        ghostView = ghost

        // Overlay'e ekle — pozisyonu ilk moveDrag'da ayarlayacağız
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        )
        overlay.addView(ghost, lp)

        // Overlay ghost tıklamayı engellemesin
        overlay.isClickable = false
        ghost.isClickable = false
        ghost.isFocusable = false
    }

    /** Parmağı takip ettir */
    fun moveDrag(rawX: Float, rawY: Float) {
        val overlay = rootOverlay ?: return
        val ghost = ghostView ?: return

        // rawX/rawY ekran koordinatı — overlay koordinatına çevir
        val overlayLoc = IntArray(2)
        overlay.getLocationOnScreen(overlayLoc)

        val localX = rawX - overlayLoc[0]
        val localY = rawY - overlayLoc[1]

        ghost.x = localX - ghost.width / 2f
        ghost.y = localY - ghost.height / 2f

        updateHovered(rawX, rawY)
    }

    private var hoveredTarget: DropTarget? = null

    private fun updateHovered(rawX: Float, rawY: Float) {
        var found: DropTarget? = null
        for (target in dropTargets) {
            val rect = Rect()
            target.view.getGlobalVisibleRect(rect)
            if (rect.contains(rawX.toInt(), rawY.toInt())) {
                found = target
                break
            }
        }
        if (found != hoveredTarget) {
            hoveredTarget?.onExit?.invoke()
            found?.onEnter?.invoke()
            hoveredTarget = found
        }
    }

    fun endDrag(rawX: Float, rawY: Float) {
        val target = hoveredTarget
        val channelId = draggingChannelId
        val channelName = draggingChannelName

        // Ghost'u kaldır
        val overlay = rootOverlay
        ghostView?.let { overlay?.removeView(it) }
        ghostView = null

        hoveredTarget?.onExit?.invoke()
        hoveredTarget = null

        if (target != null && channelId >= 0) {
            onDrop?.invoke(channelId, channelName, target.pluginId, target.pluginName)
        }

        draggingChannelId = -1
        draggingChannelName = ""
    }

    fun cancelDrag() {
        val overlay = rootOverlay
        ghostView?.let { overlay?.removeView(it) }
        ghostView = null
        hoveredTarget?.onExit?.invoke()
        hoveredTarget = null
        draggingChannelId = -1
        draggingChannelName = ""
    }
}