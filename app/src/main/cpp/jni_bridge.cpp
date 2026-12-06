#include <jni.h>
#include <android/log.h>
#include <cmath>
#include <cstring>
#include <string>
#include <array>
#include <vector>
#include <android/bitmap.h>

#define LOG_TAG "XmcJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace xmc {
    bool start();
    void stop();
    void release();
    void noteOn(int channel, int note, float velocity, float pan);
    void noteOnWithSlide(int channel, int note, float velocity, float slideSeconds, float pan);
    void scheduleMetronomeClick(int64_t offsetFrames, bool accent);
    void noteOff(int channel, int note);
    void setChannelPitchBend(int channel, float semitones);
    void allNotesOff();
    void setChannelGain(int channel, float gain);
    void setChannelPan(int channel, float pan);
    void setChannelMute(int channel, bool mute);
    void setChannelSolo(int channel, bool solo);
    void setMasterGain(float gain);
    void setChannelInstrument(int channel, const char* id);
    void setChannelParam(int channel, int paramId, float value);
    float getChannelParam(int channel, int paramId);
    float getChannelMeterL(int channel);
    float getChannelMeterR(int channel);
    float getMasterMeterL();
    float getMasterMeterR();
    bool renderOffline(float* out, int frames);
    void prepareOfflineRender();
    void setChannelReverb(int channel, bool enabled, float mix, float roomSize, float damping, float preDelayMs);
    void setChannelDelay(int channel, bool enabled, float timeMs, float feedback, float mix, float toneHz, bool pingPong);
    void setChannelChorus(int channel, bool enabled, float rateHz, float depthMs, float mix, float feedback, bool flanger);
    void setChannelEQ(int channel, float low, float mid, float high);
    void setChannelEQEnabled(int channel, bool enabled);
    void setChannelCompressor(int channel, bool enabled, float threshold, float ratio);
    void setChannelBitcrush(int channel, bool enabled, int bits, int downsample);
    void setChannelDistortion(int channel, bool enabled, float drive, float mix);
    void setAapEffectActive(int channel, int slot, bool active);
    void setAapInstrumentActive(int channel, bool active);
    bool readAapEffectInput(int channel, int slot, float* samples, int frames);
    bool writeAapEffectOutput(int channel, int slot, const float* samples, int frames);
    bool writeAapInstrumentOutput(int channel, const float* samples, int frames);

    bool samplerLoad(int channel, const char* wavPath);
    void samplerClear(int channel);
    bool samplerIsLoaded(int channel);
    void samplerSetParam(int channel, int paramId, float value);
    float samplerGetParam(int channel, int paramId);

    // Kayıtlı ses klipleri
    bool loadAudioClip(int channel, int clipId, const char* path);
    void unloadAudioClip(int channel, int clipId);
    void playAudioClip(int channel, int clipId);
    void stopAudioClip(int channel, int clipId);
    void stopAllAudioClips();
    void setAudioClipParam(int channel, int clipId, int paramId, float value);
    float getAudioClipParam(int channel, int clipId, int paramId);

    // SoundFont player
    bool soundFontLoad(int channel, const char* path);
    void soundFontUnload(int channel);
    bool soundFontIsLoaded(int channel);
    int soundFontPresetCount(int channel);
    std::string soundFontPresetInfo(int channel, int index);
    bool soundFontSetPreset(int channel, int bank, int program);
