package com.studio.xmc.panel

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.studio.xmc.C
import com.studio.xmc.project.ProjectManager
import com.studio.xmc.project.ProjectStorage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FilesBrowserView(
    context: Context,
    private val projectManager: ProjectManager,
    private val onProjectLoaded: () -> Unit,
    private val onSave: (name: String, onComplete: (Boolean) -> Unit) -> Unit,
    private val onExport: (() -> Unit)? = null
) : LinearLayout(context) {

    private lateinit var projectList: LinearLayout
    private lateinit var headerLabel: TextView

    init {
        orientation = VERTICAL
        setBackgroundColor(C.bgPanel)

        // ═══ ÜST BAR ═══
        val topBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(C.dp(context, 8), C.dp(context, 6), C.dp(context, 8), C.dp(context, 6))
            setBackgroundColor(C.bgDark)
        }

        headerLabel = TextView(context).apply {
            text = "Untitled"
            setTextColor(C.textPrimary)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(headerLabel)

        topBar.addView(actionButton("+ NEW") { showNewProjectDialog() })
        topBar.addView(actionButton("SAVE") {
            saveProject(projectManager.currentProjectName)
        }, LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = C.dp(context, 4) })

        // ═══ EXPORT ═══
        if (onExport != null) {
            topBar.addView(actionButton("EXPORT") { onExport.invoke() }, LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = C.dp(context, 4) })
        }

        addView(topBar)

        addView(View(context).apply {
            setBackgroundColor(C.divider)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        })

        val scroll = ScrollView(context).apply {
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        projectList = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(C.dp(context, 6), C.dp(context, 6), C.dp(context, 6), C.dp(context, 6))
        }
        scroll.addView(projectList)
        addView(scroll)

        refresh()
    }

    fun refresh() {
        headerLabel.text = projectManager.currentProjectName +
                if (projectManager.isDirty) " *" else ""

        projectList.removeAllViews()

        val projects = ProjectStorage.listProjects(context)
        if (projects.isEmpty()) {
            projectList.addView(TextView(context).apply {
                text = "No projects yet"
                setTextColor(C.textSecond)
                textSize = 11f
                gravity = Gravity.CENTER
                setPadding(0, C.dp(context, 20), 0, 0)
            })
            return
        }

        projects.forEach { file ->
            projectList.addView(makeProjectRow(file))
        }
    }

    private fun makeProjectRow(file: File): View {
        val isCurrent = file.nameWithoutExtension == projectManager.currentProjectName

        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(C.dp(context, 10), C.dp(context, 10), C.dp(context, 10), C.dp(context, 10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(if (isCurrent) C.bgPanel else C.bgDark)
                cornerRadius = C.dp(context, 4).toFloat()
                if (isCurrent) setStroke(C.dp(context, 1), C.accent)
            }
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = C.dp(context, 4) }

            val infoCol = LinearLayout(context).apply {
                orientation = VERTICAL
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            infoCol.addView(TextView(context).apply {
                text = file.nameWithoutExtension
                setTextColor(if (isCurrent) C.accent else C.textPrimary)
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })

            val dateStr = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())
                .format(Date(file.lastModified()))
            val sizeKb = file.length() / 1024

            infoCol.addView(TextView(context).apply {
                text = "$dateStr · ${sizeKb} KB"
                setTextColor(C.textSecond)
                textSize = 9f
            })

            addView(infoCol)

            addView(actionButton("LOAD") {
                if (projectManager.isDirty) {
                    confirmDiscard { doLoad(file) }
                } else {
                    doLoad(file)
                }
            })

            setOnLongClickListener {
                showProjectMenu(file)
                true
            }
        }
    }

    private fun doLoad(file: File) {
        if (projectManager.load(file)) {
            Toast.makeText(context, "Loaded: ${file.nameWithoutExtension}", Toast.LENGTH_SHORT).show()
            onProjectLoaded()
            refresh()
        } else {
            Toast.makeText(context, "Load failed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveProject(name: String, onComplete: (Boolean) -> Unit = {}) {
        onSave(name) { saved ->
            post {
                Toast.makeText(
                    context,
                    if (saved) "Saved" else "Save failed",
                    Toast.LENGTH_SHORT
                ).show()
                if (saved) refresh()
                onComplete(saved)
            }
        }
    }

    private fun showProjectMenu(file: File) {
        val options = arrayOf("Rename", "Duplicate", "Delete")
        AlertDialog.Builder(context)
            .setTitle(file.nameWithoutExtension)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showRenameDialog(file)
                    1 -> duplicateProject(file)
                    2 -> confirmDelete(file)
                }
            }
            .show()
    }

    private fun showNewProjectDialog() {
        val input = EditText(context).apply {
            hint = "Project name"
            setText("Untitled ${System.currentTimeMillis() % 10000}")
            inputType = InputType.TYPE_CLASS_TEXT
        }

        AlertDialog.Builder(context)
            .setTitle("New Project")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(context, "Name is empty", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                projectManager.newProject(name)
                onProjectLoaded()
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRenameDialog(file: File) {
        val input = EditText(context).apply {
            setText(file.nameWithoutExtension)
            inputType = InputType.TYPE_CLASS_TEXT
        }

        AlertDialog.Builder(context)
            .setTitle("Rename")
            .setView(input)
            .setPositiveButton("Rename") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isEmpty()) return@setPositiveButton
                val newFile = ProjectStorage.renameProject(context, file, newName)
                if (newFile != null) {
                    Toast.makeText(context, "Renamed", Toast.LENGTH_SHORT).show()
                    refresh()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun duplicateProject(file: File) {
        val newName = "${file.nameWithoutExtension} copy"
        val content = file.readText()
        if (ProjectStorage.saveProject(context, newName, content)) {
            Toast.makeText(context, "Duplicated", Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    private fun confirmDelete(file: File) {
        AlertDialog.Builder(context)
            .setTitle("Delete Project")
            .setMessage("Delete \"${file.nameWithoutExtension}\"?")
            .setPositiveButton("Delete") { _, _ ->
                if (ProjectStorage.deleteProject(context, file)) {
                    Toast.makeText(context, "Deleted", Toast.LENGTH_SHORT).show()
                    refresh()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDiscard(action: () -> Unit) {
        AlertDialog.Builder(context)
            .setTitle("Unsaved Changes")
            .setMessage("Save current project before switching?")
            .setPositiveButton("Save") { _, _ ->
                saveProject(projectManager.currentProjectName) { saved ->
                    if (saved) action()
                }
            }
            .setNeutralButton("Discard") { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun actionButton(text: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(C.textPrimary)
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(C.dp(context, 10), C.dp(context, 6), C.dp(context, 10), C.dp(context, 6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(C.btnBg)
                cornerRadius = C.dp(context, 4).toFloat()
                setStroke(C.dp(context, 1), C.divider)
            }
            setOnClickListener { onClick() }
        }
}