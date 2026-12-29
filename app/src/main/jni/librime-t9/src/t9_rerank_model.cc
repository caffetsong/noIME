#include "t9_rerank_model.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <map>
#include <mutex>
#include <string>
#include <system_error>
#include <thread>
#include <unordered_map>
#include <utility>

#if defined(_WIN32)
#include <fstream>
#else
#include <fcntl.h>
#include <sys/mman.h>
#if defined(__linux__)
#include <sys/resource.h>
#endif
#include <sys/stat.h>
#include <unistd.h>
#endif
#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#if defined(__linux__)
#include <sys/auxv.h>
#elif defined(__APPLE__)
#include <sys/sysctl.h>
#endif
#elif defined(__x86_64__) || defined(_M_X64)
#define CYIME_X86 1
#define CYIME_X86_64 1
#include <immintrin.h>
#if defined(_MSC_VER) && !defined(__clang__)
#include <intrin.h>
#else
#include <cpuid.h>
#endif
#elif defined(__SSE2__)
#define CYIME_X86 1
#include <emmintrin.h>
#endif

#if defined(__GNUC__) || defined(__clang__) || defined(CYIME_X86_64)
#define CYIME_RERANK_NATIVE 1
#if defined(__GNUC__) || defined(__clang__)
// The vectors below never leave this file.
#pragma GCC diagnostic ignored "-Wpsabi"
#endif
#endif

