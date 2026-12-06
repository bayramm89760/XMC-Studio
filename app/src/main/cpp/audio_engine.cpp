#include <jni.h>
#include <oboe/Oboe.h>
#include <oboe/LatencyTuner.h>
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <array>
#include <chrono>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>
#include "soundfont.h"
#include "sfz_player.h"

#define LOG_TAG "XmcEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace xmc {

    static constexpr int SR = 48000;
    static constexpr int MAX_CHANNELS = 16;
    static constexpr int VOICES_PER_CHANNEL = 12;
    static constexpr int MAX_EFFECT_SLOTS = 8;
    static constexpr float VOICE_GAIN = 0.4f;
    static constexpr float TWO_PI = 6.28318530718f;
    static constexpr int BUF = 512;
    static constexpr int AAP_EFFECT_BLOCK_FRAMES = 256;
    static constexpr uint32_t AAP_EFFECT_RING_FRAMES = 2048;
    static constexpr int AAP_ALIGNMENT_DELAY_FRAMES = AAP_EFFECT_BLOCK_FRAMES * (MAX_EFFECT_SLOTS + 2);

    enum Waveform { WF_SINE = 0, WF_SQUARE = 1, WF_SAW = 2, WF_TRIANGLE = 3, WF_NOISE = 4 };

    struct AapEffectBridge {
        std::array<float, AAP_EFFECT_RING_FRAMES * 2> input{};
        std::array<float, AAP_EFFECT_RING_FRAMES * 2> output{};
        std::atomic<uint64_t> inputRead{0};
        std::atomic<uint64_t> inputWrite{0};
        std::atomic<uint64_t> outputRead{0};
        std::atomic<uint64_t> outputWrite{0};

        static bool push(
                std::array<float, AAP_EFFECT_RING_FRAMES * 2>& ring,
                std::atomic<uint64_t>& readIndex,
                std::atomic<uint64_t>& writeIndex,
                const float* samples,
                int frames) {
            uint64_t write = writeIndex.load(std::memory_order_relaxed);
            uint64_t read = readIndex.load(std::memory_order_acquire);
            if (frames < 0 || static_cast<uint64_t>(frames) > AAP_EFFECT_RING_FRAMES - (write - read))
                return false;
            for (int frame = 0; frame < frames; frame++) {
                uint32_t index = static_cast<uint32_t>((write + frame) & (AAP_EFFECT_RING_FRAMES - 1));
                ring[index * 2] = samples[frame * 2];
                ring[index * 2 + 1] = samples[frame * 2 + 1];
            }
            writeIndex.store(write + frames, std::memory_order_release);
            return true;
        }

        static bool pop(
                std::array<float, AAP_EFFECT_RING_FRAMES * 2>& ring,
                std::atomic<uint64_t>& readIndex,
                std::atomic<uint64_t>& writeIndex,
                float* samples,
                int frames) {
            uint64_t read = readIndex.load(std::memory_order_relaxed);
            uint64_t write = writeIndex.load(std::memory_order_acquire);
            if (frames < 0 || write - read < static_cast<uint64_t>(frames))
                return false;
            for (int frame = 0; frame < frames; frame++) {
                uint32_t index = static_cast<uint32_t>((read + frame) & (AAP_EFFECT_RING_FRAMES - 1));
                samples[frame * 2] = ring[index * 2];
                samples[frame * 2 + 1] = ring[index * 2 + 1];
            }
            readIndex.store(read + frames, std::memory_order_release);
            return true;
        }

        bool pushInput(const float* samples, int frames) {
            return push(input, inputRead, inputWrite, samples, frames);
        }

        bool popInput(float* samples, int frames) {
            return pop(input, inputRead, inputWrite, samples, frames);
        }

        bool pushOutput(const float* samples, int frames) {
            return push(output, outputRead, outputWrite, samples, frames);
        }

        bool popOutput(float* samples, int frames) {
            return pop(output, outputRead, outputWrite, samples, frames);
        }

        void clearEffect() {
            inputRead.store(inputWrite.load(std::memory_order_acquire), std::memory_order_release);
            outputRead.store(outputWrite.load(std::memory_order_acquire), std::memory_order_release);
        }

    };

    struct AapInstrumentBridge {
        std::array<float, AAP_EFFECT_RING_FRAMES * 2> output{};
        std::atomic<uint64_t> outputRead{0};
        std::atomic<uint64_t> outputWrite{0};

        bool pushInstrumentOutput(const float* samples, int frames) {
            return AapEffectBridge::push(output, outputRead, outputWrite, samples, frames);
        }

        bool popInstrumentOutput(float* samples, int frames) {
            return AapEffectBridge::pop(output, outputRead, outputWrite, samples, frames);
        }

        void clearInstrument() {
            outputRead.store(outputWrite.load(std::memory_order_acquire), std::memory_order_release);
        }
    };

// ═══════════════════════════════════════════
//  REVERB
// ═══════════════════════════════════════════
    struct Reverb {
        static constexpr int COMB_COUNT = 8;
        static constexpr int AP_COUNT = 4;
        static constexpr int COMB_DELAYS[COMB_COUNT] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
        static constexpr int AP_DELAYS[AP_COUNT] = {556, 441, 341, 225};
        static constexpr int MAX_COMB_DELAY = 2208;
        static constexpr int PRE_DELAY_BUFFER = 8192;
        float combBuf[2][COMB_COUNT][MAX_COMB_DELAY];
        int combIdx[2][COMB_COUNT];
        float combStore[2][COMB_COUNT];
        float apBuf[2][AP_COUNT][556];
        int apIdx[2][AP_COUNT];
        float preDelayBuf[2][PRE_DELAY_BUFFER];
        int preDelayIdx[2];

        Reverb() {
            std::memset(combBuf, 0, sizeof(combBuf));
            std::memset(combStore, 0, sizeof(combStore));
            std::memset(apBuf, 0, sizeof(apBuf));
            std::memset(preDelayBuf, 0, sizeof(preDelayBuf));
            std::memset(preDelayIdx, 0, sizeof(preDelayIdx));
            std::memset(combIdx, 0, sizeof(combIdx));
            std::memset(apIdx, 0, sizeof(apIdx));
        }
        inline float process(float input, int channel, float roomSize, float damping, float preDelayMs) {
            channel = channel < 0 ? 0 : (channel > 1 ? 1 : channel);
            int preDelaySamples = static_cast<int>(preDelayMs * SR / 1000.0f);
            preDelaySamples = std::clamp(preDelaySamples, 0, 4800);
            int preRead = preDelayIdx[channel] - preDelaySamples;
            if (preRead < 0) preRead += PRE_DELAY_BUFFER;
            float delayedInput = preDelaySamples == 0 ? input : preDelayBuf[channel][preRead];
            preDelayBuf[channel][preDelayIdx[channel]] = input;
            preDelayIdx[channel] = (preDelayIdx[channel] + 1) % PRE_DELAY_BUFFER;

            const float size = std::clamp(roomSize, 0.0f, 1.0f);
            const float damp = std::clamp(damping, 0.0f, 1.0f);
            const float feedback = 0.70f + size * 0.28f;
            const float delayScale = 0.80f + size * 0.50f;
            const float spread = channel == 0 ? 1.0f : 1.023f;
            float out = 0.0f;
            for (int i = 0; i < COMB_COUNT; i++) {
                int delayLength = static_cast<int>(COMB_DELAYS[i] * delayScale * spread);
                delayLength = std::min(delayLength, MAX_COMB_DELAY - 1);
                int idx = combIdx[channel][i];
                float delayed = combBuf[channel][i][idx];
                combStore[channel][i] = delayed * (1.0f - damp) + combStore[channel][i] * damp;
                combBuf[channel][i][idx] = delayedInput + combStore[channel][i] * feedback;
                combIdx[channel][i] = (idx + 1) % delayLength;
                out += delayed;
            }
            out *= 0.125f;
            for (int i = 0; i < AP_COUNT; i++) {
                int idx = apIdx[channel][i];
                float delayed = apBuf[channel][i][idx];
                float newVal = out + delayed * 0.5f;
                apBuf[channel][i][idx] = newVal;
                apIdx[channel][i] = (idx + 1) % AP_DELAYS[i];
                out = delayed - out * 0.5f;
            }
            return out;
        }
    };

// ═══════════════════════════════════════════
//  DELAY
// ═══════════════════════════════════════════
    struct Delay {
        static constexpr int MAX_SAMPLES = 48000 * 2;
        float bufL[MAX_SAMPLES];
        float bufR[MAX_SAMPLES];
        int writeIdx;
        float timeMs;
        float feedback;
        float mix;
        float toneAlpha;
        float filteredL1, filteredL2, filteredR1, filteredR2;
        bool pingPong;
        float driftPhase;

        Delay() : writeIdx(0), timeMs(300.0f), feedback(0.4f), mix(0.3f),
                  toneAlpha(std::exp(-TWO_PI * 12000.0f / SR)),
                  filteredL1(0.0f), filteredL2(0.0f), filteredR1(0.0f), filteredR2(0.0f),
                  pingPong(false), driftPhase(0.0f) {
            std::memset(bufL, 0, sizeof(bufL));
            std::memset(bufR, 0, sizeof(bufR));
        }
        inline void process(float& l, float& r) {
            driftPhase += 0.35f / SR;
            if (driftPhase >= 1.0f) driftPhase -= 1.0f;
            const float drift = 1.0f + std::sin(TWO_PI * driftPhase) * 0.004f;
            float delaySamples = std::clamp(timeMs * drift * SR / 1000.0f, 1.0f, static_cast<float>(MAX_SAMPLES - 2));
            float readPosition = writeIdx - delaySamples;
            if (readPosition < 0.0f) readPosition += MAX_SAMPLES;
            int readIdx = static_cast<int>(readPosition);
            int nextIdx = (readIdx + 1) % MAX_SAMPLES;
            float fraction = readPosition - readIdx;
            float rawL = bufL[readIdx] + (bufL[nextIdx] - bufL[readIdx]) * fraction;
            float rawR = bufR[readIdx] + (bufR[nextIdx] - bufR[readIdx]) * fraction;
            filteredL1 = rawL * (1.0f - toneAlpha) + filteredL1 * toneAlpha;
            filteredL2 = filteredL1 * (1.0f - toneAlpha) + filteredL2 * toneAlpha;
            filteredR1 = rawR * (1.0f - toneAlpha) + filteredR1 * toneAlpha;
            filteredR2 = filteredR1 * (1.0f - toneAlpha) + filteredR2 * toneAlpha;
            bufL[writeIdx] = l + (pingPong ? filteredR2 : filteredL2) * feedback;
            bufR[writeIdx] = r + (pingPong ? filteredL2 : filteredR2) * feedback;
            writeIdx = (writeIdx + 1) % MAX_SAMPLES;
            l = l * (1.0f - mix) + filteredL2 * mix;
            r = r * (1.0f - mix) + filteredR2 * mix;
        }
    };

// ═══════════════════════════════════════════
//  EQ
// ═══════════════════════════════════════════
    struct Biquad {
        float b0 = 1.0f, b1 = 0.0f, b2 = 0.0f, a1 = 0.0f, a2 = 0.0f;
        float z1 = 0.0f, z2 = 0.0f;

        void set(float nb0, float nb1, float nb2, float na0, float na1, float na2) {
            const float invA0 = 1.0f / na0;
            b0 = nb0 * invA0;
            b1 = nb1 * invA0;
            b2 = nb2 * invA0;
            a1 = na1 * invA0;
            a2 = na2 * invA0;
        }

        void setPeak(float frequency, float q, float gainDb) {
            const float f = std::clamp(frequency, 20.0f, SR * 0.45f);
            const float safeQ = std::clamp(q, 0.2f, 12.0f);
            const float w0 = TWO_PI * f / SR;
            const float alpha = std::sin(w0) / (2.0f * safeQ);
            const float a = std::pow(10.0f, gainDb / 40.0f);
            const float cosine = std::cos(w0);
            set(1.0f + alpha * a, -2.0f * cosine, 1.0f - alpha * a,
                1.0f + alpha / a, -2.0f * cosine, 1.0f - alpha / a);
        }

        void setHighPass(float frequency) {
            const float f = std::clamp(frequency, 20.0f, SR * 0.45f);
            const float w0 = TWO_PI * f / SR;
            const float cosine = std::cos(w0);
            const float alpha = std::sin(w0) * 0.5f * 0.70710678f;
            set((1.0f + cosine) * 0.5f, -(1.0f + cosine), (1.0f + cosine) * 0.5f,
                1.0f + alpha, -2.0f * cosine, 1.0f - alpha);
        }

        void setLowPass(float frequency) {
            const float f = std::clamp(frequency, 20.0f, SR * 0.45f);
            const float w0 = TWO_PI * f / SR;
            const float cosine = std::cos(w0);
            const float alpha = std::sin(w0) * 0.5f * 0.70710678f;
            set((1.0f - cosine) * 0.5f, 1.0f - cosine, (1.0f - cosine) * 0.5f,
                1.0f + alpha, -2.0f * cosine, 1.0f - alpha);
        }

        inline float process(float sample) {
            const float output = b0 * sample + z1;
            z1 = b1 * sample - a1 * output + z2;
            z2 = b2 * sample - a2 * output;
            return output;
        }
    };

    struct EQ {
        static constexpr int BAND_COUNT = 7;
        static constexpr float DEFAULT_FREQUENCIES[BAND_COUNT] = {40.0f, 100.0f, 250.0f, 600.0f, 1500.0f, 4000.0f, 10000.0f};
        std::array<std::atomic<float>, BAND_COUNT> frequency;
        std::array<std::atomic<float>, BAND_COUNT> gainDb;
        std::array<std::atomic<float>, BAND_COUNT> q;
        std::atomic<float> lowCutFrequency{35.0f};
        std::atomic<float> highCutFrequency{18000.0f};
        std::atomic<bool> lowCutEnabled{false};
        std::atomic<bool> highCutEnabled{false};
        std::atomic<bool> dirty{true};
        std::array<Biquad, BAND_COUNT> bands;
        Biquad lowCut, highCut;

        EQ() {
            for (int i = 0; i < BAND_COUNT; ++i) {
                frequency[i].store(DEFAULT_FREQUENCIES[i], std::memory_order_relaxed);
                gainDb[i].store(0.0f, std::memory_order_relaxed);
                q[i].store(1.0f, std::memory_order_relaxed);
            }
        }

        void setBand(int index, float freq, float gain, float bandQ) {
            if (index < 0 || index >= BAND_COUNT) return;
            frequency[index].store(std::clamp(freq, 20.0f, 20000.0f), std::memory_order_relaxed);
            gainDb[index].store(std::clamp(gain, -18.0f, 18.0f), std::memory_order_relaxed);
            q[index].store(std::clamp(bandQ, 0.2f, 12.0f), std::memory_order_relaxed);
            dirty.store(true, std::memory_order_release);
        }

        void setCut(bool low, bool enabled, float freq) {
            if (low) {
                lowCutFrequency.store(std::clamp(freq, 20.0f, 2000.0f), std::memory_order_relaxed);
                lowCutEnabled.store(enabled, std::memory_order_relaxed);
            } else {
                highCutFrequency.store(std::clamp(freq, 1000.0f, 20000.0f), std::memory_order_relaxed);
                highCutEnabled.store(enabled, std::memory_order_relaxed);
            }
            dirty.store(true, std::memory_order_release);
        }

        void updateIfNeeded() {
            if (!dirty.exchange(false, std::memory_order_acq_rel)) return;
            for (int i = 0; i < BAND_COUNT; ++i)
                bands[i].setPeak(frequency[i].load(std::memory_order_relaxed),
                                 q[i].load(std::memory_order_relaxed),
                                 gainDb[i].load(std::memory_order_relaxed));
            if (lowCutEnabled.load(std::memory_order_relaxed))
                lowCut.setHighPass(lowCutFrequency.load(std::memory_order_relaxed));
            if (highCutEnabled.load(std::memory_order_relaxed))
                highCut.setLowPass(highCutFrequency.load(std::memory_order_relaxed));
        }

        inline float process(float sample) {
            for (auto& band : bands) sample = band.process(sample);
            if (lowCutEnabled.load(std::memory_order_relaxed)) sample = lowCut.process(sample);
            if (highCutEnabled.load(std::memory_order_relaxed)) sample = highCut.process(sample);
            return sample;
        }
    };

