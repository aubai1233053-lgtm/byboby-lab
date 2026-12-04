#include "Amp.h"

namespace bybobylab {

// ------------------------------------------------------------------------------------------------
// Tone stack. Transfer function of the three-knob passive network (D. Yeh, J. O. Smith,
// "Discretization of the '59 Fender Bassman Tone Stack", DAFx-06) with pot positions
// l (bass), m (mid), t (treble) in 0..1.
void ToneStack::set(const Components& c, double l, double m, double t, double sampleRate) {
    const double R1 = c.R1, R2 = c.R2, R3 = c.R3, R4 = c.R4, C1 = c.C1, C2 = c.C2, C3 = c.C3;
    l = clampv(l, 0.001, 1.0);
    m = clampv(m, 0.001, 1.0);
    t = clampv(t, 0.001, 1.0);

    const double b1 = t * C1 * R1 + m * C3 * R3 + l * (C1 * R2 + C2 * R2) + (C1 * R3 + C2 * R3);
    const double b2 = t * (C1 * C2 * R1 * R4 + C1 * C3 * R1 * R4) - m * m * (C1 * C3 * R3 * R3 + C2 * C3 * R3 * R3) +
                      m * (C1 * C3 * R1 * R3 + C1 * C3 * R3 * R3 + C2 * C3 * R3 * R3) +
                      l * (C1 * C2 * R1 * R2 + C1 * C2 * R2 * R4 + C1 * C3 * R2 * R4) +
                      l * m * (C1 * C3 * R2 * R3 + C2 * C3 * R2 * R3) +
                      (C1 * C2 * R1 * R3 + C1 * C2 * R3 * R4 + C1 * C3 * R3 * R4);
    const double b3 = l * m * (C1 * C2 * C3 * R1 * R2 * R3 + C1 * C2 * C3 * R2 * R3 * R4) -
                      m * m * (C1 * C2 * C3 * R1 * R3 * R3 + C1 * C2 * C3 * R3 * R3 * R4) +
                      m * (C1 * C2 * C3 * R1 * R3 * R3 + C1 * C2 * C3 * R3 * R3 * R4) + t * C1 * C2 * C3 * R1 * R3 * R4 -
                      t * m * C1 * C2 * C3 * R1 * R3 * R4 + t * l * C1 * C2 * C3 * R1 * R2 * R4;
    const double a0 = 1.0;
    const double a1 = (C1 * R1 + C1 * R3 + C2 * R3 + C2 * R4 + C3 * R4) + m * C3 * R3 + l * (C1 * R2 + C2 * R2);
    const double a2 = m * (C1 * C3 * R1 * R3 - C2 * C3 * R3 * R4 + C1 * C3 * R3 * R3 + C2 * C3 * R3 * R3) +
                      l * m * (C1 * C3 * R2 * R3 + C2 * C3 * R2 * R3) - m * m * (C1 * C3 * R3 * R3 + C2 * C3 * R3 * R3) +
                      l * (C1 * C2 * R2 * R4 + C1 * C2 * R1 * R2 + C1 * C3 * R2 * R4 + C2 * C3 * R2 * R4) +
                      (C1 * C2 * R1 * R4 + C1 * C3 * R1 * R4 + C1 * C2 * R3 * R4 + C1 * C2 * R1 * R3 + C1 * C3 * R3 * R4 +
                       C2 * C3 * R3 * R4);
    const double a3 = l * m * (C1 * C2 * C3 * R1 * R2 * R3 + C1 * C2 * C3 * R2 * R3 * R4) -
                      m * m * (C1 * C2 * C3 * R1 * R3 * R3 + C1 * C2 * C3 * R3 * R3 * R4) +
                      m * (C1 * C2 * C3 * R3 * R3 * R4 + C1 * C2 * C3 * R1 * R3 * R3 - C1 * C2 * C3 * R1 * R3 * R4) +
                      l * C1 * C2 * C3 * R1 * R2 * R4 + C1 * C2 * C3 * R1 * R3 * R4;

    const double k = 2.0 * sampleRate, k2 = k * k, k3 = k2 * k;
    const double B0 = -b1 * k - b2 * k2 - b3 * k3;
    const double B1 = -b1 * k + b2 * k2 + 3.0 * b3 * k3;
    const double B2 = b1 * k + b2 * k2 - 3.0 * b3 * k3;
    const double B3 = b1 * k - b2 * k2 + b3 * k3;
    const double A0 = -a0 - a1 * k - a2 * k2 - a3 * k3;
    const double A1 = -3.0 * a0 - a1 * k + a2 * k2 + 3.0 * a3 * k3;
    const double A2 = -3.0 * a0 + a1 * k + a2 * k2 - 3.0 * a3 * k3;
    const double A3 = -a0 + a1 * k - a2 * k2 + a3 * k3;

    b0_ = B0 / A0;
    b1_ = B1 / A0;
    b2_ = B2 / A0;
    b3_ = B3 / A0;
    a1_ = A1 / A0;
    a2_ = A2 / A0;
    a3_ = A3 / A0;
}

double ToneStack::magnitudeAt(double hz, double sampleRate) const {
    const double w = 2.0 * kPi * hz / sampleRate;
    double nr = b0_, ni = 0.0, dr = 1.0, di = 0.0;
    const double bs[3] = {b1_, b2_, b3_}, as[3] = {a1_, a2_, a3_};
    for (int k = 1; k <= 3; ++k) {
        const double c = std::cos(w * k), s = -std::sin(w * k);
        nr += bs[k - 1] * c;
        ni += bs[k - 1] * s;
        dr += as[k - 1] * c;
        di += as[k - 1] * s;
    }
    return std::sqrt((nr * nr + ni * ni) / (dr * dr + di * di));
}

// ------------------------------------------------------------------------------------------------
struct Amp::Voicing {
    float inputHp;                           // pre-gain high-pass: how tight the low end stays under gain
    float prePeakHz, prePeakDb, prePeakQ;    // voicing EQ ahead of the gain stages
    float brightHz, brightDb;                // bright switch shelf
    int stages;                              // number of cascaded gain stages
    float gainMinDb, gainMaxDb;              // input gain range covered by the Gain knob
    float stageDb;                           // fixed gain into every stage after the first
    float asym;                              // hardness of the negative half-wave (1 = symmetric)
    float couplingHz;                        // inter-stage coupling high-pass
    float interLpHz;                         // inter-stage high cut
    ToneStack::Components stack;             // tone-stack component values
    float powerDriveDb;                      // level into the power stage
    float powerAsym;
    float sag;                               // supply droop under sustained load
    float presenceHz, depthHz;
    float postLpHz;                          // output transformer bandwidth
    float outTrimDb;                         // level matching between models
};

namespace {
const ToneStack::Components kStackAmerican = {250e3, 250e3, 10e3, 100e3, 250e-12, 100e-9, 47e-9};
const ToneStack::Components kStackTweed = {250e3, 1e6, 25e3, 56e3, 250e-12, 20e-9, 20e-9};
const ToneStack::Components kStackBritish = {220e3, 1e6, 22e3, 33e3, 470e-12, 22e-9, 22e-9};
const ToneStack::Components kStackChime = {500e3, 1e6, 10e3, 100e3, 120e-12, 47e-9, 22e-9};
const ToneStack::Components kStackModern = {250e3, 1e6, 25e3, 47e3, 500e-12, 22e-9, 22e-9};
const ToneStack::Components kStackBass = {250e3, 1e6, 10e3, 100e3, 500e-12, 100e-9, 100e-9};
}  // namespace

const Amp::Voicing& Amp::voicing(int m) {
    static const Voicing table[kNumModels] = {
        // inHp  prePeak(Hz,dB,Q)     bright       st  gainMin gainMax stage asym  cpl   iLp     stack            pwr  pAsym sag   pres   depth  postLp  trim
        {55.0f,  800.0f, 0.0f, 0.7f,  2600.0f, 7.0f, 1, -6.0f, 20.0f, 0.0f,  1.15f, 18.0f, 16000.0f, kStackAmerican, -2.0f, 1.05f, 0.05f, 3600.0f, 90.0f,  12000.0f, 13.0f},
        {85.0f,  2400.0f, 3.0f, 0.7f, 2200.0f, 6.0f, 2, -4.0f, 22.0f, 11.0f, 1.45f, 35.0f, 12000.0f, kStackChime,    5.0f,  1.25f, 0.25f, 4200.0f, 100.0f, 10500.0f, -2.6f},
        {65.0f,  650.0f, 3.5f, 0.6f,  2400.0f, 5.0f, 2, -2.0f, 26.0f, 13.0f, 1.65f, 28.0f, 9500.0f,  kStackTweed,    7.0f,  1.35f, 0.40f, 3200.0f, 95.0f,  9000.0f,  -3.5f},
        {105.0f, 820.0f, 4.0f, 0.55f, 2800.0f, 6.0f, 3, -4.0f, 26.0f, 13.0f, 1.50f, 60.0f, 10000.0f, kStackBritish,  4.0f,  1.20f, 0.20f, 3800.0f, 100.0f, 9500.0f,  -3.7f},
        {115.0f, 950.0f, 4.0f, 0.6f,  3000.0f, 5.0f, 3, 0.0f,  32.0f, 15.0f, 1.30f, 80.0f, 9000.0f,  kStackBritish,  2.0f,  1.10f, 0.10f, 4000.0f, 105.0f, 9000.0f,  -4.1f},
        {125.0f, 1000.0f, 3.0f, 0.6f, 3000.0f, 4.0f, 4, -2.0f, 30.0f, 14.0f, 1.35f, 95.0f, 8500.0f,  kStackModern,   1.0f,  1.10f, 0.08f, 4200.0f, 110.0f, 8500.0f,  -3.2f},
        {165.0f, 1150.0f, 6.0f, 0.7f, 3200.0f, 4.0f, 4, 2.0f,  36.0f, 16.0f, 1.20f, 130.0f, 8000.0f, kStackModern,   0.0f,  1.05f, 0.02f, 4500.0f, 115.0f, 8000.0f,  -3.2f},
        {30.0f,  600.0f, 0.0f, 0.7f,  1800.0f, 5.0f, 2, -8.0f, 18.0f, 8.0f,  1.20f, 14.0f, 6500.0f,  kStackBass,     3.0f,  1.10f, 0.15f, 2200.0f, 70.0f,  6500.0f,  9.0f},
    };
    return table[clampv(m, 0, kNumModels - 1)];
}

const std::vector<AmpModelDesc>& Amp::models() {
    static const std::vector<AmpModelDesc> list = {
        {"clean", "Crystal Clean", "Clean", "High-headroom clean with a scooped, glassy top"},
        {"vintage", "Chime 30", "Vintage", "Bright class-A style chime that breaks up at the power stage"},
        {"blues", "Tweed Blues", "Blues", "Thick low mids, soft compression and early break-up"},
        {"classicrock", "Brit Stack", "Classic Rock", "Three-stage crunch with a forward midrange"},
        {"modernrock", "Modern Drive", "Modern Rock", "Tighter, hotter three-stage lead voice"},
        {"highgain", "Dual Saturator", "High Gain", "Four cascaded stages with a deep low end"},
        {"metal", "Iron Forge", "Metal", "Very tight, aggressive four-stage voice for palm mutes"},
        {"bass", "Bass 400", "Bass", "Full-range bass amplifier with gentle tube-style grit"},
    };
    return list;
}

const std::vector<ParamDesc>& Amp::paramDescs() {
    static const std::vector<ParamDesc> list = {
        knob("gain", "Gain", 0, 10, 5),     knob("bass", "Bass", 0, 10, 5),         knob("mid", "Mid", 0, 10, 5),
        knob("treble", "Treble", 0, 10, 5), knob("presence", "Presence", 0, 10, 5), knob("master", "Master", 0, 10, 5),
        toggle("bright", "Bright", false),  knob("depth", "Depth", 0, 10, 3),
    };
    return list;
}

Amp::Amp() {
    const auto& d = paramDescs();
    for (int i = 0; i < kNumParams; ++i) {
        params[i].store(d[size_t(i)].def);
        last_[i] = -1000.0f;
    }
}

void Amp::prepare(double sampleRate, int maxBlock) {
    sr_ = sampleRate;
    os_.prepare(2, maxBlock);
    osr_ = sr_ * os_.factor();
    scratch_.assign(size_t(maxBlock), 0.0f);
    gainS_.setTime(20.0f, float(osr_));
    masterS_.setTime(20.0f, float(osr_));
    brightS_.setTime(15.0f, float(sr_));
    current_ = -1;
    applyModel(model.load());
    gainS_.snap(dbToLin(voicing(current_).gainMinDb));
    masterS_.snap(0.0f);
    brightS_.snap(params[kBright].load() > 0.5f ? 1.0f : 0.0f);
    fadeIn_ = false;
}

void Amp::reset() {
    os_.reset();
    inHp_.reset();
    prePeak_.reset();
    bright_.reset();
    for (int s = 0; s < kMaxStages; ++s) {
        coupling_[s].reset();
        interLp_[s].reset();
    }
    stack_.reset();
    presence_.reset();
    depth_.reset();
    postLp_.reset();
    postHp_.reset();
    sagEnv_.reset();
}

void Amp::applyModel(int m) {
    current_ = clampv(m, 0, kNumModels - 1);
    const Voicing& v = voicing(current_);
    reset();
    inHp_.setHighpass(v.inputHp, 0.707, sr_);
    prePeak_.setPeak(v.prePeakHz, v.prePeakQ, v.prePeakDb, sr_);
    bright_.setHighShelf(v.brightHz, 0.707, v.brightDb, sr_);
    for (int s = 0; s < kMaxStages; ++s) {
        coupling_[s].setCutoff(v.couplingHz, float(osr_));
        interLp_[s].setCutoff(v.interLpHz, float(osr_));
    }
    postLp_.setLowpass(v.postLpHz, 0.707, osr_);
    postHp_.setHighpass(35.0, 0.707, osr_);
    sagEnv_.set(25.0f, 260.0f, float(osr_));
    // normalise the passive stack's insertion loss so that every model sits at a comparable level
    ToneStack probe;
    probe.set(v.stack, 0.125, 0.5, 0.5, osr_);
    stackMakeup_ = float(1.0 / std::max(1.0e-4, probe.magnitudeAt(1000.0, osr_)));
    updateCoefficients(true);
}

void Amp::updateCoefficients(bool force) {
    const Voicing& v = voicing(current_);
    float now[kNumParams];
    for (int i = 0; i < kNumParams; ++i) now[i] = params[i].load(std::memory_order_relaxed);
    if (force || now[kBass] != last_[kBass] || now[kMid] != last_[kMid] || now[kTreble] != last_[kTreble]) {
        const double b = now[kBass] * 0.1;
        stack_.set(v.stack, b * b * b, now[kMid] * 0.1, now[kTreble] * 0.1, osr_);  // bass pot has a log taper
    }
    if (force || now[kPresence] != last_[kPresence]) presence_.setHighShelf(v.presenceHz, 0.707, now[kPresence] * 0.9, osr_);
    if (force || now[kDepth] != last_[kDepth]) depth_.setLowShelf(v.depthHz, 0.707, now[kDepth] * 0.9, osr_);
    for (int i = 0; i < kNumParams; ++i) last_[i] = now[i];
}

void Amp::process(float* x, int n) {
    const int wanted = clampv(model.load(std::memory_order_relaxed), 0, kNumModels - 1);
    const bool switching = wanted != current_;
    if (!switching) updateCoefficients(false);
    const Voicing& v = voicing(current_);

    const float gainKnob = params[kGain].load(std::memory_order_relaxed) * 0.1f;
    const float master = params[kMaster].load(std::memory_order_relaxed) * 0.1f;
    const float brightOn = params[kBright].load(std::memory_order_relaxed) > 0.5f ? 1.0f : 0.0f;

    const float inGain = dbToLin(v.gainMinDb + (v.gainMaxDb - v.gainMinDb) * gainKnob);
    const float stageGain = dbToLin(v.stageDb);
    const float powerGain = dbToLin(v.powerDriveDb) * (0.4f + 1.2f * master);
    const float outGain = (0.02f + master * master) * dbToLin(v.outTrimDb);
    const float asym = v.asym, invAsym = 1.0f / v.asym;
    const float pAsym = v.powerAsym, invPAsym = 1.0f / v.powerAsym;
    const int stages = v.stages;
    // the bright cap matters less as the gain control is turned up
    const float brightAmount = brightOn * (1.0f - 0.6f * gainKnob);

    for (int i = 0; i < n; ++i) {
        float s = prePeak_.process(inHp_.process(x[i]));
        const float b = bright_.process(s);
        s += brightS_.next(brightAmount) * (b - s);
        scratch_[size_t(i)] = s;
    }

    float* u = os_.up(scratch_.data(), n);
    const int nu = n * os_.factor();
    for (int i = 0; i < nu; ++i) {
        float y = u[i] * gainS_.next(inGain);
        for (int st = 0; st < stages; ++st) {
            if (st > 0) y *= stageGain;
            // triode-style transfer: soft on the positive swing, earlier and harder on the negative
            y = y >= 0.0f ? fastTanh(y) : fastTanh(y * asym) * invAsym;
            y = coupling_[st].hp(y);   // coupling capacitor removes the offset the asymmetry creates
            y = -interLp_[st].lp(y);   // each stage inverts, so the asymmetry alternates down the chain
        }
        y = stack_.process(y) * stackMakeup_;
        y = depth_.process(presence_.process(y));
        // power stage: push-pull style soft clip whose headroom sags under sustained load
        const float droop = 1.0f / (1.0f + v.sag * sagEnv_.env * 2.5f);
        float pwr = y * powerGain * droop;
        pwr = pwr >= 0.0f ? fastTanh(pwr) : fastTanh(pwr * pAsym) * invPAsym;
        sagEnv_.process(pwr);
        u[i] = postHp_.process(postLp_.process(pwr)) * masterS_.next(outGain);
    }
    os_.down(x, n);

    if (switching) {
        // fade this block out, swap voicing with cleared state, fade the next block in
        for (int i = 0; i < n; ++i) x[i] *= 1.0f - float(i + 1) / float(n);
        applyModel(wanted);
        fadeIn_ = true;
    } else if (fadeIn_) {
        for (int i = 0; i < n; ++i) x[i] *= float(i + 1) / float(n);
        fadeIn_ = false;
    }
}

}  // namespace bybobylab
