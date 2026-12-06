#pragma once
// Minimal SoundFont 2 (.sf2) player — header-only.
// RIFF/pdta/sdta parse + preset/zone/generator çözümleme + ADSR'li voice render.
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cmath>
#include <string>
#include <vector>
#include <array>
#include <algorithm>
#include <memory>
#include <mutex>
#include <android/log.h>

#define SF2LOGI(...) __android_log_print(ANDROID_LOG_INFO, "XmcSf2", __VA_ARGS__)
#define SF2LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "XmcSf2", __VA_ARGS__)

namespace xmc {

class SoundFontPlayer {
public:
    static constexpr int SR = 48000;
    static constexpr int MAX_VOICES = 32;

    bool load(const char* path) {
        std::lock_guard<std::mutex> lk(mtx_);
        // unload() ile ayni temizlik (mtx_ zaten tutuluyor)
        samples_.clear(); presets_.clear(); instruments_.clear(); rawLoops_.clear();
        for (auto& v : voices_) v = Voice{};
        curPreset_ = -1;
        loaded_ = false;
        FILE* f = fopen(path, "rb");
        if (!f) { SF2LOGE("fopen failed: %s", path); return false; }
        fseek(f, 0, SEEK_END);
        long size = ftell(f);
        fseek(f, 0, SEEK_SET);
        if (size < 12 || size > 256L * 1024 * 1024) { fclose(f); SF2LOGE("bad size %ld", size); return false; }
        std::vector<uint8_t> data((size_t)size);
        bool okRead = fread(data.data(), 1, (size_t)size, f) == (size_t)size;
        fclose(f);
        if (!okRead) return false;
        if (std::memcmp(data.data(), "RIFF", 4) != 0 ||
            std::memcmp(data.data() + 8, "sfbk", 4) != 0) { SF2LOGE("not sfbk"); return false; }

        // RIFF chunk boyutları payload'ı ölçer; LIST'in payload'ına form tipi
        // (pdta/sdta) de dahildir. Sınırları taşmadan kontrol et.
        const uint8_t* pdta = nullptr; size_t pdtaLen = 0;
        const uint8_t* smpl = nullptr; size_t smplLen = 0;
        const size_t riffEnd = std::min(
            data.size(),
            (size_t)8 + (size_t)rd32(data.data() + 4)
        );
        if (riffEnd < 12) {
            SF2LOGE("invalid RIFF size");
            return false;
        }
        size_t pos = 12;
        while (pos <= riffEnd && riffEnd - pos >= 8) {
            uint32_t csize = rd32(data.data() + pos + 4);
            const size_t payload = pos + 8;
            if ((size_t)csize > riffEnd - payload) {
                SF2LOGE("truncated RIFF chunk at %zu size=%u", pos, csize);
                break;
            }
            if (std::memcmp(data.data() + pos, "LIST", 4) == 0 && csize >= 4) {
                const char* form = (const char*)(data.data() + payload);
                if (std::memcmp(form, "pdta", 4) == 0) {
                    pdta = data.data() + payload + 4;
                    pdtaLen = csize - 4;
                } else if (std::memcmp(form, "sdta", 4) == 0) {
                    // sdta içinde 'smpl' chunk'ı ara
                    size_t sp = payload + 4;
                    const size_t send = payload + csize;
                    while (sp <= send && send - sp >= 8) {
                        uint32_t ssz = rd32(data.data() + sp + 4);
                        const size_t samplePayload = sp + 8;
                        if ((size_t)ssz > send - samplePayload) {
                            SF2LOGE("truncated sdta chunk at %zu size=%u", sp, ssz);
                            break;
                        }
                        if (std::memcmp(data.data() + sp, "smpl", 4) == 0) {
                            smpl = data.data() + samplePayload;
                            smplLen = ssz;
                            break;
                        }
                        sp += 8 + ssz + (ssz & 1);
                    }
                }
            }
            const size_t next = payload + (size_t)csize + (csize & 1);
            if (next > riffEnd) break;
            pos = next;
        }
        if (!pdta || !smpl) {
            SF2LOGE(
                "missing pdta/smpl chunk: pdta=%s smpl=%s riffEnd=%zu fileSize=%zu",
                pdta ? "found" : "missing",
                smpl ? "found" : "missing",
                riffEnd,
                data.size()
            );
            return false;
        }

        // pdta alt chunk'larını topla
        std::vector<uint8_t> phdr, pbag, pgen, inst, ibag, igen, shdr;
        size_t pp = 0;
        while (pp + 8 <= pdtaLen) {
            char tag[5] = {0};
            std::memcpy(tag, pdta + pp, 4);
            uint32_t sz = rd32(pdta + pp + 4);
            const uint8_t* body = pdta + pp + 8;
            size_t avail = (pp + 8 + sz <= pdtaLen) ? sz : (pdtaLen - pp - 8);
            if (!std::strcmp(tag, "phdr")) phdr.assign(body, body + avail);
            else if (!std::strcmp(tag, "pbag")) pbag.assign(body, body + avail);
            else if (!std::strcmp(tag, "pgen")) pgen.assign(body, body + avail);
            else if (!std::strcmp(tag, "inst")) inst.assign(body, body + avail);
            else if (!std::strcmp(tag, "ibag")) ibag.assign(body, body + avail);
            else if (!std::strcmp(tag, "igen")) igen.assign(body, body + avail);
            else if (!std::strcmp(tag, "shdr")) shdr.assign(body, body + avail);
            pp += 8 + sz + (sz & 1);
        }
        if (phdr.empty() || shdr.empty()) { SF2LOGE("empty phdr/shdr"); return false; }

        parseShdr(shdr, smpl, smplLen);
        parsePresets(phdr, pbag, pgen, inst, ibag, igen);
        SF2LOGI("loaded: samples=%zu inst=%zu presets=%zu", samples_.size(), instruments_.size(), presets_.size());
        if (presets_.empty()) {
            SF2LOGE("no presets parsed");
            samples_.clear(); instruments_.clear(); rawLoops_.clear();
            return false;
        }
        loaded_ = true;
        return true;
    }