// ═══════════════════════════════════════════
//  COMPRESSOR
// ═══════════════════════════════════════════
    struct Compressor {
        float envelope;
        Compressor() : envelope(0) {}
        inline float gainFor(float sample, float threshold, float ratio,
                             float attackCoef, float releaseCoef,
                             float kneeLow, float kneeHigh) {
            float inputLevel = std::fabs(sample);
            const float coefficient = inputLevel > envelope ? attackCoef : releaseCoef;
            envelope = inputLevel + (envelope - inputLevel) * coefficient;
            if (envelope > kneeLow) {
                const float knee = kneeHigh - kneeLow;
                const float amount = knee > 1e-6f
                        ? std::clamp((envelope - kneeLow) / knee, 0.0f, 1.0f)
                        : 1.0f;
                const float compressed = threshold + (envelope - threshold) / ratio;
                const float compressedGain = std::clamp(compressed / (envelope + 1e-6f), 0.0f, 1.0f);
                return 1.0f + (compressedGain - 1.0f) * amount;
            }
            return 1.0f;
        }
        inline void processStereo(float& l, float& r, float threshold, float ratio,
                                  float attackCoef, float releaseCoef,
                                  float kneeLow, float kneeHigh, float makeup) {
            const float gain = gainFor(std::max(std::fabs(l), std::fabs(r)),
                                       threshold, ratio, attackCoef, releaseCoef,
                                       kneeLow, kneeHigh) * makeup;
            l *= gain;
            r *= gain;
        }
    };

// ═══════════════════════════════════════════
//  BITCRUSH
// ═══════════════════════════════════════════
    struct Bitcrush {
        int counter;
        float hold;
        Bitcrush() : counter(0), hold(0) {}
        inline float process(float sample, int bits, int downsample) {
            counter++;
            if (counter >= downsample) {
                counter = 0;
                float levels = (float)(1 << (bits - 1));
                hold = std::floor(sample * levels) / levels;
            }
            return hold;
        }
    };

    struct Distortion {
        float drive;
        float mix;
        float normalization;
        float toneAlpha;
        float toneL1, toneL2, toneR1, toneR2;
        Distortion() : drive(1.0f), mix(1.0f), normalization(std::tanh(1.0f)),
                       toneAlpha(std::exp(-TWO_PI * 12000.0f / SR)),
                       toneL1(0.0f), toneL2(0.0f), toneR1(0.0f), toneR2(0.0f) {}
        inline void setTone(float cutoffHz) {
            const float f = std::clamp(cutoffHz, 200.0f, SR * 0.45f);
            toneAlpha = std::exp(-TWO_PI * f / SR);
        }
        inline float process(float sample) const {
            const float wet = std::tanh(sample * drive) / normalization;
            return sample * (1.0f - mix) + wet * mix;
        }
        inline void processStereo(float& l, float& r) {
            l = process(l);
            r = process(r);
            toneL1 = l * (1.0f - toneAlpha) + toneL1 * toneAlpha;
            toneL2 = toneL1 * (1.0f - toneAlpha) + toneL2 * toneAlpha;
            toneR1 = r * (1.0f - toneAlpha) + toneR1 * toneAlpha;
            toneR2 = toneR1 * (1.0f - toneAlpha) + toneR2 * toneAlpha;
            l = toneL2;
            r = toneR2;
        }
    };

// ═══════════════════════════════════════════
//  CHORUS / FLANGER
// ═══════════════════════════════════════════
    struct Chorus {
        static constexpr int MAX_SAMPLES = 48000 / 10; // 100 ms
        float bufL[MAX_SAMPLES];
        float bufR[MAX_SAMPLES];
        int writeIdx;
        float rate, depthMs, mix, feedback;
        bool flanger;
        float lfoPhase;
        float fbL, fbR;
        Chorus() : writeIdx(0), rate(1.0f), depthMs(4.0f), mix(0.5f),
                   feedback(0.0f), flanger(false), lfoPhase(0.0f), fbL(0.0f), fbR(0.0f) {
            std::memset(bufL, 0, sizeof(bufL));
            std::memset(bufR, 0, sizeof(bufR));
        }
        inline void process(float& l, float& r) {
            lfoPhase += rate / SR;
            if (lfoPhase >= 1.0f) lfoPhase -= 1.0f;
            const float lfo = flanger
                    ? (lfoPhase < 0.5f ? lfoPhase * 4.0f - 1.0f : 3.0f - lfoPhase * 4.0f)
                    : std::sin(TWO_PI * lfoPhase);
            const float baseMs = flanger ? 2.5f : 12.0f;
            const float modMs = depthMs * (flanger ? 1.0f : 0.6f);
            const float delayL = std::clamp((baseMs + lfo * modMs) * SR / 1000.0f, 1.0f, (float)(MAX_SAMPLES - 2));
            const float delayR = std::clamp((baseMs - lfo * modMs * 0.7f) * SR / 1000.0f, 1.0f, (float)(MAX_SAMPLES - 2));
            auto readTap = [&](float* buf, float delaySamples) -> float {
                float readPosition = writeIdx - delaySamples;
                if (readPosition < 0.0f) readPosition += MAX_SAMPLES;
                int readIdx = (int)readPosition;
                int nextIdx = (readIdx + 1) % MAX_SAMPLES;
                float fraction = readPosition - readIdx;
                return buf[readIdx] + (buf[nextIdx] - buf[readIdx]) * fraction;
            };
            const float wetL = readTap(bufL, delayL);
            const float wetR = readTap(bufR, delayR);
            bufL[writeIdx] = l + fbL * feedback;
            bufR[writeIdx] = r + fbR * feedback;
            fbL = wetL;
            fbR = wetR;
            writeIdx = (writeIdx + 1) % MAX_SAMPLES;
            l = l * (1.0f - mix) + wetL * mix;
            r = r * (1.0f - mix) + wetR * mix;
        }
    };

// ═══════════════════════════════════════════
//  LIMITER (master bus)
// ═══════════════════════════════════════════
    struct Limiter {
        float gain;
        float ceiling;
        float attackCoef, releaseCoef;
        Limiter() : gain(1.0f), ceiling(0.95f),
                    attackCoef(std::exp(-1.0f / (0.001f * SR))),
                    releaseCoef(std::exp(-1.0f / (0.08f * SR))) {}
        inline void process(float& l, float& r) {
            const float peak = std::max(std::fabs(l), std::fabs(r));
            const float target = peak > ceiling ? ceiling / (peak + 1e-6f) : 1.0f;
            if (target < gain) gain = target;
            else gain += (target - gain) * releaseCoef;
            l *= gain;
            r *= gain;
        }
    };

// ═══════════════════════════════════════════
//  OSC / FILTER YARDIMCILARI
// ═══════════════════════════════════════════
    inline float polyBlep(float t, float dt) {
        if (t < dt) { t /= dt; return t + t - t * t - 1.0f; }
        if (t > 1.0f - dt) { t = (t - 1.0f) / dt; return t * t + t + t + 1.0f; }
        return 0.0f;
    }

    inline float xorshiftNoise(uint32_t& s) {
        s ^= s << 13; s ^= s >> 17; s ^= s << 5;
        return (float)(s >> 8) * (1.0f / 16777216.0f) * 2.0f - 1.0f;
    }

    struct SynthSettings {
        int waveform = 0;
        float waveMorph = 0.0f;
        float vibratoDepth = 0.0f, vibratoRate = 5.0f;
        float slideTime = 0.0f;
        float analogDetune = 8.0f;
        float filterCutoff = 9000.0f, filterResonance = 0.15f;
        int synthMode = 0;
        int unisonCount = 1;
        float unisonDetuneCents = 0.0f;
        float pwm = 0.5f;
        float lfoFilterDepth = 0.0f, lfoAmpDepth = 0.0f;
        float filterEnvAmount = 0.0f, filterEnvDecay = 0.3f;
    };

// ═══════════════════════════════════════════
//  VOICE
// ═══════════════════════════════════════════
    struct Voice {
        bool active;
        int note;
        float velocity;
        float pitchBendSemitones = 0.0f;
        double phase;
        double freq;
        double targetFreq;
        double glideCoefficient;
        double modulationPhase;
        float waveformPosition;
        float panL, panR;
        int synthMode;
        float envLevel;
        int envStage;
        float attackCoef, decayCoef, releaseCoef;
        float sustain;
        float vibratoDepth, vibratoRate, detuneRatio;
        int unisonCount;
        float unisonDetuneCents;
        double unisonPhase[4];
        double unisonRatio[4];
        float pwm;
        float lfoFilterDepth, lfoAmpDepth;
        float filterEnvAmount, filterEnvDecay, filterEnvLevel, filterEnvCoef;
        float filterCutoffBase, filterResonance;
        float svfIc1, svfIc2, svfA1, svfA2, svfA3, svfK;
        int svfTick;
        uint32_t noiseState;

        Voice() : active(false), note(-1), velocity(0), phase(0),
                  freq(440.0), targetFreq(440.0), glideCoefficient(1.0), modulationPhase(0),
                  waveformPosition(0), panL(1.0f), panR(1.0f), synthMode(0), envLevel(0), envStage(0),
                  attackCoef(1), decayCoef(1), releaseCoef(0), sustain(0.7f),
                  vibratoDepth(0), vibratoRate(5), detuneRatio(1),
                  unisonCount(1), unisonDetuneCents(0), pwm(0.5f),
                  lfoFilterDepth(0), lfoAmpDepth(0),
                  filterEnvAmount(0), filterEnvLevel(0), filterEnvCoef(1),
                  filterCutoffBase(9000), filterResonance(0.15f),
                  svfIc1(0), svfIc2(0), svfA1(0), svfA2(0), svfA3(0), svfK(1), svfTick(0),
                  noiseState(1) {
            for (int i = 0; i < 4; i++) { unisonPhase[i] = 0; unisonRatio[i] = 1; }
        }

        inline void configure(const SynthSettings& s) {
            synthMode = s.synthMode;
            waveformPosition = std::clamp(s.waveMorph, 0.0f, 4.0f);
            vibratoDepth = std::clamp(s.vibratoDepth, 0.0f, 0.02f);
            vibratoRate = std::clamp(s.vibratoRate, 0.5f, 12.0f);
            detuneRatio = std::pow(2.0, std::clamp(s.analogDetune, 0.0f, 30.0f) / 1200.0f);
            unisonCount = std::clamp(s.unisonCount, 1, 4);
            unisonDetuneCents = std::clamp(s.unisonDetuneCents, 0.0f, 100.0f);
            pwm = std::clamp(s.pwm, 0.05f, 0.95f);
            lfoFilterDepth = std::clamp(s.lfoFilterDepth, 0.0f, 1.0f);
            lfoAmpDepth = std::clamp(s.lfoAmpDepth, 0.0f, 1.0f);
            filterEnvAmount = std::clamp(s.filterEnvAmount, 0.0f, 4.0f);
            filterEnvDecay = std::clamp(s.filterEnvDecay, 0.02f, 2.0f);
            filterEnvCoef = std::exp(-1.0f / (filterEnvDecay * SR));
            filterCutoffBase = std::clamp(s.filterCutoff, 20.0f, SR * 0.45f);
            filterResonance = std::clamp(s.filterResonance, 0.0f, 0.95f);
            updateUnisonRatios();
        }

        inline void updateUnisonRatios() {
            const double center = (unisonCount - 1) * 0.5;
            for (int u = 0; u < unisonCount; u++) {
                const double cents = unisonDetuneCents * (u - center);
                unisonRatio[u] = std::pow(2.0, cents / 1200.0);
            }
        }

        inline void setPan(float pan) {
            pan = std::clamp(pan, -1.0f, 1.0f);
            const float angle = (pan + 1.0f) * 0.25f * 3.14159265f;
            panL = std::cos(angle);
            panR = std::sin(angle);
        }

        inline void noteOn(int midiNote, float vel, int wf, float a, float d, float s, float r, float pan = 0.0f) {
            active = true; note = midiNote; velocity = vel;
            setPan(pan);
            freq = 440.0 * std::pow(2.0, (midiNote - 69) / 12.0);
            targetFreq = freq; glideCoefficient = 1.0;
            phase = 0.0; modulationPhase = 0.0;
            waveformPosition = (float)wf;
            svfIc1 = svfIc2 = 0.0f;
            filterEnvLevel = filterEnvAmount > 0.0f ? 1.0f : 0.0f;
            noiseState = (uint32_t)(midiNote * 2654435761u + 12345u);
            const float aSec = std::max(a, 0.0005f), dSec = std::max(d, 0.0005f), rSec = std::max(r, 0.0005f);
            attackCoef = 1.0f - std::exp(-1.0f / (aSec * SR));
            decayCoef = 1.0f - std::exp(-1.0f / (dSec * SR));
            releaseCoef = std::exp(-6.9f / (rSec * SR));
            sustain = s;
            envLevel = 0.0f; envStage = 1;
            updateUnisonRatios();
            for (int u = 0; u < unisonCount; u++) unisonPhase[u] = (double)u * 0.61803398875;
        }

        inline void slideTo(int midiNote, float seconds) {
            note = midiNote;
            targetFreq = 440.0 * std::pow(2.0, (midiNote - 69) / 12.0);
            glideCoefficient = seconds <= 0.001f
                    ? 1.0
                    : 1.0 - std::exp(-1.0 / (std::clamp(seconds, 0.001f, 2.0f) * SR));
        }

        inline void noteOff() {
            if (envStage != 0) envStage = 4;
        }

        inline void updateSvfCoeffs(float lfo) {
            float octaves = filterEnvLevel * filterEnvAmount + lfo * lfoFilterDepth * 2.0f;
            float cutoff = filterCutoffBase * std::exp2(octaves);
            cutoff = std::clamp(cutoff, 20.0f, SR * 0.45f);
            const float g = std::tan(3.14159265f * cutoff / SR);
            const float q = 0.707f + filterResonance * 15.0f;
            svfK = 1.0f / q;
            svfA1 = 1.0f / (1.0f + g * (g + svfK));
            svfA2 = g * svfA1;
            svfA3 = g * svfA2;
        }

        inline float evalWave(double ph, float dt) {
            if (synthMode == 1) {
                const float saw = 2.0f * (float)(ph - std::floor(ph + 0.5)) - polyBlep((float)ph, dt);
                float pu = (ph < (double)pwm) ? 1.0f : -1.0f;
                float pt = (float)(ph - pwm); if (pt < 0.0f) pt += 1.0f;
                pu += polyBlep((float)ph, dt) - polyBlep(pt, dt);
                return (saw * 0.72f + pu * 0.28f) * 0.893f;
            }
            const int first = std::clamp((int)waveformPosition, 0, 3);
            const int second = std::min(first + 1, 3);
            const float blend = waveformPosition - (float)first;
            auto eval = [&](int wave, double p, float d) -> float {
                switch (wave) {
                    case WF_SINE: return std::sin(TWO_PI * p);
                    case WF_SQUARE: {
                        float v = (p < 0.5) ? 1.0f : -1.0f;
                        v += polyBlep((float)p, d);
                        float t = (float)(p - 0.5); if (t < 0.0f) t += 1.0f;
                        v -= polyBlep(t, d);
                        return v;
                    }
                    case WF_SAW: return 2.0f * (float)(p - std::floor(p + 0.5)) - polyBlep((float)p, d);
                    case WF_TRIANGLE: return 2.0f * std::fabs(2.0f * (float)(p - std::floor(p + 0.5))) - 1.0f;
                    default: return 0.0f;
                }
            };
            float waveA = eval(first, ph, dt);
            float waveB = eval(second, ph, dt);
            float sample = waveA + (waveB - waveA) * blend;
            if (waveformPosition > 3.5f) sample = xorshiftNoise(noiseState);
            return sample;
        }

        inline float nextSample() {
            if (!active) return 0.0f;
            switch (envStage) {
                case 1: envLevel += (1.0f - envLevel) * attackCoef; if (envLevel >= 0.999f) { envLevel = 1.0f; envStage = 2; } break;
                case 2: envLevel += (sustain - envLevel) * decayCoef; if (std::fabs(envLevel - sustain) < 0.002f) { envLevel = sustain; envStage = 3; } break;
                case 3: envLevel = sustain; break;
                case 4: envLevel *= releaseCoef; if (envLevel < 0.0008f) { envLevel = 0.0f; envStage = 0; active = false; } break;
            }
            freq += (targetFreq - freq) * glideCoefficient;
            modulationPhase += vibratoRate / SR;
            if (modulationPhase >= 1.0) modulationPhase -= 1.0;
            const float lfo = std::sin(TWO_PI * modulationPhase);
            const double freqEff = freq * (1.0 + lfo * vibratoDepth) *
                    std::pow(2.0, pitchBendSemitones / 12.0);

            if (++svfTick >= 32) {
                svfTick = 0;
                updateSvfCoeffs(lfo);
            }
            filterEnvLevel *= filterEnvCoef;

            float osc = 0.0f;
            for (int u = 0; u < unisonCount; u++) {
                unisonPhase[u] += freqEff * unisonRatio[u] / SR;
                if (unisonPhase[u] >= 1.0) unisonPhase[u] -= 1.0;
                const float dt = (float)(freqEff * unisonRatio[u] / SR);
                osc += evalWave(unisonPhase[u], dt);
            }
            osc /= (float)unisonCount;

            const float v3 = osc - svfIc2;
            const float v1 = svfA1 * svfIc1 + svfA2 * v3;
            const float v2 = svfIc2 + svfA2 * svfIc1 + svfA3 * v3;
            svfIc1 = 2.0f * v1 - svfIc1;
            svfIc2 = 2.0f * v2 - svfIc2;
            const float filtered = v2;

            const float ampLfo = 1.0f + lfo * lfoAmpDepth * 0.5f;
            return filtered * envLevel * velocity * ampLfo;
        }
    };