namespace cyime {

#if defined(CYIME_RERANK_NATIVE)
namespace {

constexpr size_t kHeadWidth = 64;  // of one attention head
constexpr int32_t kStart = 1;      // <s>
constexpr size_t kOuts = 8;        // outputs of a matrix worked out side by side
constexpr size_t kRows = 4;        // characters worked out side by side
constexpr size_t kKept = 224;      // characters remembered between calls

// ---- Eight numbers at a time. ----
#if defined(CYIME_X86)
// Two registers of the oldest kind every such processor has; written out, as not every compiler knows vectors.
struct F8 {
  __m128 a, b;
  float operator[](int k) const { float v[8]; _mm_storeu_ps(v, a); _mm_storeu_ps(v + 4, b); return v[k]; }
};
struct I8 { __m128i a, b; };
inline F8 operator+(const F8& x, const F8& y) { return {_mm_add_ps(x.a, y.a), _mm_add_ps(x.b, y.b)}; }
inline F8 operator-(const F8& x, const F8& y) { return {_mm_sub_ps(x.a, y.a), _mm_sub_ps(x.b, y.b)}; }
inline F8 operator*(const F8& x, const F8& y) { return {_mm_mul_ps(x.a, y.a), _mm_mul_ps(x.b, y.b)}; }
inline F8& operator+=(F8& x, const F8& y) { return x = x + y; }
inline F8 Eight(const float* p) { return {_mm_loadu_ps(p), _mm_loadu_ps(p + 4)}; }
inline void Put(float* p, const F8& v) { _mm_storeu_ps(p, v.a); _mm_storeu_ps(p + 4, v.b); }
inline F8 All(float x) { return {_mm_set1_ps(x), _mm_set1_ps(x)}; }
inline F8 Max(const F8& x, const F8& y) { return {_mm_max_ps(x.a, y.a), _mm_max_ps(x.b, y.b)}; }
inline F8 Min(const F8& x, const F8& y) { return {_mm_min_ps(x.a, y.a), _mm_min_ps(x.b, y.b)}; }
inline I8 operator+(const I8& x, const I8& y) { return {_mm_add_epi32(x.a, y.a), _mm_add_epi32(x.b, y.b)}; }
inline I8 operator-(const I8& x, const I8& y) { return {_mm_sub_epi32(x.a, y.a), _mm_sub_epi32(x.b, y.b)}; }
inline I8 operator<<(const I8& x, int n) { return {_mm_slli_epi32(x.a, n), _mm_slli_epi32(x.b, n)}; }
inline I8 Same(int32_t x) { return {_mm_set1_epi32(x), _mm_set1_epi32(x)}; }
inline I8 EightWhole(const int32_t* p) {
  return {_mm_loadu_si128(reinterpret_cast<const __m128i*>(p)), _mm_loadu_si128(reinterpret_cast<const __m128i*>(p + 4))};
}
inline I8 Whole(const F8& x) { return {_mm_cvttps_epi32(x.a), _mm_cvttps_epi32(x.b)}; }  // cuts the fraction off
inline F8 Real(const I8& x) { return {_mm_cvtepi32_ps(x.a), _mm_cvtepi32_ps(x.b)}; }
inline F8 Bits(const I8& x) { return {_mm_castsi128_ps(x.a), _mm_castsi128_ps(x.b)}; }
inline void PutBytes(int8_t* p, const I8& x) {
  const __m128i words = _mm_packs_epi32(x.a, x.b);
  _mm_storel_epi64(reinterpret_cast<__m128i*>(p), _mm_packs_epi16(words, words));
}
#else
typedef float F8 __attribute__((vector_size(32)));
typedef int32_t I8 __attribute__((vector_size(32)));
typedef int8_t B8 __attribute__((vector_size(8)));
inline F8 Eight(const float* p) { F8 v; std::memcpy(&v, p, sizeof v); return v; }
inline void Put(float* p, const F8& v) { std::memcpy(p, &v, sizeof v); }
inline F8 All(float x) { return F8{x, x, x, x, x, x, x, x}; }
inline F8 Max(const F8& a, const F8& b) { return a > b ? a : b; }
inline F8 Min(const F8& a, const F8& b) { return a < b ? a : b; }
inline I8 Same(int32_t x) { return I8{x, x, x, x, x, x, x, x}; }
inline I8 EightWhole(const int32_t* p) { I8 v; std::memcpy(&v, p, sizeof v); return v; }
inline I8 Whole(const F8& x) { return __builtin_convertvector(x, I8); }  // cuts the fraction off
inline F8 Real(const I8& x) { return __builtin_convertvector(x, F8); }
inline F8 Bits(const I8& x) { return reinterpret_cast<F8>(x); }
inline void PutBytes(int8_t* p, const I8& x) { const B8 b = __builtin_convertvector(x, B8); std::memcpy(p, &b, sizeof b); }
#endif
inline float Total(const F8& v) { return ((v[0] + v[1]) + (v[2] + v[3])) + ((v[4] + v[5]) + (v[6] + v[7])); }
inline float Highest(const F8& v) { float x = v[0]; for (int k = 1; k < 8; ++k) x = std::max(x, v[k]); return x; }

// e^x for x <= 0, to a few parts in ten million.
inline F8 Exp(F8 x) {
  x = Max(x, All(-86.0f));
  const I8 n = Whole(x * All(1.44269504f) - All(0.5f));
  const F8 whole = Real(n);
  const F8 r = (x - whole * All(0.693359375f)) + whole * All(2.12194440e-4f);
  F8 p = All(1.98412698e-4f);
  p = p * r + All(1.38888889e-3f);
  p = p * r + All(8.33333333e-3f);
  p = p * r + All(4.16666667e-2f);
  p = p * r + All(1.66666667e-1f);
  p = p * r + All(0.5f);
  p = p * r + All(1.0f);
  p = p * r + All(1.0f);
  return p * Bits((n + Same(127)) << 23);
}

// x * P(Z < x): P is one half plus an odd polynomial within four deviations, beyond them the last value (2e-4 off at 8).
inline void Gelu(float* x, size_t n) {
  for (size_t i = 0; i < n; i += 8) {
    const F8 v = Eight(x + i), t = Max(Min(v, All(4.0f)), All(-4.0f)), u = t * t;
    F8 p = All(-3.40678137e-12f);
    p = p * u + All(3.35331818e-10f);
    p = p * u + All(-1.49995092e-08f);
    p = p * u + All(4.08413285e-07f);
    p = p * u + All(-7.6791448e-06f);
    p = p * u + All(1.07314212e-04f);
    p = p * u + All(-1.16359151e-03f);
    p = p * u + All(9.93316434e-03f);
    p = p * u + All(-6.64563254e-02f);
    p = p * u + All(3.98932517e-01f);
    Put(x + i, v * (All(0.5f) + t * p));
  }
}

inline float Dot(const float* a, const float* b, size_t n) {
  F8 s{};
  for (size_t i = 0; i < n; i += 8) s += Eight(a + i) * Eight(b + i);
  return Total(s);
}

void Normalize(const float* x, const std::vector<float>& gain, const std::vector<float>& bias, float* out) {
  const size_t n = gain.size();
  F8 s{};
  for (size_t i = 0; i < n; i += 8) s += Eight(x + i);
  const F8 mean = All(Total(s) / static_cast<float>(n));
  F8 v{};
  for (size_t i = 0; i < n; i += 8) { const F8 d = Eight(x + i) - mean; v += d * d; }
  const F8 k = All(1.0f / std::sqrt(Total(v) / static_cast<float>(n) + 1e-5f));
  for (size_t i = 0; i < n; i += 8) Put(out + i, (Eight(x + i) - mean) * k * Eight(&gain[i]) + Eight(&bias[i]));
}

// ---- Matrices of whole numbers. ----
// The weights of eight outputs lie together, `group` inputs of each: w[in / group][output][in % group]. sum[row][output]
// is the product of rows of the input with them. |inputs| and |weights| are within 127.
struct Kernel {
  void (*run)(const int8_t* w, const int8_t* const* x, size_t rows, size_t in, int32_t (*sum)[kOuts]);
  size_t group;
  // The rows are handed over with their sign bit turned (x + 128 without a sign), and 128 times the weights comes off.
  bool shifted;
};

#if !defined(__ARM_NEON) && !defined(__aarch64__)
void KernelPlain(const int8_t* w, const int8_t* const* x, size_t rows, size_t in, int32_t (*sum)[kOuts]) {
  for (size_t r = 0; r < rows; ++r) {
    int32_t s[kOuts] = {};
    for (size_t i = 0; i < in; i += 4)
      for (size_t o = 0; o < kOuts; ++o)
        for (size_t k = 0; k < 4; ++k) s[o] += static_cast<int32_t>(w[(i * kOuts) + o * 4 + k]) * x[r][i + k];
    std::memcpy(sum[r], s, sizeof s);
  }
}
#endif

#if defined(__ARM_NEON) || defined(__aarch64__)
inline int32x4_t Four(const int8_t* x) { int32_t v; std::memcpy(&v, x, 4); return vdupq_n_s32(v); }

void KernelPlain(const int8_t* w, const int8_t* const* x, size_t rows, size_t in, int32_t (*sum)[kOuts]) {
  for (size_t r = 0; r < rows; ++r) {
    int32x4_t a = vdupq_n_s32(0), b = a, c = a, d = a;  // two sums for each output
    for (size_t i = 0; i < in; i += 8) {
      const int8x8_t p = vreinterpret_s8_s32(vget_low_s32(Four(x[r] + i))), q = vreinterpret_s8_s32(vget_low_s32(Four(x[r] + i + 4)));
      const int8x16_t w0 = vld1q_s8(w + i * 8), w1 = vld1q_s8(w + i * 8 + 16), w2 = vld1q_s8(w + i * 8 + 32), w3 = vld1q_s8(w + i * 8 + 48);
      a = vpadalq_s16(a, vmlal_s8(vmull_s8(vget_low_s8(w0), p), vget_low_s8(w2), q));
      b = vpadalq_s16(b, vmlal_s8(vmull_s8(vget_high_s8(w0), p), vget_high_s8(w2), q));
      c = vpadalq_s16(c, vmlal_s8(vmull_s8(vget_low_s8(w1), p), vget_low_s8(w3), q));
      d = vpadalq_s16(d, vmlal_s8(vmull_s8(vget_high_s8(w1), p), vget_high_s8(w3), q));
    }
    const auto pairs = [](int32x4_t s, int32x4_t t) {
      return vcombine_s32(vpadd_s32(vget_low_s32(s), vget_high_s32(s)), vpadd_s32(vget_low_s32(t), vget_high_s32(t)));
    };
    vst1q_s32(sum[r], pairs(a, b));
    vst1q_s32(sum[r] + 4, pairs(c, d));
  }
}
#endif

#if defined(__aarch64__)
// SDOT, in every 64-bit phone core since 2018 (ARMv8.2). Written out: older clang knows the intrinsic only in files built for it.
#if defined(__clang__)
#define CYIME_DOT __attribute__((target("dotprod")))
#else
#define CYIME_DOT __attribute__((target("+dotprod")))
#endif
#define CYIME_SDOT(s, w, x, lane) __asm__("sdot %0.4s, %1.16b, %2.4b[" #lane "]" : "+w"(s) : "w"(w), "x"(x))
// Four rows by eight outputs: eight sums under way keep both multipliers busy.
CYIME_DOT void KernelDot(const int8_t* w, const int8_t* const* x, size_t rows, size_t in, int32_t (*sum)[kOuts]) {
  const int32x4_t none = vdupq_n_s32(0);
  if (rows == kRows) {
    int32x4_t a0 = none, a1 = none, a2 = none, a3 = none, b0 = none, b1 = none, b2 = none, b3 = none;
    for (size_t i = 0; i < in; i += 16) {
      const int8_t* at = w + i * kOuts;
      const int8x16_t x0 = vld1q_s8(x[0] + i), x1 = vld1q_s8(x[1] + i), x2 = vld1q_s8(x[2] + i), x3 = vld1q_s8(x[3] + i);
#define CYIME_STEP(lane) { \
        const int8x16_t a = vld1q_s8(at + 32 * lane), b = vld1q_s8(at + 32 * lane + 16); \
        CYIME_SDOT(a0, a, x0, lane); CYIME_SDOT(a1, a, x1, lane); CYIME_SDOT(a2, a, x2, lane); CYIME_SDOT(a3, a, x3, lane); \
        CYIME_SDOT(b0, b, x0, lane); CYIME_SDOT(b1, b, x1, lane); CYIME_SDOT(b2, b, x2, lane); CYIME_SDOT(b3, b, x3, lane); }
      CYIME_STEP(0) CYIME_STEP(1) CYIME_STEP(2) CYIME_STEP(3)
#undef CYIME_STEP
    }
    vst1q_s32(sum[0], a0); vst1q_s32(sum[1], a1); vst1q_s32(sum[2], a2); vst1q_s32(sum[3], a3);
    vst1q_s32(sum[0] + 4, b0); vst1q_s32(sum[1] + 4, b1); vst1q_s32(sum[2] + 4, b2); vst1q_s32(sum[3] + 4, b3);
    return;
  }
  for (size_t r = 0; r < rows; ++r) {
    int32x4_t s = none, t = none;
    for (size_t i = 0; i < in; i += 16) {
      const int8_t* at = w + i * kOuts;
      const int8x16_t v = vld1q_s8(x[r] + i);
#define CYIME_STEP(lane) { \
        const int8x16_t a = vld1q_s8(at + 32 * lane), b = vld1q_s8(at + 32 * lane + 16); \
        CYIME_SDOT(s, a, v, lane); CYIME_SDOT(t, b, v, lane); }
      CYIME_STEP(0) CYIME_STEP(1) CYIME_STEP(2) CYIME_STEP(3)
#undef CYIME_STEP
    }
    vst1q_s32(sum[r], s);
    vst1q_s32(sum[r] + 4, t);
  }
}
// SMMLA (ARMv8.6, phones since 2022): two rows by two outputs by eight inputs at once.
#if defined(__clang__)
#define CYIME_MATRIX __attribute__((target("i8mm")))
#else
#define CYIME_MATRIX __attribute__((target("+i8mm")))
#endif
#define CYIME_SMMLA(s, x, w) __asm__("smmla %0.4s, %1.16b, %2.16b" : "+w"(s) : "w"(x), "w"(w))
CYIME_MATRIX void KernelMatrix(const int8_t* w, const int8_t* const* x, size_t rows, size_t in, int32_t (*sum)[kOuts]) {
  const auto pair = [](const int8_t* p, const int8_t* q) { return vcombine_s8(vld1_s8(p), vld1_s8(q)); };
  const auto spread = [](const int32x4_t* s, int32_t* one, int32_t* two) {
    for (int k = 0; k < 4; ++k) { vst1_s32(one + 2 * k, vget_low_s32(s[k])); vst1_s32(two + 2 * k, vget_high_s32(s[k])); }
  };
  int32_t unused[kOuts];
  for (size_t r = 0; r < rows; r += 4) {
    const int8_t *p0 = x[r], *p1 = r + 1 < rows ? x[r + 1] : p0;
    int32x4_t a0 = vdupq_n_s32(0), a1 = a0, a2 = a0, a3 = a0, b0 = a0, b1 = a0, b2 = a0, b3 = a0;
    if (r + 2 < rows) {
      const int8_t *p2 = x[r + 2], *p3 = r + 3 < rows ? x[r + 3] : p2;
      for (size_t i = 0; i < in; i += 8) {
        const int8_t* at = w + i * kOuts;
        const int8x16_t u = pair(p0 + i, p1 + i), v = pair(p2 + i, p3 + i);
        const int8x16_t w0 = vld1q_s8(at), w1 = vld1q_s8(at + 16), w2 = vld1q_s8(at + 32), w3 = vld1q_s8(at + 48);
        CYIME_SMMLA(a0, u, w0); CYIME_SMMLA(a1, u, w1); CYIME_SMMLA(a2, u, w2); CYIME_SMMLA(a3, u, w3);
        CYIME_SMMLA(b0, v, w0); CYIME_SMMLA(b1, v, w1); CYIME_SMMLA(b2, v, w2); CYIME_SMMLA(b3, v, w3);
      }
      const int32x4_t b[4] = {b0, b1, b2, b3};
      spread(b, sum[r + 2], r + 3 < rows ? sum[r + 3] : unused);
    } else {
      for (size_t i = 0; i < in; i += 8) {
        const int8_t* at = w + i * kOuts;
        const int8x16_t u = pair(p0 + i, p1 + i);
        const int8x16_t w0 = vld1q_s8(at), w1 = vld1q_s8(at + 16), w2 = vld1q_s8(at + 32), w3 = vld1q_s8(at + 48);
        CYIME_SMMLA(a0, u, w0); CYIME_SMMLA(a1, u, w1); CYIME_SMMLA(a2, u, w2); CYIME_SMMLA(a3, u, w3);
      }
    }
    const int32x4_t a[4] = {a0, a1, a2, a3};
    spread(a, sum[r], r + 1 < rows ? sum[r + 1] : unused);
  }
}
#if defined(__linux__)
bool HasDot() { return (getauxval(AT_HWCAP) & (1ul << 20)) != 0; }      // HWCAP_ASIMDDP
[[maybe_unused]] bool HasMatrix() { return (getauxval(AT_HWCAP2) & (1ul << 13)) != 0; }  // HWCAP2_I8MM
#elif defined(__APPLE__)
bool HasDot() { return true; }  // every 64-bit Apple processor since 2018 (A12 / M1+)
[[maybe_unused]] bool HasMatrix() {
  int has = 0;
  size_t size = sizeof has;
  return sysctlbyname("hw.optional.arm.FEAT_I8MM", &has, &size, nullptr, 0) == 0 && has != 0;
}
#else
bool HasDot() { return true; }
[[maybe_unused]] bool HasMatrix() { return false; }
#endif
#elif defined(CYIME_X86_64)
#if defined(_MSC_VER) && !defined(__clang__)
#define CYIME_TARGET(what)
#else
#define CYIME_TARGET(what) __attribute__((target(what)))
#endif
// Two sums for each row: the instructions of newer processors take five steps to finish and start two in each.
#define CYIME_ROWS(TARGET, NAME, ONE, ADD) \
  CYIME_TARGET(TARGET) void NAME(const int8_t* w, const int8_t* const* x, size_t rows, size_t in, int32_t (*sum)[kOuts]) { \
    const __m256i ones = _mm256_set1_epi16(1), none = _mm256_setzero_si256(); \
    (void)ones; \
    if (rows == kRows) { \
      __m256i s0 = none, s1 = none, s2 = none, s3 = none, t0 = none, t1 = none, t2 = none, t3 = none; \
      for (size_t i = 0; i < in; i += 8) { \
        const __m256i a = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(w + i * kOuts)); \
        const __m256i b = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(w + i * kOuts + 32)); \
        int32_t f; \
        __m256i v; \
        ONE(s0, a, x[0] + i, ADD) ONE(t0, b, x[0] + i + 4, ADD) ONE(s1, a, x[1] + i, ADD) ONE(t1, b, x[1] + i + 4, ADD) \
        ONE(s2, a, x[2] + i, ADD) ONE(t2, b, x[2] + i + 4, ADD) ONE(s3, a, x[3] + i, ADD) ONE(t3, b, x[3] + i + 4, ADD) \
      } \
      _mm256_storeu_si256(reinterpret_cast<__m256i*>(sum[0]), _mm256_add_epi32(s0, t0)); \
      _mm256_storeu_si256(reinterpret_cast<__m256i*>(sum[1]), _mm256_add_epi32(s1, t1)); \
      _mm256_storeu_si256(reinterpret_cast<__m256i*>(sum[2]), _mm256_add_epi32(s2, t2)); \
      _mm256_storeu_si256(reinterpret_cast<__m256i*>(sum[3]), _mm256_add_epi32(s3, t3)); \
      _mm256_zeroupper(); \
      return; \
    } \
    for (size_t r = 0; r < rows; ++r) { \
      __m256i s = none, t = none; \
      for (size_t i = 0; i < in; i += 8) { \
        int32_t f; \
        __m256i v; \
        const __m256i a = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(w + i * kOuts)); \
        const __m256i b = _mm256_loadu_si256(reinterpret_cast<const __m256i*>(w + i * kOuts + 32)); \
        ONE(s, a, x[r] + i, ADD) ONE(t, b, x[r] + i + 4, ADD) \
      } \
      _mm256_storeu_si256(reinterpret_cast<__m256i*>(sum[r]), _mm256_add_epi32(s, t)); \
    } \
    _mm256_zeroupper(); \
  }
