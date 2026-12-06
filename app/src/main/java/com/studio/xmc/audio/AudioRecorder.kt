package com.studio.xmc.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * Mikrofon/line-in girişini 48 kHz mono 16-bit WAV olarak diske yazar.
 *
 * Kayıt sırasında her [PEAK_BUCKET_FRAMES] çerçeve için min/max tepe değeri
 * toplanır; böylece timeline'da waveform çizmek için dosyayı yeniden okumak
 * gerekmez.
 */
class AudioRecorder(private val context: Context) {

    companion object {
        private const val TAG = "XMC.AudioRecorder"
        const val SAMPLE_RATE = 48_000
        const val MAX_PEAKS = 512
        private const val CHANNEL_MASK = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val READ_FRAMES = 2048
        private const val PEAK_BUCKET_FRAMES = 1024
    }

    data class Result(val file: File, val frames: Int, val peaks: FloatArray) {
        val durationSeconds: Float get() = frames.toFloat() / SAMPLE_RATE
    }

    @Volatile private var recording = false
    @Volatile private var totalFrames = 0
    private var thread: Thread? = null
    private var record: AudioRecord? = null
    private var outputFile: File? = null
    private val bucketMin = ArrayList<Float>(1024)
    private val bucketMax = ArrayList<Float>(1024)

    val isRecording: Boolean get() = recording

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (recording) return false
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_MASK, ENCODING)
        if (minBuffer <= 0) {
            Log.e(TAG, "Invalid minimum buffer: $minBuffer")
            return false
        }
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_MASK,
                ENCODING,
                max(minBuffer * 2, READ_FRAMES * 4)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Could not create AudioRecord", e)
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "Could not initialize AudioRecord (state=${rec.state})")
            rec.release()
            return false
        }

        val dir = File(context.filesDir, "recordings")
        if (!dir.exists() && !dir.mkdirs()) {
            Log.e(TAG, "Could not create recording directory: ${dir.absolutePath}")
            rec.release()
            return false
        }
        val file = File(dir, "rec_${System.currentTimeMillis()}.wav")

        record = rec
        outputFile = file
        totalFrames = 0
        synchronized(bucketMin) { bucketMin.clear(); bucketMax.clear() }
        recording = true
        thread = Thread({ captureLoop(rec, file) }, "XMC.AudioRecorder").apply { start() }
        return true
    }

    /** Kaydı bitirir ve diske yazılan WAV dosyasını döner. */
    fun stop(): Result? {
        if (!recording) return null
        recording = false
        val worker = thread
        thread = null
        worker?.join(3000)
        val file = outputFile ?: return null
        val frames = totalFrames
        record = null
        if (frames <= 0) {
            file.delete()
            return null
        }
        val peaks = synchronized(bucketMin) { buildPeaks() }
        return Result(file, frames, peaks)
    }

    fun cancel() {
        val worker = thread
        recording = false
        thread = null
        worker?.join(1000)
        outputFile?.delete()
        outputFile = null
        record = null
    }

    private fun captureLoop(rec: AudioRecord, file: File) {
        val buffer = ShortArray(READ_FRAMES)
        val bytes = ByteArray(READ_FRAMES * 2)
        var raf: RandomAccessFile? = null
        try {
            raf = RandomAccessFile(file, "rw")
            raf.setLength(0)
            raf.write(ByteArray(44))

            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                Log.e(TAG, "Could not start recording (state=${rec.recordingState})")
                return
            }

            var bucketFrame = 0
            var currentMin = 0f
            var currentMax = 0f

            while (recording) {
                val read = rec.read(buffer, 0, buffer.size)
                if (read <= 0) {
                    if (read == AudioRecord.ERROR_INVALID_OPERATION || read == AudioRecord.ERROR_BAD_VALUE) break
                    continue
                }
                for (i in 0 until read) {
                    val s = buffer[i].toInt()
                    bytes[i * 2] = (s and 0xFF).toByte()
                    bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                    val f = s / 32768f
                    if (bucketFrame == 0) {
                        currentMin = f
                        currentMax = f
                    } else {
                        if (f < currentMin) currentMin = f
                        if (f > currentMax) currentMax = f
                    }
                    bucketFrame++
                    if (bucketFrame >= PEAK_BUCKET_FRAMES) {
                        synchronized(bucketMin) {
                            bucketMin.add(currentMin)
                            bucketMax.add(currentMax)
                        }
                        bucketFrame = 0
                    }
                }
                raf.write(bytes, 0, read * 2)
                totalFrames += read
            }

            if (bucketFrame > 0) {
                synchronized(bucketMin) {
                    bucketMin.add(currentMin)
                    bucketMax.add(currentMax)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during recording", e)
        } finally {
            try {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop()
            } catch (_: Exception) {
            }
            rec.release()
            try {
                raf?.let {
                    writeHeader(it, totalFrames)
                    it.close()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Could not close WAV file", e)
            }
        }
    }

    private fun writeHeader(file: RandomAccessFile, frames: Int) {
        val dataSize = frames * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + dataSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(SAMPLE_RATE)
            putInt(SAMPLE_RATE * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()
        file.seek(0)
        file.write(header)
    }

    private fun buildPeaks(): FloatArray {
        val count = bucketMin.size
        if (count == 0) return FloatArray(0)
        val target = min(MAX_PEAKS, count)
        val peaks = FloatArray(target * 2)
        for (i in 0 until target) {
            val from = i * count / target
            val to = max(from + 1, (i + 1) * count / target)
            var lo = 1f
            var hi = -1f
            for (j in from until to) {
                lo = min(lo, bucketMin[j])
                hi = max(hi, bucketMax[j])
            }
            peaks[i * 2] = lo
            peaks[i * 2 + 1] = hi
        }
        return peaks
    }
}
