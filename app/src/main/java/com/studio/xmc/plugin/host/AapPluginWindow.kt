package com.studio.xmc.plugin.host

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.androidaudioplugin.PluginInformation
import org.androidaudioplugin.hosting.AudioPluginSurfaceControlClient

class AapPluginWindow(
    private val activity: Activity,
    private val plugin: PluginInformation,
    private val instanceId: Int,
    private val scope: CoroutineScope,
    private val onClose: () -> Unit,
    private val onError: (Exception) -> Unit
) : AutoCloseable {
    companion object {
        private const val TAG = "AapPluginWindow"
    }

    private val surfaceClient = AudioPluginSurfaceControlClient(activity)
    private val surfaceView = surfaceClient.surfaceView
    private val dialog = Dialog(activity, com.studio.xmc.R.style.AapPluginWindowDialog)
    private var connectStarted = false
    private var uiConnected = false
    private var closed = false
    private var panelWidth = 0
    private var panelHeight = 0
    private var restoredWidth = 0
    private var restoredHeight = 0
    private var windowOffsetX = 0
    private var windowOffsetY = 0
    private var lastSurfaceWidth = 0
    private var lastSurfaceHeight = 0

    private fun dp(value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()

    init {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            "Embedded AAP plugin UI requires Android 11 or later"
        }
        require(!plugin.pluginId.isNullOrBlank()) { "AAP plugin has no plugin ID" }
        require(!plugin.uiViewFactory.isNullOrBlank()) { "AAP plugin does not provide an embeddable UI" }

        val root = FrameLayout(activity).apply { setBackgroundColor(Color.TRANSPARENT) }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                val r = dp(12).toFloat()
                setColor(Color.rgb(26, 26, 29))
                cornerRadius = r
                setStroke(dp(1), Color.rgb(72, 72, 82))
            }
            clipToOutline = true
        }

        val titleBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(8), 0)
            setBackgroundColor(Color.rgb(36, 36, 40))
            addView(TextView(activity).apply {
                text = plugin.displayName
                setTextColor(Color.WHITE)
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(activity).apply {
                text = "\u25A1"
                setTextColor(Color.rgb(220, 220, 225))
                textSize = 19f
                gravity = Gravity.CENTER
                contentDescription = "Maximize plugin window"
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Color.argb(45, 255, 255, 255)),
                    null,
                    null
                )
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                setOnClickListener { toggleMaximize() }
            })
            addView(TextView(activity).apply {
                text = "\u2715"
                setTextColor(Color.rgb(220, 220, 225))
                textSize = 18f
                gravity = Gravity.CENTER
                contentDescription = "Close plugin window"
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Color.argb(45, 255, 255, 255)),
                    null,
                    null
                )
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                setOnClickListener { close() }
            })
        }
        body.addView(titleBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(48)
        ))

        surfaceView.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        )
        body.addView(surfaceView)
        root.addView(body, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        fun resizeHandle(
            width: Int,
            height: Int,
            gravity: Int,
            resizeX: Boolean,
            resizeY: Boolean,
            fromLeadingEdge: Boolean,
            fromTopEdge: Boolean,
            corner: Boolean = false
        ) {
            val handle = object : View(activity) {
                private val gripPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(118, 118, 128)
                    strokeWidth = dp(2).toFloat()
                    strokeCap = android.graphics.Paint.Cap.ROUND
                }

                override fun onDraw(canvas: android.graphics.Canvas) {
                    super.onDraw(canvas)
                    val cx = width / 2f
                    val cy = height / 2f
                    if (corner) {
                        for (i in 0..2) {
                            val inset = dp(7 + i * 4).toFloat()
                            canvas.drawLine(width - inset, height - dp(5).toFloat(),
                                width - dp(5).toFloat(), height - inset, gripPaint)
                        }
                    } else if (resizeX) {
                        canvas.drawLine(cx, cy - dp(18), cx, cy + dp(18), gripPaint)
                    } else {
                        canvas.drawLine(cx - dp(18), cy, cx + dp(18), cy, gripPaint)
                    }
                }
            }.apply {
                isClickable = true
                isFocusable = true
                contentDescription = "Resize plugin window"
                background = GradientDrawable().apply {
                    setColor(Color.TRANSPARENT)
                }
            }
            var startX = 0f
            var startY = 0f
            var startWidth = 0
            var startHeight = 0
            var startOffsetX = 0
            var startOffsetY = 0
            handle.setOnTouchListener { _, event ->
                val window = dialog.window ?: return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        startY = event.rawY
                        startWidth = panelWidth
                        startHeight = panelHeight
                        startOffsetX = windowOffsetX
                        startOffsetY = windowOffsetY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val metrics = activity.resources.displayMetrics
                        val dx = event.rawX - startX
                        val dy = event.rawY - startY
                        val maxWidth = (metrics.widthPixels - dp(24)).coerceAtLeast(dp(1))
                        val maxHeight = (metrics.heightPixels - dp(48)).coerceAtLeast(dp(1))
                        val minWidth = dp(300).coerceAtMost(maxWidth)
                        val minHeight = dp(220).coerceAtMost(maxHeight)
                        if (resizeX) {
                            val delta = if (fromLeadingEdge) -dx else dx
                            panelWidth = (startWidth + delta.toInt()).coerceIn(minWidth, maxWidth)
                            windowOffsetX = startOffsetX + dx.toInt() / 2
                        }
                        if (resizeY) {
                            val delta = if (fromTopEdge) -dy else dy
                            panelHeight = (startHeight + delta.toInt()).coerceIn(minHeight, maxHeight)
                            windowOffsetY = startOffsetY + dy.toInt() / 2
                        }
                        val maxOffsetX = ((metrics.widthPixels - panelWidth) / 2).coerceAtLeast(0)
                        val maxOffsetY = ((metrics.heightPixels - panelHeight) / 2).coerceAtLeast(0)
                        windowOffsetX = windowOffsetX.coerceIn(-maxOffsetX, maxOffsetX)
                        windowOffsetY = windowOffsetY.coerceIn(-maxOffsetY, maxOffsetY)
                        window.setLayout(panelWidth, panelHeight)
                        window.attributes = window.attributes.apply {
                            x = windowOffsetX
                            y = windowOffsetY
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> false
                }
            }
            root.addView(handle, FrameLayout.LayoutParams(width, height, gravity))
            if (corner) {
                val grip = View(activity).apply {
                    background = GradientDrawable().apply {
                        setColor(Color.rgb(128, 128, 138))
                        cornerRadius = dp(2).toFloat()
                    }
                    isClickable = false
                }
                root.addView(grip, FrameLayout.LayoutParams(dp(22), dp(2), gravity).apply {
                    rightMargin = dp(9)
                    bottomMargin = dp(10)
                })
            }
        }
        val edge = dp(14)
        val cornerSize = dp(30)
        resizeHandle(edge, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START,
            resizeX = true, resizeY = false, fromLeadingEdge = true, fromTopEdge = false)
        resizeHandle(edge, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END,
            resizeX = true, resizeY = false, fromLeadingEdge = false, fromTopEdge = false)
        resizeHandle(ViewGroup.LayoutParams.MATCH_PARENT, edge, Gravity.TOP,
            resizeX = false, resizeY = true, fromLeadingEdge = false, fromTopEdge = true)
        resizeHandle(ViewGroup.LayoutParams.MATCH_PARENT, edge, Gravity.BOTTOM,
            resizeX = false, resizeY = true, fromLeadingEdge = false, fromTopEdge = false)
        resizeHandle(cornerSize, cornerSize, Gravity.TOP or Gravity.START,
            resizeX = true, resizeY = true, fromLeadingEdge = true, fromTopEdge = true)
        resizeHandle(cornerSize, cornerSize, Gravity.TOP or Gravity.END,
            resizeX = true, resizeY = true, fromLeadingEdge = false, fromTopEdge = true)
        resizeHandle(cornerSize, cornerSize, Gravity.BOTTOM or Gravity.START,
            resizeX = true, resizeY = true, fromLeadingEdge = true, fromTopEdge = false)
        resizeHandle(cornerSize, cornerSize, Gravity.BOTTOM or Gravity.END,
            resizeX = true, resizeY = true, fromLeadingEdge = false, fromTopEdge = false, corner = true)

        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener { cleanup() }

        surfaceView.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val width = right - left
            val height = bottom - top
            if (width > 0 && height > 0 && !closed) {
                if (!connectStarted) {
                    connectStarted = true
                    connectUi(width, height)
                } else if (uiConnected && (width != lastSurfaceWidth || height != lastSurfaceHeight)) {
                    lastSurfaceWidth = width
                    lastSurfaceHeight = height
                    runCatching { surfaceClient.resizeUI(instanceId, width, height) }
                        .onFailure { Log.w(TAG, "Failed to resize embedded AAP UI", it) }
                }
            }
        }
    }

    fun show() {
        val metrics = activity.resources.displayMetrics
        val maxWidth = (metrics.widthPixels - dp(24)).coerceAtLeast(dp(1))
        val maxHeight = (metrics.heightPixels - dp(48)).coerceAtLeast(dp(1))
        panelWidth = minOf((metrics.widthPixels * 0.92f).toInt(), dp(1000), maxWidth)
        panelHeight = minOf((metrics.heightPixels * 0.82f).toInt(), dp(820), maxHeight)
        windowOffsetX = 0
        windowOffsetY = 0
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setDimAmount(0.42f)
            attributes = attributes.apply { gravity = Gravity.CENTER }
            clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        dialog.show()
        dialog.window?.apply {
            setLayout(panelWidth, panelHeight)
            attributes = attributes.apply {
                gravity = Gravity.CENTER
                x = 0
                y = 0
            }
        }
    }

    private fun toggleMaximize() {
        val window = dialog.window ?: return
        val metrics = activity.resources.displayMetrics
        val maxWidth = (metrics.widthPixels - dp(24)).coerceAtLeast(dp(1))
        val maxHeight = (metrics.heightPixels - dp(48)).coerceAtLeast(dp(1))
        if (panelWidth == maxWidth && panelHeight == maxHeight) {
            panelWidth = restoredWidth
            panelHeight = restoredHeight
        } else {
            restoredWidth = panelWidth
            restoredHeight = panelHeight
            panelWidth = maxWidth
            panelHeight = maxHeight
        }
        windowOffsetX = 0
        windowOffsetY = 0
        window.setLayout(panelWidth, panelHeight)
        window.attributes = window.attributes.apply {
            x = 0
            y = 0
        }
    }

    private fun connectUi(width: Int, height: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onError(IllegalStateException("Embedded AAP plugin UI requires Android 11 or later"))
            close()
            return
        }
        lastSurfaceWidth = width
        lastSurfaceHeight = height
        val pluginId = requireNotNull(plugin.pluginId)
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    surfaceClient.connectUI(plugin.packageName, pluginId, instanceId, width, height)
                }
                uiConnected = true
                val currentWidth = surfaceView.width
                val currentHeight = surfaceView.height
                if (currentWidth > 0 && currentHeight > 0 &&
                    (currentWidth != lastSurfaceWidth || currentHeight != lastSurfaceHeight)) {
                    lastSurfaceWidth = currentWidth
                    lastSurfaceHeight = currentHeight
                    surfaceClient.resizeUI(instanceId, currentWidth, currentHeight)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to connect embedded AAP UI for $pluginId", e)
                onError(e)
                close()
            }
        }
    }

    override fun close() {
        if (dialog.isShowing) {
            dialog.dismiss()
        } else {
            cleanup()
        }
    }

    private fun cleanup() {
        if (closed) return
        closed = true
        surfaceClient.close()
        onClose()
    }
}
