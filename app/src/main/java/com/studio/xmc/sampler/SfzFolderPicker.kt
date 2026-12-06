package com.studio.xmc.sampler

import android.app.AlertDialog
import android.content.Context
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File

/**
 * Basit dosya sistemi klasör seçici.
 * MANAGE_EXTERNAL_STORAGE izni gerektirir.
 * Navigate to a folder and confirm it with "SELECT".
 */
object SfzFolderPicker {

    fun show(context: Context, onSelect: (File) -> Unit) {
        val root = Environment.getExternalStorageDirectory()
        if (root == null || !root.exists()) return

        val listView = ListView(context)
        val pathLabel = TextView(context).apply {
            setPadding(24, 16, 24, 8)
            textSize = 12f
        }
        val selectBtn = Button(context).apply { text = "SELECT" }
        val cancelBtn = Button(context).apply { text = "CANCEL" }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        container.addView(pathLabel)
        container.addView(listView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        btnRow.addView(selectBtn)
        btnRow.addView(cancelBtn)
        container.addView(btnRow)

        var currentDir = root
        val dialog = AlertDialog.Builder(context)
            .setTitle("Select SFZ folder")
            .setView(container)
            .create()

        fun refresh() {
            pathLabel.text = currentDir.absolutePath
            val dirs = currentDir.listFiles()
                ?.filter { it.isDirectory && !it.name.startsWith(".") }
                ?.sortedBy { it.name.lowercase() }
                ?: emptyList()
            val items = mutableListOf<Pair<String, File?>>()
            if (currentDir.parentFile != null && currentDir != root) {
                items.add(".." to currentDir.parentFile)
            }
            dirs.forEach { items.add("📁 ${it.name}" to it) }
            listView.adapter = ArrayAdapter(context,
                android.R.layout.simple_list_item_1,
                items.map { it.first })
            listView.onItemClickListener = { _, _, pos, _ ->
                val target = items[pos].second
                if (target != null) {
                    currentDir = target
                    refresh()
                }
            }
        }

        selectBtn.setOnClickListener {
            dialog.dismiss()
            onSelect(currentDir)
        }
        cancelBtn.setOnClickListener { dialog.dismiss() }

        refresh()
        dialog.show()
    }
}
