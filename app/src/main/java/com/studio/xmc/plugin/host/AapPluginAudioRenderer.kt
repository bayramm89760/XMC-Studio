package com.studio.xmc.plugin.host

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.studio.xmc.audio.AudioEngine
import org.androidaudioplugin.PortInformation
import org.androidaudioplugin.hosting.InstanceState
import org.androidaudioplugin.hosting.NativeRemotePluginInstance
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

internal class AapPluginAudioRenderer(
    private val instance: NativeRemotePluginInstance,
    private val onError: (Exception) -> Unit,
    private val audioEngine: AudioEngine? = null,
    private val channelIndex: Int? = null,
    private val isEffect: Boolean = false,
    private val effectSlot: Int = 0
) : AutoCloseable {
    companion object {
        private const val TAG = "AapAudioRenderer"
        private const val FRAMES_PER_BLOCK = 256
        private const val CONTROL_BYTES_PER_BLOCK = 0x10000
        private const val PROCESS_TIMEOUT_NANOSECONDS = 1_000_000_000L
    }

    private val sampleRate = if (channelIndex != null) {
        48_000
    } else {
        AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: 48_000
    }
    private val audioPorts = (0 until instance.getPortCount()).map(instance::getPort)
        .filter { it.content == PortInformation.PORT_CONTENT_TYPE_AUDIO }
    private val audioOutputPorts = audioPorts
        .filter { it.direction == PortInformation.PORT_DIRECTION_OUTPUT }
        .map { it.index }
    private val audioInputPorts = audioPorts
        .filter { it.direction == PortInformation.PORT_DIRECTION_INPUT }
        .map { it.index }
    private val midi2Input = (0 until instance.getPortCount())
        .map(instance::getPort)
        .any {
            it.direction == PortInformation.PORT_DIRECTION_INPUT &&
                it.content == PortInformation.PORT_CONTENT_TYPE_MIDI2
        }
    private val outputByteCount = FRAMES_PER_BLOCK * Float.SIZE_BYTES
    private val silence = ByteBuffer.allocateDirect(outputByteCount).order(ByteOrder.nativeOrder())
    private val inputBuffers = audioInputPorts.map {
        ByteBuffer.allocateDirect(outputByteCount).order(ByteOrder.nativeOrder())
    }
    private val outputBuffers = audioOutputPorts.map {
        ByteBuffer.allocateDirect(outputByteCount).order(ByteOrder.nativeOrder())
    }
    private val stereoBlock = FloatArray(FRAMES_PER_BLOCK * 2)
    private val effectInputBlock = FloatArray(FRAMES_PER_BLOCK * 2)
    private val midiEvent = ByteBuffer.allocateDirect(if (midi2Input) 2 * Int.SIZE_BYTES else Int.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
    private val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val loggedAudioOutput = AtomicBoolean(false)
    private val audioTrack = if (channelIndex == null) createAudioTrack() else null
    private var worker: Thread? = null
    private var playbackStarted = false
    private var channelBridgeEnabled = false
    val isRunning: Boolean
        get() = running.get()

    fun start() {
        check(!closed.get()) { "AAP audio renderer is closed" }
        check(worker == null) { "AAP audio renderer has already started" }
        check(audioOutputPorts.isNotEmpty()) { "AAP plugin has no audio output ports" }
        if (channelIndex != null) {
            checkNotNull(audioEngine) { "XMC audio engine is required for AAP channel routing" }
            if (isEffect) check(audioInputPorts.isNotEmpty()) { "AAP effect has no audio input ports" }
        }

        instance.prepare(FRAMES_PER_BLOCK, sampleRate, CONTROL_BYTES_PER_BLOCK)
        check(instance.state != InstanceState.ERROR) { "AAP plugin failed to prepare for audio processing" }
        instance.activate()
        check(instance.state == InstanceState.ACTIVE) { "AAP plugin failed to activate for audio processing" }

        if (channelIndex != null) {
            if (isEffect) audioEngine!!.setAapEffectActive(channelIndex, effectSlot, true)
            else audioEngine!!.setAapInstrumentActive(channelIndex, true)
            channelBridgeEnabled = true
        } else {
            audioTrack!!.play()
            playbackStarted = true
        }
        running.set(true)
        worker = Thread(::processAudio, "AAP.AudioRenderer").apply { start() }
    }

    fun noteOn(note: Int, velocity: Float) {
        val velocity7 = (velocity.coerceIn(0f, 1f) * 127f).roundToInt().coerceIn(1, 127)
        sendMidi(0x9, note, velocity7)
    }

    fun noteOff(note: Int) {
        sendMidi(0x8, note, 0)
    }

    fun allNotesOff() {
        sendMidi(0xB, 123, 0)
        sendMidi(0xB, 120, 0)
    }

    fun pitchBend(semitones: Float) {
        if (!running.get() || closed.get()) return
        val normalized = (semitones.coerceIn(-2f, 2f) / 2f).coerceIn(-1f, 1f)
        synchronized(midiEvent) {
            val firstWord = ((if (midi2Input) 0x4 else 0x2) shl 28) or (0xE shl 20)
            if (midi2Input) {
                val valueWord = (((normalized + 1f) * 0.5 * 0xFFFF_FFFFL).toLong())
                    .coerceIn(0L, 0xFFFF_FFFFL).toInt()
                midiEvent.putInt(0, firstWord)
                midiEvent.putInt(Int.SIZE_BYTES, valueWord)
                instance.addEventUmpInput(midiEvent, 2 * Int.SIZE_BYTES)
            } else {
                val pitch = ((normalized + 1f) * 8192f).roundToInt().coerceIn(0, 16383)
                midiEvent.putInt(0, firstWord or ((pitch and 0x7F) shl 8) or ((pitch shr 7) and 0x7F))
                instance.addEventUmpInput(midiEvent, Int.SIZE_BYTES)
            }
        }
    }

    private fun sendMidi(status: Int, data1: Int, data2: Int) {
        if (!running.get() || closed.get()) return
        synchronized(midiEvent) {
            val firstWord = ((if (midi2Input) 0x4 else 0x2) shl 28) or
                (status shl 20) or (data1.coerceIn(0, 127) shl 8)
            if (midi2Input) {
                val valueWord = if (status == 0x8 || status == 0x9) {
                    (data2.coerceIn(0, 127).toLong() * 0xFFFF / 127).toInt() shl 16
                } else {
                    (data2.coerceIn(0, 127).toLong() * 0xFFFF_FFFFL / 127).toInt()
                }
                midiEvent.putInt(0, firstWord)
                midiEvent.putInt(Int.SIZE_BYTES, valueWord)
                instance.addEventUmpInput(midiEvent, 2 * Int.SIZE_BYTES)
            } else {
                midiEvent.putInt(0, firstWord or data2.coerceIn(0, 127))
                instance.addEventUmpInput(midiEvent, Int.SIZE_BYTES)
            }
        }
    }

    private fun processAudio() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        try {
            while (running.get()) {
                if (channelIndex != null && isEffect) {
                    if (!audioEngine!!.readAapEffectInput(channelIndex, effectSlot, effectInputBlock)) {
                        Thread.sleep(1)
                        continue
                    }
                    fillEffectInputPorts()
                } else {
                    audioInputPorts.forEach { instance.setPortBuffer(it, silence, outputByteCount) }
                }
                instance.process(FRAMES_PER_BLOCK, PROCESS_TIMEOUT_NANOSECONDS)
                check(instance.state != InstanceState.ERROR) { "AAP plugin disconnected while processing audio" }

                outputBuffers.forEachIndexed { index, buffer ->
                    buffer.clear()
                    instance.getPortBuffer(audioOutputPorts[index], buffer, outputByteCount)
                }
                var peak = 0f
                for (frame in 0 until FRAMES_PER_BLOCK) {
                    val rawLeft = outputBuffers[0].getFloat(frame * Float.SIZE_BYTES)
                    val rawRight = if (outputBuffers.size > 1) {
                        outputBuffers[1].getFloat(frame * Float.SIZE_BYTES)
                    } else rawLeft
                    if (rawLeft.isFinite()) peak = maxOf(peak, abs(rawLeft))
                    if (rawRight.isFinite()) peak = maxOf(peak, abs(rawRight))
                    stereoBlock[frame * 2] = rawLeft.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f
                    stereoBlock[frame * 2 + 1] = rawRight.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f
                }
                if (peak > 0.0001f && loggedAudioOutput.compareAndSet(false, true))
                    Log.i(TAG, "AAP plugin produced audio (peak=$peak)")

                if (channelIndex != null) {
                    while (running.get()) {
                        val written = if (isEffect) {
                            audioEngine!!.writeAapEffectOutput(channelIndex, effectSlot, stereoBlock)
                        } else {
                            audioEngine!!.writeAapInstrumentOutput(channelIndex, stereoBlock)
                        }
                        if (written) break
                        Thread.sleep(1)
                    }
                } else {
                    var offset = 0
                    while (offset < stereoBlock.size && running.get()) {
                        val written = audioTrack!!.write(
                            stereoBlock,
                            offset,
                            stereoBlock.size - offset,
                            AudioTrack.WRITE_BLOCKING
                        )
                        check(written > 0) { "AAP audio output failed with AudioTrack result $written" }
                        offset += written
                    }
                }
            }
        } catch (e: Exception) {
            if (running.get()) {
                running.set(false)
                Log.e(TAG, "AAP audio processing stopped", e)
                if (channelBridgeEnabled) {
                    try {
                        if (isEffect) audioEngine?.setAapEffectActive(channelIndex!!, effectSlot, false)
                        else audioEngine?.setAapInstrumentActive(channelIndex!!, false)
                        channelBridgeEnabled = false
                    } catch (stopError: Exception) {
                        Log.w(TAG, "Could not disable failed AAP channel routing", stopError)
                    }
                }
                audioTrack?.let { track ->
                    try {
                        track.pause()
                        track.flush()
                    } catch (stopError: IllegalStateException) {
                        Log.w(TAG, "Could not stop failed AAP AudioTrack", stopError)
                    }
                }
                onError(e)
            }
        }
    }

    private fun fillEffectInputPorts() {
        val leftPort = inputBuffers.firstOrNull() ?: return
        val rightPort = inputBuffers.getOrNull(1)
        for (frame in 0 until FRAMES_PER_BLOCK) {
            val left = effectInputBlock[frame * 2]
            val right = effectInputBlock[frame * 2 + 1]
            if (rightPort == null) {
                leftPort.putFloat(frame * Float.SIZE_BYTES, (left + right) * 0.5f)
            } else {
                leftPort.putFloat(frame * Float.SIZE_BYTES, left)
                rightPort.putFloat(frame * Float.SIZE_BYTES, right)
            }
        }
        audioInputPorts.forEachIndexed { index, port ->
            instance.setPortBuffer(port, inputBuffers[index], outputByteCount)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false)
        try {
            if (playbackStarted) {
                audioTrack?.pause()
                audioTrack?.flush()
            }
        } finally {
            worker?.interrupt()
            try {
                worker?.join()
            } finally {
                try {
                    if (instance.state == InstanceState.ACTIVE) instance.deactivate()
                } finally {
                    if (channelBridgeEnabled) {
                        if (isEffect) audioEngine?.setAapEffectActive(channelIndex!!, effectSlot, false)
                        else audioEngine?.setAapInstrumentActive(channelIndex!!, false)
                        channelBridgeEnabled = false
                    }
                    audioTrack?.release()
                }
            }
        }
    }

    private fun createAudioTrack(): AudioTrack {
        val minBufferSize = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        check(minBufferSize > 0) { "Could not determine AAP output buffer size: $minBufferSize" }

        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBufferSize, FRAMES_PER_BLOCK * 2 * Float.SIZE_BYTES * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }
}