// Unsigned by signed bytes is all there is: the sign of the input goes to the weight, or the input comes shifted.
#define CYIME_SIGNED(s, w, at, ADD) std::memcpy(&f, at, 4); v = _mm256_set1_epi32(f); s = ADD(s, _mm256_abs_epi8(v), _mm256_sign_epi8(w, v));
#define CYIME_SHIFTED(s, w, at, ADD) std::memcpy(&f, at, 4); v = _mm256_set1_epi32(f); s = ADD(s, v, w);
#define CYIME_ADD2(s, u, v) _mm256_add_epi32(s, _mm256_madd_epi16(_mm256_maddubs_epi16(u, v), ones))
CYIME_ROWS("avx2", KernelAvx2, CYIME_SIGNED, CYIME_ADD2)
#undef CYIME_ADD2
#if !defined(__ANDROID__)
CYIME_ROWS("avx2,avx512vnni,avx512vl", KernelVnni, CYIME_SHIFTED, _mm256_dpbusd_epi32)
#if (defined(__clang__) && __clang_major__ >= 12) || (!defined(__clang__) && defined(__GNUC__) && __GNUC__ >= 11) || \
    (defined(_MSC_VER) && _MSC_VER >= 1930)
#define CYIME_AVXVNNI 1
CYIME_ROWS("avx2,avxvnni", KernelAvxVnni, CYIME_SHIFTED, _mm256_dpbusd_avx_epi32)
#endif
#endif
#undef CYIME_SIGNED
#undef CYIME_SHIFTED
#undef CYIME_ROWS

// What the processor and the system can do.
struct Processor {
  bool avx2 = false, avx512vnni = false, avxvnni = false;
  Processor() {
    unsigned r[4] = {};
    if (!Ask(1, 0, r) || (r[2] & (1u << 27)) == 0 || (r[2] & (1u << 28)) == 0) return;  // OSXSAVE, AVX
    const uint64_t kept = Kept();
    if ((kept & 6) != 6 || !Ask(7, 0, r)) return;  // the system keeps the wide registers
    avx2 = (r[1] & (1u << 5)) != 0;
    avx512vnni = avx2 && (kept & 0xE0) == 0xE0 && (r[1] & (1u << 16)) != 0 && (r[1] & (1u << 31)) != 0 && (r[2] & (1u << 11)) != 0;
    const unsigned more = r[0];
    avxvnni = avx2 && more >= 1 && Ask(7, 1, r) && (r[0] & (1u << 4)) != 0;
  }

 private:
#if defined(_MSC_VER) && !defined(__clang__)
  static bool Ask(unsigned leaf, unsigned part, unsigned* r) {
    int v[4];
    __cpuid(v, 0);
    if (static_cast<unsigned>(v[0]) < leaf) return false;
    __cpuidex(v, static_cast<int>(leaf), static_cast<int>(part));
    for (int k = 0; k < 4; ++k) r[k] = static_cast<unsigned>(v[k]);
    return true;
  }
  static uint64_t Kept() { return _xgetbv(0); }
#else
  static bool Ask(unsigned leaf, unsigned part, unsigned* r) { return __get_cpuid_count(leaf, part, &r[0], &r[1], &r[2], &r[3]) != 0; }
  static uint64_t Kept() {
    uint32_t low = 0, high = 0;
    __asm__("xgetbv" : "=a"(low), "=d"(high) : "c"(0));
    return static_cast<uint64_t>(high) << 32 | low;
  }
#endif
};
#endif

// All give the same numbers: whole ones, no rounding.
Kernel BestKernel() {
#if defined(__aarch64__)
#if !defined(CYIME_RERANK_WITHOUT_MATRIX)  // the bench measures older processors this way
  if (HasMatrix()) return {KernelMatrix, 8, false};
#endif
  return {HasDot() ? KernelDot : KernelPlain, 4, false};
#elif defined(CYIME_X86_64)
  static const Processor processor;
#if !defined(__ANDROID__)
  if (processor.avx512vnni) return {KernelVnni, 4, true};
#if defined(CYIME_AVXVNNI)
  if (processor.avxvnni) return {KernelAvxVnni, 4, true};
#endif
#endif
  return {processor.avx2 ? KernelAvx2 : KernelPlain, 4, false};
#else
  return {KernelPlain, 4, false};
#endif
}
const Kernel& TheKernel() { static const Kernel kernel = BestKernel(); return kernel; }

// x86 before AVX2 (older Chromebooks, emulators on old PCs) has only the loop above: ten times slower, 0.15 to 3 seconds a
// key with the 34 MB model (2026-12-22). ONNX Runtime's own kernels do better there.
bool Quick() {
#if defined(CYIME_X86)
  return TheKernel().run != KernelPlain;
#else
  return true;
#endif
}

// A row as whole numbers within 127: x = step * (q - zero). The smallest and the largest number of the row decide, so a
// row that is nearly all on one side (after Gelu) keeps its precision.
struct Scale { float step = 0; int32_t zero = 0; };