// ═══════════════════════════════════════════
//  SAMPLER
// ═══════════════════════════════════════════
    struct SampleData {
        std::vector<float> dataL;
        std::vector<float> dataR;
        int sampleRate = 48000;
        int length = 0;
        bool loaded = false;
        void clear() { dataL.clear(); dataR.clear(); length = 0; loaded = false; }
    };

    struct SamplerVoice {
        bool active = false;
        int note = -1;
        float velocity = 0.0f;
        double position = 0.0;
        double pitchRatio = 1.0;
        double basePitchRatio = 1.0;
        int envState = 0;
        float envLevel = 0.0f;
    };

    static bool parseWav(const char* path, SampleData& out) {
        FILE* f = fopen(path, "rb");
        if (!f) { LOGE("WAV fopen failed: %s", path); return false; }
        char riff[4];
        if (fread(riff, 1, 4, f) != 4 || memcmp(riff, "RIFF", 4) != 0) { fclose(f); return false; }
        fseek(f, 4, SEEK_CUR);
        char wave[4];
        if (fread(wave, 1, 4, f) != 4 || memcmp(wave, "WAVE", 4) != 0) { fclose(f); return false; }
        int channels = 0, sampleRate = 0, bitsPerSample = 0;
        int dataOffset = 0, dataSize = 0;
        short audioFormat = 0;
        while (!feof(f)) {
            char chunkId[4]; uint32_t chunkSize;
            if (fread(chunkId, 1, 4, f) != 4) break;
            if (fread(&chunkSize, 4, 1, f) != 1) break;
            if (memcmp(chunkId, "fmt ", 4) == 0) {
                short fmtTag, ch; uint32_t sr; short bps;
                fread(&fmtTag, 2, 1, f); fread(&ch, 2, 1, f);
                fread(&sr, 4, 1, f); fseek(f, 6, SEEK_CUR); fread(&bps, 2, 1, f);
                audioFormat = fmtTag; channels = ch; sampleRate = (int)sr; bitsPerSample = bps;
                fseek(f, chunkSize - 16, SEEK_CUR);
            } else if (memcmp(chunkId, "data", 4) == 0) {
                dataOffset = (int)ftell(f); dataSize = (int)chunkSize;
                fseek(f, chunkSize, SEEK_CUR);
            } else {
                fseek(f, chunkSize, SEEK_CUR);
            }
        }
        if (dataOffset == 0 || dataSize == 0) { fclose(f); return false; }
        bool isFloat = (audioFormat == 3);
        bool isPCM = (audioFormat == 1);
        if (!isFloat && !isPCM) { fclose(f); return false; }
        if (bitsPerSample != 16 && bitsPerSample != 32) { fclose(f); return false; }
        int bytesPerSample = bitsPerSample / 8;
        int totalSamples = dataSize / bytesPerSample;
        int frames = totalSamples / channels;
        out.dataL.resize(frames);
        out.dataR.resize(frames);
        out.sampleRate = sampleRate;
        out.length = frames;
        fseek(f, dataOffset, SEEK_SET);
        std::vector<uint8_t> buf(dataSize);
        fread(buf.data(), 1, dataSize, f);
        fclose(f);
        for (int i = 0; i < frames; i++) {
            float l = 0.0f, r = 0.0f;
            if (channels >= 1) {
                int idx = i * channels * bytesPerSample;
                if (isFloat) { float v; memcpy(&v, &buf[idx], 4); l = v; }
                else if (bitsPerSample == 16) { int16_t v; memcpy(&v, &buf[idx], 2); l = v / 32768.0f; }
                else { int32_t v; memcpy(&v, &buf[idx], 4); l = v / 2147483648.0f; }
            }
            if (channels >= 2) {
                int idx = (i * channels + 1) * bytesPerSample;
                if (isFloat) { float v; memcpy(&v, &buf[idx], 4); r = v; }
                else if (bitsPerSample == 16) { int16_t v; memcpy(&v, &buf[idx], 2); r = v / 32768.0f; }
                else { int32_t v; memcpy(&v, &buf[idx], 4); r = v / 2147483648.0f; }
            } else { r = l; }
            out.dataL[i] = l;
            out.dataR[i] = r;
        }
        out.loaded = true;
        LOGI("WAV: %s, %d frames, SR=%d ch=%d bits=%d", path, frames, sampleRate, channels, bitsPerSample);
        return true;
    }

    struct Sampler {
        SampleData sample;
        std::array<SamplerVoice, 16> voices;
        float attack = 0.001f, decay = 0.1f, sustain = 1.0f, release = 0.05f;
        float gain = 1.0f;
        int rootNote = 60;
        float pitchSemitones = 0.0f;
        float pitchBendSemitones = 0.0f;
        int playMode = 0;
        bool loop = false;

        bool loadWav(const char* path) {
            sample.clear(); allNotesOff();
            return parseWav(path, sample);
        }
        void clearSample() { sample.clear(); allNotesOff(); }
        bool isLoaded() const { return sample.loaded; }

        void noteOn(int note, float velocity) {
            if (!sample.loaded) return;
            int idx = -1;
            for (int i = 0; i < (int)voices.size(); i++) { if (!voices[i].active) { idx = i; break; } }
            if (idx < 0) idx = 0;
            auto& v = voices[idx];
            v.active = true; v.note = note; v.velocity = velocity;
            v.position = 0.0; v.envState = 1; v.envLevel = 0.0f;
            float semitones = (float)(note - rootNote) + pitchSemitones;
            double srRatio = (double)sample.sampleRate / (double)SR;
            v.basePitchRatio = srRatio * pow(2.0, semitones / 12.0);
            v.pitchRatio = v.basePitchRatio * pow(2.0, pitchBendSemitones / 12.0);
        }
        void setPitchBend(float semitones) {
            pitchBendSemitones = std::clamp(semitones, -2.0f, 2.0f);
            const double ratio = std::pow(2.0, pitchBendSemitones / 12.0);
            for (auto& v : voices) {
                if (v.active) v.pitchRatio = v.basePitchRatio * ratio;
            }
        }
        void noteOff(int note) {
            for (auto& v : voices) {
                if (v.active && v.note == note && v.envState != 4) {
                    if (playMode != 0) v.envState = 4;
                }
            }
        }
        void allNotesOff() {
            for (auto& v : voices) { v.active = false; v.envState = 0; v.envLevel = 0.0f; }
        }
        void process(float* outL, float* outR, int frames) {
            if (!sample.loaded) return;
            const float sr = (float)SR;
            const float atkStep = (attack  > 0.0001f) ? 1.0f / (attack  * sr) : 1.0f;
            const float decStep = (decay   > 0.0001f) ? 1.0f / (decay   * sr) : 1.0f;
            const float relStep = (release > 0.0001f) ? 1.0f / (release * sr) : 1.0f;
            for (auto& v : voices) {
                if (!v.active) continue;
                for (int i = 0; i < frames; i++) {
                    switch (v.envState) {
                        case 1: v.envLevel += atkStep; if (v.envLevel >= 1.0f) { v.envLevel = 1.0f; v.envState = 2; } break;
                        case 2: v.envLevel -= decStep * (1.0f - sustain); if (v.envLevel <= sustain) { v.envLevel = sustain; v.envState = 3; } break;
                        case 3: v.envLevel = sustain; break;
                        case 4: v.envLevel -= relStep * sustain; if (v.envLevel <= 0.0f) { v.envLevel = 0.0f; v.active = false; } break;
                    }
                    if (!v.active) break;
                    int pos = (int)v.position;
                    if (pos >= sample.length - 1) {
                        if (loop) { v.position = 0.0; pos = 0; }
                        else { v.active = false; break; }
                    }
                    int p0 = pos;
                    int p1 = (p0 + 1 < sample.length) ? p0 + 1 : p0;
                    float frac = (float)(v.position - (double)p0);
                    float sL = sample.dataL[p0] * (1.0f - frac) + sample.dataL[p1] * frac;
                    float sR = sample.dataR[p0] * (1.0f - frac) + sample.dataR[p1] * frac;
                    float amp = v.envLevel * v.velocity * gain;
                    outL[i] += sL * amp;
                    outR[i] += sR * amp;
                    v.position += v.pitchRatio;
                }
            }
        }
    };

// ═══════════════════════════════════════════
//  AUDIO CLIP PLAYER (kayıtlı ses klipleri)
// ═══════════════════════════════════════════
    static constexpr int MAX_AUDIO_CLIPS = 16;
    static constexpr int MAX_AUDIO_VOICES = 4;

    struct AudioClipEntry {
        int clipId = -1;
        std::shared_ptr<SampleData> sample;
        // Sample editor parametreleri
        float gain = 1.0f;
        float pitchSemitones = 0.0f;   // yarım ses
        float fineTuneCents = 0.0f;    // sent
        float timeStretch = 1.0f;      // hız çarpanı
        float fadeInSec = 0.0f;
        float fadeOutSec = 0.0f;
    };

    struct AudioClipVoice {
        int clipId = -1;
        double position = 0.0;
        double playedFrames = 0.0;     // çıkış karesi sayacı (fade için)
        bool active = false;
    };

    struct AudioClipPlayer {
        std::array<AudioClipEntry, MAX_AUDIO_CLIPS> clips;
        std::array<AudioClipVoice, MAX_AUDIO_VOICES> voices;
        mutable std::mutex mutex;
        std::atomic<bool> busy{false};

        bool load(int clipId, const char* path) {
            auto data = std::make_shared<SampleData>();
            if (!parseWav(path, *data)) return false;
            std::lock_guard<std::mutex> lock(mutex);
            for (auto& entry : clips) {
                if (entry.clipId == clipId) {
                    entry.sample = data;
                    return true;
                }
            }
            for (auto& entry : clips) {
                if (!entry.sample) {
                    entry.clipId = clipId;
                    entry.sample = data;
                    return true;
                }
            }
            // Bank dolu: aynı kanalda 16'dan fazla farklı ses klibi varsa
            // en eski girdiyi değiştir.
            clips[0].clipId = clipId;
            clips[0].sample = data;
            return true;
        }

        void unload(int clipId) {
            std::lock_guard<std::mutex> lock(mutex);
            for (auto& entry : clips) {
                if (entry.clipId == clipId) {
                    entry.clipId = -1;
                    entry.sample.reset();
                }
            }
            for (auto& voice : voices) {
                if (voice.clipId == clipId) {
                    voice.active = false;
                    voice.clipId = -1;
                }
            }
            busy.store(anyVoiceActiveLocked(), std::memory_order_release);
        }

        void play(int clipId) {
            std::lock_guard<std::mutex> lock(mutex);
            if (findClipLocked(clipId) == nullptr) return;
            // Aynı klip zaten çalıyorsa baştan başlatma; yeniden tetikle.
            AudioClipVoice* target = nullptr;
            for (auto& voice : voices) {
                if (voice.active && voice.clipId == clipId) { target = &voice; break; }
            }
            if (target == nullptr) {
                for (auto& voice : voices) {
                    if (!voice.active) { target = &voice; break; }
                }
            }
            if (target == nullptr) target = &voices[0];
            target->clipId = clipId;
            target->position = 0.0;
            target->playedFrames = 0.0;
            target->active = true;
            busy.store(true, std::memory_order_release);
        }

        void stop(int clipId) {
            std::lock_guard<std::mutex> lock(mutex);
            for (auto& voice : voices) {
                if (voice.clipId == clipId) {
                    voice.active = false;
                    voice.clipId = -1;
                }
            }
            busy.store(anyVoiceActiveLocked(), std::memory_order_release);
        }

        void stopAll() {
            std::lock_guard<std::mutex> lock(mutex);
            for (auto& voice : voices) {
                voice.active = false;
                voice.clipId = -1;
            }
            busy.store(false, std::memory_order_release);
        }

        // Sample editor: paramId 0=gain 1=pitchSemitones 2=fineTuneCents
        // 3=timeStretch 4=fadeInSec 5=fadeOutSec
        void setParam(int clipId, int paramId, float value) {
            std::lock_guard<std::mutex> lock(mutex);
            AudioClipEntry* e = findEntryLocked(clipId);
            if (!e) return;
            switch (paramId) {
                case 0: e->gain = value; break;
                case 1: e->pitchSemitones = value; break;
                case 2: e->fineTuneCents = value; break;
                case 3: e->timeStretch = value > 0.01f ? value : 1.0f; break;
                case 4: e->fadeInSec = value; break;
                case 5: e->fadeOutSec = value; break;
            }
        }

        float getParam(int clipId, int paramId) const {
            std::lock_guard<std::mutex> lock(mutex);
            for (const auto& entry : clips) {
                if (entry.clipId == clipId && entry.sample) {
                    switch (paramId) {
                        case 0: return entry.gain;
                        case 1: return entry.pitchSemitones;
                        case 2: return entry.fineTuneCents;
                        case 3: return entry.timeStretch;
                        case 4: return entry.fadeInSec;
                        case 5: return entry.fadeOutSec;
                    }
                }
            }
            return 0.0f;
        }

        bool isBusy() const { return busy.load(std::memory_order_acquire); }

        void mixInto(float* out, int frames) {
            if (!busy.load(std::memory_order_acquire)) return;
            if (frames <= 0) return;
            std::unique_lock<std::mutex> lock(mutex, std::try_to_lock);
            if (!lock.owns_lock()) return;
            for (auto& voice : voices) {
                if (!voice.active) continue;
                SampleData* sample = findClipLocked(voice.clipId);
                if (sample == nullptr || !sample->loaded || sample->length < 2) {
                    voice.active = false;
                    continue;
                }
                const AudioClipEntry* entry = findEntryLocked(voice.clipId);
                const float gain = entry ? entry->gain : 1.0f;
                const float semis = entry ? (entry->pitchSemitones + entry->fineTuneCents / 100.0f) : 0.0f;
                const float stretch = entry ? entry->timeStretch : 1.0f;
                const float fadeIn = entry ? entry->fadeInSec : 0.0f;
                const float fadeOut = entry ? entry->fadeOutSec : 0.0f;
                // Kaynak örnek hızı × pitch × timestretch = çıkış hızı
                const double pitchRatio = pow(2.0, semis / 12.0) * (double) stretch;
                const double ratio = (double) sample->sampleRate / (double) SR * pitchRatio;
                // Toplam çıkış karesi (fade-out için)
                const double totalOutFrames = ratio > 0.0
                    ? (double) sample->length / ratio : 0.0;
                for (int i = 0; i < frames; i++) {
                    if (voice.position >= (double) sample->length - 1.0) {
                        voice.active = false;
                        break;
                    }
                    const int p0 = (int) voice.position;
                    const int p1 = (p0 + 1 < sample->length) ? p0 + 1 : p0;
                    const float frac = (float) (voice.position - (double) p0);
                    const float left = sample->dataL[p0] * (1.0f - frac) + sample->dataL[p1] * frac;
                    const float right = sample->dataR[p0] * (1.0f - frac) + sample->dataR[p1] * frac;
                    // Fade zarfı (çıkış karesi bazlı)
                    float env = 1.0f;
                    if (fadeIn > 0.0f) {
                        const double fi = fadeIn * (double) SR;
                        env *= (float) std::min(1.0, voice.playedFrames / fi);
                    }
                    if (fadeOut > 0.0f && totalOutFrames > 0.0) {
                        const double fo = fadeOut * (double) SR;
                        const double remaining = totalOutFrames - voice.playedFrames;
                        if (remaining < fo) env *= (float) std::max(0.0, remaining / fo);
                    }
                    const float amp = gain * env;
                    out[i * 2] += left * amp;
                    out[i * 2 + 1] += right * amp;
                    voice.position += ratio;
                    voice.playedFrames += 1.0;
                }
            }
            busy.store(anyVoiceActiveLocked(), std::memory_order_release);
        }

    private:
        AudioClipEntry* findEntryLocked(int clipId) {
            for (auto& entry : clips) {
                if (entry.clipId == clipId && entry.sample) return &entry;
            }
            return nullptr;
        }

        SampleData* findClipLocked(int clipId) {
            for (auto& entry : clips) {
                if (entry.clipId == clipId && entry.sample) return entry.sample.get();
            }
            return nullptr;
        }

        bool anyVoiceActiveLocked() const {
            for (const auto& voice : voices) {
                if (voice.active) return true;
            }
            return false;
        }
    };

