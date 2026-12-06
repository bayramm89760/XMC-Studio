#include <jni.h>
#include <oboe/Oboe.h>
#include <android/log.h>
#include <cmath>

#define LOG_TAG "OboeTest"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

class ToneGenerator : public oboe::AudioStreamDataCallback {
public:
    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream *stream,
        void *audioData,
        int32_t numFrames
    ) override {
        float *out = static_cast<float*>(audioData);
        int32_t channels = stream->getChannelCount();
        float sampleRate = stream->getSampleRate();
        float twoPi = 6.28318530718f;

        for (int32_t i = 0; i < numFrames; i++) {
            float sample = std::sin(twoPi * phase_) * 0.3f;
            for (int32_t ch = 0; ch < channels; ch++) {
                *out++ = sample;
            }
            phase_ += 440.0f / sampleRate;
            if (phase_ >= 1.0f) phase_ -= 1.0f;
        }
        return oboe::DataCallbackResult::Continue;
    }

private:
    float phase_ = 0.0f;
};

static ToneGenerator *gGenerator = nullptr;
static oboe::AudioStream *gStream = nullptr;

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_studio_xmc_audio_OboeTest_nativeStart(JNIEnv* env, jclass clazz) {
    if (gStream != nullptr) {
        LOGI("Stream already running");
        return JNI_TRUE;
    }

    gGenerator = new ToneGenerator();

    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output);
    builder.setPerformanceMode(oboe::PerformanceMode::LowLatency);
    builder.setSharingMode(oboe::SharingMode::Exclusive);
    builder.setFormat(oboe::AudioFormat::Float);
    builder.setChannelCount(oboe::ChannelCount::Stereo);
    builder.setSampleRate(48000);
    builder.setDataCallback(gGenerator);

    oboe::Result result = builder.openStream(&gStream);
    if (result != oboe::Result::OK) {
        LOGE("openStream error: %s", oboe::convertToText(result));
        delete gGenerator;
        gGenerator = nullptr;
        gStream = nullptr;
        return JNI_FALSE;
    }

    LOGI("Stream opened: sampleRate=%d, channels=%d",
         gStream->getSampleRate(), gStream->getChannelCount());

    result = gStream->requestStart();
    if (result != oboe::Result::OK) {
        LOGE("requestStart error: %s", oboe::convertToText(result));
        gStream->close();
        gStream = nullptr;
        delete gGenerator;
        gGenerator = nullptr;
        return JNI_FALSE;
    }

    LOGI("Oboe stream running");
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_audio_OboeTest_nativeStop(JNIEnv* env, jclass clazz) {
    if (gStream != nullptr) {
        gStream->requestStop();
        gStream->close();
        gStream = nullptr;
        LOGI("Stream closed");
    }
    if (gGenerator != nullptr) {
        delete gGenerator;
        gGenerator = nullptr;
    }
}

}