Scale Quantize(const float* x, size_t n, int8_t* out) {
  F8 low{}, high{}, odd{};
  for (size_t i = 0; i < n; i += 8) { const F8 v = Eight(x + i); low = Min(low, v); high = Max(high, v); odd += v - v; }
  float a = 0, b = 0;
  for (int k = 0; k < 8; ++k) { a = std::min(a, low[k]); b = std::max(b, high[k]); }
  Scale s;
  if (!(b - a > 0) || !std::isfinite(b - a) || !std::isfinite(Total(odd))) {
    std::memset(out, 0, n);
    // What is no number stays none all the way to the score, and the caller leaves such a score out.
    if (!std::isfinite(b - a) || !std::isfinite(Total(odd))) s.step = std::numeric_limits<float>::quiet_NaN();
    return s;
  }
  s.step = (b - a) / 254.0f;
  const float zero = std::nearbyint(-127.0f - a / s.step);
  s.zero = static_cast<int32_t>(zero);
  // Shifted to be positive, so that cutting the fraction off rounds to the nearest.
  const F8 k = All(1.0f / s.step), shift = All(zero + 127.0f + 0.5f), top = All(254.0f);
  for (size_t i = 0; i < n; i += 8) {
    PutBytes(out + i, Whole(Max(Min(Eight(x + i) * k + shift, top), F8{})) - Same(127));
  }
  return s;
}

// For the kernels that want it so.
void Shift(int8_t* x, size_t n) {
  if (!TheKernel().shifted) return;
  for (size_t i = 0; i < n; i += 8) {
    uint64_t v;
    std::memcpy(&v, x + i, 8);
    v ^= 0x8080808080808080ull;
    std::memcpy(x + i, &v, 8);
  }
}

// ---- Half a byte for each weight. ----
// kShare inputs of an output share a step: weight = step * (half - 8), 0 <= half < 16. In the order the kernels want the
// weights, 32 at a time: the first 16 in the low halves of 16 bytes, the other 16 in the high ones.
constexpr size_t kShare = 32;
constexpr size_t kMostHalved = 4096;  // inputs of a matrix kept so: eight outputs are opened on the stack

// 32 weights from 16 bytes, by the steps of their outputs.
inline void OpenHalves(const uint8_t* from, const int8_t* steps, int8_t* into) {
#if defined(__ARM_NEON) || defined(__aarch64__)
  const uint8x16_t h = vld1q_u8(from);
  const int8x16_t eight = vdupq_n_s8(8);
  vst1q_s8(into, vmulq_s8(vsubq_s8(vreinterpretq_s8_u8(vandq_u8(h, vdupq_n_u8(15))), eight), vld1q_s8(steps)));
  vst1q_s8(into + 16, vmulq_s8(vsubq_s8(vreinterpretq_s8_u8(vshrq_n_u8(h, 4)), eight), vld1q_s8(steps + 16)));
#elif defined(CYIME_X86)
  const __m128i low = _mm_set1_epi8(15), eight = _mm_set1_epi8(8), even = _mm_set1_epi16(255);
  const __m128i h = _mm_loadu_si128(reinterpret_cast<const __m128i*>(from));
  const auto times = [&](const __m128i& halves, const int8_t* by, int8_t* to) {
    const __m128i x = _mm_sub_epi8(halves, eight), s = _mm_loadu_si128(reinterpret_cast<const __m128i*>(by));
    const __m128i a = _mm_mullo_epi16(x, s), b = _mm_mullo_epi16(_mm_srli_epi16(x, 8), _mm_srli_epi16(s, 8));
    _mm_storeu_si128(reinterpret_cast<__m128i*>(to), _mm_or_si128(_mm_and_si128(a, even), _mm_slli_epi16(b, 8)));
  };
  times(_mm_and_si128(h, low), steps, into);
  times(_mm_and_si128(_mm_srli_epi16(h, 4), low), steps + 16, into + 16);
#else
  for (size_t k = 0; k < 16; ++k) {
    into[k] = static_cast<int8_t>(((from[k] & 15) - 8) * steps[k]);
    into[16 + k] = static_cast<int8_t>(((from[k] >> 4) - 8) * steps[16 + k]);
  }
#endif
}

// The steps of eight outputs, each as often as the kernels take weights of an output at a time (4 or 8), by the 16: what
// was just written byte by byte is slow to read back in one piece.
inline void SpreadSteps(const int8_t* steps, size_t group, int8_t* into) {
#if defined(__ARM_NEON) || defined(__aarch64__)
  const int8x8_t s = vld1_s8(steps);
  const int8x8x2_t two = vzip_s8(s, s), a = vzip_s8(two.val[0], two.val[0]), b = vzip_s8(two.val[1], two.val[1]);
  if (group == 4) {
    vst1q_s8(into, vcombine_s8(a.val[0], a.val[1]));
    vst1q_s8(into + 16, vcombine_s8(b.val[0], b.val[1]));
    return;
  }
  const int8x8_t by4[4] = {a.val[0], a.val[1], b.val[0], b.val[1]};  // 00001111 22223333 ...
  for (int k = 0; k < 4; ++k) {
    const int32x2_t w = vreinterpret_s32_s8(by4[k]);
    vst1q_s8(into + 16 * k, vcombine_s8(vreinterpret_s8_s32(vdup_lane_s32(w, 0)), vreinterpret_s8_s32(vdup_lane_s32(w, 1))));
  }
#elif defined(CYIME_X86)
  if (group == 4) {
    const __m128i s = _mm_loadl_epi64(reinterpret_cast<const __m128i*>(steps)), two = _mm_unpacklo_epi8(s, s);
    _mm_storeu_si128(reinterpret_cast<__m128i*>(into), _mm_unpacklo_epi16(two, two));
    _mm_storeu_si128(reinterpret_cast<__m128i*>(into + 16), _mm_unpackhi_epi16(two, two));
    return;
  }
  for (size_t lane = 0; lane < kOuts; ++lane) std::memset(into + lane * group, steps[lane], group);
#else
  for (size_t lane = 0; lane < kOuts; ++lane) std::memset(into + lane * group, steps[lane], group);
#endif
}

// The step for the weights of one output that share it, and their halves: of the smallest step that holds them all and the
// next finer one, which cuts the largest off, the one that is less far off altogether.
int ShareStep(const int8_t* weights, uint8_t* halves) {
  int top = 0;
  for (size_t k = 0; k < kShare; ++k) top = std::max(top, std::abs(static_cast<int>(weights[k])));
  // At most 18: 7 * 19 is no longer a signed byte once opened (127 became -123).
  const int whole = std::min(18, std::max(1, (top + 6) / 7));
  int best = 0, least = std::numeric_limits<int>::max();
  for (int step = whole; step >= std::max(1, whole - 1); --step) {
    uint8_t some[kShare];
    int off = 0;
    const int over = 65536 / (2 * step) + 1;  // n * over >> 16 is n / (2 * step) for the n there are (under 700)
    for (size_t k = 0; k < kShare; ++k) {
      const int w = weights[k];  // rounded to the nearest, halves up
      const int half = std::min(15, std::max(0, 2 * (w + 8 * step) + step) * over >> 16);
      some[k] = static_cast<uint8_t>(half);
      const int far = (half - 8) * step - w;
      off += far * far;
    }
    if (off < least) { least = off; best = step; std::memcpy(halves, some, kShare); }
  }
  return best;
}

// ---- Two threads for one matrix, as ONNX Runtime had. ----
// Both take the next piece until none is left. The helper joins a matrix only while it is open; when the caller runs out
// of pieces and nobody joined, it goes on at once, so it never waits for a thread that has not come to run, only for a
// piece under way. The helper waits a moment for the next matrix before it sleeps: there is one every few hundred
// microseconds while a model runs. The nine-key worker runs at a lower priority than the input thread: the helper takes
// the priority of the one it helps, and where the system does not allow that, the caller works alone.
int Niceness() {
#if defined(__linux__)
  return getpriority(PRIO_PROCESS, 0);  // on Linux: of the calling thread
#else
  return 0;
#endif
}

class Pair {
 public:
  Pair() : nice_(Niceness()), wanted_(nice_.load()), refused_(kNone), helper_([this] { Work(); }) {}
  ~Pair() {
    { std::lock_guard<std::mutex> lock(mutex_); stop_ = true; }
    wake_.notify_one();
    helper_.join();
  }
  // How the caller of the runs that follow runs.
  void For(int niceness) { wanted_.store(niceness, std::memory_order_relaxed); }

  template <class Piece>
  void Run(size_t pieces, const Piece& piece) {
    // Nobody reads these now: the round before is closed or done.
    call_ = [](const void* p, size_t i) { (*static_cast<const Piece*>(p))(i); };
    piece_ = &piece;
    pieces_ = pieces;
    next_.store(0, std::memory_order_relaxed);
    const uint32_t round = ++round_ << 2;
    uint32_t state = round | kOpen;
    state_.store(state, std::memory_order_seq_cst);
    if (asleep_.load(std::memory_order_seq_cst)) {
      { std::lock_guard<std::mutex> lock(mutex_); }
      wake_.notify_one();
    }
    Take();
    if (state_.compare_exchange_strong(state, round | kClosed, std::memory_order_acq_rel)) return;
    while (state_.load(std::memory_order_acquire) != (round | kDone)) std::this_thread::yield();
  }

