package com.studio.xmc.audio

import android.util.Log

class AudioEngine {
    companion object {
        private const val TAG = "AudioEngine"
        const val SR = 48000
        const val MAX_CHANNELS = 16
        const val MAX_EFFECT_SLOTS = 8
        const val RACK_PADS = 16
        const val RACK_BASE_NOTE = 36

        // SYNTH PARAMETRELERİ
        const val P_WAVEFORM = 0
        const val P_ATTACK = 1
        const val P_DECAY = 2
        const val P_SUSTAIN = 3
        const val P_RELEASE = 4
        const val P_CUTOFF = 5
        const val P_RESONANCE = 6
        const val P_SYNTH_MONO = 7
        const val P_SYNTH_SLIDE = 8
        const val P_SYNTH_VIBRATO_DEPTH = 9
        const val P_SYNTH_VIBRATO_RATE = 10
        const val P_SYNTH_WAVE_MORPH = 11
        const val P_ANALOG_DETUNE = 12
        const val P_LFO_FILTER = 13
        const val P_LFO_AMP = 14
        const val P_UNISON = 15
        const val P_UNISON_DETUNE = 16
        const val P_PWM = 17
        const val P_FILTER_ENV = 18
        const val P_FILTER_ENV_DECAY = 19

        // EFEKT PARAMETRELERİ
        const val P_REVERB_MIX = 100
        const val P_REVERB_SIZE = 101
        const val P_REVERB_DAMPING = 102
        const val P_REVERB_PRE_DELAY = 103
        const val P_DELAY_TIME = 110
        const val P_DELAY_FEEDBACK = 111
        const val P_DELAY_MIX = 112
        const val P_DELAY_TONE = 113
        const val P_DELAY_PING_PONG = 114
        const val P_EQ_LOW = 120
        const val P_EQ_MID = 121
        const val P_EQ_HIGH = 122
        const val P_EQ_BAND_FREQ_BASE = 150
        const val P_EQ_BAND_GAIN_BASE = 160
        const val P_EQ_BAND_Q_BASE = 170
        const val P_EQ_LOW_CUT_FREQ = 180
        const val P_EQ_HIGH_CUT_FREQ = 181
        const val P_EQ_LOW_CUT_ENABLED = 182
        const val P_EQ_HIGH_CUT_ENABLED = 183
        const val P_COMP_THRESHOLD = 130
        const val P_COMP_RATIO = 131
        const val P_COMP_ATTACK = 132
        const val P_COMP_RELEASE = 133
        const val P_COMP_KNEE = 134
        const val P_COMP_MAKEUP = 135
        const val P_BITCRUSH_BITS = 140
        const val P_BITCRUSH_DOWNSAMPLE = 141
        const val P_DISTORTION_DRIVE = 142
        const val P_DISTORTION_MIX = 143
        const val P_DISTORTION_TONE = 144
        const val P_CHORUS_RATE = 145
        const val P_CHORUS_DEPTH = 146
        const val P_CHORUS_MIX = 147
        const val P_CHORUS_FEEDBACK = 148
        const val P_CHORUS_TYPE = 149

        // SAMPLER PARAMETRELERİ
        const val SAMPLER_ATTACK = 0
        const val SAMPLER_DECAY = 1
        const val SAMPLER_SUSTAIN = 2
        const val SAMPLER_RELEASE = 3
        const val SAMPLER_GAIN = 4
        const val SAMPLER_PITCH = 5
        const val SAMPLER_ROOT_NOTE = 6
        const val SAMPLER_PLAY_MODE = 7
        const val SAMPLER_LOOP = 8

        @Volatile private var isNativeLoaded = false

        init {
            try {
                System.loadLibrary("xmc-native")
                isNativeLoaded = true
                Log.d(TAG, "✅ Native library (xmc-native) loaded successfully!")
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "❌ Could not load native library!", e)
            }
        }
    }

    private fun ensureLoaded(): Boolean {
        if (!isNativeLoaded) Log.e(TAG, "Native library was not loaded at startup!")
        return isNativeLoaded
    }


    // ═══════════════════════════════════════════
    //  JNI FONKSİYONLARI (Stock + AAP)
    // ═══════════════════════════════════════════
    private external fun nativeStart(): Boolean
    private external fun nativeStop()
    private external fun nativeRelease()
    private external fun nativeNoteOn(channel: Int, note: Int, velocity: Float, pan: Float)
    private external fun nativeNoteOnWithSlide(channel: Int, note: Int, velocity: Float, slideSeconds: Float, pan: Float)
    private external fun nativeScheduleMetronomeClick(offsetFrames: Long, accent: Boolean)
    private external fun nativeNoteOff(channel: Int, note: Int)
    private external fun nativeSetChannelPitchBend(channel: Int, semitones: Float)
    private external fun nativeAllNotesOff()
    private external fun nativeSetChannelGain(channel: Int, gain: Float)
    private external fun nativeSetChannelPan(channel: Int, pan: Float)
    private external fun nativeSetChannelMute(channel: Int, mute: Boolean)
    private external fun nativeSetChannelSolo(channel: Int, solo: Boolean)
    private external fun nativeSetMasterGain(gain: Float)
    private external fun nativeSetChannelInstrument(channel: Int, instrumentId: String)
    private external fun nativeSetChannelParam(channel: Int, paramId: Int, value: Float)
    private external fun nativeGetChannelParam(channel: Int, paramId: Int): Float
    private external fun nativeGetChannelMeterL(channel: Int): Float
    private external fun nativeGetChannelMeterR(channel: Int): Float
    private external fun nativeGetMasterMeterL(): Float
    private external fun nativeGetMasterMeterR(): Float
    private external fun nativeRenderOffline(outArr: FloatArray, frames: Int): Boolean
    private external fun nativePrepareOfflineRender()
    private external fun nativeSetChannelReverb(channel: Int, enabled: Boolean, mix: Float, roomSize: Float, damping: Float, preDelayMs: Float)
    private external fun nativeSetChannelDelay(channel: Int, enabled: Boolean, timeMs: Float, feedback: Float, mix: Float, toneHz: Float, pingPong: Boolean)
    private external fun nativeSetChannelChorus(channel: Int, enabled: Boolean, rateHz: Float, depthMs: Float, mix: Float, feedback: Float, flanger: Boolean)
    private external fun nativeSetChannelEQ(channel: Int, low: Float, mid: Float, high: Float)
    private external fun nativeSetChannelEQEnabled(channel: Int, enabled: Boolean)
    private external fun nativeSetChannelCompressor(channel: Int, enabled: Boolean, threshold: Float, ratio: Float)
    private external fun nativeSetChannelBitcrush(channel: Int, enabled: Boolean, bits: Int, downsample: Int)
    private external fun nativeSetChannelDistortion(channel: Int, enabled: Boolean, drive: Float, mix: Float)
    private external fun nativeSetAapEffectActive(channel: Int, slot: Int, active: Boolean)
    private external fun nativeSetAapInstrumentActive(channel: Int, active: Boolean)
    private external fun nativeReadAapEffectInput(channel: Int, slot: Int, samples: FloatArray): Boolean
    private external fun nativeWriteAapEffectOutput(channel: Int, slot: Int, samples: FloatArray): Boolean
    private external fun nativeWriteAapInstrumentOutput(channel: Int, samples: FloatArray): Boolean

    private external fun nativeSamplerLoad(channel: Int, wavPath: String): Boolean
    private external fun nativeSamplerClear(channel: Int)
    private external fun nativeSamplerIsLoaded(channel: Int): Boolean
    private external fun nativeSamplerSetParam(channel: Int, paramId: Int, value: Float)
    private external fun nativeSamplerGetParam(channel: Int, paramId: Int): Float

    // ═══ KAYITLI SES KLİPLERİ ═══
    private external fun nativeLoadAudioClip(channel: Int, clipId: Int, path: String): Boolean
    private external fun nativeUnloadAudioClip(channel: Int, clipId: Int)
    private external fun nativePlayAudioClip(channel: Int, clipId: Int)
    private external fun nativeStopAudioClip(channel: Int, clipId: Int)
    private external fun nativeStopAllAudioClips()

    // ═══ SAMPLE PAD GRID ═══
    private external fun nativeRackLoadPad(channel: Int, pad: Int, path: String): Boolean
    private external fun nativeRackClearPad(channel: Int, pad: Int)
    private external fun nativeRackTrigger(channel: Int, pad: Int, velocity: Float)
    private external fun nativeRackStopAll(channel: Int)
    private external fun nativeRackSetEnabled(channel: Int, enabled: Boolean)

    // ═══════════════════════════════════════════
    //  DURUM
    // ═══════════════════════════════════════════
    @Volatile private var started = false
    val isRunning: Boolean get() = started

    // ═══════════════════════════════════════════
    //  YAŞAM DÖNGÜSÜ
    // ═══════════════════════════════════════════
    @Synchronized
    fun start(): Boolean {
        if (!ensureLoaded()) return false
        if (started) return true
        return try {
            val ok = nativeStart()
            started = ok
            Log.d(TAG, "nativeStart() = $ok")
            ok
        } catch (e: Throwable) {
            Log.e(TAG, "start error", e)
            false
        }
    }

    @Synchronized
    fun stop() {
        if (!started) return
        try { nativeStop() } catch (e: Throwable) { Log.e(TAG, "stop error", e) }
        started = false
    }

    @Synchronized
    fun release() {
        try { nativeRelease() } catch (_: Exception) {}
        started = false
    }

    // ═══════════════════════════════════════════
    //  NOTA API
    // ═══════════════════════════════════════════
    fun noteOn(channelId: Int, note: Int, velocity: Float = 0.8f, pan: Float = 0f) {
        if (!started) start()
        try { nativeNoteOn(channelId.coerceIn(0, MAX_CHANNELS - 1), note, velocity, pan) }
        catch (e: Throwable) { Log.e(TAG, "noteOn error", e) }
    }

    fun noteOnOffline(channelId: Int, note: Int, velocity: Float = 0.8f, pan: Float = 0f) {
        try { nativeNoteOn(channelId.coerceIn(0, MAX_CHANNELS - 1), note, velocity, pan) }
        catch (e: Throwable) { Log.e(TAG, "offline noteOn error", e) }
    }

    fun noteOn(note: Int, velocity: Float = 0.8f, pan: Float = 0f) = noteOn(0, note, velocity, pan)

    fun noteOnWithSlide(channelId: Int, note: Int, velocity: Float, slideSeconds: Float, pan: Float = 0f) {
        if (!started) start()
        try { nativeNoteOnWithSlide(channelId.coerceIn(0, MAX_CHANNELS - 1), note, velocity, slideSeconds, pan) }
        catch (e: Throwable) { Log.e(TAG, "noteOnWithSlide error", e) }
    }

    fun scheduleMetronomeClick(offsetFrames: Long, accent: Boolean) {
        try { nativeScheduleMetronomeClick(offsetFrames, accent) }
        catch (e: Throwable) { Log.e(TAG, "metronome schedule error", e) }
    }

    fun noteOff(channelId: Int, note: Int) {
        try { nativeNoteOff(channelId.coerceIn(0, MAX_CHANNELS - 1), note) }
        catch (e: Throwable) { Log.e(TAG, "noteOff error", e) }
    }

    fun setChannelPitchBend(channelId: Int, semitones: Float) {
        try {
            nativeSetChannelPitchBend(
                channelId.coerceIn(0, MAX_CHANNELS - 1),
                semitones.coerceIn(-2f, 2f)
            )
        } catch (e: Throwable) { Log.e(TAG, "pitch bend error", e) }
    }

    fun noteOffOffline(channelId: Int, note: Int) {
        try { nativeNoteOff(channelId.coerceIn(0, MAX_CHANNELS - 1), note) }
        catch (e: Throwable) { Log.e(TAG, "offline noteOff error", e) }
    }

    fun noteOff(note: Int) = noteOff(0, note)

    fun allNotesOff() {
        try { nativeAllNotesOff() } catch (e: Throwable) { Log.e(TAG, "allNotesOff error", e) }
    }

    // ═══════════════════════════════════════════
    //  MIXER
    // ═══════════════════════════════════════════
    fun setChannelGain(channelId: Int, gain: Float) {
        try { nativeSetChannelGain(channelId.coerceIn(0, MAX_CHANNELS - 1), gain) } catch (_: Throwable) {}
    }
    fun setChannelPan(channelId: Int, pan: Float) {
        try { nativeSetChannelPan(channelId.coerceIn(0, MAX_CHANNELS - 1), pan) } catch (_: Throwable) {}
    }
    fun setChannelMute(channelId: Int, mute: Boolean) {
        try { nativeSetChannelMute(channelId.coerceIn(0, MAX_CHANNELS - 1), mute) } catch (_: Throwable) {}
    }
    fun setChannelSolo(channelId: Int, solo: Boolean) {
        try { nativeSetChannelSolo(channelId.coerceIn(0, MAX_CHANNELS - 1), solo) } catch (_: Throwable) {}
    }
    fun setMasterGain(gain: Float) {
        try { nativeSetMasterGain(gain) } catch (_: Throwable) {}
    }

    // ═══════════════════════════════════════════
    //  ENSTRÜMAN / PARAM
    // ═══════════════════════════════════════════
    fun setChannelInstrument(channelId: Int, instrumentId: String) {
        try { nativeSetChannelInstrument(channelId.coerceIn(0, MAX_CHANNELS - 1), instrumentId) } catch (_: Throwable) {}
    }

    fun setChannelParam(channelId: Int, paramId: Int, value: Float) {
        try { nativeSetChannelParam(channelId.coerceIn(0, MAX_CHANNELS - 1), paramId, value) }
        catch (_: Throwable) {}
    }

    fun getChannelParam(channelId: Int, paramId: Int): Float {
        return try { nativeGetChannelParam(channelId.coerceIn(0, MAX_CHANNELS - 1), paramId) }
        catch (e: UnsatisfiedLinkError) { 0f }
        catch (e: Throwable) { Log.e(TAG, "getChannelParam error", e); 0f }
    }

    // ═══════════════════════════════════════════
    //  EFEKTLER (stock)
    // ═══════════════════════════════════════════
    fun setChannelReverb(
        channelId: Int,
        enabled: Boolean,
        mix: Float = 0.3f,
        roomSize: Float = 0.65f,
        damping: Float = 0.35f,
        preDelayMs: Float = 20f
    ) {
        try {
            nativeSetChannelReverb(
                channelId.coerceIn(0, MAX_CHANNELS - 1), enabled, mix, roomSize, damping, preDelayMs
            )
        } catch (_: Throwable) {}
    }
    fun setChannelDelay(
        channelId: Int,
        enabled: Boolean,
        timeMs: Float = 300f,
        feedback: Float = 0.4f,
        mix: Float = 0.3f,
        toneHz: Float = 12000f,
        pingPong: Boolean = false
    ) {
        try {
            nativeSetChannelDelay(
                channelId.coerceIn(0, MAX_CHANNELS - 1), enabled, timeMs, feedback, mix, toneHz, pingPong
            )
        } catch (_: Throwable) {}
    }
    fun setChannelChorus(
        channelId: Int,
        enabled: Boolean,
        rateHz: Float = 1.0f,
        depthMs: Float = 4.0f,
        mix: Float = 0.5f,
        feedback: Float = 0.2f,
        flanger: Boolean = false
    ) {
        try {
            nativeSetChannelChorus(
                channelId.coerceIn(0, MAX_CHANNELS - 1), enabled, rateHz, depthMs, mix, feedback, flanger
            )
        } catch (_: Throwable) {}
    }
    fun setChannelEQ(channelId: Int, low: Float, mid: Float, high: Float) {
        try { nativeSetChannelEQ(channelId.coerceIn(0, MAX_CHANNELS - 1), low, mid, high) } catch (_: Throwable) {}
    }
    fun setChannelEQEnabled(channelId: Int, enabled: Boolean) {
        try { nativeSetChannelEQEnabled(channelId.coerceIn(0, MAX_CHANNELS - 1), enabled) } catch (_: Throwable) {}
    }
    fun setChannelCompressor(channelId: Int, enabled: Boolean, threshold: Float = 0.7f, ratio: Float = 4f) {
        try { nativeSetChannelCompressor(channelId.coerceIn(0, MAX_CHANNELS - 1), enabled, threshold, ratio) } catch (_: Throwable) {}
    }
    fun setChannelDistortion(channelId: Int, enabled: Boolean, drive: Float = 0.45f, mix: Float = 1f) {
        try { nativeSetChannelDistortion(channelId.coerceIn(0, MAX_CHANNELS - 1), enabled, drive, mix) } catch (_: Throwable) {}
    }
    fun setChannelBitcrush(channelId: Int, enabled: Boolean, bits: Int = 8, downsample: Int = 2) {
        try { nativeSetChannelBitcrush(channelId.coerceIn(0, MAX_CHANNELS - 1), enabled, bits, downsample) } catch (_: Throwable) {}
    }

    fun setAapEffectActive(channelId: Int, slot: Int, active: Boolean) {
        if (active && !started) check(start()) { "Audio output unavailable; XMC could not start AAP effect processing" }
        nativeSetAapEffectActive(
            channelId.coerceIn(0, MAX_CHANNELS - 1),
            slot.coerceIn(0, MAX_EFFECT_SLOTS - 1),
            active
        )
    }

    fun setAapInstrumentActive(channelId: Int, active: Boolean) {
        if (active && !started) check(start()) { "Audio output unavailable; XMC could not start AAP instrument processing" }
        nativeSetAapInstrumentActive(channelId.coerceIn(0, MAX_CHANNELS - 1), active)
    }

    fun readAapEffectInput(channelId: Int, slot: Int, samples: FloatArray): Boolean =
        nativeReadAapEffectInput(
            channelId.coerceIn(0, MAX_CHANNELS - 1),
            slot.coerceIn(0, MAX_EFFECT_SLOTS - 1),
            samples
        )

    fun writeAapEffectOutput(channelId: Int, slot: Int, samples: FloatArray): Boolean =
        nativeWriteAapEffectOutput(
            channelId.coerceIn(0, MAX_CHANNELS - 1),
            slot.coerceIn(0, MAX_EFFECT_SLOTS - 1),
            samples
        )

    fun writeAapInstrumentOutput(channelId: Int, samples: FloatArray): Boolean =
        nativeWriteAapInstrumentOutput(channelId.coerceIn(0, MAX_CHANNELS - 1), samples)

    // ═══════════════════════════════════════════
    //  SAMPLER
    // ═══════════════════════════════════════════
    fun loadSample(channelId: Int, wavPath: String): Boolean {
        return try { nativeSamplerLoad(channelId.coerceIn(0, MAX_CHANNELS - 1), wavPath) } catch (_: Throwable) { false }
    }

    fun clearSample(channelId: Int) {
        try { nativeSamplerClear(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) {}
    }

    fun isSampleLoaded(channelId: Int): Boolean {
        return try { nativeSamplerIsLoaded(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) { false }
    }

    fun setSamplerParam(channelId: Int, paramId: Int, value: Float) {
        try { nativeSamplerSetParam(channelId.coerceIn(0, MAX_CHANNELS - 1), paramId, value) } catch (_: Throwable) {}
    }

    fun getSamplerParam(channelId: Int, paramId: Int): Float {
        return try { nativeSamplerGetParam(channelId.coerceIn(0, MAX_CHANNELS - 1), paramId) } catch (_: Throwable) { 0f }
    }

    // ═══════════════════════════════════════════
    //  KAYITLI SES KLİPLERİ
    // ═══════════════════════════════════════════
    fun loadAudioClip(channelId: Int, clipId: Int, wavPath: String): Boolean {
        return try {
            nativeLoadAudioClip(channelId.coerceIn(0, MAX_CHANNELS - 1), clipId, wavPath)
        } catch (_: Throwable) { false }
    }

    fun unloadAudioClip(channelId: Int, clipId: Int) {
        try { nativeUnloadAudioClip(channelId.coerceIn(0, MAX_CHANNELS - 1), clipId) } catch (_: Throwable) {}
    }

    fun playAudioClip(channelId: Int, clipId: Int) {
        try { nativePlayAudioClip(channelId.coerceIn(0, MAX_CHANNELS - 1), clipId) } catch (_: Throwable) {}
    }

    fun stopAudioClip(channelId: Int, clipId: Int) {
        try { nativeStopAudioClip(channelId.coerceIn(0, MAX_CHANNELS - 1), clipId) } catch (_: Throwable) {}
    }

    fun stopAllAudioClips() {
        try { nativeStopAllAudioClips() } catch (_: Throwable) {}
    }

    // Sample editor parametreleri: 0=gain 1=pitchSemitones 2=fineTuneCents
    // 3=timeStretch 4=fadeInSec 5=fadeOutSec
    private external fun nativeSetAudioClipParam(channel: Int, clipId: Int, paramId: Int, value: Float)
    private external fun nativeGetAudioClipParam(channel: Int, clipId: Int, paramId: Int): Float

    fun setAudioClipParam(channelId: Int, clipId: Int, paramId: Int, value: Float) {
        try { nativeSetAudioClipParam(channelId.coerceIn(0, MAX_CHANNELS - 1), clipId, paramId, value) } catch (_: Throwable) {}
    }

    fun getAudioClipParam(channelId: Int, clipId: Int, paramId: Int): Float {
        return try { nativeGetAudioClipParam(channelId.coerceIn(0, MAX_CHANNELS - 1), clipId, paramId) } catch (_: Throwable) { 0f }
    }

    // ═══ SOUNDFONT ═══
    private external fun nativeSoundFontLoad(channel: Int, path: String): Boolean
    private external fun nativeSoundFontUnload(channel: Int)
    private external fun nativeSoundFontIsLoaded(channel: Int): Boolean
    private external fun nativeSoundFontPresetCount(channel: Int): Int
    private external fun nativeSoundFontPresetInfo(channel: Int, index: Int): String
    private external fun nativeSoundFontSetPreset(channel: Int, bank: Int, program: Int): Boolean

    fun loadSoundFont(channelId: Int, path: String): Boolean {
        return try { nativeSoundFontLoad(channelId.coerceIn(0, MAX_CHANNELS - 1), path) } catch (_: Throwable) { false }
    }
    fun unloadSoundFont(channelId: Int) {
        try { nativeSoundFontUnload(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) {}
    }
    fun isSoundFontLoaded(channelId: Int): Boolean {
        return try { nativeSoundFontIsLoaded(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) { false }
    }
    fun soundFontPresetCount(channelId: Int): Int {
        return try { nativeSoundFontPresetCount(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) { 0 }
    }
    /** "bank|program|name" döndürür */
    fun soundFontPresetInfo(channelId: Int, index: Int): String {
        return try { nativeSoundFontPresetInfo(channelId.coerceIn(0, MAX_CHANNELS - 1), index) } catch (_: Throwable) { "" }
    }
    fun setSoundFontPreset(channelId: Int, bank: Int, program: Int): Boolean {
        return try { nativeSoundFontSetPreset(channelId.coerceIn(0, MAX_CHANNELS - 1), bank, program) } catch (_: Throwable) { false }
    }

    // ═══ SFZ (sfizz) ═══
    private external fun nativeSfzLoad(channel: Int, path: String): Boolean
    private external fun nativeSfzUnload(channel: Int)
    private external fun nativeSfzIsLoaded(channel: Int): Boolean
    private external fun nativeSfzLoadFailed(channel: Int): Boolean
    private external fun nativeSfzActiveVoices(channel: Int): Int

    fun loadSfz(channelId: Int, path: String): Boolean {
        return try { nativeSfzLoad(channelId.coerceIn(0, MAX_CHANNELS - 1), path) } catch (_: Throwable) { false }
    }
    fun unloadSfz(channelId: Int) {
        try { nativeSfzUnload(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) {}
    }
    fun isSfzLoaded(channelId: Int): Boolean {
        return try { nativeSfzIsLoaded(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) { false }
    }
    fun isSfzLoadFailed(channelId: Int): Boolean {
        return try { nativeSfzLoadFailed(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) { false }
    }
    fun sfzActiveVoices(channelId: Int): Int {
        return try { nativeSfzActiveVoices(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) { 0 }
    }

    // ═══════════════════════════════════════════
    //  SAMPLE PAD GRID (drum rack)
    // ═══════════════════════════════════════════
    fun loadRackPad(channelId: Int, pad: Int, wavPath: String): Boolean {
        if (pad !in 0 until RACK_PADS) return false
        return try {
            nativeRackLoadPad(channelId.coerceIn(0, MAX_CHANNELS - 1), pad, wavPath)
        } catch (_: Throwable) { false }
    }

    fun clearRackPad(channelId: Int, pad: Int) {
        if (pad !in 0 until RACK_PADS) return
        try { nativeRackClearPad(channelId.coerceIn(0, MAX_CHANNELS - 1), pad) } catch (_: Throwable) {}
    }

    fun triggerRackPad(channelId: Int, pad: Int, velocity: Float = 1f) {
        if (pad !in 0 until RACK_PADS) return
        try { nativeRackTrigger(channelId.coerceIn(0, MAX_CHANNELS - 1), pad, velocity) } catch (_: Throwable) {}
    }

    fun stopRack(channelId: Int) {
        try { nativeRackStopAll(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) {}
    }

    fun setRackEnabled(channelId: Int, enabled: Boolean) {
        try { nativeRackSetEnabled(channelId.coerceIn(0, MAX_CHANNELS - 1), enabled) } catch (_: Throwable) {}
    }

    // ═══════════════════════════════════════════
    //  METER / OFFLINE
    // ═══════════════════════════════════════════
    fun getChannelLevelL(channelId: Int): Float =
        try { nativeGetChannelMeterL(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) { 0f }
    fun getChannelLevelR(channelId: Int): Float =
        try { nativeGetChannelMeterR(channelId.coerceIn(0, MAX_CHANNELS - 1)) } catch (_: Throwable) { 0f }
    fun getMasterLevelL(): Float = try { nativeGetMasterMeterL() } catch (_: Throwable) { 0f }
    fun getMasterLevelR(): Float = try { nativeGetMasterMeterR() } catch (_: Throwable) { 0f }

    fun renderBlockOffline(outBuffer: FloatArray, frames: Int) {
        require(frames > 0 && outBuffer.size >= frames * 2) {
            "Offline render buffer is smaller than the requested frame count."
        }
        check(ensureLoaded()) { "Native audio engine is unavailable for offline rendering." }
        check(nativeRenderOffline(outBuffer, frames)) {
            "AAP audio processing timed out during offline rendering."
        }
    }

    fun prepareOfflineRender() {
        check(ensureLoaded()) { "Native audio engine is unavailable for offline rendering." }
        nativePrepareOfflineRender()
    }
}
