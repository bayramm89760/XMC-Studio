package com.studio.xmc.project

import android.content.Context
import android.os.Build
import android.os.Environment
import android.util.Log
import java.io.File

object ProjectStorage {

    private const val TAG = "ProjectStorage"
    private const val FOLDER_NAME = "XMC Studio"
    private const val EXT = ".xmc"

    /** Proje klasörünü ver */
    fun getProjectDir(context: Context): File {
        val dir = File(
            Environment.getExternalStorageDirectory(),
            FOLDER_NAME
        )
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Proje listesi */
    fun listProjects(context: Context): List<File> {
        val dir = getProjectDir(context)
        if (!dir.exists()) return emptyList()
        return dir.listFiles { f -> f.isFile && f.name.endsWith(EXT) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    fun isSampleReferenced(context: Context, path: String): Boolean {
        val target = runCatching { File(path).canonicalFile }.getOrNull() ?: return true
        val dir = getProjectDir(context)
        val projects = dir.listFiles { file ->
            file.isFile && (file.name.endsWith(EXT) || file.name.endsWith("$EXT.bak"))
        } ?: return false

        return projects.any { file ->
            val project = runCatching {
                ProjectSerializer.fromJson(file.readText())
            }.getOrNull() ?: return@any false
            val referencedPaths = buildList {
                project.tracks.forEach { track ->
                    track.samplePath?.let(::add)
                    track.rackPads.values.forEach(::add)
                }
                project.clips.forEach { clip -> clip.audioPath?.let(::add) }
            }
            referencedPaths.any { savedPath ->
                runCatching { File(savedPath).canonicalFile == target }.getOrDefault(false)
            }
        }
    }

    /** Kaydet */
    fun saveProject(context: Context, name: String, json: String): Boolean {
        return try {
            val dir = getProjectDir(context)
            val file = File(dir, "${sanitize(name)}$EXT")

            // Yedek: eski dosya varsa .bak yap
            if (file.exists()) {
                val backup = File(dir, "${sanitize(name)}$EXT.bak")
                if (backup.exists()) backup.delete()
                file.copyTo(backup, overwrite = true)
            }

            file.writeText(json)
            Log.d(TAG, "Saved: ${file.absolutePath}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "saveProject error", e)
            false
        }
    }

    /** Yükle */
    fun loadProject(context: Context, file: File): String? {
        return try {
            if (!file.exists()) return null
            file.readText()
        } catch (e: Exception) {
            Log.e(TAG, "loadProject error", e)
            null
        }
    }

    /** Sil */
    fun deleteProject(context: Context, file: File): Boolean {
        return try {
            if (file.exists()) file.delete() else false
        } catch (e: Exception) {
            Log.e(TAG, "deleteProject error", e)
            false
        }
    }

    /** Yeniden adlandır */
    fun renameProject(context: Context, oldFile: File, newName: String): File? {
        return try {
            val dir = getProjectDir(context)
            val newFile = File(dir, "${sanitize(newName)}$EXT")
            if (oldFile.renameTo(newFile)) newFile else null
        } catch (e: Exception) {
            Log.e(TAG, "renameProject error", e)
            null
        }
    }

    /** İsim temizle */
    private fun sanitize(name: String): String {
        return name.replace(Regex("[^a-zA-Z0-9_\\-çğıöşüÇĞİÖŞÜ ]"), "_").trim()
    }

    /** Aktif proje bilgisini saklamak için SharedPreferences */
    fun getLastProjectName(context: Context): String? {
        val prefs = context.getSharedPreferences("xmc_prefs", Context.MODE_PRIVATE)
        return prefs.getString("last_project", null)
    }

    fun setLastProjectName(context: Context, name: String) {
        val prefs = context.getSharedPreferences("xmc_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("last_project", name).apply()
    }
}