    void unload() {
        std::lock_guard<std::mutex> lk(mtx_);
        samples_.clear(); presets_.clear(); instruments_.clear(); rawLoops_.clear();
        for (auto& v : voices_) v = Voice{};
        curPreset_ = -1;
        loaded_ = false;
    }
    bool isLoaded() const { std::lock_guard<std::mutex> lk(mtx_); return loaded_; }

    int presetCount() const { std::lock_guard<std::mutex> lk(mtx_); return (int)presets_.size(); }
    bool presetInfo(int idx, int& bank, int& program, std::string& name) const {
        std::lock_guard<std::mutex> lk(mtx_);
        if (idx < 0 || idx >= (int)presets_.size()) return false;
        const auto& p = presets_[idx];
        bank = p.bank; program = p.program; name = p.name;
        return true;
    }
    bool setPreset(int bank, int program) {
        std::lock_guard<std::mutex> lk(mtx_);
        for (int i = 0; i < (int)presets_.size(); i++) {
            if (presets_[i].bank == bank && presets_[i].program == program) {
                curPreset_ = i;
                return true;
            }
        }
        return false;
    }

    void noteOn(int note, float velocity) {
        std::lock_guard<std::mutex> lk(mtx_);
        if (!loaded_ || curPreset_ < 0) return;
        const Preset& p = presets_[curPreset_];
        for (const auto& pz : p.zones) {
            if (note < pz.keyLo || note > pz.keyHi) continue;
            if (velocity * 127.0f < pz.velLo || velocity * 127.0f > pz.velHi) continue;
            if (pz.instIndex < 0 || pz.instIndex >= (int)instruments_.size()) continue;
            const Instrument& inst = instruments_[pz.instIndex];
            for (const auto& iz : inst.zones) {
                if (note < iz.keyLo || note > iz.keyHi) continue;
                if (velocity * 127.0f < iz.velLo || velocity * 127.0f > iz.velHi) continue;
                if (iz.sampleIndex < 0 || iz.sampleIndex >= (int)samples_.size()) continue;
                spawnVoice(note, velocity, pz, iz);
            }
        }
    }

    void noteOff(int note) {
        std::lock_guard<std::mutex> lk(mtx_);
        for (auto& v : voices_) {
            if (v.active && v.note == note && v.envState != 4) {
                if (v.loopMode == 3) v.looping = false; // release'te loop bitir
                v.envState = 4;
            }
        }
    }
    void allNotesOff() {
        std::lock_guard<std::mutex> lk(mtx_);
        for (auto& v : voices_) v = Voice{};
    }
    void setPitchBend(float semitones) {
        std::lock_guard<std::mutex> lk(mtx_);
        pitchBendSemitones_ = std::clamp(semitones, -2.0f, 2.0f);
        const double ratio = std::pow(2.0, pitchBendSemitones_ / 12.0);
        for (auto& v : voices_) {
            if (v.active) v.pitchRatio = v.basePitchRatio * ratio;
        }
    }
    bool hasActiveVoices() const {
        std::lock_guard<std::mutex> lk(mtx_);
        for (const auto& v : voices_) if (v.active) return true;
        return false;
    }

