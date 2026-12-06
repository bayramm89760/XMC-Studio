package com.studio.xmc.sampler

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import java.io.File

/**
 * SFZ enstrüman yükleme yardımcısı.
 *
 * SFZ dosyaları sample'ları ve `#include` modüllerini göreli path'lerle
 * referanslar; bu yüzden kullanıcı enstrümanın bulunduğu KLASÖRÜ seçer
 * (ACTION_OPEN_DOCUMENT_TREE) ve klasörün tamamı app storage'a kopyalanır.
 */
object SfzLoader {

    const val TAG = "SfzLoader"
    private const val COPY_BUFFER_SIZE = 64 * 1024

    /** Klasör seçici intent'i (SFZ + sample'ların tamamı için) */
    fun createPickerIntent(): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        }
    }

    /** Tree URI için kalıcı okuma izni al */
    fun takePersistablePermission(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            Log.w(TAG, "takePersistableUriPermission failed", e)
        }
    }

    /**
     * Seçilen klasör ağacının tamamını `filesDir/sfz/<klasör>/` altına kopyalar.
     * Hedef klasörün mutlak path'ini döndürür (içindeki .sfz'ler ayrıca listelenir).
     */
    fun copyInstrumentToStorage(context: Context, treeUri: Uri): String? {
        return try {
            val copyStartedAt = SystemClock.elapsedRealtime()
            val resolver = context.contentResolver
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            Log.d(TAG, "Picked tree docId=$treeDocId uri=$treeUri")

            // Klasör adını al (desteklemeyen provider'larda atla)
            var folderName = treeDocId.substringAfterLast('/')
            try {
                resolver.query(treeUri, arrayOf(OpenableColumns.DISPLAY_NAME),
                    null, null, null)?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) {
                        cursor.getString(idx)?.let { if (it.isNotEmpty()) folderName = it }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "display name query unsupported, using $folderName")
            }

            val destDir = File(
                File(context.filesDir, "sfz"),
                "${safeFileName(folderName)}_${System.currentTimeMillis()}"
            )
            if (!destDir.exists() && !destDir.mkdirs()) return null

            val copied = copyTreeRecursive(
                resolver,
                treeUri,
                treeDocId,
                destDir,
                mutableSetOf()
            )
            if (copied < 0) {
                destDir.deleteRecursively()
                Log.e(TAG, "Instrument folder copy failed; refusing to load a partial SFZ")
                return null
            }
            Log.i(
                TAG,
                "Copied $copied SFZ instrument files in ${SystemClock.elapsedRealtime() - copyStartedAt}ms"
            )
            if (findAllSfz(destDir).isEmpty()) {
                Log.e(TAG, "No .sfz file found inside ${destDir.absolutePath}")
                destDir.deleteRecursively()
                return null
            }
            destDir.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "copyInstrumentToStorage failed", e)
            null
        }
    }

    /**
     * Dosya sistemi klasörünü `filesDir/sfz/<klasör>/` altına kopyalar.
     * MANAGE_EXTERNAL_STORAGE izni gerektirir. Hedef klasör path'ini döndürür.
     */
    fun copyFromFilePath(context: Context, srcDir: File): String? {
        return try {
            val copyStartedAt = SystemClock.elapsedRealtime()
            val destDir = File(
                File(context.filesDir, "sfz"),
                "${safeFileName(srcDir.name)}_${System.currentTimeMillis()}"
            )
            if (!destDir.exists() && !destDir.mkdirs()) return null
            val copied = copyDirRecursive(srcDir, destDir)
            if (copied < 0) {
                destDir.deleteRecursively()
                Log.e(TAG, "Instrument folder copy failed; refusing to load a partial SFZ")
                return null
            }
            Log.i(
                TAG,
                "Copied $copied SFZ instrument files in ${SystemClock.elapsedRealtime() - copyStartedAt}ms"
            )
            if (findAllSfz(destDir).isEmpty()) {
                Log.e(TAG, "No .sfz file found inside ${destDir.absolutePath}")
                destDir.deleteRecursively()
                return null
            }
            destDir.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "copyFromFilePath failed", e)
            null
        }
    }

    private fun copyDirRecursive(src: File, dest: File): Int {
        if (!src.isDirectory || (!dest.exists() && !dest.mkdirs())) return -1
        val children = src.listFiles() ?: return -1
        var count = 0
        children.forEach { child ->
            if (child.name.startsWith(".")) return@forEach
            val out = File(dest, child.name)
            if (child.isDirectory) {
                val childCount = copyDirRecursive(child, out)
                if (childCount < 0) return -1
                count += childCount
            } else {
                try {
                    child.inputStream().use { input ->
                        out.outputStream().use { output -> input.copyTo(output, COPY_BUFFER_SIZE) }
                    }
                    count++
                } catch (e: Exception) {
                    Log.w(TAG, "copy failed: ${child.name}", e)
                    return -1
                }
            }
        }
        return count
    }

    private fun copyTreeRecursive(
        resolver: android.content.ContentResolver,
        treeUri: Uri,
        documentId: String,
        destDir: File,
        visited: MutableSet<String>
    ): Int {
        if (!visited.add(documentId)) return 0
        if (!destDir.exists() && !destDir.mkdirs()) return -1
        var count = 0
        var failed = false
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri, documentId)
        try {
            resolver.query(childrenUri, arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ), null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val childId = cursor.getString(0)
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2) ?: ""
                    val safeName = safeFileName(name)
                    val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    val out = File(destDir, safeName)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        val childCount = copyTreeRecursive(resolver, treeUri, childId, out, visited)
                        if (childCount < 0) failed = true else count += childCount
                    } else {
                        if (copyUriToFile(resolver, childUri, out)) count++ else failed = true
                    }
                }
            } ?: run {
                Log.w(TAG, "children query null for $treeUri")
                failed = true
            }
        } catch (e: Exception) {
            Log.e(TAG, "children query failed for $treeUri", e)
            failed = true
        }
        return if (failed) -1 else count
    }

    private fun safeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "instrument"

    /** Klasör içindeki preset .sfz dosyalarını recursive bulur.
     *  "modules" adlı klasörler atlanır (onlar preset değil, include modülleri). */
    fun findAllSfz(dir: File): List<File> {
        val result = mutableListOf<File>()
        dir.listFiles()?.filter { it.isFile && it.extension.equals("sfz", true) }
            ?.sortedBy { it.name.lowercase() }?.let { result.addAll(it) }
        dir.listFiles()?.filter {
            it.isDirectory && !it.name.equals("modules", ignoreCase = true)
        }?.sortedBy { it.name.lowercase() }
            ?.forEach { result.addAll(findAllSfz(it)) }
        return result
    }

    private fun copyUriToFile(resolver: android.content.ContentResolver, uri: Uri, outFile: File): Boolean {
        return try {
            resolver.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output, COPY_BUFFER_SIZE) }
            } != null
        } catch (e: Exception) {
            outFile.delete()
            Log.w(TAG, "copy failed: ${outFile.name}", e)
            false
        }
    }
}