 private:
  enum : uint32_t { kOpen = 0, kJoined = 1, kClosed = 2, kDone = 3 };
  static constexpr int kNone = 1000;
  void Take() {
    for (size_t i; (i = next_.fetch_add(1, std::memory_order_relaxed)) < pieces_;) call_(piece_, i);
  }
  static bool Open(uint32_t state) { return state != 0 && (state & 3) == kOpen; }
  // Whether the helper runs as the caller does.
  bool Fits() {
    const int wanted = wanted_.load(std::memory_order_relaxed);
#if defined(__linux__)
    if (nice_.load(std::memory_order_relaxed) != wanted && refused_ != wanted) {
      setpriority(PRIO_PROCESS, 0, wanted);
      nice_.store(Niceness(), std::memory_order_relaxed);
      if (nice_.load(std::memory_order_relaxed) > wanted) refused_ = wanted;
    }
#endif
    return nice_.load(std::memory_order_relaxed) <= wanted;
  }
  void Work() {
    while (true) {
      const auto since = std::chrono::steady_clock::now();
      uint32_t state;
      while (!Open(state = state_.load(std::memory_order_acquire)) || !Fits()) {
        if (std::chrono::steady_clock::now() - since < std::chrono::microseconds(150)) { std::this_thread::yield(); continue; }
        std::unique_lock<std::mutex> lock(mutex_);
        asleep_.store(true, std::memory_order_seq_cst);
        // A matrix left alone (Fits) is not waited for again: the next one is.
        const uint32_t left = Open(state) ? state : 0;
        wake_.wait(lock, [&] {
          const uint32_t now = state_.load(std::memory_order_seq_cst);
          return stop_ || (Open(now) && now != left);
        });
        asleep_.store(false, std::memory_order_seq_cst);
        if (stop_) return;
      }
      const uint32_t round = state & ~3u;
      if (!state_.compare_exchange_strong(state, round | kJoined, std::memory_order_acq_rel)) continue;
      Take();
      state_.store(round | kDone, std::memory_order_release);
    }
  }
  void (*call_)(const void*, size_t) = nullptr;
  const void* piece_ = nullptr;
  size_t pieces_ = 0;
  uint32_t round_ = 0;
  std::atomic<size_t> next_{0};
  std::atomic<uint32_t> state_{0};
  std::atomic<bool> asleep_{false};
  std::atomic<int> nice_, wanted_;
  int refused_;
  std::mutex mutex_;
  std::condition_variable wake_;
  bool stop_ = false;
  std::thread helper_;
};

// ---- Just enough of the ONNX file format (protocol buffers). ----
struct Span { const uint8_t* at = nullptr; size_t size = 0; };

// The file while it is read: mapped where that is possible, so it never lies in memory beside the weights made from it.
class MappedFile {
 public:
  explicit MappedFile(const std::filesystem::path& name) {
#if defined(_WIN32)
    std::ifstream in(name, std::ios::binary | std::ios::ate);
    if (!in || in.tellg() <= 0) return;
    copy_.resize(static_cast<size_t>(in.tellg()));
    in.seekg(0);
    if (in.read(reinterpret_cast<char*>(copy_.data()), static_cast<std::streamsize>(copy_.size()))) bytes_ = {copy_.data(), copy_.size()};
#else
    const int fd = open(name.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return;
    struct stat st {};
    if (fstat(fd, &st) == 0 && st.st_size > 0 && st.st_size < (off_t{1} << 30)) {
      void* at = mmap(nullptr, static_cast<size_t>(st.st_size), PROT_READ, MAP_PRIVATE, fd, 0);
      if (at != MAP_FAILED) bytes_ = {static_cast<const uint8_t*>(at), static_cast<size_t>(st.st_size)};
    }
    close(fd);
#endif
  }
  ~MappedFile() {
#if !defined(_WIN32)
    if (bytes_.at) munmap(const_cast<uint8_t*>(bytes_.at), bytes_.size);
#endif
  }
  MappedFile(const MappedFile&) = delete;
  MappedFile& operator=(const MappedFile&) = delete;
  Span bytes() const { return bytes_; }

 private:
  Span bytes_;
#if defined(_WIN32)
  std::vector<uint8_t> copy_;
#endif
};

class Fields {
 public:
  explicit Fields(Span s) : at_(s.at), end_(s.at + s.size) {}
  // The next field: its number, and its bytes or its number value. False at the end and for what is no message.
  bool Next() {
    if (at_ >= end_) return false;
    uint64_t tag = 0;
    if (!Varint(&tag)) return false;
    number = static_cast<uint32_t>(tag >> 3);
    bytes = Span();
    value = 0;
    kind = tag & 7;
    if (kind == 0) return Varint(&value);
    uint64_t size = kind == 1 ? 8 : 4;
    if (kind == 2 ? !Varint(&size) : (kind != 1 && kind != 5)) return Fail();
    if (size > static_cast<uint64_t>(end_ - at_)) return Fail();
    bytes = {at_, static_cast<size_t>(size)};
    at_ += size;
    return true;
  }
  bool bad() const { return bad_; }
  bool Varint(uint64_t* out) {
    *out = 0;
    for (int shift = 0; shift < 64 && at_ < end_; shift += 7) {
      const uint8_t b = *at_++;
      *out |= static_cast<uint64_t>(b & 0x7F) << shift;
      if (b < 0x80) return true;
    }
    return Fail();
  }
  bool more() const { return at_ < end_; }
  uint32_t number = 0;
  uint64_t kind = 0, value = 0;
  Span bytes;

 private:
  bool Fail() { bad_ = true; at_ = end_; return false; }
  const uint8_t *at_, *end_;
  bool bad_ = false;
};

struct Tensor {
  std::vector<uint64_t> dims;
  uint64_t kind = 0;
  Span raw;                    // raw_data or packed floats
  std::vector<uint64_t> ints;  // int32_data
  size_t count() const { size_t n = 1; for (auto d : dims) n *= static_cast<size_t>(d); return n; }
};

// A table in the file: a number is its byte less the zero point, times the scale.
struct ByteTable {
  const uint8_t* at = nullptr;
  bool is_signed = false;
  int zero = 0;
  float scale = 0;
  int operator[](size_t i) const { return (is_signed ? static_cast<int8_t>(at[i]) : static_cast<int>(at[i])) - zero; }
};

std::string Text(Span s) { return std::string(reinterpret_cast<const char*>(s.at), s.size); }

class Weights {
 public:
  bool Read(Span file) {
    Fields model(file);
    while (model.Next())
      if (model.number == 7 && model.kind == 2 && !Graph(model.bytes)) return false;
    return !model.bad() && !tensors_.empty();
  }
  bool usual_norms() const { return usual_norms_; }
  std::vector<uint64_t> Input(const char* name) const {
    const auto it = inputs_.find(name);
    return it == inputs_.end() ? std::vector<uint64_t>() : it->second;
  }
  size_t Operations(const char* name) const { const auto it = operations_.find(name); return it == operations_.end() ? 0 : it->second; }
  const Tensor* Get(const std::string& name) const { const auto it = tensors_.find(name); return it == tensors_.end() ? nullptr : &it->second; }
  // The weights the network multiplies by, in the order it does (a file lists its operations in the order they run), without
  // their ending.
  std::string Matrix(size_t which) const {
    static const std::string end = "_quantized";
    if (which >= matrices_.size() || matrices_[which].size() <= end.size()) return std::string();
    const std::string& name = matrices_[which];
    return name.compare(name.size() - end.size(), end.size(), end) ? std::string() : name.substr(0, name.size() - end.size());
  }
  bool Floats(const std::string& name, size_t want, std::vector<float>* out) const {
    const Tensor* t = Get(name);
    if (!t || t->kind != 1 || t->count() != want || t->raw.size != want * 4) return false;
    out->resize(want);
    std::memcpy(out->data(), t->raw.at, want * 4);
    return std::all_of(out->begin(), out->end(), [](float v) { return std::isfinite(v); });
  }
  // One int8 or uint8 table with one scale.
  bool Table(const std::string& name, size_t rows, size_t columns, ByteTable* out) const {
    const Tensor *t = Get(name + "_quantized"), *zero = Get(name + "_zero_point");
    std::vector<float> s;
    if (!t || !zero || (t->kind != 2 && t->kind != 3) || zero->kind != t->kind || zero->count() != 1 || t->dims.size() != 2 ||
        t->dims[0] != rows || t->dims[1] != columns || t->raw.size != rows * columns || !Floats(name + "_scale", 1, &s) || !(s[0] > 0))
      return false;
    const int byte = zero->raw.size == 1 ? zero->raw.at[0] : zero->ints.size() == 1 ? static_cast<int>(zero->ints[0] & 0xFF) : -1;
    if (byte < 0) return false;
    out->at = t->raw.at;
    out->is_signed = t->kind == 3;
    out->zero = out->is_signed ? static_cast<int8_t>(byte) : byte;
    out->scale = s[0];
    return true;
  }