    void process(float* outL, float* outR, int frames) {
        std::lock_guard<std::mutex> lk(mtx_);
        if (!loaded_) return;
        for (int i = 0; i < frames; i++) {
            float l = 0.0f, r = 0.0f;
            for (auto& v : voices_) {
                if (!v.active) continue;
                // Envelope
                switch (v.envState) {
                    case 1: // attack
                        v.envLevel += v.attackCoef;
                        if (v.envLevel >= 1.0f) { v.envLevel = 1.0f; v.envState = 2; }
                        break;
                    case 2: // decay → sustain
                        v.envLevel -= v.decayCoef * (1.0f - v.sustainLevel);
                        if (v.envLevel <= v.sustainLevel) { v.envLevel = v.sustainLevel; v.envState = 3; }
                        break;
                    case 3: v.envLevel = v.sustainLevel; break;
                    case 4: // release
                        v.envLevel -= v.releaseCoef * v.sustainLevel;
                        if (v.envLevel <= 0.0f) { v.envLevel = 0.0f; v.active = false; }
                        break;
                }
                if (!v.active) continue;
                // Loop
                if (v.position >= v.loopEnd) {
                    if (v.looping && v.loopEnd > v.loopStart) v.position = v.loopStart;
                    else if (v.position >= (double)v.sample->frames - 1) { v.active = false; continue; }
                }
                int p0 = (int)v.position;
                int p1 = std::min(p0 + 1, v.sample->frames - 1);
                float frac = (float)(v.position - (double)p0);
                float sL = v.sample->dataL[p0] * (1.0f - frac) + v.sample->dataL[p1] * frac;
                float sR = v.sample->dataR[p0] * (1.0f - frac) + v.sample->dataR[p1] * frac;
                float amp = v.envLevel * v.velocityGain * v.attenGain;
                l += sL * amp * v.panL;
                r += sR * amp * v.panR;
                v.position += v.pitchRatio;
            }
            outL[i] += l; outR[i] += r;
        }
    }

private:
    static uint16_t rd16(const uint8_t* p) { return (uint16_t)(p[0] | (p[1] << 8)); }
    static uint32_t rd32(const uint8_t* p) { return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24); }
    static int32_t rds16(const uint8_t* p) { return (int16_t)rd16(p); }

    struct SampleData {
        int sampleRate = SR;
        int frames = 0;
        std::vector<float> dataL, dataR;
    };
    struct Zone {
        int keyLo = 0, keyHi = 127, velLo = 0, velHi = 127;
        int sampleIndex = -1;
        int rootKey = -1;
        int coarseTune = 0;      // semitone
        int fineTune = 0;        // cents
        float attackSec = 0.001f, decaySec = 0.1f, releaseSec = 0.05f;
        float sustainLevel = 1.0f;
        float attenGain = 1.0f;  // initialAttenuation
        float pan = 0.0f;        // -1..1
        int loopMode = 0;
    };
    struct Instrument { std::string name; std::vector<Zone> zones; };
    struct PresetZone {
        int keyLo = 0, keyHi = 127, velLo = 0, velHi = 127;
        int instIndex = -1;
    };
    struct Preset { std::string name; int bank = 0, program = 0; std::vector<PresetZone> zones; };

    struct Voice {
        bool active = false;
        int note = 0;
        int envState = 0;         // 1 attack, 2 decay, 3 sustain, 4 release
        float envLevel = 0.0f;
        float velocityGain = 1.0f;
        float attackCoef = 1.0f, decayCoef = 0.0f, releaseCoef = 0.0f;
        float sustainLevel = 1.0f;
        float attenGain = 1.0f;
        float panL = 1.0f, panR = 1.0f;
        double position = 0.0;
        double pitchRatio = 1.0;
        double basePitchRatio = 1.0;
        double loopStart = 0.0, loopEnd = 0.0;
        bool looping = false;
        const SampleData* sample = nullptr;
        int loopMode = 0;
    };

