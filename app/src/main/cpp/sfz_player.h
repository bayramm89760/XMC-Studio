// SFZ player — sfizz engine wrapper (BSD-3, sfztools/sfizz)
// Channel basina bir sfizz_synth_t tutar; SoundFontPlayer ile ayni arayuz.
//
// Threading (sfizz RT/CT kurallari):
//  - sfizz_load_file CT+OFF: ayri worker thread'de, henuz render edilmeyen
//    yeni bir synth uzerinde calisir. Render'daki synth'e ASRA dokunmaz.
//  - RT fonksiyonlar (note/render) sadece audio thread'de, aktif synth uzerinde.
//  - Worker bitirince synth'i readySynth_'e yayinlar; audio thread process()
//    icinde takas eder (eski synth'i orada free eder — tek thread erisir).
// Boylece buyuk enstrumanlar audio callback'i bloklamaz.
#pragma once

#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <deque>
#include <mutex>
#include <optional>
#include <string>
#include <thread>
#include <unordered_set>

#include "third_party/sfizz/src/sfizz.h"

class SfzPlayer {
public:
    static constexpr int SR = 48000;
    static constexpr int MAX_BLOCK = 1024;

    SfzPlayer() = default;
    ~SfzPlayer() { shutdown(); }
    SfzPlayer(const SfzPlayer&) = delete;
    SfzPlayer& operator=(const SfzPlayer&) = delete;

    // ── Dis thread API (UI/sequencer) ──────────────────────────────
    void requestLoad(const std::string& path) {
        {
            std::lock_guard<std::mutex> lk(mtx_);
            ++loadGeneration_;
            loaded_.store(false, std::memory_order_release);
            loadFailed_.store(false, std::memory_order_release);
            pendingLoad_ = std::make_pair(path, loadGeneration_);
            pendingUnload_ = false;
        }
        ensureWorker();
    }

    void requestUnload() {
        {
            std::lock_guard<std::mutex> lk(mtx_);
            ++loadGeneration_;
            loaded_.store(false, std::memory_order_release);
            pendingUnload_ = true;
            pendingLoad_.reset();
            events_.clear();
        }
        loadFailed_.store(false, std::memory_order_release);
        // Unload audio thread'de uygulanir; worker'a gerek yok
    }

    void noteOn(int note, float velocity) {
        std::lock_guard<std::mutex> lk(mtx_);
        events_.push_back({0, note, velocity});
    }

    void noteOff(int note) {
        std::lock_guard<std::mutex> lk(mtx_);
        events_.push_back({1, note, 0.0f});
    }

    void allNotesOff() {
        std::lock_guard<std::mutex> lk(mtx_);
        events_.push_back({2, 0, 0.0f});
    }

    void setPitchBend(float semitones) {
        std::lock_guard<std::mutex> lk(mtx_);
        pitchBendSemitones_ = std::clamp(semitones, -2.0f, 2.0f);
        events_.push_back({3, 0, pitchBendSemitones_ / 2.0f});
    }

    // ── Sorgular (atomic, bloklamaz) ──────────────────────────────
    bool isLoaded() const { return loaded_.load(std::memory_order_acquire); }
    bool loadFailed() const { return loadFailed_.load(std::memory_order_acquire); }

    bool isBusy() const {
        std::lock_guard<std::mutex> lk(mtx_);
        return pendingLoad_.has_value() || pendingUnload_ ||
               workerRunning_ || !events_.empty() || readySynth_.load() != nullptr;
    }

    bool hasActiveVoices() const {
        return activeVoiceCount_.load(std::memory_order_acquire) > 0;
    }

