package com.studio.xmc.audio

import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * Timeline'a bırakılan WAV dosyalarının süresini ve waveform tepe
 * değerlerini okur. Dosyanın tamamını belleğe almaz; veri bloğunu
 * parça parça tarar.
 */
object WavFile {

    data class Info(
        val sampleRate: Int,
        val channels: Int,
        val frames: Int,
        val durationSeconds: Float,
        val peaks: FloatArray
    )

    fun analyze(path: String, peakBuckets: Int = 400): Info? {
        val file = File(path)
        if (!file.isFile) return null
        return try {
            FileInputStream(file).use { input ->
                val header = ByteArray(12)
                if (input.read(header) != 12) return null
                if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF") return null
                if (String(header, 8, 4, Charsets.US_ASCII) != "WAVE") return null

                var audioFormat = 0
                var channels = 0
                var sampleRate = 0
                var bits = 0
                var dataOffset = -1L
                var dataSize = 0

                val chunkHeader = ByteArray(8)
                while (input.read(chunkHeader) == 8) {
                    val id = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                    val size = ByteBuffer.wrap(chunkHeader, 4, 4)
                        .order(ByteOrder.LITTLE_ENDIAN).int
                    if (size < 0) break
                    when (id) {
                        "fmt " -> {
                            val fmt = ByteArray(min(size, 40))
                            var read = 0
                            while (read < fmt.size) {
                                val n = input.read(fmt, read, fmt.size - read)
                                if (n <= 0) break
                                read += n
                            }
                            if (fmt.size >= 16) {
                                val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                                audioFormat = bb.short.toInt() and 0xFFFF
                                channels = bb.short.toInt() and 0xFFFF
                                sampleRate = bb.int
                                bb.int // byte rate
                                bb.short // block align
                                bits = bb.short.toInt() and 0xFFFF
                            }
                            val remaining = size - fmt.size
                            if (remaining > 0) input.skip(remaining.toLong())
                        }
                        "data" -> {
                            dataOffset = getDataOffset(input)
                            dataSize = size
                            break
                        }
                        else -> input.skip(size.toLong() + (size % 2))
                    }
                }

                if (dataOffset < 0 || dataSize <= 0 || channels <= 0 || sampleRate <= 0) return null
                if (audioFormat != 1 && audioFormat != 3) return null
                if (bits != 16 && bits != 32) return null

                val bytesPerSample = bits / 8
                val frames = dataSize / (channels * bytesPerSample)
                if (frames <= 0) return null

                val peaks = computePeaks(input, dataOffset, frames, channels, bytesPerSample, audioFormat == 3, peakBuckets)
                Info(
                    sampleRate = sampleRate,
                    channels = channels,
                    frames = frames,
                    durationSeconds = frames.toFloat() / sampleRate,
                    peaks = peaks
                )
            }
        } catch (e: Exception) {
            null
        }
    }

    /** "data" başlığı okunduktan sonra ses verisinin başladığı konum. */
    private fun getDataOffset(input: FileInputStream): Long = input.channel.position()

    private fun computePeaks(
        input: FileInputStream,
        dataOffset: Long,
        frames: Int,
        channels: Int,
        bytesPerSample: Int,
        isFloat: Boolean,
        peakBuckets: Int
    ): FloatArray {
        val bucketCount = peakBuckets.coerceAtLeast(8)
        val framesPerBucket = max(1, frames / bucketCount)
        val out = FloatArray(bucketCount * 2)
        for (i in out.indices) out[i] = if (i % 2 == 0) 0f else 0f

        input.channel.position(dataOffset)
        val frameBytes = channels * bytesPerSample
        val chunkFrames = 8192
        val buffer = ByteArray(chunkFrames * frameBytes)
        var frameIndex = 0
        var bucket = 0
        var bucketMin = 1f
        var bucketMax = -1f
        var bucketFill = 0

        while (frameIndex < frames) {
            val toRead = min(chunkFrames, frames - frameIndex) * frameBytes
            var read = 0
            while (read < toRead) {
                val n = input.read(buffer, read, toRead - read)
                if (n <= 0) break
                read += n
            }
            if (read <= 0) break
            val bb = ByteBuffer.wrap(buffer, 0, read).order(ByteOrder.LITTLE_ENDIAN)
            val availableFrames = read / frameBytes
            for (f in 0 until availableFrames) {
                var value = 0f
                val base = f * frameBytes
                if (isFloat) {
                    value = bb.getFloat(base)
                } else if (bytesPerSample == 2) {
                    value = bb.getShort(base) / 32768f
                } else {
                    value = bb.getInt(base) / 2147483648f
                }
                if (value.isFinite()) {
                    bucketMin = min(bucketMin, value)
                    bucketMax = max(bucketMax, value)
                }
                bucketFill++
                if (bucketFill >= framesPerBucket) {
                    if (bucket < bucketCount) {
                        out[bucket * 2] = bucketMin
                        out[bucket * 2 + 1] = bucketMax
                    }
                    bucket++
                    bucketFill = 0
                    bucketMin = 1f
                    bucketMax = -1f
                }
            }
            frameIndex += availableFrames
        }
        if (bucket > 0 && bucket <= bucketCount) {
            out[(bucket - 1) * 2] = bucketMin
            out[(bucket - 1) * 2 + 1] = bucketMax
        }
        return out
    }
}