// SFZ player (sfizz)
bool sfzLoad(int channel, const char* path);
void sfzUnload(int channel);
bool sfzIsLoaded(int channel);
bool sfzLoadFailed(int channel);
int sfzActiveVoices(int channel);

    // Sample pad grid
    bool rackLoadPad(int channel, int pad, const char* path);
    void rackClearPad(int channel, int pad);
    void rackTrigger(int channel, int pad, float velocity);
    void rackStopAll(int channel);
    void rackSetEnabled(int channel, bool enabled);
}

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    LOGI("JNI_OnLoad xmc_audio");
    return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeStart(JNIEnv* env, jclass clazz) {
    LOGI("nativeStart");
    return xmc::start() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeStop(JNIEnv* env, jclass clazz) {
    xmc::stop();
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeNoteOn(
    JNIEnv* env, jclass clazz, jint channel, jint note, jfloat velocity, jfloat pan
) {
    xmc::noteOn(channel, note, velocity, pan);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeNoteOnWithSlide(
    JNIEnv* env, jclass clazz, jint channel, jint note, jfloat velocity, jfloat slideSeconds, jfloat pan
) {
    xmc::noteOnWithSlide(channel, note, velocity, slideSeconds, pan);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeScheduleMetronomeClick(
    JNIEnv* env, jclass clazz, jlong offsetFrames, jboolean accent
) {
    xmc::scheduleMetronomeClick(offsetFrames, accent == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeNoteOff(
    JNIEnv* env, jclass clazz, jint channel, jint note
) {
    xmc::noteOff(channel, note);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelPitchBend(
    JNIEnv* env, jclass clazz, jint channel, jfloat semitones
) {
    xmc::setChannelPitchBend(channel, semitones);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeAllNotesOff(JNIEnv* env, jclass clazz) {
    xmc::allNotesOff();
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelGain(
    JNIEnv* env, jclass clazz, jint channel, jfloat gain
) {
    xmc::setChannelGain(channel, gain);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelPan(
    JNIEnv* env, jclass clazz, jint channel, jfloat pan
) {
    xmc::setChannelPan(channel, pan);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelMute(
    JNIEnv* env, jclass clazz, jint channel, jboolean mute
) {
    xmc::setChannelMute(channel, mute == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelSolo(
    JNIEnv* env, jclass clazz, jint channel, jboolean solo
) {
    xmc::setChannelSolo(channel, solo == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetMasterGain(
    JNIEnv* env, jclass clazz, jfloat gain
) {
    xmc::setMasterGain(gain);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelInstrument(
    JNIEnv* env, jclass clazz, jint channel, jstring instrumentId
) {
    const char* id = env->GetStringUTFChars(instrumentId, nullptr);
    if (!id) return;
    xmc::setChannelInstrument(channel, id);
    env->ReleaseStringUTFChars(instrumentId, id);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelParam(
    JNIEnv* env, jclass clazz, jint channel, jint paramId, jfloat value
) {
    xmc::setChannelParam(channel, paramId, value);
}

JNIEXPORT jfloat JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeGetChannelParam(
    JNIEnv* env, jclass clazz, jint channel, jint paramId
) {
    return xmc::getChannelParam(channel, paramId);
}

JNIEXPORT jfloat JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeGetChannelMeterL(
    JNIEnv* env, jclass clazz, jint channel
) {
    return xmc::getChannelMeterL(channel);
}

JNIEXPORT jfloat JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeGetChannelMeterR(
    JNIEnv* env, jclass clazz, jint channel
) {
    return xmc::getChannelMeterR(channel);
}

JNIEXPORT jfloat JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeGetMasterMeterL(JNIEnv* env, jclass clazz) {
    return xmc::getMasterMeterL();
}

JNIEXPORT jfloat JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeGetMasterMeterR(JNIEnv* env, jclass clazz) {
    return xmc::getMasterMeterR();
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelReverb(
    JNIEnv* env, jclass clazz, jint channel, jboolean enabled, jfloat mix,
    jfloat roomSize, jfloat damping, jfloat preDelayMs
) {
    xmc::setChannelReverb(channel, enabled == JNI_TRUE, mix, roomSize, damping, preDelayMs);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelDelay(
    JNIEnv* env, jclass clazz, jint channel, jboolean enabled,
    jfloat timeMs, jfloat feedback, jfloat mix, jfloat toneHz, jboolean pingPong
) {
    xmc::setChannelDelay(channel, enabled == JNI_TRUE, timeMs, feedback, mix, toneHz, pingPong == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelChorus(
    JNIEnv* env, jclass clazz, jint channel, jboolean enabled,
    jfloat rateHz, jfloat depthMs, jfloat mix, jfloat feedback, jboolean flanger
) {
    xmc::setChannelChorus(channel, enabled == JNI_TRUE, rateHz, depthMs, mix, feedback, flanger == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelEQ(
    JNIEnv* env, jclass clazz, jint channel, jfloat low, jfloat mid, jfloat high
) {
    xmc::setChannelEQ(channel, low, mid, high);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelEQEnabled(
    JNIEnv* env, jclass clazz, jint channel, jboolean enabled
) {
    xmc::setChannelEQEnabled(channel, enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelCompressor(
    JNIEnv* env, jclass clazz, jint channel, jboolean enabled,
    jfloat threshold, jfloat ratio
) {
    xmc::setChannelCompressor(channel, enabled == JNI_TRUE, threshold, ratio);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelBitcrush(
    JNIEnv* env, jclass clazz, jint channel, jboolean enabled,
    jint bits, jint downsample
) {
    xmc::setChannelBitcrush(channel, enabled == JNI_TRUE, bits, downsample);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetChannelDistortion(
    JNIEnv* env, jclass clazz, jint channel, jboolean enabled,
    jfloat drive, jfloat mix
) {
    xmc::setChannelDistortion(channel, enabled == JNI_TRUE, drive, mix);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetAapEffectActive(
    JNIEnv* env, jclass clazz, jint channel, jint slot, jboolean active
) {
    xmc::setAapEffectActive(channel, slot, active == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeSetAapInstrumentActive(
    JNIEnv* env, jclass clazz, jint channel, jboolean active
) {
    xmc::setAapInstrumentActive(channel, active == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeReadAapEffectInput(
    JNIEnv* env, jclass clazz, jint channel, jint slot, jfloatArray samples
) {
    constexpr int frames = 256;
    constexpr int sampleCount = frames * 2;
    if (!samples || env->GetArrayLength(samples) < sampleCount) return JNI_FALSE;
    std::array<float, sampleCount> block{};
    if (!xmc::readAapEffectInput(channel, slot, block.data(), frames)) return JNI_FALSE;
    env->SetFloatArrayRegion(samples, 0, sampleCount, block.data());
    return env->ExceptionCheck() ? JNI_FALSE : JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeWriteAapEffectOutput(
    JNIEnv* env, jclass clazz, jint channel, jint slot, jfloatArray samples
) {
    constexpr int frames = 256;
    constexpr int sampleCount = frames * 2;
    if (!samples || env->GetArrayLength(samples) < sampleCount) return JNI_FALSE;
    std::array<float, sampleCount> block{};
    env->GetFloatArrayRegion(samples, 0, sampleCount, block.data());
    if (env->ExceptionCheck()) return JNI_FALSE;
    return xmc::writeAapEffectOutput(channel, slot, block.data(), frames) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeWriteAapInstrumentOutput(
    JNIEnv* env, jclass clazz, jint channel, jfloatArray samples
) {
    constexpr int frames = 256;
    constexpr int sampleCount = frames * 2;
    if (!samples || env->GetArrayLength(samples) < sampleCount) return JNI_FALSE;
    std::array<float, sampleCount> block{};
    env->GetFloatArrayRegion(samples, 0, sampleCount, block.data());
    if (env->ExceptionCheck()) return JNI_FALSE;
    return xmc::writeAapInstrumentOutput(channel, block.data(), frames) ? JNI_TRUE : JNI_FALSE;
}

// ═══════════════════════════════════════════
//  OFFLINE RENDER JNI
// ═══════════════════════════════════════════

JNIEXPORT jboolean JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeRenderOffline(
    JNIEnv* env, jclass clazz, jfloatArray outArr, jint frames
) {
    if (!outArr || frames <= 0 || env->GetArrayLength(outArr) < frames * 2) return JNI_FALSE;
    jfloat* out = env->GetFloatArrayElements(outArr, NULL);
    if (!out) return JNI_FALSE;
    const bool rendered = xmc::renderOffline(out, frames);
    env->ReleaseFloatArrayElements(outArr, out, 0);
    return rendered ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativePrepareOfflineRender(
    JNIEnv* env, jclass clazz
) {
    xmc::prepareOfflineRender();
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_AudioEngine_nativeRelease(
    JNIEnv* env, jclass clazz
) {
    xmc::release();
}

JNIEXPORT jboolean JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSamplerLoad(JNIEnv* e, jclass c, jint ch, jstring path) {
    const char* p = e->GetStringUTFChars(path, nullptr);
    if (!p) return JNI_FALSE;
    bool ok = xmc::samplerLoad(ch, p);
    e->ReleaseStringUTFChars(path, p);
    return ok ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSamplerClear(JNIEnv* e, jclass c, jint ch) {
    xmc::samplerClear(ch);
}
JNIEXPORT jboolean JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSamplerIsLoaded(JNIEnv* e, jclass c, jint ch) {
    return xmc::samplerIsLoaded(ch) ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSamplerSetParam(JNIEnv* e, jclass c, jint ch, jint pid, jfloat v) {
    xmc::samplerSetParam(ch, pid, v);
}
JNIEXPORT jfloat JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSamplerGetParam(JNIEnv* e, jclass c, jint ch, jint pid) {
    return xmc::samplerGetParam(ch, pid);
}



JNIEXPORT jboolean JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeLoadAudioClip(JNIEnv* e, jclass c, jint ch, jint clipId, jstring path) {
    const char* p = e->GetStringUTFChars(path, nullptr);
    if (!p) return JNI_FALSE;
    bool ok = xmc::loadAudioClip(ch, clipId, p);
    e->ReleaseStringUTFChars(path, p);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeUnloadAudioClip(JNIEnv* e, jclass c, jint ch, jint clipId) {
    xmc::unloadAudioClip(ch, clipId);
}

JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativePlayAudioClip(JNIEnv* e, jclass c, jint ch, jint clipId) {
    xmc::playAudioClip(ch, clipId);
}

JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeStopAudioClip(JNIEnv* e, jclass c, jint ch, jint clipId) {
    xmc::stopAudioClip(ch, clipId);
}

JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeStopAllAudioClips(JNIEnv* e, jclass c) {
    xmc::stopAllAudioClips();
}

JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSetAudioClipParam(JNIEnv* e, jclass c, jint ch, jint clipId, jint pid, jfloat v) {
    xmc::setAudioClipParam(ch, clipId, pid, v);
}
JNIEXPORT jfloat JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeGetAudioClipParam(JNIEnv* e, jclass c, jint ch, jint clipId, jint pid) {
    return xmc::getAudioClipParam(ch, clipId, pid);
}

JNIEXPORT jboolean JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSoundFontLoad(JNIEnv* e, jclass c, jint ch, jstring path) {
    const char* p = e->GetStringUTFChars(path, nullptr);
    bool ok = xmc::soundFontLoad(ch, p);
    e->ReleaseStringUTFChars(path, p);
    return ok ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSoundFontUnload(JNIEnv* e, jclass c, jint ch) {
    xmc::soundFontUnload(ch);
}
JNIEXPORT jboolean JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSoundFontIsLoaded(JNIEnv* e, jclass c, jint ch) {
    return xmc::soundFontIsLoaded(ch) ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT jint JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSoundFontPresetCount(JNIEnv* e, jclass c, jint ch) {
    return xmc::soundFontPresetCount(ch);
}
JNIEXPORT jstring JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSoundFontPresetInfo(JNIEnv* e, jclass c, jint ch, jint idx) {
    std::string s = xmc::soundFontPresetInfo(ch, idx);
    return e->NewStringUTF(s.c_str());
}
JNIEXPORT jboolean JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSoundFontSetPreset(JNIEnv* e, jclass c, jint ch, jint bank, jint program) {
    return xmc::soundFontSetPreset(ch, bank, program) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSfzLoad(JNIEnv* e, jclass c, jint ch, jstring path) {
    const char* p = e->GetStringUTFChars(path, nullptr);
    if (!p) return JNI_FALSE;
    bool ok = xmc::sfzLoad(ch, p);
    e->ReleaseStringUTFChars(path, p);
    return ok ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSfzUnload(JNIEnv* e, jclass c, jint ch) {
    xmc::sfzUnload(ch);
}
JNIEXPORT jboolean JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSfzIsLoaded(JNIEnv* e, jclass c, jint ch) {
    return xmc::sfzIsLoaded(ch) ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT jboolean JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSfzLoadFailed(JNIEnv* e, jclass c, jint ch) {
    return xmc::sfzLoadFailed(ch) ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT jint JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeSfzActiveVoices(JNIEnv* e, jclass c, jint ch) {
    return xmc::sfzActiveVoices(ch);
}

JNIEXPORT jboolean JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeRackLoadPad(JNIEnv* e, jclass c, jint ch, jint pad, jstring path) {
    const char* p = e->GetStringUTFChars(path, nullptr);
    if (!p) return JNI_FALSE;
    bool ok = xmc::rackLoadPad(ch, pad, p);
    e->ReleaseStringUTFChars(path, p);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeRackClearPad(JNIEnv* e, jclass c, jint ch, jint pad) {
    xmc::rackClearPad(ch, pad);
}

JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeRackTrigger(JNIEnv* e, jclass c, jint ch, jint pad, jfloat velocity) {
    xmc::rackTrigger(ch, pad, velocity);
}

JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeRackStopAll(JNIEnv* e, jclass c, jint ch) {
    xmc::rackStopAll(ch);
}

JNIEXPORT void JNICALL Java_com_studio_xmc_audio_AudioEngine_nativeRackSetEnabled(JNIEnv* e, jclass c, jint ch, jboolean enabled) {
    xmc::rackSetEnabled(ch, enabled == JNI_TRUE);
}

} // extern "C"
