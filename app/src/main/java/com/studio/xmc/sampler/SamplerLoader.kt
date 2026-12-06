package com.studio.xmc.sampler

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.File

/**
 * WAV sample yükleme yardımcısı.
 *
 * - Android file picker açar
 * - Seçilen URI'yi kalıcı sample klasörüne kopyalar
 * - Native sampler'a path verir
 */
object SamplerLoader {

    const val TAG = "SamplerLoader"
    const val REQUEST_CODE = 2001

    /** File picker intent'i oluştur */
    fun createPickerIntent(): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "audio/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
    }

    /** URI'yi kalıcı app storage'a kopyala, path döndür */
    fun copyToStorage(context: Context, uri: Uri): String? {
        var partialFile: File? = null
        return try {
            // Dosya adını al
            var fileName = "sample_${System.currentTimeMillis()}.wav"
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIdx >= 0 && cursor.moveToFirst()) {
                    val name = cursor.getString(nameIdx)
                    if (!name.isNullOrEmpty()) fileName = name
                }
            }

            val samplesDir = File(context.filesDir, "samples")
            if (!samplesDir.exists() && !samplesDir.mkdirs()) return null
            fileName = File(fileName).name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                .ifBlank { "sample_${System.currentTimeMillis()}.wav" }
            val base = File(fileName).nameWithoutExtension
            val extension = File(fileName).extension
            var outFile = File(samplesDir, fileName)
            if (outFile.exists()) {
                val suffix = System.currentTimeMillis()
                outFile = File(samplesDir, "${base}_$suffix${if (extension.isEmpty()) "" else ".$extension"}")
            }
            val stagingFile = File(samplesDir, "${outFile.name}.part")
            partialFile = stagingFile

            context.contentResolver.openInputStream(uri)?.use { input ->
                stagingFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return null
            if (!stagingFile.renameTo(outFile)) {
                return null
            }

            Log.d(TAG, "Sample stored: ${outFile.absolutePath} (${outFile.length()} bytes)")
            outFile.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "copyToStorage failed", e)
            null
        } finally {
            partialFile?.takeIf { it.exists() }?.delete()
        }
    }
}