// ═══════════════════════════════════════════
//  DRUM RACK (sample pad grid)
// ═══════════════════════════════════════════
    static constexpr int RACK_PADS = 16;
    static constexpr int RACK_VOICES = 32;
    static constexpr int RACK_BASE_NOTE = 36; // C1

    struct RackVoice {
        int pad = -1;
        double position = 0.0;
        bool active = false;
        float velocity = 1.0f;
    };

    struct DrumRack {
        std::array<std::shared_ptr<SampleData>, RACK_PADS> pads;
        std::array<RackVoice, RACK_VOICES> voices;
        std::mutex mutex;
        std::atomic<bool> enabled{false};

        bool loadPad(int index, const char* path) {
            if (index < 0 || index >= RACK_PADS || !path) return false;
            auto data = std::make_shared<SampleData>();
            if (!parseWav(path, *data)) return false;
            std::lock_guard<std::mutex> lock(mutex);
            pads[index] = data;
            enabled.store(true, std::memory_order_release);
            return true;
        }

        void clearPad(int index) {
            if (index < 0 || index >= RACK_PADS) return;
            std::lock_guard<std::mutex> lock(mutex);
            pads[index].reset();
            for (auto& voice : voices) {
                if (voice.pad == index) {
                    voice.active = false;
                    voice.pad = -1;
                }
            }
            enabled.store(hasPadsLocked(), std::memory_order_release);
        }

        void clearAll() {
            std::lock_guard<std::mutex> lock(mutex);
            for (auto& pad : pads) pad.reset();
            for (auto& voice : voices) { voice.active = false; voice.pad = -1; }
            enabled.store(false, std::memory_order_release);
        }

        void setEnabled(bool on) { enabled.store(on, std::memory_order_release); }
        bool isEnabled() const { return enabled.load(std::memory_order_acquire); }

        void trigger(int index, float velocity) {
            std::lock_guard<std::mutex> lock(mutex);
            if (index < 0 || index >= RACK_PADS || !pads[index]) return;
            RackVoice* target = nullptr;
            for (auto& voice : voices) {
                if (!voice.active) { target = &voice; break; }
            }
            if (target == nullptr) target = &voices[0];
            target->pad = index;
            target->position = 0.0;
            target->active = true;
            target->velocity = velocity;
            enabled.store(true, std::memory_order_release);
        }

        void stopAll() {
            std::lock_guard<std::mutex> lock(mutex);
            for (auto& voice : voices) {
                voice.active = false;
                voice.pad = -1;
            }
        }

        void mixInto(float* out, int frames) {
            if (!enabled.load(std::memory_order_acquire)) return;
            if (frames <= 0) return;
            std::unique_lock<std::mutex> lock(mutex, std::try_to_lock);
            if (!lock.owns_lock()) return;
            for (auto& voice : voices) {
                if (!voice.active) continue;
                if (voice.pad < 0 || voice.pad >= RACK_PADS) { voice.active = false; continue; }
                const auto& sample = pads[voice.pad];
                if (!sample || !sample->loaded || sample->length < 2) {
                    voice.active = false;
                    continue;
                }
                const double ratio = (double) sample->sampleRate / (double) SR;
                for (int i = 0; i < frames; i++) {
                    if (voice.position >= (double) sample->length - 1.0) {
                        voice.active = false;
                        break;
                    }
                    const int p0 = (int) voice.position;
                    const int p1 = (p0 + 1 < sample->length) ? p0 + 1 : p0;
                    const float frac = (float) (voice.position - (double) p0);
                    const float left = sample->dataL[p0] * (1.0f - frac) + sample->dataL[p1] * frac;
                    const float right = sample->dataR[p0] * (1.0f - frac) + sample->dataR[p1] * frac;
                    const float amp = voice.velocity * VOICE_GAIN;
                    out[i * 2] += left * amp;
                    out[i * 2 + 1] += right * amp;
                    voice.position += ratio;
                }
            }
        }

    private:
        bool hasPadsLocked() const {
            for (const auto& pad : pads) {
                if (pad) return true;
            }
            return false;
        }
    };

