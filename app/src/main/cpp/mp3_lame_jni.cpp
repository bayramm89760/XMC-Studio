#include <jni.h>
#include <lame.h>

#include <algorithm>
#include <vector>

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_studio_xmc_export_Mp3EncoderNative_create(
        JNIEnv*, jobject, jint sampleRate, jint bitrateKbps) {
    lame_t encoder = lame_init();
    if (encoder == nullptr) return 0;

    lame_set_in_samplerate(encoder, sampleRate);
    lame_set_out_samplerate(encoder, sampleRate);
    lame_set_num_channels(encoder, 2);
    lame_set_brate(encoder, bitrateKbps);
    lame_set_quality(encoder, 2);
    lame_set_VBR(encoder, vbr_off);

    if (lame_init_params(encoder) < 0) {
        lame_close(encoder);
        return 0;
    }
    return reinterpret_cast<jlong>(encoder);
}

JNIEXPORT jbyteArray JNICALL
Java_com_studio_xmc_export_Mp3EncoderNative_encode(
        JNIEnv* env, jobject, jlong handle, jshortArray input) {
    auto* encoder = reinterpret_cast<lame_t>(handle);
    if (encoder == nullptr || input == nullptr) return nullptr;

    const jsize sampleCount = env->GetArrayLength(input);
    if ((sampleCount & 1) != 0) return nullptr;

    jboolean isCopy = JNI_FALSE;
    auto* samples = env->GetShortArrayElements(input, &isCopy);
    if (samples == nullptr) return nullptr;

    const int frames = sampleCount / 2;
    const int capacity = static_cast<int>(1.25 * frames + 7200);
    std::vector<unsigned char> encoded(static_cast<size_t>(capacity));
    const int encodedSize = lame_encode_buffer_interleaved(
            encoder,
            reinterpret_cast<short int*>(samples),
            frames,
            encoded.data(),
            capacity);
    env->ReleaseShortArrayElements(input, samples, JNI_ABORT);
    if (encodedSize < 0) return nullptr;

    jbyteArray result = env->NewByteArray(encodedSize);
    if (result != nullptr && encodedSize > 0) {
        env->SetByteArrayRegion(
                result, 0, encodedSize, reinterpret_cast<const jbyte*>(encoded.data()));
    }
    return result;
}

JNIEXPORT jbyteArray JNICALL
Java_com_studio_xmc_export_Mp3EncoderNative_flush(
        JNIEnv* env, jobject, jlong handle) {
    auto* encoder = reinterpret_cast<lame_t>(handle);
    if (encoder == nullptr) return nullptr;

    std::vector<unsigned char> encoded(7200);
    const int encodedSize = lame_encode_flush(encoder, encoded.data(), encoded.size());
    if (encodedSize < 0) return nullptr;

    jbyteArray result = env->NewByteArray(encodedSize);
    if (result != nullptr && encodedSize > 0) {
        env->SetByteArrayRegion(
                result, 0, encodedSize, reinterpret_cast<const jbyte*>(encoded.data()));
    }
    return result;
}

JNIEXPORT void JNICALL
Java_com_studio_xmc_export_Mp3EncoderNative_close(
        JNIEnv*, jobject, jlong handle) {
    auto* encoder = reinterpret_cast<lame_t>(handle);
    if (encoder != nullptr) lame_close(encoder);
}

}