    std::vector<SampleData> samples_;
    std::vector<Instrument> instruments_;
    std::vector<Preset> presets_;
    std::array<Voice, MAX_VOICES> voices_{};
    int curPreset_ = -1;
    float pitchBendSemitones_ = 0.0f;
    bool loaded_ = false;
    // load/unload (arka thread) ile process/noteOn (audio thread) arasindaki
    // yarisi onler — vektorler clear edilirken render'in okumasini engeller.
    mutable std::mutex mtx_;

    // ─── shdr + smpl parse ───
    void parseShdr(const std::vector<uint8_t>& shdr, const uint8_t* smpl, size_t smplLen) {
        size_t count = shdr.size() / 46;
        if (count == 0) return;
        count -= 1; // terminal EOS
        // Önce ham shdr bilgilerini topla
        struct Raw { std::string name; uint32_t start, end, ls, le, rate; int pitch; int link; uint16_t type; };
        std::vector<Raw> raws(count);
        for (size_t i = 0; i < count; i++) {
            const uint8_t* r = shdr.data() + i * 46;
            char nm[21] = {0}; std::memcpy(nm, r, 20);
            raws[i].name = nm;
            raws[i].start = rd32(r + 20); raws[i].end = rd32(r + 24);
            raws[i].ls = rd32(r + 28); raws[i].le = rd32(r + 32);
            raws[i].rate = rd32(r + 36);
            raws[i].pitch = r[40] == 255 ? -1 : r[40];
            raws[i].link = rd16(r + 42);
            raws[i].type = rd16(r + 44);
        }
        // Her shdr için SampleData üret (stereo link çiftlerini birleştir)
        samples_.resize(count);
        std::vector<bool> done(count, false);
        for (size_t i = 0; i < count; i++) {
            if (done[i]) continue;
            const Raw& a = raws[i];
            bool isLeft = (a.type & 0x0004) != 0;
            bool isRight = (a.type & 0x0002) != 0;
            bool isMono = (a.type & 0x000F) == 0x0001 || (a.type & 0x0003) == 0;
            SampleData& sd = samples_[i];
            sd.sampleRate = a.rate > 0 ? (int)a.rate : SR;
            uint32_t s0 = a.start, s1 = a.end;
            if (s1 <= s0 || s1 > smplLen / 2) continue;
            int frames = (int)(s1 - s0);
            sd.frames = frames;
            sd.dataL.resize(frames); sd.dataR.resize(frames);
            const int16_t* pcm = (const int16_t*)smpl;
            for (int k = 0; k < frames; k++) {
                float v = pcm[s0 + k] / 32768.0f;
                sd.dataL[k] = v; sd.dataR[k] = v;
            }
            // Loop noktaları (varsa)
            // (loop bilgisi zone'a taşınacak; burada sample'a sakla)
            // Stereo sağ channel
            if (isLeft && a.link != (int)i && (size_t)a.link < count && !done[a.link]) {
                const Raw& b = raws[a.link];
                uint32_t s0b = b.start, s1b = b.end;
                if (s1b > s0b && s1b <= smplLen / 2) {
                    int fb = (int)(s1b - s0b);
                    int n = std::min(frames, fb);
                    for (int k = 0; k < n; k++) sd.dataR[k] = pcm[s0b + k] / 32768.0f;
                    done[a.link] = true;
                    // link'lenen sample'ı boş bırak
                    samples_[a.link].frames = 0;
                }
            }
            (void)isRight; (void)isMono;
            done[i] = true;
        }
        // Loop bilgilerini SampleData'ya eklemek için ayrı map — basitlik için
        // loopStart/End'i zone oluştururken shdr'dan okuyacağız; burada sakla:
        // (SampleData'ya loop alanları ekleyemedik — zone'da sampleIndex ile
        //  shdr loop bilgisine erişim için rawLoop vektörü)
        rawLoops_.resize(count);
        for (size_t i = 0; i < count; i++) {
            const uint32_t sampleFrames = raws[i].end > raws[i].start
                    ? raws[i].end - raws[i].start : 0;
            const uint32_t loopStart = raws[i].ls >= raws[i].start
                    ? raws[i].ls - raws[i].start : 0;
            const uint32_t loopEnd = raws[i].le >= raws[i].start
                    ? raws[i].le - raws[i].start : 0;
            rawLoops_[i] = { (double)loopStart, (double)std::min(loopEnd, sampleFrames),
                             raws[i].pitch, raws[i].rate > 0 ? (int)raws[i].rate : SR };
        }
    }