// ═══════════════════════════════════════════
//  CHANNEL
// ═══════════════════════════════════════════
    struct Channel {
        std::array<Voice, VOICES_PER_CHANNEL> voices;
        float gain, gainL, gainR;
        bool mute, solo;
        int waveform;
        int synthMode;
        float waveMorph, vibratoDepth, vibratoRate, slideTime;
        float analogDetune, filterCutoff, filterResonance;
        int unisonCount;
        float unisonDetuneCents, pwm;
        float lfoFilterDepth, lfoAmpDepth;
        float filterEnvAmount, filterEnvDecay;
        bool monoEnabled;
        std::array<int, VOICES_PER_CHANNEL> monoHeldNotes{};
        int monoHeldCount = 0;
        float attack, decay, sustain, release;
        float pitchBendSemitones = 0.0f;
        int instrumentType = 0;
        std::atomic<bool> aapInstrumentActive{false};
        std::array<std::atomic<bool>, MAX_EFFECT_SLOTS> aapEffectSlotActive{};
        std::atomic<int> aapCallbackUsers{0};
        AapInstrumentBridge aapInstrumentBridge;
        std::array<AapEffectBridge, MAX_EFFECT_SLOTS> aapEffectBridges;
        std::array<float, AAP_ALIGNMENT_DELAY_FRAMES * 2> aapAlignmentDelay{};
        int aapAlignmentPosition = 0;

        int aapLatencyBlocks() const {
            int blocks = aapInstrumentActive.load(std::memory_order_acquire) ? 1 : 0;
            for (const auto& active : aapEffectSlotActive)
                if (active.load(std::memory_order_acquire)) blocks++;
            return blocks;
        }
        Sampler sampler;
        SoundFontPlayer soundfont;
        SfzPlayer sfz;
        AudioClipPlayer audioClipPlayer;
        DrumRack rack;
        Reverb reverb;
        Delay delay;
        EQ eqL, eqR;
        Compressor compL, compR;
        Bitcrush bitcrushL, bitcrushR;
        Distortion distortionL, distortionR;
        Chorus chorus;
        bool bitcrushEnabled;
        int bitcrushBits, bitcrushDownsample;
        bool distortionEnabled;
        float distortionTone;
        bool eqEnabled;
        bool compEnabled;
        float compThreshold, compRatio;
        float compAttackCoef, compReleaseCoef, compKneeDb;
        float compKneeLow, compKneeHigh, compMakeup;
        bool delayEnabled;
        bool reverbEnabled;
        float reverbMix;
        float reverbRoomSize;
        float reverbDamping;
        float reverbPreDelayMs;
        bool chorusEnabled;
        float chorusRate, chorusDepth, chorusMix, chorusFeedback;
        bool chorusFlanger;
        float paramValues[256];
        bool paramSet[256];
        std::atomic<float> meterL{0.0f};
        std::atomic<float> meterR{0.0f};

        Channel() : gain(1.0f), gainL(0.707f), gainR(0.707f),
                    mute(false), solo(false), waveform(WF_SINE),
                    synthMode(0), waveMorph(0.0f), vibratoDepth(0.0f),
                    vibratoRate(5.0f), slideTime(0.0f), analogDetune(8.0f),
                    filterCutoff(9000.0f), filterResonance(0.15f),
                    unisonCount(1), unisonDetuneCents(0.0f), pwm(0.5f),
                    lfoFilterDepth(0.0f), lfoAmpDepth(0.0f),
                    filterEnvAmount(0.0f), filterEnvDecay(0.3f), monoEnabled(false),
                    attack(0.01f), decay(0.1f), sustain(0.7f), release(0.4f),
                    bitcrushEnabled(false), bitcrushBits(8), bitcrushDownsample(2),
                    distortionEnabled(false), distortionTone(12000.0f),
                    eqEnabled(false),
                    compEnabled(false), compThreshold(0.7f), compRatio(4.0f),
                    compAttackCoef(std::exp(-1.0f / (0.01f * SR))),
                    compReleaseCoef(std::exp(-1.0f / (0.1f * SR))),
                    compKneeDb(6.0f), compKneeLow(0.495f), compKneeHigh(0.989f),
                    compMakeup(1.0f),
                    delayEnabled(false), reverbEnabled(false), reverbMix(0.3f),
                    reverbRoomSize(0.65f), reverbDamping(0.35f), reverbPreDelayMs(20.0f),
                    chorusEnabled(false), chorusRate(1.0f), chorusDepth(4.0f),
                    chorusMix(0.5f), chorusFeedback(0.0f), chorusFlanger(false) {
            for (int i = 0; i < 256; i++) { paramValues[i] = 0.0f; paramSet[i] = false; }
        }

        inline bool hasActiveVoices() const {
            for (auto& v : voices) if (v.active) return true;
            return false;
        }

        inline SynthSettings synthSettings() const {
            SynthSettings s;
            s.waveform = waveform;
            s.waveMorph = waveMorph;
            s.vibratoDepth = vibratoDepth;
            s.vibratoRate = vibratoRate;
            s.slideTime = slideTime;
            s.analogDetune = analogDetune;
            s.filterCutoff = filterCutoff;
            s.filterResonance = filterResonance;
            s.synthMode = synthMode;
            s.unisonCount = unisonCount;
            s.unisonDetuneCents = unisonDetuneCents;
            s.pwm = pwm;
            s.lfoFilterDepth = lfoFilterDepth;
            s.lfoAmpDepth = lfoAmpDepth;
            s.filterEnvAmount = filterEnvAmount;
            s.filterEnvDecay = filterEnvDecay;
            return s;
        }

        inline void noteOn(int note, float velocity, float pan = 0.0f) {
            if (rack.isEnabled()) {
                const int pad = note - RACK_BASE_NOTE;
                if (pad >= 0 && pad < RACK_PADS) { rack.trigger(pad, velocity); return; }
            }
            if (instrumentType == 1) { sampler.noteOn(note, velocity); return; }
            if (instrumentType == 2) { soundfont.noteOn(note, velocity); return; }
            if (instrumentType == 3) { sfz.noteOn(note, velocity); return; }
            if (monoEnabled) {
                for (int i = 0; i < monoHeldCount; ++i) {
                    if (monoHeldNotes[i] == note) {
                        for (int j = i; j + 1 < monoHeldCount; ++j) monoHeldNotes[j] = monoHeldNotes[j + 1];
                        --monoHeldCount;
                        break;
                    }
                }
                if (monoHeldCount < VOICES_PER_CHANNEL) monoHeldNotes[monoHeldCount++] = note;
                auto& voice = voices[0];
                if (voice.active && voice.envStage != 4) {
                    voice.slideTo(note, slideTime);
                    voice.velocity = velocity;
                    voice.setPan(pan);
                } else {
                    voice.noteOn(note, velocity, waveform, attack, decay, sustain, release, pan);
                }
                voice.configure(synthSettings());
                voice.pitchBendSemitones = pitchBendSemitones;
                return;
            }
            for (auto& v : voices) {
                if (!v.active) {
                    v.noteOn(note, velocity, waveform, attack, decay, sustain, release, pan);
                    v.configure(synthSettings());
                    v.pitchBendSemitones = pitchBendSemitones;
                    return;
                }
            }
            voices[0].noteOn(note, velocity, waveform, attack, decay, sustain, release, pan);
            voices[0].configure(synthSettings());
            voices[0].pitchBendSemitones = pitchBendSemitones;
        }

        inline void setPitchBend(float semitones) {
            pitchBendSemitones = std::clamp(semitones, -2.0f, 2.0f);
            for (auto& voice : voices) voice.pitchBendSemitones = pitchBendSemitones;
            sampler.setPitchBend(pitchBendSemitones);
            soundfont.setPitchBend(pitchBendSemitones);
            sfz.setPitchBend(pitchBendSemitones);
        }

        inline void noteOff(int note) {
            if (rack.isEnabled()) {
                const int pad = note - RACK_BASE_NOTE;
                if (pad >= 0 && pad < RACK_PADS) return; // pad tek vuruşluk, note-off yok
            }
            if (instrumentType == 1) { sampler.noteOff(note); return; }
            if (instrumentType == 2) { soundfont.noteOff(note); return; }
            if (instrumentType == 3) { sfz.noteOff(note); return; }
            if (monoEnabled) {
                bool wasCurrent = voices[0].active && voices[0].note == note;
                for (int i = 0; i < monoHeldCount; ++i) {
                    if (monoHeldNotes[i] == note) {
                        for (int j = i; j + 1 < monoHeldCount; ++j) monoHeldNotes[j] = monoHeldNotes[j + 1];
                        --monoHeldCount;
                        break;
                    }
                }
                if (wasCurrent) {
                    if (monoHeldCount > 0) voices[0].slideTo(monoHeldNotes[monoHeldCount - 1], slideTime);
                    else voices[0].noteOff();
                }
                return;
            }
            for (auto& v : voices) { if (v.active && v.note == note) v.noteOff(); }
        }

        inline void allNotesOff() {
            monoHeldCount = 0;
            rack.stopAll();
            if (instrumentType == 1) { sampler.allNotesOff(); return; }
            if (instrumentType == 2) { soundfont.allNotesOff(); return; }
            if (instrumentType == 3) { sfz.allNotesOff(); return; }
            for (auto& v : voices) v.noteOff();
        }

        inline void refreshVoiceSettings() {
            const SynthSettings settings = synthSettings();
            for (auto& voice : voices) {
                if (voice.active) voice.configure(settings);
            }
        }

        inline void applyInstrumentStereo(float& outL, float& outR) {
            if (sampler.sample.loaded) {
                float tmpL[1] = {0.0f};
                float tmpR[1] = {0.0f};
                sampler.process(tmpL, tmpR, 1);
                outL = tmpL[0]; outR = tmpR[0];
                return;
            }
            if (instrumentType == 1) { outL = 0.0f; outR = 0.0f; return; }
            if (instrumentType == 2) {
                float tmpL[1] = {0.0f}, tmpR[1] = {0.0f};
                soundfont.process(tmpL, tmpR, 1);
                outL = tmpL[0]; outR = tmpR[0];
                return;
            }
            if (instrumentType == 3) {
                float tmpL[1] = {0.0f}, tmpR[1] = {0.0f};
                sfz.process(tmpL, tmpR, 1);
                outL = tmpL[0]; outR = tmpR[0];
                return;
            }
            float sumL = 0.0f, sumR = 0.0f;
            for (auto& v : voices) {
                const float s = v.nextSample();
                sumL += s * v.panL;
                sumR += s * v.panR;
            }
            if (sumL > 1.0f) sumL = 1.0f;
            if (sumL < -1.0f) sumL = -1.0f;
            if (sumR > 1.0f) sumR = 1.0f;
            if (sumR < -1.0f) sumR = -1.0f;
            outL = sumL; outR = sumR;
        }

        inline void applyEffectChainStereo(float& l, float& r) {
            if (bitcrushEnabled) { l = bitcrushL.process(l, bitcrushBits, bitcrushDownsample); r = bitcrushR.process(r, bitcrushBits, bitcrushDownsample); }
            if (eqEnabled) {
                eqL.updateIfNeeded();
                eqR.updateIfNeeded();
                l = eqL.process(l);
                r = eqR.process(r);
            }
            if (distortionEnabled) distortionL.processStereo(l, r);
            if (compEnabled) {
                compL.processStereo(l, r, compThreshold, compRatio, compAttackCoef, compReleaseCoef, compKneeLow, compKneeHigh, compMakeup);
            }
            if (delayEnabled) delay.process(l, r);
            if (chorusEnabled) chorus.process(l, r);
            if (reverbEnabled) {
                float revL = reverb.process(l, 0, reverbRoomSize, reverbDamping, reverbPreDelayMs);
                float revR = reverb.process(r, 1, reverbRoomSize, reverbDamping, reverbPreDelayMs);
                l = l * (1.0f - reverbMix) + revL * reverbMix;
                r = r * (1.0f - reverbMix) + revR * reverbMix;
            }
        }

        inline void applyInstrument(float* out, int frames) {
            if (rack.isEnabled()) {
                rack.mixInto(out, frames);
            } else if (instrumentType == 1) {
                static thread_local float tmpL[4096];
                static thread_local float tmpR[4096];
                int n = (frames < 4096) ? frames : 4096;
                for (int i = 0; i < n; i++) { tmpL[i] = 0.0f; tmpR[i] = 0.0f; }
                sampler.process(tmpL, tmpR, n);
                for (int i = 0; i < n; i++) { out[i * 2] = tmpL[i]; out[i * 2 + 1] = tmpR[i]; }
            } else if (instrumentType == 2) {
                static thread_local float tmpL[4096];
                static thread_local float tmpR[4096];
                int n = (frames < 4096) ? frames : 4096;
                for (int i = 0; i < n; i++) { tmpL[i] = 0.0f; tmpR[i] = 0.0f; }
                soundfont.process(tmpL, tmpR, n);
                for (int i = 0; i < n; i++) { out[i * 2] = tmpL[i]; out[i * 2 + 1] = tmpR[i]; }
            } else if (instrumentType == 3) {
                static thread_local float tmpL[4096];
                static thread_local float tmpR[4096];
                int n = (frames < 4096) ? frames : 4096;
                for (int i = 0; i < n; i++) { tmpL[i] = 0.0f; tmpR[i] = 0.0f; }
                int done = 0;
                while (done < n) {
                    int chunk = std::min(n - done, SfzPlayer::MAX_BLOCK);
                    sfz.process(tmpL + done, tmpR + done, chunk);
                    done += chunk;
                }
                for (int i = 0; i < n; i++) { out[i * 2] = tmpL[i]; out[i * 2 + 1] = tmpR[i]; }
            } else {
                for (int i = 0; i < frames; i++) {
                    float sumL = 0.0f, sumR = 0.0f;
                    for (auto& v : voices) {
                        const float s = v.nextSample();
                        sumL += s * v.panL;
                        sumR += s * v.panR;
                    }
                    if (sumL > 1.0f) sumL = 1.0f;
                    if (sumL < -1.0f) sumL = -1.0f;
                    if (sumR > 1.0f) sumR = 1.0f;
                    if (sumR < -1.0f) sumR = -1.0f;
                    out[i * 2] = sumL; out[i * 2 + 1] = sumR;
                }
            }
            // Kayıtlı ses klipleri enstrümanın üzerine karışır.
            audioClipPlayer.mixInto(out, frames);
        }

        inline void applyEffectChain(float* buf, int frames) {
            if (eqEnabled) {
                eqL.updateIfNeeded();
                eqR.updateIfNeeded();
            }
            for (int i = 0; i < frames; i++) {
                float l = buf[i * 2]; float r = buf[i * 2 + 1];
                if (bitcrushEnabled) { l = bitcrushL.process(l, bitcrushBits, bitcrushDownsample); r = bitcrushR.process(r, bitcrushBits, bitcrushDownsample); }
                if (eqEnabled) { l = eqL.process(l); r = eqR.process(r); }
                if (distortionEnabled) distortionL.processStereo(l, r);
                if (compEnabled) {
                    compL.processStereo(l, r, compThreshold, compRatio, compAttackCoef, compReleaseCoef, compKneeLow, compKneeHigh, compMakeup);
                }
                if (delayEnabled) delay.process(l, r);
                if (chorusEnabled) chorus.process(l, r);
                if (reverbEnabled) {
                    float revL = reverb.process(l, 0, reverbRoomSize, reverbDamping, reverbPreDelayMs);
                    float revR = reverb.process(r, 1, reverbRoomSize, reverbDamping, reverbPreDelayMs);
                    l = l * (1.0f - reverbMix) + revL * reverbMix;
                    r = r * (1.0f - reverbMix) + revR * reverbMix;
                }
                buf[i * 2] = l; buf[i * 2 + 1] = r;
            }
        }

        inline void applyAapAlignmentDelay(float* buf, int frames, int delayFrames) {
            for (int i = 0; i < frames; i++) {
                int index = aapAlignmentPosition * 2;
                aapAlignmentDelay[index] = buf[i * 2];
                aapAlignmentDelay[index + 1] = buf[i * 2 + 1];
                int readPosition =
                        (aapAlignmentPosition + AAP_ALIGNMENT_DELAY_FRAMES - delayFrames) %
                        AAP_ALIGNMENT_DELAY_FRAMES;
                buf[i * 2] = aapAlignmentDelay[readPosition * 2];
                buf[i * 2 + 1] = aapAlignmentDelay[readPosition * 2 + 1];
                aapAlignmentPosition = (aapAlignmentPosition + 1) % AAP_ALIGNMENT_DELAY_FRAMES;
            }
        }
    };

