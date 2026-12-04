#include "Cabinet.h"

#include <algorithm>
#include <cmath>

#include "../core/Dsp.h"
#include "../io/AudioFile.h"

namespace bybobylab {

// ------------------------------------------------------------------------------------------------
// Built-in cabinet voices
namespace {

struct CabVoice {
    float size;                    // enclosure scale: spacing of the internal reflections
    float hpHz;                    // low-frequency roll-off of the driver/enclosure
    float resHz, resDb, resQ;      // enclosure resonance
    float p1Hz, p1Db, p1Q;         // low-mid character
    float p2Hz, p2Db, p2Q;         // upper-mid presence of the cone
    float p3Hz, p3Db, p3Q;         // cone break-up peak or notch
    float lpHz, lpQ;               // high-frequency roll-off of the cone
    float airDb;                   // open-back / tweeter style high shelf
};

const CabVoice kVoices[] = {
    // size  hp     res            p1                p2                 p3                 lp          air
    {1.00f, 78.0f, 105.0f, 3.0f, 1.2f, 420.0f, -2.5f, 0.9f, 2400.0f, 4.5f, 1.2f, 3900.0f, -3.0f, 3.0f, 5200.0f, 0.85f, 1.5f},   // 1x12 open
    {1.25f, 72.0f, 95.0f, 3.5f, 1.2f, 380.0f, -2.0f, 0.8f, 2700.0f, 3.5f, 1.1f, 4300.0f, -2.5f, 3.5f, 5600.0f, 0.80f, 1.0f},    // 2x12 open
    {1.20f, 82.0f, 110.0f, 2.5f, 1.1f, 520.0f, -1.5f, 0.8f, 2150.0f, 5.5f, 1.3f, 3400.0f, 2.5f, 2.5f, 6500.0f, 0.75f, 2.5f},    // 2x12 chime
    {1.35f, 85.0f, 115.0f, 3.0f, 1.3f, 800.0f, 2.0f, 0.8f, 2300.0f, 3.0f, 1.2f, 4000.0f, -3.5f, 3.0f, 5000.0f, 0.80f, 0.5f},    // 4x10 tweed
    {1.60f, 80.0f, 108.0f, 4.5f, 1.5f, 410.0f, -3.0f, 0.9f, 2400.0f, 5.0f, 1.4f, 3600.0f, -4.0f, 3.5f, 4800.0f, 0.90f, 0.0f},   // 4x12 british
    {1.60f, 82.0f, 102.0f, 5.0f, 1.5f, 500.0f, -2.5f, 0.8f, 3200.0f, 6.0f, 1.6f, 4600.0f, -3.0f, 4.0f, 5500.0f, 0.95f, 0.0f},   // 4x12 modern
    {1.70f, 90.0f, 118.0f, 6.0f, 1.7f, 620.0f, -4.5f, 0.8f, 3600.0f, 5.5f, 1.5f, 5000.0f, -2.5f, 4.0f, 6000.0f, 1.00f, 0.0f},   // 4x12 metal
    {1.30f, 42.0f, 62.0f, 4.0f, 1.3f, 250.0f, -1.5f, 0.7f, 1300.0f, 2.0f, 1.0f, 2400.0f, -2.0f, 2.0f, 3200.0f, 0.75f, 0.0f},    // 1x15 bass
    {1.90f, 45.0f, 72.0f, 3.0f, 1.2f, 300.0f, -1.0f, 0.7f, 1800.0f, 2.5f, 1.0f, 3000.0f, 1.5f, 2.0f, 4300.0f, 0.75f, 3.0f},     // 8x10 bass
    {0.90f, 70.0f, 105.0f, 6.0f, 2.2f, 210.0f, 4.0f, 2.5f, 800.0f, -5.0f, 0.8f, 5200.0f, 4.0f, 1.0f, 13000.0f, 0.70f, 6.0f},    // acoustic body
};
constexpr int kVoiceCount = int(sizeof(kVoices) / sizeof(kVoices[0]));

void runFilter(Biquad f, std::vector<float>& x) {
    f.reset();
    for (float& v : x) v = f.process(v);
}

}  // namespace

const std::vector<CabModelDesc>& cabinetModels() {
    static const std::vector<CabModelDesc> list = {
        {"1x12-open", "1x12 Open Back", "1x12", "Airy American-style combo speaker"},
        {"2x12-open", "2x12 Open Back", "2x12", "Wide, balanced combo cabinet"},
        {"2x12-chime", "2x12 Chime", "2x12", "Bright alnico-style top end with complex upper mids"},
        {"4x10-tweed", "4x10 Tweed", "4x10", "Punchy mids, quick low end"},
        {"4x12-british", "4x12 British", "4x12", "Closed back, woody mids, smooth top"},
        {"4x12-modern", "4x12 Modern", "4x12", "Closed back with a strong upper-mid bite"},
        {"4x12-metal", "4x12 Metal", "4x12", "Tight resonance, scooped low mids, extended highs"},
        {"1x15-bass", "1x15 Bass", "1x15", "Deep, round bass cabinet"},
        {"8x10-bass", "8x10 Bass", "8x10", "Fast, punchy bass stack with added top"},
        {"acoustic-body", "Acoustic Body", "Body", "Resonant body filter for acoustic simulation (use without an amp)"},
    };
    return list;
}

const std::vector<std::string>& microphoneTypes() {
    static const std::vector<std::string> list = {"Dynamic", "Condenser", "Ribbon"};
    return list;
}

std::vector<float> generateCabinetIr(int model, float micPosition, float micDistance, int micType, double sr) {
    const CabVoice& v = kVoices[clampv(model, 0, kVoiceCount - 1)];
    const float pos = clampv(micPosition, 0.0f, 1.0f), dist = clampv(micDistance, 0.0f, 1.0f);
    sr = clampv(sr, 8000.0, 768000.0);
    const int len = int(0.09 * sr);
    std::vector<float> h(size_t(len), 0.0f);

    // Direct sound plus the first reflections inside the enclosure. The fixed pattern below gives each
    // cabinet size its own comb structure, which is what keeps a modelled response from sounding like a plain EQ.
    h[0] = 1.0f;
    static const float tapMs[6] = {0.35f, 0.62f, 0.97f, 1.43f, 1.90f, 2.60f};
    float g = 0.30f;
    for (int t = 0; t < 6; ++t) {
        const int idx = int(tapMs[t] * v.size * 0.001 * sr);
        if (idx > 0 && idx < len) h[size_t(idx)] += (t & 1) ? -g : g;
        g *= 0.72f;
    }
    // Moving the microphone back adds a floor/room reflection and reduces the direct level a little.
    if (dist > 0.02f) {
        const int idx = int((0.7f + 4.6f * dist) * 0.001 * sr);
        if (idx < len) h[size_t(idx)] += -0.28f * dist;
        const int idx2 = int((2.1f + 9.0f * dist) * 0.001 * sr);
        if (idx2 < len) h[size_t(idx2)] += 0.16f * dist;
    }

    Biquad f;
    f.setHighpass(v.hpHz, 0.8, sr);
    runFilter(f, h);
    f.setPeak(v.resHz, v.resQ, v.resDb, sr);
    runFilter(f, h);
    f.setPeak(v.p1Hz, v.p1Q, v.p1Db, sr);
    runFilter(f, h);
    f.setPeak(v.p2Hz, v.p2Q, v.p2Db, sr);
    runFilter(f, h);
    f.setPeak(v.p3Hz, v.p3Q, v.p3Db, sr);
    runFilter(f, h);
    if (v.airDb != 0.0f) {
        f.setHighShelf(6000.0, 0.707, v.airDb, sr);
        runFilter(f, h);
    }

    // Microphone position: the centre of the cone is bright and beamy, the edge is darker.
    const float lpHz = std::min(v.lpHz * (1.18f - 0.42f * pos), float(sr * 0.45));
    f.setLowpass(lpHz, v.lpQ, sr);
    runFilter(f, h);
    f.setLowpass(std::min(lpHz * 1.2f, float(sr * 0.45)), 0.65, sr);
    runFilter(f, h);
    f.setLowpass(std::min(lpHz * 1.6f, float(sr * 0.45)), 0.707, sr);  // cones fall away steeply above break-up
    runFilter(f, h);
    f.setHighShelf(3000.0, 0.707, (0.5f - pos) * 8.0f, sr);
    runFilter(f, h);
    // Proximity effect: close microphones exaggerate the lows.
    f.setLowShelf(160.0, 0.707, (1.0f - dist) * 4.0f - 1.5f, sr);
    runFilter(f, h);

    switch (clampv(micType, 0, 2)) {
        case 0:  // dynamic: presence lift, limited extension at both ends
            f.setPeak(4800.0, 1.1, 3.5, sr);
            runFilter(f, h);
            f.setHighpass(70.0, 0.707, sr);
            runFilter(f, h);
            f.setLowpass(std::min(13000.0, sr * 0.45), 0.707, sr);
            runFilter(f, h);
            break;
        case 1:  // condenser: flat with a little air
            f.setHighShelf(9000.0, 0.707, 2.5, sr);
            runFilter(f, h);
            break;
        default:  // ribbon: warm, rolled-off top, strong proximity
            f.setHighShelf(5500.0, 0.707, -5.0, sr);
            runFilter(f, h);
            f.setLowShelf(220.0, 0.707, 2.5, sr);
            runFilter(f, h);
            break;
    }

    const int fadeStart = len * 3 / 4;
    for (int i = fadeStart; i < len; ++i) {
        const float t = float(i - fadeStart) / float(len - fadeStart);
        h[size_t(i)] *= 0.5f + 0.5f * std::cos(kPiF * t);
    }
    return h;
}

std::vector<float> loadImpulseResponse(const std::string& path, double sampleRate, std::string& error) {
    std::vector<float> ir;
    std::unique_ptr<AudioSource> src = openAudioSource(path, 1, sampleRate, error);
    if (!src) return ir;
    const int64_t maxFrames = int64_t(IrData::kBlock) * (IrData::kMaxPartitions + 1);
    ir.resize(size_t(maxFrames));
    int64_t got = 0;
    while (got < maxFrames) {
        const int64_t r = src->read(ir.data() + got, maxFrames - got);
        if (r <= 0) break;
        got += r;
    }
    ir.resize(size_t(got));
    if (got < 8) {
        error = "The impulse response file contains no audio";
        ir.clear();
        return ir;
    }
    const size_t fade = std::max<size_t>(8, ir.size() / 10);
    for (size_t i = 0; i < fade; ++i) ir[ir.size() - 1 - i] *= float(i) / float(fade);
    return ir;
}

// ------------------------------------------------------------------------------------------------
IrData* IrData::build(const std::vector<float>& input) {
    std::vector<float> h = input;
    if (h.empty()) h.push_back(1.0f);
    const size_t maxLen = size_t(kBlock) * size_t(kMaxPartitions + 1);
    if (h.size() > maxLen) h.resize(maxLen);
    double energy = 0.0;
    for (float v : h) energy += double(v) * v;
    if (energy > 1.0e-12) {
        const float s = float(1.0 / std::sqrt(energy));
        for (float& v : h) v *= s;
    }

    IrData* d = new IrData();
    d->length = int(h.size());
    for (int i = 0; i < kBlock; ++i) d->head[i] = size_t(i) < h.size() ? h[size_t(i)] : 0.0f;
    d->partitions = h.size() > size_t(kBlock) ? int((h.size() - kBlock + kBlock - 1) / kBlock) : 0;
    d->re.assign(size_t(d->partitions) * kBins, 0.0f);
    d->im.assign(size_t(d->partitions) * kBins, 0.0f);
    Fft fft(kFft);
    float re[kFft], im[kFft];
    for (int k = 0; k < d->partitions; ++k) {
        for (int i = 0; i < kFft; ++i) {
            const size_t idx = size_t(kBlock) * size_t(k + 1) + size_t(i);
            re[i] = (i < kBlock && idx < h.size()) ? h[idx] : 0.0f;
            im[i] = 0.0f;
        }
        fft.forward(re, im);
        for (int b = 0; b < kBins; ++b) {
            d->re[size_t(k) * kBins + size_t(b)] = re[b];
            d->im[size_t(k) * kBins + size_t(b)] = im[b];
        }
    }
    return d;
}

// ------------------------------------------------------------------------------------------------
Convolver::Convolver() : fft_(IrData::kFft) {
    fdlRe_.assign(size_t(IrData::kMaxPartitions) * IrData::kBins, 0.0f);
    fdlIm_.assign(size_t(IrData::kMaxPartitions) * IrData::kBins, 0.0f);
    setIr(nullptr);
}

void Convolver::setIr(const IrData* ir) {
    ir_ = ir;
    std::memset(hist_, 0, sizeof(hist_));
    std::memset(cur_, 0, sizeof(cur_));
    std::memset(prev_, 0, sizeof(prev_));
    std::memset(tail_, 0, sizeof(tail_));
    std::fill(fdlRe_.begin(), fdlRe_.end(), 0.0f);
    std::fill(fdlIm_.begin(), fdlIm_.end(), 0.0f);
    histPos_ = 0;
    pos_ = 0;
    fdlHead_ = 0;
}

void Convolver::process(const float* in, float* out, int n) {
    constexpr int B = IrData::kBlock;
    if (!ir_) {
        if (out != in) std::memcpy(out, in, size_t(n) * sizeof(float));
        return;
    }
    const float* head = ir_->head;
    for (int i = 0; i < n; ++i) {
        const float x = in[i];
        histPos_ = (histPos_ == 0) ? B - 1 : histPos_ - 1;
        hist_[histPos_] = hist_[histPos_ + B] = x;
        const float* hp = &hist_[histPos_];
        float acc = 0.0f;
        for (int k = 0; k < B; ++k) acc += head[k] * hp[k];
        out[i] = acc + tail_[pos_];
        cur_[pos_] = x;
        if (++pos_ == B) finishBlock();
    }
}

/// Called every 64 samples: transforms the newest input block and prepares the tail of the
/// convolution for the block that is about to start.
void Convolver::finishBlock() {
    constexpr int B = IrData::kBlock, N = IrData::kFft, bins = IrData::kBins, P = IrData::kMaxPartitions;
    for (int i = 0; i < B; ++i) {
        workRe_[i] = prev_[i];
        workRe_[B + i] = cur_[i];
    }
    std::memset(workIm_, 0, sizeof(workIm_));
    fft_.forward(workRe_, workIm_);
    fdlHead_ = (fdlHead_ == 0 ? P : fdlHead_) - 1;
    std::memcpy(&fdlRe_[size_t(fdlHead_) * bins], workRe_, size_t(bins) * sizeof(float));
    std::memcpy(&fdlIm_[size_t(fdlHead_) * bins], workIm_, size_t(bins) * sizeof(float));

    float accRe[IrData::kBins], accIm[IrData::kBins];
    std::memset(accRe, 0, sizeof(accRe));
    std::memset(accIm, 0, sizeof(accIm));
    const int parts = ir_->partitions;
    const float* hRe = ir_->re.data();
    const float* hIm = ir_->im.data();
    for (int k = 0; k < parts; ++k) {
        int idx = fdlHead_ + k;
        if (idx >= P) idx -= P;
        const float* xr = &fdlRe_[size_t(idx) * bins];
        const float* xi = &fdlIm_[size_t(idx) * bins];
        const float* hr = hRe + size_t(k) * bins;
        const float* hi = hIm + size_t(k) * bins;
        for (int b = 0; b < bins; ++b) {
            accRe[b] += xr[b] * hr[b] - xi[b] * hi[b];
            accIm[b] += xr[b] * hi[b] + xi[b] * hr[b];
        }
    }
    for (int b = 0; b < bins; ++b) {
        workRe_[b] = accRe[b];
        workIm_[b] = accIm[b];
    }
    for (int b = bins; b < N; ++b) {  // conjugate symmetry of a real signal
        workRe_[b] = accRe[N - b];
        workIm_[b] = -accIm[N - b];
    }
    fft_.inverse(workRe_, workIm_);
    for (int i = 0; i < B; ++i) {
        tail_[i] = workRe_[B + i];
        prev_[i] = cur_[i];
    }
    pos_ = 0;
}

// ------------------------------------------------------------------------------------------------
CabinetStage::~CabinetStage() {
    delete pending_.exchange(nullptr);
    delete irs_[0];
    delete irs_[1];
}

void CabinetStage::prepare(double sampleRate, Retirer* retirer) {
    retirer_ = retirer;
    fadeStep_ = float(1.0 / (0.02 * sampleRate));
    level_ = dbToLin(levelDb.load());
}

void CabinetStage::submitIr(IrData* ir) {
    delete pending_.exchange(ir);  // an IR the audio thread never picked up is still ours to delete
}

void CabinetStage::process(float* x, int n) {
    if (!fading_) {
        if (IrData* next = pending_.exchange(nullptr, std::memory_order_acq_rel)) {
            const int other = 1 - active_;
            if (irs_[other] && retirer_) retirer_->retire(irs_[other]);
            irs_[other] = next;
            conv_[other].setIr(next);
            if (!conv_[active_].hasIr()) {
                active_ = other;
            } else {
                fading_ = true;
                fade_ = 0.0f;
            }
        }
    }
    const float targetLevel = dbToLin(levelDb.load(std::memory_order_relaxed));
    int done = 0;
    while (done < n) {
        const int c = std::min(256, n - done);
        float* p = x + done;
        if (fading_) {
            conv_[active_].process(p, tmp_[0], c);
            conv_[1 - active_].process(p, tmp_[1], c);
            for (int i = 0; i < c; ++i) {
                fade_ = std::min(1.0f, fade_ + fadeStep_);
                p[i] = tmp_[0][i] + fade_ * (tmp_[1][i] - tmp_[0][i]);
            }
            if (fade_ >= 1.0f) {
                active_ = 1 - active_;
                fading_ = false;
            }
        } else {
            conv_[active_].process(p, p, c);
        }
        for (int i = 0; i < c; ++i) {
            level_ += 0.002f * (targetLevel - level_);
            p[i] *= level_;
        }
        done += c;
    }
}

}  // namespace bybobylab