    struct RawLoop { double ls, le; int pitch, rate; };
    std::vector<RawLoop> rawLoops_;

    // ─── preset/inst/zone parse ───
    void parsePresets(const std::vector<uint8_t>& phdr, const std::vector<uint8_t>& pbag,
                      const std::vector<uint8_t>& pgen, const std::vector<uint8_t>& inst,
                      const std::vector<uint8_t>& ibag, const std::vector<uint8_t>& igen) {
        // inst parse
        size_t instCount = inst.size() / 22;
        instruments_.resize(instCount);
        for (size_t i = 0; i < instCount; i++) {
            const uint8_t* r = inst.data() + i * 22;
            char nm[21] = {0}; std::memcpy(nm, r, 20);
            instruments_[i].name = nm;
            uint16_t bagNdx = rd16(r + 20);
            // ibag zones: bagNdx .. next inst bagNdx (veya son)
            size_t nextNdx = (i + 1 < instCount) ? rd16(inst.data() + (i + 1) * 22 + 20)
                                                 : (uint16_t)(ibag.size() / 4);
            // Son bag'in gen sınırı: sonraki inst'in ilk bag genNdx'i
            uint16_t afterGenNdx = (uint16_t)(igen.size() / 4);
            if (i + 1 < instCount) {
                uint16_t nb = rd16(inst.data() + (i + 1) * 22 + 20);
                if (nb * 4 + 4 <= ibag.size()) afterGenNdx = rd16(ibag.data() + nb * 4);
            }
            for (size_t b = bagNdx; b < nextNdx && b * 4 + 4 <= ibag.size(); b++) {
                uint16_t genNdx = rd16(ibag.data() + b * 4);
                uint16_t nextGen = (b + 1 < nextNdx) ? rd16(ibag.data() + (b + 1) * 4)
                                                    : afterGenNdx;
                Zone z;
                bool hasSample = false;
                for (size_t g = genNdx; g < nextGen && g * 4 + 4 <= igen.size(); g++) {
                    uint16_t oper = rd16(igen.data() + g * 4);
                    int16_t amt = rds16(igen.data() + g * 4 + 2);
                    if (oper == 60) break; // endOper
                    applyZoneGen(z, oper, amt, hasSample);
                }
                if (hasSample && z.sampleIndex >= 0) instruments_[i].zones.push_back(z);
            }
        }
        // phdr parse
        size_t phCount = phdr.size() / 38;
        for (size_t i = 0; i + 1 < phCount; i++) { // son terminal
            const uint8_t* r = phdr.data() + i * 38;
            char nm[21] = {0}; std::memcpy(nm, r, 20);
            Preset p;
            p.name = nm;
            p.program = rd16(r + 20);
            p.bank = rd16(r + 22);
            uint16_t bagNdx = rd16(r + 24);
            uint16_t nextBag = (i + 1 < phCount) ? rd16(phdr.data() + (i + 1) * 38 + 24)
                                                 : (uint16_t)(pbag.size() / 4);
            // Son bag'in gen sınırı: sonraki preset'in ilk bag genNdx'i
            uint16_t afterGenNdx = (uint16_t)(pgen.size() / 4);
            if (i + 1 < phCount) {
                uint16_t nb = rd16(phdr.data() + (i + 1) * 38 + 24);
                if (nb * 4 + 4 <= pbag.size()) afterGenNdx = rd16(pbag.data() + nb * 4);
            }
            // İlk bag = global zone (instrument'suz), sonrakiler preset zone
            for (size_t b = bagNdx; b < nextBag && b * 4 + 4 <= pbag.size(); b++) {
                uint16_t genNdx = rd16(pbag.data() + b * 4);
                uint16_t nextGen = (b + 1 < nextBag) ? rd16(pbag.data() + (b + 1) * 4)
                                                     : afterGenNdx;
                PresetZone pz;
                bool first = (b == bagNdx);
                for (size_t g = genNdx; g < nextGen && g * 4 + 4 <= pgen.size(); g++) {
                    uint16_t oper = rd16(pgen.data() + g * 4);
                    int16_t amt = rds16(pgen.data() + g * 4 + 2);
                    if (oper == 60) break;
                    if (oper == 43) { // keyRange: low byte=MIN, high byte=MAX
                        pz.keyLo = amt & 0xFF; pz.keyHi = (amt >> 8) & 0xFF;
                    } else if (oper == 44) { // velRange
                        pz.velLo = amt & 0xFF; pz.velHi = (amt >> 8) & 0xFF;
                    } else if (oper == 41) { // instrument
                        pz.instIndex = amt;
                    }
                    (void)first;
                }
                if (pz.instIndex >= 0) p.zones.push_back(pz);
            }
            if (!p.zones.empty()) presets_.push_back(p);
        }
    }