 private:
  bool Graph(Span graph) {
    Fields f(graph);
    while (f.Next()) {
      if (f.kind != 2) continue;
      if (f.number == 1) {
        Fields node(f.bytes);
        std::string operation;
        std::vector<std::string> taken;
        float epsilon = 1e-5f;
        uint64_t axis = ~uint64_t{0};  // -1
        while (node.Next()) {
          if (node.number == 4 && node.kind == 2) operation = Text(node.bytes);
          if (node.number == 1 && node.kind == 2) taken.push_back(Text(node.bytes));
          if (node.number != 5 || node.kind != 2) continue;
          Fields field(node.bytes);
          std::string name;
          Span number;
          uint64_t whole = 0;
          while (field.Next()) {
            if (field.number == 1 && field.kind == 2) name = Text(field.bytes);
            else if (field.number == 2 && field.kind == 5) number = field.bytes;
            else if (field.number == 3 && field.kind == 0) whole = field.value;
          }
          if (field.bad()) return false;
          if (name == "epsilon" && number.size == 4) std::memcpy(&epsilon, number.at, 4);
          if (name == "axis") axis = whole;
        }
        if (node.bad()) return false;
        ++operations_[operation];
        if (operation == "MatMulInteger") matrices_.push_back(taken.size() > 1 ? taken[1] : std::string());
        if (operation == "LayerNormalization" && (std::fabs(epsilon - 1e-5f) > 1e-9f || axis != ~uint64_t{0})) usual_norms_ = false;
      } else if (f.number == 11) {  // an input: its name and its shape, 0 where the shape is open
        std::string name;
        std::vector<uint64_t> shape;
        const auto inside = [](Span in, uint32_t number, const auto& each) {
          Fields field(in);
          while (field.Next()) if (field.number == number && field.kind == 2) each(field.bytes);
          return !field.bad();
        };
        bool good = inside(f.bytes, 1, [&](Span s) { name = Text(s); });
        good = good && inside(f.bytes, 2, [&](Span type) {
          good = good && inside(type, 1, [&](Span tensor) {
            good = good && inside(tensor, 2, [&](Span dims) {
              good = good && inside(dims, 1, [&](Span dim) {
                Fields field(dim);
                uint64_t value = 0;
                while (field.Next()) if (field.number == 1 && field.kind == 0) value = field.value;
                shape.push_back(value);
              });
            });
          });
        });
        if (!good) return false;
        inputs_[name] = shape;
      } else if (f.number == 5) {
        Tensor t;
        std::string name;
        Fields field(f.bytes);
        while (field.Next()) {
          if (field.number == 1 || field.number == 5) {
            auto& into = field.number == 1 ? t.dims : t.ints;
            if (field.kind == 0) { into.push_back(field.value); continue; }
            Fields packed(field.bytes);
            uint64_t v = 0;
            while (packed.more()) { if (!packed.Varint(&v)) return false; into.push_back(v); }
          } else if (field.number == 2 && field.kind == 0) {
            t.kind = field.value;
          } else if ((field.number == 9 || field.number == 4) && field.kind == 2) {
            t.raw = field.bytes;
          } else if (field.number == 8 && field.kind == 2) {
            name = Text(field.bytes);
          }
        }
        if (field.bad() || t.dims.size() > 4) return false;
        for (auto d : t.dims) if (d > (1u << 20)) return false;
        tensors_[name] = std::move(t);
      }
    }
    return !f.bad();
  }
  std::unordered_map<std::string, Tensor> tensors_;
  std::unordered_map<std::string, size_t> operations_;
  std::vector<std::string> matrices_;
  std::unordered_map<std::string, std::vector<uint64_t>> inputs_;
  bool usual_norms_ = true;
};

}  // namespace

struct T9RerankModel::Matrix {
  size_t in = 0, out = 0;
  float scale = 0;
  std::vector<int8_t> weight;  // as the kernels want them; empty when they are kept in half the room:
  std::vector<uint8_t> halves;
  std::vector<int8_t> steps;   // of each kShare inputs, eight outputs together
  std::vector<float> sum;      // of the weights of each output, for the zero point of the input
  std::vector<float> bias;

  // From a table input x output.
  // False when a weight does not fit the kernels (uint8 tables far off the middle).
  bool Pack(const ByteTable& w, size_t inputs, size_t outputs, bool half) {
    in = inputs; out = outputs; scale = w.scale;
    std::vector<int32_t> sums(out, 0);
    const size_t group = TheKernel().group;
    // The files have int8 without a zero point, which copies as it is; anything else goes number by number first.
    std::vector<int8_t> plain;
    const int8_t* from = reinterpret_cast<const int8_t*>(w.at);
    if (!w.is_signed || w.zero != 0 || std::find(from, from + in * out, static_cast<int8_t>(-128)) != from + in * out) {
      plain.resize(in * out);
      for (size_t i = 0; i < plain.size(); ++i) {
        if (w[i] > 127 || w[i] < -128) return false;
        plain[i] = static_cast<int8_t>(std::max(-127, w[i]));  // -128 is one step off
      }
      from = plain.data();
    }
    if (half) {
      Halve(from, group, &sums);
    } else {
      weight.resize(in * out);
      // A cache line of outputs at a time: the table lies the other way round in the file, and going through it output by
      // output took several times as long.
      constexpr size_t kLine = 64;
      for (size_t line = 0; line < out; line += kLine)
        for (size_t i = 0; i < in; i += group)
          for (size_t block = line; block < std::min(out, line + kLine); block += kOuts) {
            int8_t* into = &weight[block * in + i * kOuts];
            for (size_t k = 0; k < group; ++k)
              for (size_t o = 0; o < kOuts; ++o) into[o * group + k] = from[(i + k) * out + block + o];
          }
      for (size_t i = 0; i < in; ++i)
        for (size_t o = 0; o < out; ++o) sums[o] += from[i * out + o];
    }
    sum.assign(sums.begin(), sums.end());
    if (bias.empty()) bias.assign(out, 0.0f);
    return true;
  }

  // Straight from the table (`from`: input x output), a cache line of outputs and kShare inputs at a time: the weights never
  // lie in memory whole, which the allocator would keep for itself.
  void Halve(const int8_t* from, size_t group, std::vector<int32_t>* sums) {
    halves.assign(in * out / 2, 0);
    steps.resize(in / kShare * out);
    constexpr size_t kLine = 64;
    for (size_t i = 0; i < in; i += kShare)
      for (size_t line = 0; line < out; line += kLine) {
        int8_t mine[kLine][kShare];
        const size_t some = std::min(kLine, out - line);
        for (size_t k = 0; k < kShare; ++k)
          for (size_t o = 0; o < some; ++o) mine[o][k] = from[(i + k) * out + line + o];
        for (size_t o = 0; o < some; ++o) {
          const size_t block = (line + o) / kOuts * kOuts, lane = o % kOuts, begin = block * in + i * kOuts;
          uint8_t cut[kShare];
          const int step = ShareStep(mine[o], cut);
          steps[begin / kShare + lane] = static_cast<int8_t>(step);
          uint8_t* into = &halves[begin / 2];
          for (size_t k = 0; k < kShare; ++k) {
            const size_t at = k / group * group * kOuts + lane * group + k % group;
            into[at / 32 * 16 + at % 16] |= static_cast<uint8_t>(at % 32 < 16 ? cut[k] : cut[k] << 4);
            (*sums)[line + o] += (cut[k] - 8) * step;
          }
        }
      }
  }

  // The weights of the eight outputs from `o` on, as the kernels want them; in `room` (in * kOuts) when they are halved.
  const int8_t* Weights(size_t o, int8_t* room) const {
    if (halves.empty()) return &weight[o * in];
    const size_t group = TheKernel().group;
    for (size_t i = 0; i < in; i += kShare) {
      int8_t step[kOuts * 8];
      SpreadSteps(&steps[(o * in + i * kOuts) / kShare], group, step);
      const uint8_t* from = &halves[(o * in + i * kOuts) / 2];
      for (size_t k = 0; k < kShare * kOuts; k += 32) OpenHalves(from + k / 2, step + k % (kOuts * group), room + i * kOuts + k);
    }
    return room;
  }

  // `x`: rows as Quantize and Shift leave them. use(output, row, numbers): eight outputs of a row at a time. Pieces of kPiece outputs, by both hands when it is
  // worth it; the outputs of one piece come in order.
  static constexpr size_t kPiece = 64;
  template <class Use>
  void Times(const std::vector<int8_t>& x, const std::vector<Scale>& scales, size_t rows, Pair* pair, const Use& use) const {
    const Kernel& kernel = TheKernel();
    const auto piece = [&](size_t p) {
      int32_t sums[kRows][kOuts];
      const int8_t* at[kRows];
      int8_t room[kMostHalved * kOuts];
      for (size_t o = p * kPiece; o < std::min(out, (p + 1) * kPiece); o += kOuts) {
        const F8 totals = Eight(&sum[o]), biases = Eight(&bias[o]);
        const I8 shift = kernel.shifted ? Whole(totals) << 7 : Same(0);
        const int8_t* weights = Weights(o, room);
        for (size_t r = 0; r < rows; r += kRows) {
          const size_t some = std::min(kRows, rows - r);
          for (size_t k = 0; k < some; ++k) at[k] = &x[(r + k) * in];
          kernel.run(weights, at, some, in, sums);
          for (size_t k = 0; k < some; ++k) {
            const Scale& q = scales[r + k];
            use(o, r + k, (Real(EightWhole(sums[k]) - shift) - totals * All(static_cast<float>(q.zero))) * All(q.step * scale) + biases);
          }
        }
      }
    };
    const size_t pieces = (out + kPiece - 1) / kPiece;
    if (pair && rows * in * out > (size_t{1} << 20)) pair->Run(pieces, piece);
    else for (size_t p = 0; p < pieces; ++p) piece(p);
  }
};

struct T9RerankModel::Layer {
  std::vector<float> gain1, bias1, gain2, bias2;
  Matrix look, join, up, down;  // query, key and value; what the heads found; the two of the feed-forward part
};