    // ── RT thread: audio callback icinden cagrilir ────────────────
    void process(float* outL, float* outR, int frames, bool render = true) {
        if (dbgCount_ < 5) {
            dbgCount_++;
            __android_log_print(ANDROID_LOG_INFO, "SfzPlayer",
                "process #%d synth=%p ready=%p loaded=%d", dbgCount_, (void*)synth_,
                (void*)readySynth_.load(), loaded_.load() ? 1 : 0);
        }
        // 1) Worker'dan hazir synth'i al + istekleri topla (kisa kritik bolge)
        sfizz_synth_t* newSynth = nullptr;
        sfizz_synth_t* staleSynth = nullptr;
        bool unloadFlag = false;
        float currentPitchBend = 0.0f;
        std::deque<Ev> evs;
        {
            std::lock_guard<std::mutex> lk(mtx_);
            newSynth = readySynth_.exchange(nullptr, std::memory_order_acq_rel);
            if (newSynth && readyGeneration_ != loadGeneration_) {
                staleSynth = newSynth;
                newSynth = nullptr;
            }
            if (pendingUnload_) {
                unloadFlag = true;
                pendingUnload_ = false;
                pendingLoad_.reset();
            }
            currentPitchBend = pitchBendSemitones_;
            evs.swap(events_);
        }
        if (staleSynth) sfizz_free(staleSynth);

        // 2) Unload: aktif + hazir synth'i birak (sadece audio thread erisir)
        if (unloadFlag) {
            if (synth_) { sfizz_free(synth_); synth_ = nullptr; }
            if (newSynth) { sfizz_free(newSynth); newSynth = nullptr; }
            activeNotes_.clear();
            activeVoiceCount_.store(0, std::memory_order_release);
            loaded_.store(false, std::memory_order_release);
        }

        // 3) Hazir synth'i takas et
        if (newSynth) {
            if (synth_) sfizz_free(synth_);
            synth_ = newSynth;
            sfizz_send_pitch_wheel(
                synth_,
                0,
                std::clamp((int)std::lround(currentPitchBend * 4096.0f), -8192, 8191)
            );
            activeNotes_.clear();
            activeVoiceCount_.store(0, std::memory_order_release);
            loaded_.store(true, std::memory_order_release);
            loadFailed_.store(false, std::memory_order_release);
            __android_log_print(ANDROID_LOG_INFO, "SfzPlayer", "synth swapped in");
        }

        // 4) Nota event'leri — aktif synth uzerinde (RT)
        if (synth_) {
            for (const auto& ev : evs) {
                if (ev.type == 0) {
                    int vel = std::clamp((int)std::lround(ev.vel * 127.0f), 1, 127);
                    sfizz_send_note_on(synth_, 0, ev.note, vel);
                    activeNotes_.insert(ev.note);
                } else if (ev.type == 1) {
                    sfizz_send_note_off(synth_, 0, ev.note, 64);
                    activeNotes_.erase(ev.note);
                } else if (ev.type == 3) {
                    sfizz_send_pitch_wheel(
                        synth_,
                        0,
                        std::clamp((int)std::lround(ev.vel * 8192.0f), -8192, 8191)
                    );
                } else {
                    for (int n : activeNotes_) sfizz_send_note_off(synth_, 0, n, 64);
                    activeNotes_.clear();
                }
            }
        }

        if (!render) {
            activeVoiceCount_.store(
                synth_ ? sfizz_get_num_active_voices(synth_) : 0,
                std::memory_order_release
            );
            return;
        }

        // 5) Render
        if (!synth_ || frames <= 0) {
            if (outL) std::fill(outL, outL + frames, 0.0f);
            if (outR) std::fill(outR, outR + frames, 0.0f);
            return;
        }
        frames = std::min(frames, MAX_BLOCK);
        float* chans[2] = { outL, outR };
        sfizz_render_block(synth_, chans, 2, frames);
        activeVoiceCount_.store(sfizz_get_num_active_voices(synth_), std::memory_order_release);
    }

private:
    struct Ev { int type; int note; float vel; };

    void ensureWorker() {
        std::thread finishedWorker;
        {
            std::lock_guard<std::mutex> lk(mtx_);
            if (workerRunning_) return;
            if (worker_.joinable()) finishedWorker = std::move(worker_);
            workerRunning_ = true;
        }
        if (finishedWorker.joinable()) finishedWorker.join();
        {
            std::lock_guard<std::mutex> lk(mtx_);
            worker_ = std::thread([this] { workerLoop(); });
        }
    }