    void applyZoneGen(Zone& z, uint16_t oper, int16_t amt, bool& hasSample) {
        switch (oper) {
            case 43: z.keyLo = amt & 0xFF; z.keyHi = (amt >> 8) & 0xFF; break;
            case 44: z.velLo = amt & 0xFF; z.velHi = (amt >> 8) & 0xFF; break;
            case 53: z.sampleIndex = amt; hasSample = true; break;
            case 58: if (amt >= 0 && amt <= 127) z.rootKey = amt; break;
            case 51: z.coarseTune = amt; break;
            case 52: z.fineTune = amt; break;
            case 34: z.attackSec = timecentsToSec(amt); break;
            case 36: z.decaySec = timecentsToSec(amt); break;
            case 38: z.releaseSec = timecentsToSec(amt); break;
            case 37: z.sustainLevel = cbToGain(amt); break;
            case 48: z.attenGain *= cbToGain(amt); break;
            case 17: z.pan = amt / 500.0f; break;
            case 54: z.loopMode = amt & 0xFF; break;
            default: break;
        }
    }

    static float timecentsToSec(int tc) {
        if (tc <= -32768 / 2) return 0.0f; // instant
        return (float)std::pow(2.0, tc / 1200.0);
    }
    static float cbToGain(int cb) {
        // centibel → gain (100 cb = -10 dB)
        return (float)std::pow(10.0, -(double)cb / 200.0);
    }

    void spawnVoice(int note, float velocity, const PresetZone& pz, const Zone& iz) {
        int idx = -1;
        for (int i = 0; i < MAX_VOICES; i++) if (!voices_[i].active) { idx = i; break; }
        if (idx < 0) idx = 0;
        Voice& v = voices_[idx];
        v = Voice{};
        v.active = true;
        v.note = note;
        v.envState = 1;
        v.envLevel = 0.0f;
        v.velocityGain = velocity;
        v.attackCoef = iz.attackSec > 0.0001f ? 1.0f / (iz.attackSec * SR) : 1.0f;
        v.decayCoef = iz.decaySec > 0.0001f ? 1.0f / (iz.decaySec * SR) : 1.0f;
        v.releaseCoef = iz.releaseSec > 0.0001f ? 1.0f / (iz.releaseSec * SR) : 1.0f;
        v.sustainLevel = iz.sustainLevel;
        v.attenGain = iz.attenGain;
        float pan = std::clamp(iz.pan, -1.0f, 1.0f);
        v.panL = pan < 0 ? 1.0f : (1.0f - pan);
        v.panR = pan > 0 ? 1.0f : (1.0f + pan);
        v.sample = &samples_[iz.sampleIndex];
        if (v.sample->frames <= 0) { SF2LOGE("voice dead: sample %d frames=%d", iz.sampleIndex, v.sample->frames); v.active = false; return; }
        // Loop
        v.loopMode = iz.loopMode;
        v.looping = (iz.loopMode == 1 || iz.loopMode == 3);
        if (iz.sampleIndex < (int)rawLoops_.size()) {
            const RawLoop& rl = rawLoops_[iz.sampleIndex];
            v.loopStart = rl.ls;
            v.loopEnd = std::min(rl.le, (double)v.sample->frames);
            if (v.loopEnd <= v.loopStart) { v.looping = false; v.loopEnd = v.sample->frames; }
        } else {
            v.loopStart = 0; v.loopEnd = v.sample->frames;
        }
        v.position = 0.0;
        // Pitch
        int rootKey = iz.rootKey >= 0 ? iz.rootKey : rawLoops_[iz.sampleIndex].pitch;
        if (rootKey < 0) rootKey = 60;
        double semis = (note - rootKey) + iz.coarseTune + iz.fineTune / 100.0;
        double srRatio = (double)v.sample->sampleRate / (double)SR;
        v.basePitchRatio = srRatio * std::pow(2.0, semis / 12.0);
        v.pitchRatio = v.basePitchRatio * std::pow(2.0, pitchBendSemitones_ / 12.0);
    }
};

} // namespace xmc
