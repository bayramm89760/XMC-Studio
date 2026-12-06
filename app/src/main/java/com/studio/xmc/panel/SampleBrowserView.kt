package com.studio.xmc.panel

import android.content.ClipData
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.studio.xmc.C
import java.io.File

/**
 * Sağ panelin SAMPLES sekmesi: kalıcı sample klasöründeki WAV dosyalarını
 * listeler. Bir dosyaya uzun basıp sürükleyerek timeline'a (audio clip) veya
 * drum pad enstrümanının pad'ine bırakabilirsin.
 */
class SampleBrowserView(
    context: Context,
    private val onImportRequested: () -> Unit,
    private val onDeleteRequested: (File) -> Boolean = { it.delete() }
) : LinearLayout(context) {

    companion object {
        private const val TAG = "SampleBrowser"
        const val DRAG_LABEL = "xmc/sample"
    }

    private val samplesDir = File(context.filesDir, "samples")
    private lateinit var headerLabel: TextView
    private lateinit var sampleList: LinearLayout

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgPanel)

        val topBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(C.dp(context, 8), C.dp(context, 6), C.dp(context, 8), C.dp(context, 6))
            setBackgroundColor(C.bgDark)
        }
        headerLabel = TextView(context).apply {
            text = "SAMPLES"
            setTextColor(C.textPrimary)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(headerLabel)
        topBar.addView(actionButton("IMPORT") { onImportRequested() })
        topBar.addView(actionButton("↻") { refreshSamples() }, LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = C.dp(context, 4) })
        addView(topBar)

        addView(divider())

        addView(TextView(context).apply {
            text = "Long press to drag a sample to the timeline or a pad"
            setTextColor(C.textSecond)
            textSize = 9f
            setPadding(C.dp(context, 8), C.dp(context, 5), C.dp(context, 8), C.dp(context, 3))
        })

        val scroll = ScrollView(context).apply {
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isVerticalScrollBarEnabled = false
        }
        sampleList = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(C.dp(context, 6), 0, C.dp(context, 6), C.dp(context, 6))
        }
        scroll.addView(sampleList)
        addView(scroll)

        refreshSamples()
    }

    fun refreshSamples() {
        if (!samplesDir.exists()) samplesDir.mkdirs()
        val files = samplesDir.listFiles { file ->
            file.isFile && file.extension.equals("wav", ignoreCase = true)
        }?.sortedBy { it.name.lowercase() } ?: emptyList()

        headerLabel.text = "SAMPLES (${files.size})"
        sampleList.removeAllViews()

        if (files.isEmpty()) {
            sampleList.addView(TextView(context).apply {
                text = "No samples yet.\nPress IMPORT to add a WAV."
                setTextColor(C.textSecond)
                textSize = 10f
                gravity = Gravity.CENTER
                setPadding(0, C.dp(context, 16), 0, C.dp(context, 8))
            })
            return
        }

        files.forEach { file -> sampleList.addView(makeSampleRow(file)) }
    }

    private fun makeSampleRow(file: File): View {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(C.dp(context, 8), C.dp(context, 7), C.dp(context, 8), C.dp(context, 7))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.bgDark)
                cornerRadius = C.dp(context, 4).toFloat()
                setStroke(C.dp(context, 1), C.divider)
            }
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = C.dp(context, 4) }
        }

        row.addView(TextView(context).apply {
            text = file.nameWithoutExtension
            setTextColor(C.textPrimary)
            textSize = 10f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(context).apply {
            text = "${(file.length() / 1024f).toInt()}K"
            setTextColor(C.textSecond)
            textSize = 8f
            setPadding(C.dp(context, 6), 0, 0, 0)
        })
        row.addView(TextView(context).apply {
            text = "DELETE"
            setTextColor(C.recordRed)
            textSize = 8f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(C.dp(context, 8), C.dp(context, 4), C.dp(context, 4), C.dp(context, 4))
            setOnClickListener {
                android.app.AlertDialog.Builder(context)
                    .setTitle("Delete sample?")
                    .setMessage("Delete ${file.name} from this device?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ ->
                        if (onDeleteRequested(file)) {
                            Toast.makeText(context, "Sample deleted", Toast.LENGTH_SHORT).show()
                            refreshSamples()
                        } else {
                            Toast.makeText(context, "This sample is in use or could not be deleted", Toast.LENGTH_LONG).show()
                        }
                    }
                    .show()
            }
        })

        row.setOnClickListener {
            Toast.makeText(
                context,
                "Long press to drag to the timeline or a pad",
                Toast.LENGTH_SHORT
            ).show()
        }

        row.setOnLongClickListener {
            val data = ClipData.newPlainText(DRAG_LABEL, file.absolutePath)
            val shadow = View.DragShadowBuilder(row)
            row.startDragAndDrop(data, shadow, file.absolutePath, 0)
            Log.d(TAG, "Drag started: ${file.name}")
            true
        }
        return row
    }

    private fun divider(): View = View(context).apply {
        setBackgroundColor(C.divider)
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    private fun actionButton(text: String, onClick: () -> Unit): TextView = TextView(context).apply {
        this.text = text
        setTextColor(C.playGreen)
        textSize = 9f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(C.dp(context, 8), C.dp(context, 3), C.dp(context, 8), C.dp(context, 3))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(C.bgPanel)
            cornerRadius = C.dp(context, 3).toFloat()
            setStroke(C.dp(context, 1), C.playGreen)
        }
        setOnClickListener { onClick() }
    }
}