// ═══════════════════════════════════════════
//  ENGINE
// ═══════════════════════════════════════════
    void onStreamDisconnected();

    class Engine : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
    public:
        std::array<Channel, MAX_CHANNELS> channels_;
        float channelBuffer_[BUF * 2];
        float aapEffectOutputBuffer_[AAP_EFFECT_BLOCK_FRAMES * 2];
        int aapAlignmentBlocks_ = 0;
        Limiter limiter_;
        std::unique_ptr<oboe::LatencyTuner> latencyTuner_;
        oboe::AudioStream* tunedStream_ = nullptr;

        std::atomic<int64_t> metronomeClickFrame_{-1};
        std::atomic<bool> metronomeClickAccent_{false};
        std::atomic<int64_t> renderedFrames_{0};
        int metronomeClickPos_ = -1;
        double metronomeClickPhase_ = 0.0;
        double metronomeClickFreq_ = 1174.7;

        void scheduleMetronomeClick(int64_t offsetFrames, bool accent) {
            metronomeClickFrame_.store(renderedFrames_.load(std::memory_order_relaxed) + offsetFrames,
                                       std::memory_order_relaxed);
            metronomeClickAccent_.store(accent, std::memory_order_relaxed);
        }

        Engine() {
            for (auto& ch : channels_) {
                ch.waveform = WF_SINE; ch.attack = 0.005f; ch.decay = 0.05f; ch.sustain = 0.7f; ch.release = 0.3f;
            }
        }

        oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) override {
            if (tunedStream_ != stream) {
                latencyTuner_ = std::make_unique<oboe::LatencyTuner>(*stream);
                tunedStream_ = stream;
            }
            latencyTuner_->tune();
            float* out = static_cast<float*>(audioData);
            int32_t channels = stream->getChannelCount();
            bool anySolo = false;
            for (auto& ch : channels_) if (ch.solo) { anySolo = true; break; }
            int maxAapLatencyBlocks = 0;
            for (auto& ch : channels_)
                maxAapLatencyBlocks = std::max(maxAapLatencyBlocks, ch.aapLatencyBlocks());
            if (maxAapLatencyBlocks != aapAlignmentBlocks_) {
                for (auto& ch : channels_) {
                    ch.aapAlignmentDelay.fill(0.0f);
                    ch.aapAlignmentPosition = 0;
                }
                aapAlignmentBlocks_ = maxAapLatencyBlocks;
            }
            bool anyAapProcessing = maxAapLatencyBlocks > 0;
            float master = masterGain_.load();
            const int64_t baseFrame = renderedFrames_.load(std::memory_order_relaxed);
            std::array<float, MAX_CHANNELS> channelPeakL{};
            std::array<float, MAX_CHANNELS> channelPeakR{};
            float masterPeakL = 0.0f;
            float masterPeakR = 0.0f;

            int32_t framesRemaining = numFrames;
            int32_t outOffset = 0;
            while (framesRemaining > 0) {
                int32_t chunkLimit = anyAapProcessing ? AAP_EFFECT_BLOCK_FRAMES : BUF;
                int32_t chunk = (framesRemaining > chunkLimit) ? chunkLimit : framesRemaining;
                for (int i = 0; i < chunk * 2; i++) out[outOffset * 2 + i] = 0.0f;

                // Stock kanallarını işle
                for (int c = 0; c < MAX_CHANNELS; c++) {
                    auto& ch = channels_[c];
                    bool aapInstrumentActive = ch.aapInstrumentActive.load(std::memory_order_acquire);
                    std::array<bool, MAX_EFFECT_SLOTS> aapEffectSlots{};
                    int aapEffectSlotCount = 0;
                    for (int s = 0; s < MAX_EFFECT_SLOTS; s++) {
                        aapEffectSlots[s] = ch.aapEffectSlotActive[s].load(std::memory_order_acquire);
                        if (aapEffectSlots[s]) aapEffectSlotCount++;
                    }
                    bool aapEffectActive = aapEffectSlotCount > 0;
                    bool channelSkipped = ch.mute || (anySolo && !ch.solo);

                    bool hasSource = ch.hasActiveVoices() || ch.sampler.sample.loaded || ch.soundfont.hasActiveVoices() || ch.sfz.hasActiveVoices() || ch.sfz.isBusy() || ch.audioClipPlayer.isBusy() || ch.rack.isEnabled();
                    bool hasFx = ch.delayEnabled || ch.reverbEnabled || ch.bitcrushEnabled ||
                                 ch.distortionEnabled || ch.eqEnabled || ch.compEnabled;
                    if (!hasSource && !hasFx && !aapInstrumentActive && !aapEffectActive && !anyAapProcessing) continue;

                    for (int i = 0; i < chunk * 2; i++) channelBuffer_[i] = 0.0f;
                    if (!channelSkipped) {
                        ch.applyInstrument(channelBuffer_, chunk);
                    } else if (ch.instrumentType == 3 && ch.sfz.isBusy()) {
                        ch.sfz.process(nullptr, nullptr, chunk, false);
                    }

                    if (aapInstrumentActive) {
                        ch.aapCallbackUsers.fetch_add(1, std::memory_order_acq_rel);
                        if (ch.aapInstrumentActive.load(std::memory_order_acquire)) {
                            if (ch.aapInstrumentBridge.popInstrumentOutput(aapEffectOutputBuffer_, chunk) && !channelSkipped) {
                                for (int i = 0; i < chunk * 2; i++)
                                    channelBuffer_[i] += aapEffectOutputBuffer_[i];
                            }
                        }
                        ch.aapCallbackUsers.fetch_sub(1, std::memory_order_release);
                    }

                    if (!channelSkipped) {
                        ch.applyEffectChain(channelBuffer_, chunk);
                    }

                    if (aapEffectActive || aapInstrumentActive) {
                        ch.aapCallbackUsers.fetch_add(1, std::memory_order_acq_rel);
                        bool anyEffectProcessed = false;
                        for (int s = 0; s < MAX_EFFECT_SLOTS; s++) {
                            if (!aapEffectSlots[s]) continue;
                            if (!ch.aapEffectSlotActive[s].load(std::memory_order_acquire)) continue;
                            if (!anyEffectProcessed && channelSkipped) {
                                for (int i = 0; i < chunk * 2; i++) channelBuffer_[i] = 0.0f;
                            }
                            anyEffectProcessed = true;
                            auto& bridge = ch.aapEffectBridges[s];
                            bridge.pushInput(channelBuffer_, chunk);
                            if (!bridge.popOutput(channelBuffer_, chunk)) {
                                for (int i = 0; i < chunk * 2; i++) channelBuffer_[i] = 0.0f;
                            }
                        }
                        ch.aapCallbackUsers.fetch_sub(1, std::memory_order_release);
                    }
                    int channelLatencyBlocks =
                            (aapInstrumentActive ? 1 : 0) + aapEffectSlotCount;
                    int alignmentBlocks = std::max(0, maxAapLatencyBlocks - channelLatencyBlocks);
                    if (alignmentBlocks > 0)
                        ch.applyAapAlignmentDelay(channelBuffer_, chunk, alignmentBlocks * AAP_EFFECT_BLOCK_FRAMES);
                    if (channelSkipped) continue;

                    for (int i = 0; i < chunk; i++) {
                        float preMasterL = channelBuffer_[i * 2] * VOICE_GAIN * ch.gainL * ch.gain;
                        float preMasterR = channelBuffer_[i * 2 + 1] * VOICE_GAIN * ch.gainR * ch.gain;
                        channelPeakL[c] = std::max(channelPeakL[c], std::fabs(preMasterL));
                        channelPeakR[c] = std::max(channelPeakR[c], std::fabs(preMasterR));
                        float l = preMasterL * master;
                        float r = preMasterR * master;
                        out[(outOffset + i) * 2] += l;
                        out[(outOffset + i) * 2 + 1] += r;
                    }
                }

                for (int i = 0; i < chunk; i++) {
                    const int64_t absFrame = baseFrame + outOffset + i;
                    float click = 0.0f;
                    if (metronomeClickPos_ < 0 &&
                        metronomeClickFrame_.load(std::memory_order_relaxed) == absFrame) {
                        metronomeClickPos_ = 0;
                        metronomeClickFreq_ = metronomeClickAccent_.load(std::memory_order_relaxed) ? 1760.0 : 1174.7;
                        metronomeClickPhase_ = 0.0;
                    }
                    if (metronomeClickPos_ >= 0) {
                        const double t = metronomeClickPos_ / (double)SR;
                        click = (float)(std::sin(metronomeClickPhase_) * std::exp(-t * 90.0) * 0.5);
                        metronomeClickPhase_ += TWO_PI * metronomeClickFreq_ / SR;
                        if (++metronomeClickPos_ > (int)(SR * 0.05)) metronomeClickPos_ = -1;
                    }
                    float l = out[(outOffset + i) * 2] + click;
                    float r = out[(outOffset + i) * 2 + 1] + click;
                    limiter_.process(l, r);
                    out[(outOffset + i) * 2] = l;
                    out[(outOffset + i) * 2 + 1] = r;
                }
                // Final limiter
                for (int i = 0; i < chunk * 2; i++) {
                    float& v = out[outOffset * 2 + i];
                    if (v > 1.0f) v = 1.0f;
                    if (v < -1.0f) v = -1.0f;
                    const float level = std::fabs(v);
                    if ((i & 1) == 0) masterPeakL = std::max(masterPeakL, level);
                    else masterPeakR = std::max(masterPeakR, level);
                }
                framesRemaining -= chunk;
                outOffset += chunk;
            }
            renderedFrames_.fetch_add(numFrames, std::memory_order_relaxed);

            for (int c = 0; c < MAX_CHANNELS; ++c) {
                auto& ch = channels_[c];
                ch.meterL.store(std::max(channelPeakL[c], ch.meterL.load(std::memory_order_relaxed) * 0.92f),
                                std::memory_order_relaxed);
                ch.meterR.store(std::max(channelPeakR[c], ch.meterR.load(std::memory_order_relaxed) * 0.92f),
                                std::memory_order_relaxed);
            }
            masterMeterL_.store(std::max(masterPeakL, masterMeterL_.load(std::memory_order_relaxed) * 0.92f),
                                std::memory_order_relaxed);
            masterMeterR_.store(std::max(masterPeakR, masterMeterR_.load(std::memory_order_relaxed) * 0.92f),
                                std::memory_order_relaxed);

            if (channels == 1) {
                for (int i = 0; i < numFrames; i++) out[i] = (out[i * 2] + out[i * 2 + 1]) * 0.5f;
            }
            return oboe::DataCallbackResult::Continue;
        }

        void onErrorBeforeClose(oboe::AudioStream*, oboe::Result) override {}

        void onErrorAfterClose(oboe::AudioStream*, oboe::Result error) override {
            LOGW("Audio stream error after close: %s — restarting",
                 oboe::convertToText(error));
            onStreamDisconnected();
        }

        bool renderOffline(float* out, int numFrames) {
            bool anySolo = false;
            for (auto& ch : channels_) if (ch.solo) { anySolo = true; break; }
            float master = masterGain_.load();
            int maxAapLatencyBlocks = 0;
            for (auto& ch : channels_)
                maxAapLatencyBlocks = std::max(maxAapLatencyBlocks, ch.aapLatencyBlocks());
            if (maxAapLatencyBlocks != aapAlignmentBlocks_) {
                for (auto& ch : channels_) {
                    ch.aapAlignmentDelay.fill(0.0f);
                    ch.aapAlignmentPosition = 0;
                }
                aapAlignmentBlocks_ = maxAapLatencyBlocks;
            }
            const bool anyAapProcessing = maxAapLatencyBlocks > 0;
            int framesRemaining = numFrames;
            int outOffset = 0;
            while (framesRemaining > 0) {
                const int chunk = std::min(
                        framesRemaining,
                        anyAapProcessing ? AAP_EFFECT_BLOCK_FRAMES : BUF);
                std::fill(out + outOffset * 2, out + (outOffset + chunk) * 2, 0.0f);
                for (int c = 0; c < MAX_CHANNELS; c++) {
                    auto& ch = channels_[c];
                    const bool aapInstrumentActive = ch.aapInstrumentActive.load(std::memory_order_acquire);
                    std::array<bool, MAX_EFFECT_SLOTS> aapEffectSlots{};
                    int aapEffectSlotCount = 0;
                    for (int s = 0; s < MAX_EFFECT_SLOTS; s++) {
                        aapEffectSlots[s] = ch.aapEffectSlotActive[s].load(std::memory_order_acquire);
                        if (aapEffectSlots[s]) aapEffectSlotCount++;
                    }
                    const bool aapEffectActive = aapEffectSlotCount > 0;
                    const bool channelSkipped = ch.mute || (anySolo && !ch.solo);
                    bool hasSource = ch.hasActiveVoices() || ch.sampler.sample.loaded || ch.soundfont.hasActiveVoices() || ch.sfz.hasActiveVoices() || ch.sfz.isBusy() || ch.audioClipPlayer.isBusy() || ch.rack.isEnabled();
                    bool hasFx = ch.delayEnabled || ch.reverbEnabled || ch.bitcrushEnabled ||
                                 ch.distortionEnabled || ch.eqEnabled || ch.compEnabled;
                    if (!hasSource && !hasFx && !aapInstrumentActive && !aapEffectActive && !anyAapProcessing) continue;

                    std::fill(channelBuffer_, channelBuffer_ + chunk * 2, 0.0f);
                    if (!channelSkipped) {
                        ch.applyInstrument(channelBuffer_, chunk);
                    } else if (ch.instrumentType == 3 && ch.sfz.isBusy()) {
                        ch.sfz.process(nullptr, nullptr, chunk, false);
                    }

                    if (aapInstrumentActive) {
                        ch.aapCallbackUsers.fetch_add(1, std::memory_order_acq_rel);
                        bool popped = false;
                        const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(2);
                        while (ch.aapInstrumentActive.load(std::memory_order_acquire) && !popped &&
                               std::chrono::steady_clock::now() < deadline) {
                            popped = ch.aapInstrumentBridge.popInstrumentOutput(aapEffectOutputBuffer_, chunk);
                            if (!popped) std::this_thread::sleep_for(std::chrono::milliseconds(1));
                        }
                        if (!popped) {
                            ch.aapCallbackUsers.fetch_sub(1, std::memory_order_release);
                            return false;
                        }
                        if (!channelSkipped) {
                            for (int i = 0; i < chunk * 2; i++)
                                channelBuffer_[i] += aapEffectOutputBuffer_[i];
                        }
                        ch.aapCallbackUsers.fetch_sub(1, std::memory_order_release);
                    }

                    if (!channelSkipped) ch.applyEffectChain(channelBuffer_, chunk);

                    if (aapEffectActive) {
                        ch.aapCallbackUsers.fetch_add(1, std::memory_order_acq_rel);
                        bool chainOk = true;
                        for (int s = 0; s < MAX_EFFECT_SLOTS && chainOk; s++) {
                            if (!aapEffectSlots[s]) continue;
                            auto& bridge = ch.aapEffectBridges[s];
                            bool pushed = false;
                            const auto pushDeadline = std::chrono::steady_clock::now() + std::chrono::seconds(2);
                            while (ch.aapEffectSlotActive[s].load(std::memory_order_acquire) && !pushed &&
                                   std::chrono::steady_clock::now() < pushDeadline) {
                                pushed = bridge.pushInput(channelBuffer_, chunk);
                                if (!pushed) std::this_thread::sleep_for(std::chrono::milliseconds(1));
                            }
                            bool popped = false;
                            const auto popDeadline = std::chrono::steady_clock::now() + std::chrono::seconds(2);
                            while (pushed && ch.aapEffectSlotActive[s].load(std::memory_order_acquire) && !popped &&
                                   std::chrono::steady_clock::now() < popDeadline) {
                                popped = bridge.popOutput(channelBuffer_, chunk);
                                if (!popped) std::this_thread::sleep_for(std::chrono::milliseconds(1));
                            }
                            chainOk = popped;
                        }
                        ch.aapCallbackUsers.fetch_sub(1, std::memory_order_release);
                        if (!chainOk) return false;
                    }

                    const int channelLatencyBlocks =
                            (aapInstrumentActive ? 1 : 0) + aapEffectSlotCount;
                    const int alignmentBlocks = std::max(0, maxAapLatencyBlocks - channelLatencyBlocks);
                    if (alignmentBlocks > 0)
                        ch.applyAapAlignmentDelay(channelBuffer_, chunk, alignmentBlocks * AAP_EFFECT_BLOCK_FRAMES);
                    if (channelSkipped) continue;

                    for (int i = 0; i < chunk; i++) {
                        const float gain = VOICE_GAIN * ch.gain * master;
                        out[(outOffset + i) * 2] += channelBuffer_[i * 2] * gain * ch.gainL;
                        out[(outOffset + i) * 2 + 1] += channelBuffer_[i * 2 + 1] * gain * ch.gainR;
                    }
                }
                for (int i = 0; i < chunk; i++) {
                    float l = out[(outOffset + i) * 2];
                    float r = out[(outOffset + i) * 2 + 1];
                    limiter_.process(l, r);
                    out[(outOffset + i) * 2] = l;
                    out[(outOffset + i) * 2 + 1] = r;
                }
                for (int i = 0; i < chunk * 2; i++)
                    out[outOffset * 2 + i] = std::clamp(out[outOffset * 2 + i], -1.0f, 1.0f);
                framesRemaining -= chunk;
                outOffset += chunk;
            }
            return true;
        }

        void prepareOfflineRender() {
            for (auto& ch : channels_) {
                ch.rack.stopAll();
                ch.audioClipPlayer.stopAll();
                for (auto& bridge : ch.aapEffectBridges) bridge.clearEffect();
                ch.aapInstrumentBridge.clearInstrument();
                ch.aapAlignmentDelay.fill(0.0f);
                ch.aapAlignmentPosition = 0;
            }
            aapAlignmentBlocks_ = 0;
        }

        Channel& channel(int idx) { return channels_[idx]; }
        void setMasterGain(float g) { masterGain_.store(g); }
        float getMasterGain() const { return masterGain_.load(); }
        float getMasterMeterL() const { return masterMeterL_.load(std::memory_order_relaxed); }
        float getMasterMeterR() const { return masterMeterR_.load(std::memory_order_relaxed); }

    private:
        std::atomic<float> masterGain_{1.0f};
        std::atomic<float> masterMeterL_{0.0f};
        std::atomic<float> masterMeterR_{0.0f};
    };

// ═══════════════════════════════════════════
//  GLOBAL
// ═══════════════════════════════════════════
    static Engine* gEngine = nullptr;
    static oboe::AudioStream* gStream = nullptr;
    static std::mutex gStreamMutex;

    bool openAndStartStream(oboe::PerformanceMode performanceMode, oboe::SharingMode sharingMode) {
        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Output);
        builder.setPerformanceMode(performanceMode);
        builder.setSharingMode(sharingMode);
        builder.setFormat(oboe::AudioFormat::Float);
        builder.setChannelCount(oboe::ChannelCount::Stereo);
        builder.setSampleRate(SR);
        builder.setUsage(oboe::Usage::Media);
        builder.setContentType(oboe::ContentType::Music);
        builder.setAllowedCapturePolicy(oboe::AllowedCapturePolicy::System);
        // Engine'in ömrü bu modül tarafından yönetilir; stream'e verilen
        // shared_ptr sahiplik almasın (yoksa stream kapanınca Engine silinir
        // ve gEngine dangling kalır).
        builder.setDataCallback(std::shared_ptr<oboe::AudioStreamDataCallback>(
                gEngine, [](oboe::AudioStreamDataCallback*) {}));
        builder.setErrorCallback(static_cast<oboe::AudioStreamErrorCallback*>(gEngine));
        oboe::Result result = builder.openStream(&gStream);
        if (result != oboe::Result::OK) {
            LOGE("openStream failed (perf=%s sharing=%s): %s",
                 oboe::convertToText(performanceMode), oboe::convertToText(sharingMode),
                 oboe::convertToText(result));
            gStream = nullptr;
            return false;
        }
        LOGI("Stream opened: SR=%d ch=%d api=%s sharing=%s perf=%s",
             gStream->getSampleRate(), gStream->getChannelCount(),
             oboe::convertToText(gStream->getAudioApi()),
             oboe::convertToText(gStream->getSharingMode()),
             oboe::convertToText(gStream->getPerformanceMode()));
        const int32_t framesPerBurst = gStream->getFramesPerBurst();
        if (framesPerBurst > 0) {
            const auto bufferResult = gStream->setBufferSizeInFrames(framesPerBurst * 2);
            if (bufferResult) {
                LOGI("Audio buffer: %d frames (%d bursts)", bufferResult.value(), framesPerBurst);
            } else {
                LOGW("Could not reduce audio buffer: %s", oboe::convertToText(bufferResult.error()));
            }
        }
        result = gStream->requestStart();
        if (result != oboe::Result::OK) {
            LOGE("requestStart failed (perf=%s sharing=%s): %s",
                 oboe::convertToText(performanceMode), oboe::convertToText(sharingMode),
                 oboe::convertToText(result));
            gStream->close();
            gStream = nullptr;
            return false;
        }
        LOGI("Engine started");
        return true;
    }

    bool openStreamChain() {
        if (openAndStartStream(oboe::PerformanceMode::LowLatency, oboe::SharingMode::Exclusive)) return true;
        LOGW("Exclusive/MMAP unavailable; falling back to shared low-latency");
        if (openAndStartStream(oboe::PerformanceMode::LowLatency, oboe::SharingMode::Shared)) return true;
        LOGW("Retrying audio output without the low-latency performance request");
        return openAndStartStream(oboe::PerformanceMode::None, oboe::SharingMode::Shared);
    }

    bool start() {
        std::lock_guard<std::mutex> lock(gStreamMutex);
        if (gStream != nullptr) return true;
        if (gEngine == nullptr) gEngine = new Engine();
        if (openStreamChain()) return true;
        // Hemen önceki bir close/teardown yüzünden AAudio açılışı reddetmiş
        // olabilir; kısa bir beklemenin ardından bir kez daha dene.
        LOGW("Audio output open failed; retrying after teardown delay");
        std::this_thread::sleep_for(std::chrono::milliseconds(150));
        if (gStream != nullptr) return true;
        return openStreamChain();
    }

    void onStreamDisconnected() {
        LOGW("Audio stream disconnected; restarting output");
        std::thread([] {
            std::lock_guard<std::mutex> lock(gStreamMutex);
            if (gStream == nullptr || gEngine == nullptr) return;
            gStream = nullptr;
            gEngine->latencyTuner_.reset();
            gEngine->tunedStream_ = nullptr;
            openStreamChain();
        }).detach();
    }

    void stop() {
        std::lock_guard<std::mutex> lock(gStreamMutex);
        if (gStream != nullptr) { gStream->requestStop(); gStream->close(); gStream = nullptr; }
        if (gEngine != nullptr) { gEngine->latencyTuner_.reset(); gEngine->tunedStream_ = nullptr; }
    }

    void release() {
        std::lock_guard<std::mutex> lock(gStreamMutex);
        if (gStream != nullptr) { gStream->requestStop(); gStream->close(); gStream = nullptr; }
        if (gEngine != nullptr) { delete gEngine; gEngine = nullptr; }
    }

    Engine* engine() { return gEngine; }

    Engine* ensureEngine() {
        std::lock_guard<std::mutex> lock(gStreamMutex);
        if (gEngine == nullptr) gEngine = new Engine();
        return gEngine;
    }

    float getChannelMeterL(int channel) {
        auto* e = engine();
        return (!e || channel < 0 || channel >= MAX_CHANNELS)
                ? 0.0f : e->channel(channel).meterL.load(std::memory_order_relaxed);
    }

    float getChannelMeterR(int channel) {
        auto* e = engine();
        return (!e || channel < 0 || channel >= MAX_CHANNELS)
                ? 0.0f : e->channel(channel).meterR.load(std::memory_order_relaxed);
    }

    float getMasterMeterL() {
        auto* e = engine();
        return e ? e->getMasterMeterL() : 0.0f;
    }

    float getMasterMeterR() {
        auto* e = engine();
        return e ? e->getMasterMeterR() : 0.0f;
    }

