package com.studio.xmc.export

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.studio.xmc.TrackManager
import com.studio.xmc.audio.AudioEngine
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class AudioExportFormat(val extension: String, val mimeType: String) {
    WAV("wav", "audio/wav"),
    MP3("mp3", "audio/mpeg"),
    OGG("ogg", "audio/ogg")
}

data class ExportResult(val uri: Uri, val displayName: String)

/**
 * Renders the project offline as PCM, then writes a real WAV, MP3, or Ogg/Opus file.
 */
object WaveExporter {

    private const val TAG = "WaveExporter"
    private const val SAMPLE_RATE = 48000
    private const val CHANNELS = 2
    private const val PCM_BYTES_PER_FRAME = CHANNELS * 2
    private const val BLOCK_FRAMES = 4096
    private const val AAP_BLOCK_FRAMES = 256

    /**
     * Estimates the rendered length in seconds, including two bars for effect tails.
     */
    fun estimateDuration(trackManager: TrackManager, bpm: Float): Float {
        val safeBpm = bpm.coerceAtLeast(1f)
        val lastBar = trackManager.clips
            .filterNot { it.muted }
            .maxOfOrNull { it.startBar + it.lengthBars }
            ?.takeIf { it > 0f } ?: 4f
        return (lastBar + 2f) * 240f / safeBpm
    }

    fun export(
        context: Context,
        trackManager: TrackManager,
        audioEngine: AudioEngine,
        bpm: Float,
        durationSeconds: Float,
        format: AudioExportFormat,
        progress: (Float) -> Unit,
        noteOn: ((Int, Int, Float) -> Unit)? = null,
        noteOff: ((Int, Int) -> Unit)? = null
    ): ExportResult {
        require((noteOn == null) == (noteOff == null)) {
            "Offline note-on and note-off routing must be provided together."
        }
        require(durationSeconds.isFinite() && durationSeconds > 0f) {
            "Export duration must be greater than zero."
        }
        val totalFramesLong = (durationSeconds.toDouble() * SAMPLE_RATE).roundToLong()
        require(totalFramesLong > 0 && totalFramesLong <= Int.MAX_VALUE.toLong()) {
            "Export duration is too long."
        }

        val wasRunning = audioEngine.isRunning
        var pcmFile: File? = null
        var encodedFile: File? = null
        try {
            if (wasRunning) {
                audioEngine.allNotesOff()
                audioEngine.stop()
            }
            audioEngine.prepareOfflineRender()

            pcmFile = File.createTempFile("xmc-render-", ".pcm", context.cacheDir)
            renderPcm(
                pcmFile,
                trackManager,
                audioEngine,
                bpm,
                totalFramesLong.toInt(),
                progress,
                noteOn,
                noteOff
            )

            encodedFile = File.createTempFile(
                "xmc-export-",
                ".${format.extension}",
                context.cacheDir
            )
            when (format) {
                AudioExportFormat.WAV -> writeWav(pcmFile, encodedFile)
                AudioExportFormat.MP3 -> encodeMp3(pcmFile, encodedFile)
                AudioExportFormat.OGG -> encodeOggOpus(pcmFile, encodedFile)
            }

            val displayName = "XMC_${System.currentTimeMillis()}.${format.extension}"
            val uri = publish(context, encodedFile, displayName, format.mimeType)
            progress(1f)
            return ExportResult(uri, displayName)
        } finally {
            audioEngine.allNotesOff()
            pcmFile?.delete()
            encodedFile?.delete()
            if (wasRunning && !audioEngine.start()) {
                throw IllegalStateException("Audio engine could not be restarted after export.")
            }
        }
    }

    private data class NoteEvent(
        val frame: Int,
        val channelId: Int,
        val pitch: Int,
        val velocity: Float,
        val isNoteOn: Boolean
    )

    private data class AudioClipEvent(
        val frame: Int,
        val channelId: Int,
        val clipId: Int,
        val start: Boolean
    )

