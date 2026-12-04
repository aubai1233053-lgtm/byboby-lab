// Byboby-lab - speaker cabinet simulation.
//
// A cabinet is an impulse response applied with a zero-latency partitioned convolver: the first
// 64 taps are convolved directly in the time domain, the remainder in 64-sample FFT partitions
// whose result is always ready one block ahead. Impulse responses come either from the built-in
// parametric cabinet/microphone model (rendered to an IR whenever a setting changes) or from an
// audio file supplied by the user.
#pragma once

#include <atomic>
#include <memory>
#include <string>
#include <vector>

#include "../core/Fft.h"
#include "../core/Realtime.h"

namespace bybobylab {

struct CabModelDesc {
    std::string id;
    std::string name;
    std::string speakers;  // speaker configuration, e.g. "4x12"
    std::string summary;
};

const std::vector<CabModelDesc>& cabinetModels();
const std::vector<std::string>& microphoneTypes();

/// Renders the built-in cabinet + microphone model to an impulse response at the given rate.
/// micPosition: 0 = cone centre (bright) .. 1 = cone edge (dark). micDistance: 0 = on the grille .. 1 = ~30 cm back.
std::vector<float> generateCabinetIr(int model, float micPosition, float micDistance, int micType, double sampleRate);

/// Loads a user impulse response (any format the decoder reads), mixed to mono and resampled.
/// Returns an empty vector and sets `error` on failure.
std::vector<float> loadImpulseResponse(const std::string& path, double sampleRate, std::string& error);

/// Immutable, pre-transformed impulse response.
struct IrData final : Retirable {
    static constexpr int kBlock = 64;
    static constexpr int kFft = 128;
    static constexpr int kBins = kFft / 2 + 1;
    static constexpr int kMaxPartitions = 384;  // ~0.5 s at 48 kHz

    /// Normalises the IR to unit energy and builds the partition spectra.
    static IrData* build(const std::vector<float>& ir);

    float head[kBlock];
    int partitions = 0;
    std::vector<float> re, im;  // partitions * kBins
    int length = 0;
};

class Convolver {
public:
    Convolver();
    void setIr(const IrData* ir);  // audio thread; clears history
    void process(const float* in, float* out, int n);
    bool hasIr() const { return ir_ != nullptr; }

private:
    void finishBlock();

    const IrData* ir_ = nullptr;
    Fft fft_;
    float hist_[IrData::kBlock * 2];
    int histPos_ = 0;
    float cur_[IrData::kBlock], prev_[IrData::kBlock], tail_[IrData::kBlock];
    int pos_ = 0;
    std::vector<float> fdlRe_, fdlIm_;  // kMaxPartitions * kBins, newest block at fdlHead_
    int fdlHead_ = 0;
    float workRe_[IrData::kFft], workIm_[IrData::kFft];
};

/// Cabinet block of a rig: owns two convolvers so that a new impulse response can be faded in.
class CabinetStage {
public:
    ~CabinetStage();
    void prepare(double sampleRate, Retirer* retirer);
    /// Control thread. Takes ownership of `ir`.
    void submitIr(IrData* ir);
    /// Audio thread, in place.
    void process(float* x, int n);

    std::atomic<float> levelDb{0.0f};

private:
    Retirer* retirer_ = nullptr;
    std::atomic<IrData*> pending_{nullptr};
    Convolver conv_[2];
    IrData* irs_[2] = {nullptr, nullptr};
    int active_ = 0;
    bool fading_ = false;
    float fade_ = 1.0f, fadeStep_ = 0.001f, level_ = 1.0f;
    float tmp_[2][256];
};

}  // namespace bybobylab