// The characters read, each after the one it follows. Later ones may share a beginning.
struct T9RerankModel::Tree {
  std::unique_ptr<Pair> pair;
  bool alone = false;  // no thread was to be had: not asked for again
  struct Node {
    int32_t parent = -1, token = 0, place = 0;
    bool wanted = false, weighed = false;
    float top = 0, whole = 0;  // the log of the sum over the vocabulary
    Scale scale;
  };
  std::vector<Node> nodes;
  std::map<std::pair<int32_t, int32_t>, int32_t> after;  // (node, character read next) -> node
  std::vector<float> seen;                              // node, layer: key, value
  std::vector<int8_t> end;                              // node: what the chances of the next character are made from

  int32_t Add(int32_t parent, int32_t token, int32_t place) {
    const auto known = after.emplace(std::make_pair(parent, token), static_cast<int32_t>(nodes.size()));
    if (known.second) {
      Node n;
      n.parent = parent; n.token = token; n.place = place;
      nodes.push_back(n);
    }
    nodes[static_cast<size_t>(known.first->second)].wanted = true;
    return known.first->second;
  }
};

T9RerankModel::T9RerankModel() : tree_(new Tree) {}
T9RerankModel::~T9RerankModel() = default;
void T9RerankModel::Forget() {
  // Without a throw: Score calls this to leave nothing half read behind.
  tree_->nodes.clear();
  tree_->after.clear();
  std::vector<float>().swap(tree_->seen);
  std::vector<int8_t>().swap(tree_->end);
}

void T9RerankModel::Remember(size_t characters) {
  kept_ = characters;
  if (tree_->nodes.size() > std::max(kKept, kept_)) Forget();
}

std::unique_ptr<T9RerankModel> T9RerankModel::Load(const std::filesystem::path& onnx_file, bool half) {
  if (!Quick()) return nullptr;
  const MappedFile file(onnx_file);
  if (!file.bytes().size) return nullptr;
  Weights w;
  if (!w.Read(file.bytes())) return nullptr;
  std::unique_ptr<T9RerankModel> m(new T9RerankModel);
  const Tensor *embedding = w.Get("lm.emb.weight_quantized"), *places = w.Get("lm.pos.weight_quantized");
  if (!embedding || !places || embedding->dims.size() != 2 || places->dims.size() != 2) return nullptr;
  m->vocabulary_ = static_cast<size_t>(embedding->dims[0]);
  m->width_ = static_cast<size_t>(embedding->dims[1]);
  m->places_ = static_cast<size_t>(places->dims[0]);
  const size_t d = m->width_;
  if (d < kHeadWidth || d % kHeadWidth || d > 2048 || m->vocabulary_ < 8 || m->vocabulary_ % kOuts || m->places_ < 2) return nullptr;
  size_t layers = 0;
  while (w.Get("lm.blocks." + std::to_string(layers) + ".ln1.weight")) ++layers;
  // Every operation of the network accounted for: another activation, norm or shape is not this network.
  if (layers < 1 || layers > 48 || w.Operations("LayerNormalization") != 2 * layers + 1 || w.Operations("Erf") != layers ||
      w.Operations("Softmax") != layers || w.Operations("LogSoftmax") != 1 || w.Operations("MatMulInteger") != 4 * layers + 1 ||
      w.Operations("MatMul") != 2 * layers || w.Operations("Tanh") || w.Operations("Relu") || w.Operations("Sigmoid") ||
      !w.usual_norms() || w.Operations("Gemm") || w.Operations("Sub") || w.Operations("Cos") || w.Operations("Sin"))
    return nullptr;
  // How many heads there are only shows in what the network takes in: past_k is layers x heads x characters x width.
  const auto past = w.Input("past_k");
  if (past.size() != 4 || past[0] != layers || past[1] != d / kHeadWidth || past[3] != kHeadWidth) return nullptr;
  ByteTable table;
  if (!w.Table("lm.pos.weight", m->places_, d, &table)) return nullptr;
  m->place_.reserve(m->places_ * d);
  for (size_t i = 0; i < m->places_ * d; ++i) m->place_.push_back(static_cast<float>(table[i]) * table.scale);
  // An embedding is read a row at a time. uint8 less its zero point may pass 127: such a row is kept with a coarser scale.
  if (!w.Table("lm.emb.weight", m->vocabulary_, d, &table)) return nullptr;
  m->embedding_.resize(m->vocabulary_ * d);
  m->embedding_scale_.resize(m->vocabulary_);
  for (size_t t = 0; t < m->vocabulary_; ++t) {
    int top = 1;
    for (size_t k = 0; k < d; ++k) top = std::max(top, std::abs(table[t * d + k]));
    m->embedding_scale_[t] = table.scale;
    if (top <= 127) {
      for (size_t k = 0; k < d; ++k) m->embedding_[t * d + k] = static_cast<int8_t>(table[t * d + k]);
      continue;
    }
    const float step = static_cast<float>(top) / 127.0f;
    m->embedding_scale_[t] = step * table.scale;
    for (size_t k = 0; k < d; ++k)
      m->embedding_[t * d + k] = static_cast<int8_t>(std::nearbyint(static_cast<float>(table[t * d + k]) / step));
  }
  const auto matrix = [&](const std::string& name, size_t in, size_t out, const std::string& bias, Matrix* into) {
    if (in % 16 || out % kOuts || !w.Table(name, in, out, &table)) return false;
    if (!bias.empty() && !w.Floats(bias, out, &into->bias)) return false;
    return into->Pack(table, in, out, half && in % kShare == 0 && in <= kMostHalved);
  };
  // Some exporters name the matrices after the layers (lm.blocks.0.qkv.weight), others number them (onnx::MatMul_940, t9_rerank-
  // r6-pt1, 2026-12-23: not read here until then, and ONNX Runtime took its place). By their order in the network they are the
  // same: four in a layer, then the head. Their shapes and biases are checked below either way.
  for (size_t i = 0; i < layers; ++i) {
    const std::string p = "lm.blocks." + std::to_string(i) + ".";
    const auto named = [&](const char* name, size_t which) {
      return w.Get(p + name + "_quantized") ? p + name : w.Matrix(4 * i + which);
    };
    m->layers_.emplace_back();
    Layer& l = m->layers_.back();
    if (!w.Floats(p + "ln1.weight", d, &l.gain1) || !w.Floats(p + "ln1.bias", d, &l.bias1) ||
        !w.Floats(p + "ln2.weight", d, &l.gain2) || !w.Floats(p + "ln2.bias", d, &l.bias2) ||
        !matrix(named("qkv.weight", 0), d, 3 * d, p + "qkv.bias", &l.look) || !matrix(named("proj.weight", 1), d, d, p + "proj.bias", &l.join) ||
        !matrix(named("ff.0.weight", 2), d, 4 * d, p + "ff.0.bias", &l.up) || !matrix(named("ff.2.weight", 3), 4 * d, d, p + "ff.2.bias", &l.down))
      return nullptr;
  }
  m->head_.reset(new Matrix);
  const std::string head = w.Matrix(4 * layers);
  if (head.empty() || !w.Floats("lm.ln.weight", d, &m->last_gain_) || !w.Floats("lm.ln.bias", d, &m->last_bias_) ||
      !matrix(head, d, m->vocabulary_, "", m->head_.get()))
    return nullptr;
  return m;
}