    void workerLoop() {
        for (;;) {
            std::string path;
            uint64_t generation = 0;
            {
                std::lock_guard<std::mutex> lk(mtx_);
                if (pendingLoad_) {
                    path = pendingLoad_->first;
                    generation = pendingLoad_->second;
                    pendingLoad_.reset();
                } else {
                    workerRunning_ = false;
                    return;
                }
            }

            // CT+OFF: yeni synth uzerinde load — render'daki synth'e dokunmaz
            sfizz_synth_t* s = sfizz_create_synth();
            if (!s) {
                std::lock_guard<std::mutex> lk(mtx_);
                if (generation == loadGeneration_ && !pendingUnload_)
                    loadFailed_.store(true, std::memory_order_release);
                continue;
            }
            sfizz_set_sample_rate(s, (float)SR);
            sfizz_set_samples_per_block(s, MAX_BLOCK);
            sfizz_set_num_voices(s, 64);
            // Keep sfizz's default preload so notes have enough sample data
            // available immediately when playback starts.
            sfizz_set_preload_size(s, 8192);
            const auto loadStarted = std::chrono::steady_clock::now();
            const bool parsed = sfizz_load_file(s, path.c_str());
            const int regionCount = parsed ? sfizz_get_num_regions(s) : 0;
            const auto loadDurationMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - loadStarted
            ).count();
            if (!parsed || regionCount <= 0) {
                __android_log_print(
                    ANDROID_LOG_ERROR,
                    "SfzPlayer",
                    "load_file FAILED: %s parsed=%d playableRegions=%d elapsedMs=%lld",
                    path.c_str(),
                    parsed ? 1 : 0,
                    regionCount,
                    static_cast<long long>(loadDurationMs)
                );
                sfizz_free(s);
                std::lock_guard<std::mutex> lk(mtx_);
                if (generation == loadGeneration_ && !pendingUnload_)
                    loadFailed_.store(true, std::memory_order_release);
                continue;
            }
            __android_log_print(
                ANDROID_LOG_INFO,
                "SfzPlayer",
                "load_file OK: %s playableRegions=%d preloadedFiles=%zu elapsedMs=%lld preloadFrames=8192",
                path.c_str(),
                regionCount,
                sfizz_get_num_preloaded_samples(s),
                static_cast<long long>(loadDurationMs)
            );

            sfizz_synth_t* old = nullptr;
            bool discard = false;
            {
                std::lock_guard<std::mutex> lk(mtx_);
                if (generation != loadGeneration_ || pendingUnload_) {
                    discard = true;
                } else {
                    old = readySynth_.exchange(s, std::memory_order_acq_rel);
                    readyGeneration_ = generation;
                }
            }
            if (discard) sfizz_free(s);
            if (old) sfizz_free(old);
        }
    }

    void shutdown() {
        {
            std::lock_guard<std::mutex> lk(mtx_);
            ++loadGeneration_;
            pendingLoad_.reset();
            pendingUnload_ = false;
            events_.clear();
            workerRunning_ = false;
        }
        if (worker_.joinable()) worker_.join();
        sfizz_synth_t* s = readySynth_.exchange(nullptr);
        if (s) sfizz_free(s);
        if (synth_) { sfizz_free(synth_); synth_ = nullptr; }
    }

    mutable std::mutex mtx_;
    sfizz_synth_t* synth_ = nullptr;                    // sadece audio thread
    std::atomic<sfizz_synth_t*> readySynth_{nullptr};   // worker -> audio thread
    std::atomic<bool> loaded_{false};
    std::atomic<bool> loadFailed_{false};
    std::atomic<int> activeVoiceCount_{0};
    std::unordered_set<int> activeNotes_;               // sadece audio thread
    std::deque<Ev> events_;
    std::optional<std::pair<std::string, uint64_t>> pendingLoad_;
    bool pendingUnload_ = false;
    bool workerRunning_ = false;
    uint64_t loadGeneration_ = 0;
    uint64_t readyGeneration_ = 0;
    float pitchBendSemitones_ = 0.0f;
    std::thread worker_;
    int dbgCount_ = 0;
};