    private fun renderPcm(
        file: File,
        trackManager: TrackManager,
        audioEngine: AudioEngine,
        bpm: Float,
        totalFrames: Int,
        progress: (Float) -> Unit,
        noteOn: ((Int, Int, Float) -> Unit)?,
        noteOff: ((Int, Int) -> Unit)?
    ) {
        val events = collectNoteEvents(trackManager, bpm)
        val audioEvents = collectAudioClipEvents(trackManager, bpm)
        val aapBlockRendering = trackManager.tracks.any { it.hasAapPlugin || it.aapEffects.isNotEmpty() }
        val buffer = FloatArray(BLOCK_FRAMES * CHANNELS)
        val pcmBytes = ByteArray(BLOCK_FRAMES * PCM_BYTES_PER_FRAME)
        var eventIndex = 0
        var audioEventIndex = 0
        var frameIndex = 0
        var nextProgressFrame = SAMPLE_RATE
        audioEngine.stopAllAudioClips()

        BufferedOutputStream(FileOutputStream(file)).use { output ->
            while (frameIndex < totalFrames) {
                while (eventIndex < events.size && events[eventIndex].frame <= frameIndex) {
                    val event = events[eventIndex++]
                    if (event.isNoteOn) {
                        if (noteOn != null) noteOn(event.channelId, event.pitch, event.velocity)
                        else audioEngine.noteOnOffline(event.channelId, event.pitch, event.velocity)
                    } else {
                        if (noteOff != null) noteOff(event.channelId, event.pitch)
                        else audioEngine.noteOffOffline(event.channelId, event.pitch)
                    }
                }

                while (audioEventIndex < audioEvents.size && audioEvents[audioEventIndex].frame <= frameIndex) {
                    val audioEvent = audioEvents[audioEventIndex++]
                    if (audioEvent.start) {
                        audioEngine.playAudioClip(audioEvent.channelId, audioEvent.clipId)
                    } else {
                        audioEngine.stopAudioClip(audioEvent.channelId, audioEvent.clipId)
                    }
                }

                val nextNoteFrame = events.getOrNull(eventIndex)?.frame ?: totalFrames
                val nextAudioFrame = audioEvents.getOrNull(audioEventIndex)?.frame ?: totalFrames
                val maxBlock = if (aapBlockRendering) AAP_BLOCK_FRAMES else BLOCK_FRAMES
                val framesToWrite = if (aapBlockRendering) {
                    minOf(maxBlock, totalFrames - frameIndex)
                } else {
                    minOf(
                        maxBlock,
                        totalFrames - frameIndex,
                        (minOf(nextNoteFrame, nextAudioFrame) - frameIndex).coerceAtLeast(1)
                    )
                }
                audioEngine.renderBlockOffline(buffer, framesToWrite)

                val pcmBuffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until framesToWrite * CHANNELS) {
                    val sample = buffer[i].coerceIn(-1f, 1f)
                    val pcm = if (sample <= -1f) Short.MIN_VALUE
                    else (sample * Short.MAX_VALUE).roundToInt().toShort()
                    pcmBuffer.putShort(pcm)
                }
                output.write(pcmBytes, 0, framesToWrite * PCM_BYTES_PER_FRAME)
                frameIndex += framesToWrite

                if (frameIndex >= nextProgressFrame) {
                    progress(frameIndex.toFloat() / totalFrames)
                    nextProgressFrame += SAMPLE_RATE
                }
            }
        }
        audioEngine.allNotesOff()
        audioEngine.stopAllAudioClips()
    }

    private fun collectNoteEvents(trackManager: TrackManager, bpm: Float): List<NoteEvent> {
        val events = mutableListOf<NoteEvent>()
        val safeBpm = bpm.coerceAtLeast(1f)
        val secondsPerStep = 60f / safeBpm / 4f

        trackManager.clips.forEach { clip ->
            if (clip.muted) return@forEach
            val channelId = trackManager.tracks.indexOfFirst { it.id == clip.trackId }
            if (channelId < 0) return@forEach

            val clipStartSteps = clip.startBar * 16f
            val clipLenSteps = clip.lengthBars * 16f
            val loopSteps = clip.loopSteps
            clip.notes.forEach { note ->
                val vel = (note.velocity * trackManager.fadeFactor(clip, note.startStep, note.startStep + note.lengthSteps))
                    .coerceIn(0.05f, 1f)
                val startStep = clipStartSteps + note.startStep
                val endStep = startStep + note.lengthSteps
                if (loopSteps > 0 && note.startStep + note.lengthSteps <= loopSteps) {
                    var iterStart = startStep
                    while (iterStart < clipStartSteps + clipLenSteps) {
                        val iterEnd = iterStart + note.lengthSteps
                        events.add(NoteEvent((iterStart * secondsPerStep * SAMPLE_RATE).roundToInt(), channelId, note.pitch, vel, true))
                        events.add(NoteEvent((iterEnd * secondsPerStep * SAMPLE_RATE).roundToInt(), channelId, note.pitch, vel, false))
                        iterStart += loopSteps
                    }
                } else {
                    events.add(NoteEvent((startStep * secondsPerStep * SAMPLE_RATE).roundToInt(), channelId, note.pitch, vel, true))
                    events.add(NoteEvent((endStep * secondsPerStep * SAMPLE_RATE).roundToInt(), channelId, note.pitch, vel, false))
                }
            }
        }
        return events.sortedBy { it.frame }
    }

    private fun collectAudioClipEvents(trackManager: TrackManager, bpm: Float): List<AudioClipEvent> {
        val events = mutableListOf<AudioClipEvent>()
        val safeBpm = bpm.coerceAtLeast(1f)
        val secondsPerBar = 240f / safeBpm

        trackManager.clips.forEach { clip ->
            if (!clip.isAudio || clip.muted) return@forEach
            val channelId = trackManager.tracks.indexOfFirst { it.id == clip.trackId }
            if (channelId < 0) return@forEach
            val startFrame = (clip.startBar * secondsPerBar * SAMPLE_RATE).roundToInt().coerceAtLeast(0)
            val endFrame = ((clip.startBar + clip.lengthBars) * secondsPerBar * SAMPLE_RATE)
                .roundToInt()
                .coerceAtLeast(startFrame)
            events.add(AudioClipEvent(startFrame, channelId, clip.id, true))
            events.add(AudioClipEvent(endFrame, channelId, clip.id, false))
        }
        return events.sortedBy { it.frame }
    }

    internal fun writeWav(pcmFile: File, wavFile: File) {
        val dataSize = pcmFile.length()
        if (dataSize > Int.MAX_VALUE - 36) throw IOException("WAV export is too large.")
        val byteRate = SAMPLE_RATE * PCM_BYTES_PER_FRAME
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt((36 + dataSize).toInt())
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(CHANNELS.toShort())
            putInt(SAMPLE_RATE)
            putInt(byteRate)
            putShort(PCM_BYTES_PER_FRAME.toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize.toInt())
        }.array()
        FileOutputStream(wavFile).use { output ->
            output.write(header)
            FileInputStream(pcmFile).use { it.copyTo(output) }
        }
    }

    internal fun encodeMp3(pcmFile: File, mp3File: File) {
        val encoder = Mp3EncoderNative.create(SAMPLE_RATE, 192)
        check(encoder != 0L) { "MP3 encoder could not be initialized." }
        try {
            val inputBytes = ByteArray(BLOCK_FRAMES * PCM_BYTES_PER_FRAME)
            BufferedInputStream(FileInputStream(pcmFile)).use { input ->
                BufferedOutputStream(FileOutputStream(mp3File)).use { output ->
                    while (true) {
                        var count = 0
                        while (count < inputBytes.size) {
                            val read = input.read(inputBytes, count, inputBytes.size - count)
                            if (read < 0) break
                            count += read
                        }
                        if (count == 0) break
                        check(count % PCM_BYTES_PER_FRAME == 0) { "Invalid PCM data for MP3 encoding." }

                        val samples = ShortArray(count / 2)
                        ByteBuffer.wrap(inputBytes, 0, count)
                            .order(ByteOrder.LITTLE_ENDIAN)
                            .asShortBuffer()
                            .get(samples)
                        val encoded = Mp3EncoderNative.encode(encoder, samples)
                            ?: throw IOException("MP3 encoding failed.")
                        output.write(encoded)
                        if (count < inputBytes.size) break
                    }
                    val tail = Mp3EncoderNative.flush(encoder)
                        ?: throw IOException("MP3 encoder could not finish the file.")
                    output.write(tail)
                }
            }
        } finally {
            Mp3EncoderNative.close(encoder)
        }
    }

    internal fun encodeOggOpus(pcmFile: File, oggFile: File) {
        val codec = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        } catch (e: Exception) {
            throw IOException("This Android device does not provide an Opus encoder for OGG export.", e)
        }
        val muxer = try {
            MediaMuxer(oggFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
        } catch (e: Exception) {
            codec.release()
            throw e
        }
        var muxerStarted = false
        var trackIndex = -1
        try {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_OPUS,
                SAMPLE_RATE,
                CHANNELS
            ).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, BLOCK_FRAMES * PCM_BYTES_PER_FRAME)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            val inputBytes = ByteArray(BLOCK_FRAMES * PCM_BYTES_PER_FRAME)
            var inputEnded = false
            var outputEnded = false
            var submittedFrames = 0L
            val info = MediaCodec.BufferInfo()

            BufferedInputStream(FileInputStream(pcmFile)).use { input ->
                while (!outputEnded) {
                    if (!inputEnded) {
                        val inputIndex = codec.dequeueInputBuffer(10_000)
                        if (inputIndex >= 0) {
                            val inputBuffer = codec.getInputBuffer(inputIndex)
                                ?: throw IOException("Opus encoder returned no input buffer.")
                            inputBuffer.clear()
                            val bytesRead = input.read(inputBytes, 0, minOf(inputBytes.size, inputBuffer.remaining()))
                            if (bytesRead < 0) {
                                codec.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    0,
                                    submittedFrames * 1_000_000L / SAMPLE_RATE,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputEnded = true
                            } else {
                                if (bytesRead % PCM_BYTES_PER_FRAME != 0) {
                                    throw IOException("Invalid PCM data for OGG encoding.")
                                }
                                inputBuffer.put(inputBytes, 0, bytesRead)
                                val frames = bytesRead / PCM_BYTES_PER_FRAME
                                codec.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    bytesRead,
                                    submittedFrames * 1_000_000L / SAMPLE_RATE,
                                    0
                                )
                                submittedFrames += frames
                            }
                        }
                    }

                    var draining = true
                    while (draining) {
                        when (val outputIndex = codec.dequeueOutputBuffer(info, 0)) {
                            MediaCodec.INFO_TRY_AGAIN_LATER -> draining = false
                            MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                trackIndex = muxer.addTrack(codec.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                            else -> if (outputIndex >= 0) {
                                val outputBuffer = codec.getOutputBuffer(outputIndex)
                                if (info.size > 0 &&
                                    info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                                ) {
                                    check(muxerStarted && outputBuffer != null) {
                                        "Opus encoder did not produce a muxable stream."
                                    }
                                    outputBuffer.position(info.offset)
                                    outputBuffer.limit(info.offset + info.size)
                                    muxer.writeSampleData(trackIndex, outputBuffer, info)
                                }
                                outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                codec.releaseOutputBuffer(outputIndex, false)
                            }
                        }
                    }
                }
            }
            check(muxerStarted) { "Opus encoder produced no output stream." }
        } finally {
            try {
                codec.stop()
            } catch (_: IllegalStateException) {
                Log.w(TAG, "Opus encoder was not running during cleanup")
            }
            codec.release()
            if (muxerStarted) muxer.stop()
            muxer.release()
        }
    }

    private fun publish(
        context: Context,
        sourceFile: File,
        displayName: String,
        mimeType: String
    ): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(
                MediaStore.Audio.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_MUSIC}/XMC Studio/Exports"
            )
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create an export file in Music/XMC Studio/Exports.")

        try {
            val output = resolver.openOutputStream(uri, "w")
                ?: throw IOException("Could not open the export file for writing.")
            output.use { stream ->
                FileInputStream(sourceFile).use { it.copyTo(stream) }
            }
            val published = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            if (resolver.update(uri, published, null, null) != 1) {
                throw IOException("Could not publish the exported audio file.")
            }
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