// ═══════════════════════════════════════════
//  WRAPPER API
// ═══════════════════════════════════════════
    void noteOn(int channel, int note, float velocity, float pan) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).noteOn(note, velocity, pan);
    }
    void noteOnWithSlide(int channel, int note, float velocity, float slideSeconds, float pan) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& ch = e->channel(channel);
        const float saved = ch.slideTime;
        ch.slideTime = std::clamp(slideSeconds, 0.0f, 2.0f);
        ch.noteOn(note, velocity, pan);
        ch.slideTime = saved;
    }
    void scheduleMetronomeClick(int64_t offsetFrames, bool accent) {
        auto* e = engine(); if (!e) return;
        e->scheduleMetronomeClick(offsetFrames, accent);
    }
    void noteOff(int channel, int note) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).noteOff(note);
    }
    void setChannelPitchBend(int channel, float semitones) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).setPitchBend(semitones);
    }
    void allNotesOff() {
        auto* e = engine();
        if (!e) return;
        for (int i = 0; i < MAX_CHANNELS; i++) e->channel(i).allNotesOff();
    }
    void setChannelGain(int channel, float gain) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).gain = (gain < 0.0f) ? 0.0f : ((gain > 1.5f) ? 1.5f : gain);
    }
    void setChannelPan(int channel, float pan) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        pan = (pan < -1.0f) ? -1.0f : ((pan > 1.0f) ? 1.0f : pan);
        float angle = (pan + 1.0f) * 0.25f * 3.14159265f;
        e->channel(channel).gainL = std::cos(angle);
        e->channel(channel).gainR = std::sin(angle);
    }
    void setChannelMute(int channel, bool mute) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).mute = mute;
    }
    void setChannelSolo(int channel, bool solo) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).solo = solo;
    }
    void setMasterGain(float gain) {
        auto* e = engine(); if (!e) return;
        e->setMasterGain((gain < 0.0f) ? 0.0f : ((gain > 1.5f) ? 1.5f : gain));
    }
    void setChannelInstrument(int channel, const char* id) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& ch = e->channel(channel);
        ch.allNotesOff();
        ch.rack.setEnabled(false);
        ch.synthMode = 0;
        ch.monoEnabled = false;
        ch.vibratoDepth = 0.0f;
        ch.vibratoRate = 5.0f;
        ch.slideTime = 0.0f;
        ch.waveMorph = 0.0f;
        ch.analogDetune = 8.0f;
        ch.filterCutoff = 9000.0f;
        ch.filterResonance = 0.15f;
        ch.unisonCount = 1;
        ch.unisonDetuneCents = 0.0f;
        ch.pwm = 0.5f;
        ch.lfoFilterDepth = 0.0f;
        ch.lfoAmpDepth = 0.0f;
        ch.filterEnvAmount = 0.0f;
        ch.filterEnvDecay = 0.3f;
        if (strcmp(id, "stock.drums.rack") == 0) {
            ch.instrumentType = 0;
            ch.rack.setEnabled(true);
            return;
        }
        if (strcmp(id, "stock.sampler") == 0) { ch.instrumentType = 1; return; }
        if (strcmp(id, "stock.soundfont") == 0) { ch.instrumentType = 2; return; }
        if (strcmp(id, "stock.sfz") == 0) { ch.instrumentType = 3; return; }
        ch.instrumentType = 0;
        if (strcmp(id, "stock.synth.simple") == 0) { ch.waveform = 0; ch.waveMorph = 0.0f; ch.attack = 0.005f; ch.decay = 0.05f; ch.sustain = 0.7f; ch.release = 0.3f; }
        else if (strcmp(id, "stock.synth.analog") == 0) { ch.synthMode = 1; ch.waveform = 2; ch.waveMorph = 2.0f; ch.attack = 0.05f; ch.decay = 0.3f; ch.sustain = 0.6f; ch.release = 0.5f; }
        else if (strcmp(id, "stock.synth.bass") == 0) { ch.waveform = 1; ch.waveMorph = 1.0f; ch.attack = 0.002f; ch.decay = 0.02f; ch.sustain = 0.9f; ch.release = 0.1f; }
        else if (strcmp(id, "stock.synth.pad") == 0) { ch.waveform = 3; ch.waveMorph = 3.0f; ch.attack = 0.3f; ch.decay = 0.4f; ch.sustain = 0.8f; ch.release = 0.8f; }
        else if (strcmp(id, "stock.synth.fender") == 0) { ch.waveform = 2; ch.waveMorph = 2.0f; ch.attack = 0.003f; ch.decay = 0.15f; ch.sustain = 0.55f; ch.release = 0.25f; }
        else if (strcmp(id, "stock.drums") == 0) { ch.waveform = 4; ch.waveMorph = 4.0f; ch.attack = 0.001f; ch.decay = 0.01f; ch.sustain = 0.0f; ch.release = 0.05f; }
        else { ch.waveform = 0; ch.waveMorph = 0.0f; ch.attack = 0.005f; ch.decay = 0.05f; ch.sustain = 0.7f; ch.release = 0.3f; }
    }
    void setChannelParam(int channel, int paramId, float value) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS || paramId < 0 || paramId >= 256) return;
        auto& ch = e->channel(channel);
        ch.paramValues[paramId] = value; ch.paramSet[paramId] = true;
        switch (paramId) {
            case 0: ch.waveform = (int)value; ch.waveMorph = std::clamp(value, 0.0f, 4.0f); ch.refreshVoiceSettings(); break;
            case 1: ch.attack = std::clamp(value, 0.001f, 1.0f); break;
            case 2: ch.decay = std::clamp(value, 0.001f, 1.0f); break;
            case 3: ch.sustain = std::clamp(value, 0.0f, 1.0f); break;
            case 4: ch.release = std::clamp(value, 0.001f, 1.0f); break;
            case 5:
                ch.filterCutoff = 80.0f * std::pow(200.0f, std::clamp(value, 0.0f, 1.0f));
                ch.refreshVoiceSettings();
                break;
            case 6:
                ch.filterResonance = std::clamp(value, 0.0f, 1.0f) * 0.95f;
                ch.refreshVoiceSettings();
                break;
            case 7: ch.monoEnabled = value >= 0.5f; break;
            case 8: ch.slideTime = std::clamp(value, 0.0f, 1.0f) * 2.0f; break;
            case 9: ch.vibratoDepth = std::clamp(value, 0.0f, 1.0f) * 0.02f; ch.refreshVoiceSettings(); break;
            case 10: ch.vibratoRate = 0.5f * std::pow(24.0f, std::clamp(value, 0.0f, 1.0f)); ch.refreshVoiceSettings(); break;
            case 11: ch.waveMorph = std::clamp(value, 0.0f, 1.0f) * 3.0f; ch.refreshVoiceSettings(); break;
            case 12: ch.analogDetune = std::clamp(value, 0.0f, 1.0f) * 30.0f; ch.refreshVoiceSettings(); break;
            case 13: ch.lfoFilterDepth = std::clamp(value, 0.0f, 1.0f); ch.refreshVoiceSettings(); break;
            case 14: ch.lfoAmpDepth = std::clamp(value, 0.0f, 1.0f); ch.refreshVoiceSettings(); break;
            case 15: ch.unisonCount = 1 + (int)std::lround(std::clamp(value, 0.0f, 1.0f) * 3.0f); ch.refreshVoiceSettings(); break;
            case 16: ch.unisonDetuneCents = std::clamp(value, 0.0f, 1.0f) * 100.0f; ch.refreshVoiceSettings(); break;
            case 17: ch.pwm = 0.1f + std::clamp(value, 0.0f, 1.0f) * 0.8f; ch.refreshVoiceSettings(); break;
            case 18: ch.filterEnvAmount = std::clamp(value, 0.0f, 1.0f) * 4.0f; ch.refreshVoiceSettings(); break;
            case 19: ch.filterEnvDecay = 0.05f + std::clamp(value, 0.0f, 1.0f) * 1.95f; ch.refreshVoiceSettings(); break;
            case 100: ch.reverbMix = std::clamp(value, 0.0f, 1.0f); break;
            case 101: ch.reverbRoomSize = std::clamp(value, 0.0f, 1.0f); break;
            case 102: ch.reverbDamping = std::clamp(value, 0.0f, 1.0f); break;
            case 103: ch.reverbPreDelayMs = std::clamp(value, 0.0f, 1.0f) * 100.0f; break;
            case 110:
                ch.delayEnabled = true;
                ch.delay.timeMs = 30.0f * std::pow(2000.0f / 30.0f, std::clamp(value, 0.0f, 1.0f));
                break;
            case 111: ch.delay.feedback = std::clamp(value, 0.0f, 0.95f); break;
            case 112: ch.delay.mix = std::clamp(value, 0.0f, 1.0f); break;
            case 113: {
                const float cutoff = 1000.0f * std::pow(18.0f, std::clamp(value, 0.0f, 1.0f));
                ch.delay.toneAlpha = std::exp(-TWO_PI * cutoff / SR);
                break;
            }
            case 114: ch.delay.pingPong = value >= 0.5f; break;
            case 120: case 121: case 122: {
                const int band = paramId == 120 ? 0 : (paramId == 121 ? 3 : 6);
                const float freq = ch.eqL.frequency[band].load(std::memory_order_relaxed);
                const float q = ch.eqL.q[band].load(std::memory_order_relaxed);
                const float gain = std::clamp(value, 0.0f, 1.0f) * 36.0f - 18.0f;
                ch.eqL.setBand(band, freq, gain, q);
                ch.eqR.setBand(band, freq, gain, q);
                ch.eqEnabled = true;
                break;
            }
            default:
                if (paramId >= 150 && paramId <= 156) {
                    const int band = paramId - 150;
                    const float freq = 20.0f * std::pow(1000.0f, std::clamp(value, 0.0f, 1.0f));
                    const float gain = ch.eqL.gainDb[band].load(std::memory_order_relaxed);
                    const float q = ch.eqL.q[band].load(std::memory_order_relaxed);
                    ch.eqL.setBand(band, freq, gain, q);
                    ch.eqR.setBand(band, freq, gain, q);
                    ch.eqEnabled = true;
                } else if (paramId >= 160 && paramId <= 166) {
                    const int band = paramId - 160;
                    const float freq = ch.eqL.frequency[band].load(std::memory_order_relaxed);
                    const float q = ch.eqL.q[band].load(std::memory_order_relaxed);
                    const float gain = std::clamp(value, 0.0f, 1.0f) * 36.0f - 18.0f;
                    ch.eqL.setBand(band, freq, gain, q);
                    ch.eqR.setBand(band, freq, gain, q);
                    ch.eqEnabled = true;
                } else if (paramId >= 170 && paramId <= 176) {
                    const int band = paramId - 170;
                    const float freq = ch.eqL.frequency[band].load(std::memory_order_relaxed);
                    const float gain = ch.eqL.gainDb[band].load(std::memory_order_relaxed);
                    const float q = 0.2f * std::pow(60.0f, std::clamp(value, 0.0f, 1.0f));
                    ch.eqL.setBand(band, freq, gain, q);
                    ch.eqR.setBand(band, freq, gain, q);
                    ch.eqEnabled = true;
                } else if (paramId == 180 || paramId == 182) {
                    const float freq = paramId == 180
                            ? 20.0f * std::pow(100.0f, std::clamp(value, 0.0f, 1.0f))
                            : ch.eqL.lowCutFrequency.load(std::memory_order_relaxed);
                    const bool enabled = paramId == 182
                            ? value >= 0.5f
                            : ch.eqL.lowCutEnabled.load(std::memory_order_relaxed);
                    ch.eqL.setCut(true, enabled, freq);
                    ch.eqR.setCut(true, enabled, freq);
                    ch.eqEnabled = true;
                } else if (paramId == 181 || paramId == 183) {
                    const float freq = paramId == 181
                            ? 1000.0f * std::pow(20.0f, std::clamp(value, 0.0f, 1.0f))
                            : ch.eqL.highCutFrequency.load(std::memory_order_relaxed);
                    const bool enabled = paramId == 183
                            ? value >= 0.5f
                            : ch.eqL.highCutEnabled.load(std::memory_order_relaxed);
                    ch.eqL.setCut(false, enabled, freq);
                    ch.eqR.setCut(false, enabled, freq);
                    ch.eqEnabled = true;
                }
                break;
            case 130:
                ch.compEnabled = true;
                ch.compThreshold = std::pow(10.0f, (-36.0f + std::clamp(value, 0.0f, 1.0f) * 36.0f) / 20.0f);
                ch.compKneeLow = ch.compThreshold * std::pow(10.0f, -ch.compKneeDb / 40.0f);
                ch.compKneeHigh = ch.compThreshold * std::pow(10.0f, ch.compKneeDb / 40.0f);
                break;
            case 131: ch.compEnabled = true; ch.compRatio = 1.0f + std::clamp(value, 0.0f, 1.0f) * 19.0f; break;
            case 132: {
                const float seconds = 0.0001f * std::pow(1000.0f, std::clamp(value, 0.0f, 1.0f));
                ch.compAttackCoef = std::exp(-1.0f / (seconds * SR));
                ch.compEnabled = true;
                break;
            }
            case 133: {
                const float seconds = 0.005f * std::pow(400.0f, std::clamp(value, 0.0f, 1.0f));
                ch.compReleaseCoef = std::exp(-1.0f / (seconds * SR));
                ch.compEnabled = true;
                break;
            }
            case 134:
                ch.compKneeDb = std::clamp(value, 0.0f, 1.0f) * 12.0f;
                ch.compKneeLow = ch.compThreshold * std::pow(10.0f, -ch.compKneeDb / 40.0f);
                ch.compKneeHigh = ch.compThreshold * std::pow(10.0f, ch.compKneeDb / 40.0f);
                ch.compEnabled = true;
                break;
            case 135:
                ch.compMakeup = std::pow(10.0f, std::clamp(value, 0.0f, 1.0f) * 18.0f / 20.0f);
                ch.compEnabled = true;
                break;
            case 140: ch.bitcrushEnabled = true; ch.bitcrushBits = 1 + (int)(value * 15.0f); if (ch.bitcrushBits < 1) ch.bitcrushBits = 1; if (ch.bitcrushBits > 16) ch.bitcrushBits = 16; break;
            case 141: ch.bitcrushEnabled = true; ch.bitcrushDownsample = 1 + (int)(value * 15.0f); if (ch.bitcrushDownsample < 1) ch.bitcrushDownsample = 1; if (ch.bitcrushDownsample > 16) ch.bitcrushDownsample = 16; break;
            case 142:
                ch.distortionL.drive = ch.distortionR.drive = 1.0f + std::clamp(value, 0.0f, 1.0f) * 19.0f;
                ch.distortionL.normalization = ch.distortionR.normalization = std::tanh(ch.distortionL.drive);
                ch.distortionEnabled = true;
                break;
            case 143:
                ch.distortionL.mix = ch.distortionR.mix = std::clamp(value, 0.0f, 1.0f);
                ch.distortionEnabled = true;
                break;
            case 144: {
                ch.distortionTone = 800.0f * std::pow(22.5f, std::clamp(value, 0.0f, 1.0f));
                ch.distortionL.setTone(ch.distortionTone);
                ch.distortionR.setTone(ch.distortionTone);
                ch.distortionEnabled = true;
                break;
            }
            case 145:
                ch.chorusRate = 0.1f * std::pow(100.0f, std::clamp(value, 0.0f, 1.0f));
                ch.chorus.rate = ch.chorusRate;
                ch.chorusEnabled = true;
                break;
            case 146:
                ch.chorusDepth = std::clamp(value, 0.0f, 1.0f) * 10.0f;
                ch.chorus.depthMs = ch.chorusDepth;
                ch.chorusEnabled = true;
                break;
            case 147:
                ch.chorusMix = std::clamp(value, 0.0f, 1.0f);
                ch.chorus.mix = ch.chorusMix;
                ch.chorusEnabled = true;
                break;
            case 148:
                ch.chorusFeedback = std::clamp(value, 0.0f, 0.9f);
                ch.chorus.feedback = ch.chorusFeedback;
                ch.chorusEnabled = true;
                break;
            case 149:
                ch.chorusFlanger = value >= 0.5f;
                ch.chorus.flanger = ch.chorusFlanger;
                ch.chorusEnabled = true;
                break;
        }
    }
    float getChannelParam(int channel, int paramId) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS || paramId < 0 || paramId >= 256) return 0.0f;
        auto& ch = e->channel(channel);
        return ch.paramSet[paramId] ? ch.paramValues[paramId] : 0.0f;
    }
    void setChannelReverb(int channel, bool enabled, float mix, float roomSize, float damping, float preDelayMs) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& ch = e->channel(channel);
        ch.reverbEnabled = enabled;
        ch.reverbMix = std::clamp(mix, 0.0f, 1.0f);
        ch.reverbRoomSize = std::clamp(roomSize, 0.0f, 1.0f);
        ch.reverbDamping = std::clamp(damping, 0.0f, 1.0f);
        ch.reverbPreDelayMs = std::clamp(preDelayMs, 0.0f, 100.0f);
    }
    void setChannelDelay(int channel, bool enabled, float timeMs, float feedback, float mix, float toneHz, bool pingPong) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& ch = e->channel(channel); ch.delayEnabled = enabled;
        ch.delay.timeMs = (timeMs < 10.0f) ? 10.0f : ((timeMs > 2000.0f) ? 2000.0f : timeMs);
        ch.delay.feedback = (feedback < 0.0f) ? 0.0f : ((feedback > 0.95f) ? 0.95f : feedback);
        ch.delay.mix = (mix < 0.0f) ? 0.0f : ((mix > 1.0f) ? 1.0f : mix);
        const float cutoff = std::clamp(toneHz, 1000.0f, 18000.0f);
        ch.delay.toneAlpha = std::exp(-TWO_PI * cutoff / SR);
        ch.delay.pingPong = pingPong;
    }
    void setChannelChorus(int channel, bool enabled, float rateHz, float depthMs, float mix, float feedback, bool flanger) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& ch = e->channel(channel);
        ch.chorusEnabled = enabled;
        ch.chorus.rate = std::clamp(rateHz, 0.05f, 20.0f);
        ch.chorus.depthMs = std::clamp(depthMs, 0.0f, 10.0f);
        ch.chorus.mix = std::clamp(mix, 0.0f, 1.0f);
        ch.chorus.feedback = std::clamp(feedback, 0.0f, 0.9f);
        ch.chorus.flanger = flanger;
        ch.chorusRate = ch.chorus.rate;
        ch.chorusDepth = ch.chorus.depthMs;
        ch.chorusMix = ch.chorus.mix;
        ch.chorusFeedback = ch.chorus.feedback;
        ch.chorusFlanger = flanger;
    }
    void setChannelEQ(int channel, float low, float mid, float high) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& ch = e->channel(channel);
        ch.eqEnabled = (low != 0.0f || mid != 0.0f || high != 0.0f);
        for (auto& eq : {&ch.eqL, &ch.eqR}) {
            eq->setBand(0, EQ::DEFAULT_FREQUENCIES[0], low, 1.0f);
            eq->setBand(3, EQ::DEFAULT_FREQUENCIES[3], mid, 1.0f);
            eq->setBand(6, EQ::DEFAULT_FREQUENCIES[6], high, 1.0f);
        }
    }
    void setChannelEQEnabled(int channel, bool enabled) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).eqEnabled = enabled;
    }
    void setChannelCompressor(int channel, bool enabled, float threshold, float ratio) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& ch = e->channel(channel);
        ch.compEnabled = enabled;
        if (!ch.paramSet[130])
            ch.compThreshold = std::pow(10.0f, (-36.0f + std::clamp(threshold, 0.0f, 1.0f) * 36.0f) / 20.0f);
        if (!ch.paramSet[131]) ch.compRatio = std::clamp(ratio, 1.0f, 20.0f);
        ch.compKneeLow = ch.compThreshold * std::pow(10.0f, -ch.compKneeDb / 40.0f);
        ch.compKneeHigh = ch.compThreshold * std::pow(10.0f, ch.compKneeDb / 40.0f);
    }
    void setChannelBitcrush(int channel, bool enabled, int bits, int downsample) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& ch = e->channel(channel); ch.bitcrushEnabled = enabled;
        ch.bitcrushBits = (bits < 1) ? 1 : ((bits > 16) ? 16 : bits);
        ch.bitcrushDownsample = (downsample < 1) ? 1 : ((downsample > 16) ? 16 : downsample);
    }
    void setChannelDistortion(int channel, bool enabled, float drive, float mix) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& ch = e->channel(channel);
        if (enabled && !ch.paramSet[142]) {
            const float linearDrive = 1.0f + std::clamp(drive, 0.0f, 1.0f) * 19.0f;
            ch.distortionL.drive = ch.distortionR.drive = linearDrive;
            ch.distortionL.normalization = ch.distortionR.normalization = std::tanh(linearDrive);
        }
        if (enabled && !ch.paramSet[143])
            ch.distortionL.mix = ch.distortionR.mix = std::clamp(mix, 0.0f, 1.0f);
        ch.distortionEnabled = enabled;
    }
    void setAapEffectActive(int channel, int slot, bool active) {
        auto* e = engine();
        if (!e || channel < 0 || channel >= MAX_CHANNELS || slot < 0 || slot >= MAX_EFFECT_SLOTS) return;
        auto& ch = e->channel(channel);
        ch.aapEffectSlotActive[slot].store(false, std::memory_order_release);
        while (ch.aapCallbackUsers.load(std::memory_order_acquire) != 0)
            std::this_thread::yield();
        ch.aapEffectBridges[slot].clearEffect();
        if (active) ch.aapEffectSlotActive[slot].store(true, std::memory_order_release);
    }
    void setAapInstrumentActive(int channel, bool active) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& ch = e->channel(channel);
        ch.aapInstrumentActive.store(false, std::memory_order_release);
        while (ch.aapCallbackUsers.load(std::memory_order_acquire) != 0)
            std::this_thread::yield();
        ch.aapInstrumentBridge.clearInstrument();
        if (active) ch.aapInstrumentActive.store(true, std::memory_order_release);
    }
    bool readAapEffectInput(int channel, int slot, float* samples, int frames) {
        auto* e = engine();
        if (!e || channel < 0 || channel >= MAX_CHANNELS || slot < 0 || slot >= MAX_EFFECT_SLOTS || !samples)
            return false;
        auto& ch = e->channel(channel);
        ch.aapCallbackUsers.fetch_add(1, std::memory_order_acq_rel);
        bool ok = ch.aapEffectSlotActive[slot].load(std::memory_order_acquire) &&
                  ch.aapEffectBridges[slot].popInput(samples, frames);
        ch.aapCallbackUsers.fetch_sub(1, std::memory_order_release);
        return ok;
    }
    bool writeAapEffectOutput(int channel, int slot, const float* samples, int frames) {
        auto* e = engine();
        if (!e || channel < 0 || channel >= MAX_CHANNELS || slot < 0 || slot >= MAX_EFFECT_SLOTS || !samples)
            return false;
        auto& ch = e->channel(channel);
        ch.aapCallbackUsers.fetch_add(1, std::memory_order_acq_rel);
        bool ok = ch.aapEffectSlotActive[slot].load(std::memory_order_acquire) &&
                  ch.aapEffectBridges[slot].pushOutput(samples, frames);
        ch.aapCallbackUsers.fetch_sub(1, std::memory_order_release);
        return ok;
    }
    bool writeAapInstrumentOutput(int channel, const float* samples, int frames) {
        auto* e = engine();
        if (!e || channel < 0 || channel >= MAX_CHANNELS || !samples) return false;
        auto& ch = e->channel(channel);
        ch.aapCallbackUsers.fetch_add(1, std::memory_order_acq_rel);
        bool ok = ch.aapInstrumentActive.load(std::memory_order_acquire) &&
                  ch.aapInstrumentBridge.pushInstrumentOutput(samples, frames);
        ch.aapCallbackUsers.fetch_sub(1, std::memory_order_release);
        return ok;
    }

    bool renderOffline(float* out, int frames) {
        auto* e = ensureEngine();
        return e->renderOffline(out, frames);
    }
    void prepareOfflineRender() {
        auto* e = ensureEngine();
        e->prepareOfflineRender();
    }

