// Byboby-lab - lock-free primitives shared between the audio thread and control threads.
#pragma once

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <vector>

namespace bybobylab {

/// Objects that the audio thread stops using are never deleted there. They are pushed to a
/// RetireQueue and destroyed later by a control thread.
struct Retirable {
    virtual ~Retirable() = default;
};

struct Retirer {
    virtual ~Retirer() = default;
    /// Real-time safe hand-off of an object the audio thread no longer references.
    virtual void retire(Retirable* object) = 0;
};

/// Deletes immediately; for offline rendering where there is no real-time thread.
struct ImmediateRetirer final : Retirer {
    void retire(Retirable* object) override { delete object; }
};

/// Single-producer single-consumer queue of trivially copyable items.
template <class T>
class SpscQueue {
public:
    explicit SpscQueue(size_t capacityPow2 = 256) : buf_(capacityPow2), mask_(capacityPow2 - 1) {}

    bool push(const T& v) {
        const size_t w = w_.load(std::memory_order_relaxed);
        if (w - r_.load(std::memory_order_acquire) > mask_) return false;
        buf_[w & mask_] = v;
        w_.store(w + 1, std::memory_order_release);
        return true;
    }
    bool pop(T& out) {
        const size_t r = r_.load(std::memory_order_relaxed);
        if (r == w_.load(std::memory_order_acquire)) return false;
        out = buf_[r & mask_];
        r_.store(r + 1, std::memory_order_release);
        return true;
    }
    bool peek(T& out) const {
        const size_t r = r_.load(std::memory_order_relaxed);
        if (r == w_.load(std::memory_order_acquire)) return false;
        out = buf_[r & mask_];
        return true;
    }
    bool empty() const { return r_.load(std::memory_order_acquire) == w_.load(std::memory_order_acquire); }

private:
    std::vector<T> buf_;
    size_t mask_;
    std::atomic<size_t> w_{0}, r_{0};
};

class RetireQueue final : public Retirer {
public:
    RetireQueue() : q_(1024) {}
    ~RetireQueue() override { drain(); }
    void retire(Retirable* object) override {
        if (object && !q_.push(object)) leaked_.fetch_add(1, std::memory_order_relaxed);  // never block; never delete here
    }
    /// Control thread: destroy everything the audio thread has handed back.
    void drain() {
        Retirable* r = nullptr;
        while (q_.pop(r)) delete r;
    }

private:
    SpscQueue<Retirable*> q_;
    std::atomic<int> leaked_{0};
};

/// Single-producer single-consumer ring of float samples addressed by absolute 64-bit positions.
/// The consumer may skip forward (discard) which is what makes click-free seeking possible.
class SampleRing {
public:
    void resize(size_t capacityPow2) {
        buf_.assign(capacityPow2, 0.0f);
        mask_ = capacityPow2 - 1;
        w_.store(0);
        r_.store(0);
    }
    uint64_t writePos() const { return w_.load(std::memory_order_acquire); }
    uint64_t readPos() const { return r_.load(std::memory_order_acquire); }
    size_t available() const { return size_t(writePos() - readPos()); }
    size_t space() const { return buf_.size() - available(); }
    size_t capacity() const { return buf_.size(); }

    /// Producer. Writes up to n samples, returns how many were written.
    size_t write(const float* src, size_t n) {
        const uint64_t w = w_.load(std::memory_order_relaxed);
        n = std::min(n, buf_.size() - size_t(w - r_.load(std::memory_order_acquire)));
        const size_t idx = size_t(w) & mask_, first = std::min(n, buf_.size() - idx);
        std::memcpy(&buf_[idx], src, first * sizeof(float));
        std::memcpy(&buf_[0], src + first, (n - first) * sizeof(float));
        w_.store(w + n, std::memory_order_release);
        return n;
    }
    /// Consumer. Reads up to n samples, returns how many were read.
    size_t read(float* dst, size_t n) {
        const uint64_t r = r_.load(std::memory_order_relaxed);
        n = std::min(n, size_t(w_.load(std::memory_order_acquire) - r));
        const size_t idx = size_t(r) & mask_, first = std::min(n, buf_.size() - idx);
        std::memcpy(dst, &buf_[idx], first * sizeof(float));
        std::memcpy(dst + first, &buf_[0], (n - first) * sizeof(float));
        r_.store(r + n, std::memory_order_release);
        return n;
    }
    /// Consumer. Drops everything before the absolute position `pos` (no-op if already past it).
    void skipTo(uint64_t pos) {
        const uint64_t r = r_.load(std::memory_order_relaxed);
        const uint64_t w = w_.load(std::memory_order_acquire);
        if (pos > r) r_.store(std::min(pos, w), std::memory_order_release);
    }

private:
    std::vector<float> buf_;
    size_t mask_ = 0;
    std::atomic<uint64_t> w_{0}, r_{0};
};

}  // namespace bybobylab
