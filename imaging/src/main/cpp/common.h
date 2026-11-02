#pragma once

#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <cstring>

namespace wq {

enum Status : int {
    kOk = 0,
    kOutOfMemory = 1,
    kBadArgument = 2,
    kNotFound = 3,
};

// Owning, uninitialised, 64-byte aligned array. No exceptions in this library, so callers check ok().
template <typename T>
class Buf {
public:
    Buf() = default;
    explicit Buf(size_t count) { alloc(count); }
    ~Buf() { std::free(data_); }
    Buf(const Buf&) = delete;
    Buf& operator=(const Buf&) = delete;

    bool alloc(size_t count) {
        std::free(data_);
        data_ = nullptr;
        count_ = 0;
        if (count == 0 || count > SIZE_MAX / sizeof(T) - 64) return false;
        const size_t bytes = (count * sizeof(T) + 63) & ~size_t(63);
        data_ = static_cast<T*>(std::aligned_alloc(64, bytes));
        if (data_) count_ = count;
        return data_ != nullptr;
    }

    bool ok() const { return data_ != nullptr; }
    T* get() { return data_; }
    const T* get() const { return data_; }
    size_t size() const { return count_; }
    T& operator[](size_t i) { return data_[i]; }
    const T& operator[](size_t i) const { return data_[i]; }

private:
    T* data_ = nullptr;
    size_t count_ = 0;
};

// Pixels are RGBA bytes in memory, which is what Android calls ARGB_8888.
struct Rgba {
    uint8_t* px;
    int w;
    int h;
    int stride;
    uint8_t* row(int y) { return px + static_cast<ptrdiff_t>(y) * stride; }
    const uint8_t* row(int y) const { return px + static_cast<ptrdiff_t>(y) * stride; }
};

struct Pt {
    float x;
    float y;
};

// Rec.601 in 8.8 fixed point. Weights sum to 256 so white stays 255.
inline int luma8(int r, int g, int b) { return (77 * r + 150 * g + 29 * b + 128) >> 8; }

template <typename T>
inline T clampTo(T v, T lo, T hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

}  // namespace wq