// Reads the nodes from `from` on, all of one layer before the next: a matrix is fetched from memory once for all of them.
bool T9RerankModel::Read(size_t from, const std::function<bool()>& stop) {
  Tree& t = *tree_;
  const size_t d = width_, block = layers_.size() * 2 * d, n = t.nodes.size() - from;
  if (!n) return true;
#if !defined(CYIME_RERANK_ONE_THREAD)
  if (!t.pair && !t.alone && std::thread::hardware_concurrency() > 1) {
    try {
      t.pair.reset(new Pair);
    } catch (const std::system_error&) {
      t.alone = true;
    }
  }
  if (t.pair) t.pair->For(Niceness());
#endif
  t.seen.resize(t.nodes.size() * block);
  t.end.resize(t.nodes.size() * d);
  std::vector<float> state(n * d), a(n * 4 * d), look(n * 3 * d);
  std::vector<int8_t> whole(n * 4 * d);
  std::vector<Scale> scales(n);
  std::vector<float> weight(places_);
  std::vector<const float*> back(places_);
  for (size_t i = 0; i < n; ++i) {
    const auto& node = t.nodes[from + i];
    const size_t token = static_cast<size_t>(node.token);
    const float scale = embedding_scale_[token];
    const float* place = &place_[static_cast<size_t>(node.place) * d];
    for (size_t k = 0; k < d; ++k) state[i * d + k] = scale * static_cast<float>(embedding_[token * d + k]) + place[k];
  }
  const auto times = [&](const Matrix& m, const std::vector<float>& x, auto use) {
    for (size_t i = 0; i < n; ++i) scales[i] = Quantize(&x[i * m.in], m.in, &whole[i * m.in]);
    Shift(whole.data(), n * m.in);
    m.Times(whole, scales, n, t.pair.get(), use);
  };
  const auto add = [&](size_t o, size_t i, const F8& v) { Put(&state[i * d + o], Eight(&state[i * d + o]) + v); };
  for (size_t layer = 0; layer < layers_.size(); ++layer) {
    if (stop && stop()) return false;
    const Layer& l = layers_[layer];
    for (size_t i = 0; i < n; ++i) Normalize(&state[i * d], l.gain1, l.bias1, &a[i * d]);
    times(l.look, a, [&](size_t o, size_t i, const F8& v) { Put(&look[i * 3 * d + o], v); });
    for (size_t i = 0; i < n; ++i) std::memcpy(&t.seen[(from + i) * block + layer * 2 * d], &look[i * 3 * d + d], 2 * d * sizeof(float));
    for (size_t i = 0; i < n; ++i) {
      size_t count = 0;
      for (int32_t at = static_cast<int32_t>(from + i); at >= 0 && count < back.size(); at = t.nodes[static_cast<size_t>(at)].parent)
        back[count++] = &t.seen[static_cast<size_t>(at) * block + layer * 2 * d];
      const float* ask = &look[i * 3 * d];
      for (size_t h = 0; h < d; h += kHeadWidth) {
        float top = -std::numeric_limits<float>::infinity(), sum = 0;
        for (size_t j = 0; j < count; ++j) top = std::max(top, weight[j] = Dot(ask + h, back[j] + h, kHeadWidth) * 0.125f);
        for (size_t j = 0; j < count; ++j) sum += weight[j] = std::exp(weight[j] - top);
        F8 found[kHeadWidth / 8] = {};
        for (size_t j = 0; j < count; ++j) {
          const F8 share = All(weight[j] / sum);
          for (size_t k = 0; k < kHeadWidth / 8; ++k) found[k] += share * Eight(back[j] + d + h + k * 8);
        }
        std::memcpy(&a[i * d + h], found, sizeof found);
      }
    }
    times(l.join, a, add);
    for (size_t i = 0; i < n; ++i) Normalize(&state[i * d], l.gain2, l.bias2, &a[i * d]);
    times(l.up, a, [&](size_t o, size_t i, const F8& v) { Put(&a[i * 4 * d + o], v); });
    Gelu(a.data(), n * 4 * d);
    times(l.down, a, add);
  }
  for (size_t i = 0; i < n; ++i) {
    Normalize(&state[i * d], last_gain_, last_bias_, a.data());
    t.nodes[from + i].scale = Quantize(a.data(), d, &t.end[(from + i) * d]);
  }
  return true;
}

// The sum over everything that could follow each of these characters, as a logarithm.
void T9RerankModel::Weigh(const std::vector<int32_t>& nodes) {
  Tree& t = *tree_;
  const size_t d = width_, n = nodes.size();
  if (!n) return;
  std::vector<int8_t> x(n * d);
  std::vector<Scale> scales(n);
  // One share for each piece of the vocabulary and row, added up in order: the same sum whichever thread did which piece.
  struct Share { float top = -std::numeric_limits<float>::infinity(); F8 sum{}; };
  const size_t pieces = (vocabulary_ + Matrix::kPiece - 1) / Matrix::kPiece;
  std::vector<Share> shares(pieces * n);
  for (size_t i = 0; i < n; ++i) {
    std::memcpy(&x[i * d], &t.end[static_cast<size_t>(nodes[i]) * d], d);
    scales[i] = t.nodes[static_cast<size_t>(nodes[i])].scale;
  }
  Shift(x.data(), x.size());
  const auto join = [](Share* into, float high, const F8& sum) {
    if (high > into->top) {
      into->sum = std::isfinite(into->top) ? into->sum * All(std::exp(into->top - high)) + sum : sum;
      into->top = high;
    } else {
      into->sum += std::isfinite(high) ? sum * All(std::exp(high - into->top)) : F8{};
    }
  };
  head_->Times(x, scales, n, t.pair.get(), [&](size_t o, size_t i, const F8& v) {
    Share& share = shares[o / Matrix::kPiece * n + i];
    const float high = Highest(v);
    if (high > share.top) join(&share, high, F8{});
    share.sum += Exp(v - All(share.top));
  });
  for (size_t i = 0; i < n; ++i) {
    Share all;
    for (size_t p = 0; p < pieces; ++p) join(&all, shares[p * n + i].top, shares[p * n + i].sum);
    auto& node = t.nodes[static_cast<size_t>(nodes[i])];
    node.top = all.top;
    node.whole = std::log(Total(all.sum));
    node.weighed = true;
  }
}

std::vector<double> T9RerankModel::Score(const std::vector<int32_t>& context, const std::vector<std::vector<int32_t>>& texts,
                                         const std::function<bool()>& stop) {
  try {
    return ReadAndWeigh(context, texts, stop);
  } catch (...) {  // out of memory: characters noted but not read must not count as read the next time
    Forget();
    throw;
  }
}

std::vector<double> T9RerankModel::ReadAndWeigh(const std::vector<int32_t>& context, const std::vector<std::vector<int32_t>>& texts,
                                                const std::function<bool()>& stop) {
  std::vector<double> result(texts.size(), std::numeric_limits<double>::quiet_NaN());
  const auto good = [&](int32_t token) { return token >= 0 && static_cast<size_t>(token) < vocabulary_; };
  if (!std::all_of(context.begin(), context.end(), good)) return result;
  last_read_ = 0;
  if (tree_->nodes.size() > std::max(kKept, kept_)) Forget();
  std::vector<std::vector<int32_t>> way(texts.size());
  const auto lay = [&]() -> size_t {  // the nodes these texts need; from which on they are new
    const size_t old = tree_->nodes.size();
    int32_t at = tree_->Add(-1, kStart, 0), place = 1;
    for (int32_t token : context) at = tree_->Add(at, token, place++);
    for (size_t i = 0; i < texts.size(); ++i) {
      way[i].clear();
      if (texts[i].empty() || context.size() + texts[i].size() > places_ || !std::all_of(texts[i].begin(), texts[i].end(), good)) continue;
      int32_t node = at, next = place;
      for (size_t k = 0; k < texts[i].size(); ++k) {
        way[i].push_back(node);
        if (k + 1 < texts[i].size()) node = tree_->Add(node, texts[i][k], next++);
      }
    }
    return old;
  };
  if (context.size() + 1 >= places_) return result;
  size_t from = lay();
  if (from && tree_->nodes.size() > std::max(kKept, kept_)) {  // no room for what is remembered beside what is asked
    Forget();
    from = lay();
  }
  last_read_ = tree_->nodes.size() - from;
  // Stopped: the new characters are noted but not read (or half), so all of it goes, as after a throw.
  if (!Read(from, stop) || (stop && stop())) {
    Forget();
    return result;
  }
  std::vector<int32_t> open;
  for (const auto& nodes : way)
    for (int32_t node : nodes)
      if (!tree_->nodes[static_cast<size_t>(node)].weighed) { tree_->nodes[static_cast<size_t>(node)].weighed = true; open.push_back(node); }
  Weigh(open);
  // The character that did follow: one row of the head.
  std::map<std::pair<int32_t, int32_t>, double> known;
  const size_t d = width_;
  std::vector<int8_t> room(head_->halves.empty() ? 0 : d * kOuts);
  for (size_t i = 0; i < texts.size(); ++i) {
    if (way[i].empty()) continue;
    double total = 0;
    for (size_t k = 0; k < way[i].size(); ++k) {
      const auto found = known.emplace(std::make_pair(way[i][k], texts[i][k]), 0.0);
      if (found.second) {
        const auto& node = tree_->nodes[static_cast<size_t>(way[i][k])];
        const size_t token = static_cast<size_t>(texts[i][k]), o = token / kOuts * kOuts, lane = token % kOuts;
        const int8_t* x = &tree_->end[static_cast<size_t>(way[i][k]) * d];
        const int8_t* w = head_->Weights(o, room.data());
        int32_t sum = 0;
        const size_t group = TheKernel().group;
        for (size_t j = 0; j < d; j += group)
          for (size_t q = 0; q < group; ++q) sum += static_cast<int32_t>(w[j * kOuts + lane * group + q]) * x[j + q];
        const float logit = (static_cast<float>(sum) - head_->sum[token] * static_cast<float>(node.scale.zero)) * (node.scale.step * head_->scale);
        found.first->second = static_cast<double>(logit - node.top) - static_cast<double>(node.whole);
      }
      total += found.first->second;
    }
    result[i] = total;
  }
  if (tree_->nodes.size() > std::max(kKept, kept_)) Forget();
  return result;
}

#else   // other compilers: ONNX Runtime does it
struct T9RerankModel::Matrix {};
struct T9RerankModel::Layer {};
struct T9RerankModel::Tree {};
T9RerankModel::T9RerankModel() = default;
T9RerankModel::~T9RerankModel() = default;
std::unique_ptr<T9RerankModel> T9RerankModel::Load(const std::filesystem::path&, bool) { return nullptr; }
std::vector<double> T9RerankModel::Score(const std::vector<int32_t>&, const std::vector<std::vector<int32_t>>& texts,
                                         const std::function<bool()>&) {
  return std::vector<double>(texts.size(), std::numeric_limits<double>::quiet_NaN());
}
void T9RerankModel::Forget() {}
void T9RerankModel::Remember(size_t) {}
bool T9RerankModel::Read(size_t, const std::function<bool()>&) { return true; }
void T9RerankModel::Weigh(const std::vector<int32_t>&) {}
#endif

}  // namespace cyime