// ═══ SAMPLER WRAPPER ═══
    bool samplerLoad(int channel, const char* wavPath) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return false;
        auto& s = e->channel(channel).sampler;
        bool ok = s.loadWav(wavPath);
        if (ok) e->channel(channel).instrumentType = 1;
        return ok;
    }
    void samplerClear(int channel) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).sampler.clearSample();
    }
    bool samplerIsLoaded(int channel) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return false;
        return e->channel(channel).sampler.isLoaded();
    }
    void samplerSetParam(int channel, int paramId, float value) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        auto& s = e->channel(channel).sampler;
        switch (paramId) {
            case 0: s.attack = value; break;
            case 1: s.decay = value; break;
            case 2: s.sustain = value; break;
            case 3: s.release = value; break;
            case 4: s.gain = value; break;
            case 5: s.pitchSemitones = value * 24.0f - 12.0f; break;
            case 6: s.rootNote = (int)(value * 127); break;
            case 7: s.playMode = (value > 0.5f) ? 1 : 0; break;
            case 8: s.loop = (value > 0.5f); break;
        }
    }
    float samplerGetParam(int channel, int paramId) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return 0.0f;
        auto& s = e->channel(channel).sampler;
        switch (paramId) {
            case 0: return s.attack;
            case 1: return s.decay;
            case 2: return s.sustain;
            case 3: return s.release;
            case 4: return s.gain;
            case 5: return (s.pitchSemitones + 12.0f) / 24.0f;
            case 6: return (float)s.rootNote / 127.0f;
            case 7: return (float)s.playMode;
            case 8: return s.loop ? 1.0f : 0.0f;
        }
        return 0.0f;
    }

// ═══ SOUNDFONT API ═══
    bool soundFontLoad(int channel, const char* path) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return false;
        auto& sf = e->channel(channel).soundfont;
        bool ok = sf.load(path);
        if (ok) e->channel(channel).instrumentType = 2;
        return ok;
    }
    void soundFontUnload(int channel) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).soundfont.unload();
    }
    bool soundFontIsLoaded(int channel) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return false;
        return e->channel(channel).soundfont.isLoaded();
    }
    int soundFontPresetCount(int channel) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return 0;
        return e->channel(channel).soundfont.presetCount();
    }
    // "bank|program|name" formatında string döndürür (JNI tarafı parse eder)
    std::string soundFontPresetInfo(int channel, int index) {
        auto* e = engine();
        if (!e || channel < 0 || channel >= MAX_CHANNELS) return "";
        int bank = 0, program = 0; std::string name;
        if (!e->channel(channel).soundfont.presetInfo(index, bank, program, name)) return "";
        return std::to_string(bank) + "|" + std::to_string(program) + "|" + name;
    }
    bool soundFontSetPreset(int channel, int bank, int program) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return false;
        return e->channel(channel).soundfont.setPreset(bank, program);
    }

// ═══ SFZ API ═══
    bool sfzLoad(int channel, const char* path) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS || !path) return false;
        LOGI("sfzLoad ch=%d path=%s (queued)", channel, path);
        e->channel(channel).sfz.requestLoad(path);
        e->channel(channel).instrumentType = 3;
        return true;
    }
    void sfzUnload(int channel) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).sfz.requestUnload();
    }
    bool sfzIsLoaded(int channel) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return false;
        return e->channel(channel).sfz.isLoaded();
    }
    bool sfzLoadFailed(int channel) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return false;
        return e->channel(channel).sfz.loadFailed();
    }
    int sfzActiveVoices(int channel) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return 0;
        return e->channel(channel).sfz.hasActiveVoices() ? 1 : 0;
    }

// ═══ DRUM RACK API ═══
    bool rackLoadPad(int channel, int pad, const char* path) {
        auto* e = engine();
        if (!e || channel < 0 || channel >= MAX_CHANNELS) return false;
        return e->channel(channel).rack.loadPad(pad, path);
    }
    void rackClearPad(int channel, int pad) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).rack.clearPad(pad);
    }
    void rackTrigger(int channel, int pad, float velocity) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).rack.trigger(pad, velocity);
    }
    void rackStopAll(int channel) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).rack.stopAll();
    }
    void rackSetEnabled(int channel, bool enabled) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).rack.setEnabled(enabled);
    }

// ═══ AUDIO CLIP (KAYIT) API ═══
    bool loadAudioClip(int channel, int clipId, const char* path) {
        auto* e = engine();
        if (!e || channel < 0 || channel >= MAX_CHANNELS || clipId < 0 || !path) return false;
        return e->channel(channel).audioClipPlayer.load(clipId, path);
    }
    void unloadAudioClip(int channel, int clipId) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).audioClipPlayer.unload(clipId);
    }
    void playAudioClip(int channel, int clipId) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).audioClipPlayer.play(clipId);
    }
    void stopAudioClip(int channel, int clipId) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).audioClipPlayer.stop(clipId);
    }
    void stopAllAudioClips() {
        auto* e = engine(); if (!e) return;
        for (int i = 0; i < MAX_CHANNELS; i++) e->channel(i).audioClipPlayer.stopAll();
    }
    void setAudioClipParam(int channel, int clipId, int paramId, float value) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return;
        e->channel(channel).audioClipPlayer.setParam(clipId, paramId, value);
    }
    float getAudioClipParam(int channel, int clipId, int paramId) {
        auto* e = engine(); if (!e || channel < 0 || channel >= MAX_CHANNELS) return 0.0f;
        return e->channel(channel).audioClipPlayer.getParam(clipId, paramId);
    }
} // namespace xmc
