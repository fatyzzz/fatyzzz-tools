// Portable replacement for the three Accelerate calls fbeats.h makes (vDSP real FFT, vDSP_conv), used on every
// platform but macOS (and on macOS with -DFB_PORTABLE, to compare the two offline). Same conventions as fbeats.h's
// rfft/irfft: true DFT in re/im[0..N/2], inverse returns N*x. Tables are shared and read-only after
// global_init(); the scratch is the caller's (State::sre/sim), so workers on different threads do not meet.
#pragma once
#include <cmath>
#include <cstdint>
#include <cstring>

namespace fbfft {
constexpr int LGMAX = 13, NMAX = 1 << LGMAX;
// g_tw[len/2 + j] = e^(-2 pi i j / len) for every power of two len <= NMAX/2 (the stages of the half-size complex
// FFT); g_rw[lg][k] = e^(-2 pi i k / 2^lg), k < 2^(lg-1) (the real <-> half-size complex step)
static float g_twr[NMAX / 2], g_twi[NMAX / 2];
static float *g_rwr[LGMAX + 1], *g_rwi[LGMAX + 1];
static uint16_t *g_rev[LGMAX + 1];  // bit reversal for the complex FFT of 2^(lg-1) points
static bool g_ready;

static inline void init() {
    if (g_ready) return;
    const double PI2 = 6.283185307179586476925286766559;
    for (int len = 2; len <= NMAX / 2; len <<= 1)
        for (int j = 0; j < len / 2; ++j) g_twr[len / 2 + j] = float(std::cos(PI2 * j / len)), g_twi[len / 2 + j] = float(-std::sin(PI2 * j / len));
    for (int lg = 2; lg <= LGMAX; ++lg) {
        const int n = 1 << lg, h = n / 2;
        g_rwr[lg] = new float[h], g_rwi[lg] = new float[h], g_rev[lg] = new uint16_t[h];
        for (int k = 0; k < h; ++k) g_rwr[lg][k] = float(std::cos(PI2 * k / n)), g_rwi[lg][k] = float(-std::sin(PI2 * k / n));
        for (int k = 0; k < h; ++k) {
            int r = 0;
            for (int b = 0; b < lg - 1; ++b) r |= ((k >> b) & 1) << (lg - 2 - b);
            g_rev[lg][k] = uint16_t(r);
        }
    }
    g_ready = true;
}

// in-place complex FFT of h = 2^(lg-1) points, input already in bit-reversed order; inverse = conjugated twiddles
static inline void cfft(float *re, float *im, int h, bool inverse) {
    for (int len = 2; len <= h; len <<= 1) {
        const int half = len / 2;
        const float *wr = g_twr + half, *wi = g_twi + half;
        for (int i = 0; i < h; i += len) {
            float *ar = re + i, *ai = im + i, *br = ar + half, *bi = ai + half;
            for (int j = 0; j < half; ++j) {
                const float c = wr[j], d = inverse ? -wi[j] : wi[j];
                const float tr = br[j] * c - bi[j] * d, ti = br[j] * d + bi[j] * c;
                br[j] = ar[j] - tr, bi[j] = ai[j] - ti;
                ar[j] += tr, ai[j] += ti;
            }
        }
    }
}

// x: n = 2^lg reals; re/im: n/2 + 1 bins; sr/si: scratch of n/2
static inline void rfft(int lg, const float *x, float *re, float *im, float *sr, float *si) {
    const int h = 1 << (lg - 1);
    const uint16_t *rv = g_rev[lg];
    for (int k = 0; k < h; ++k) sr[rv[k]] = x[2 * k], si[rv[k]] = x[2 * k + 1];
    cfft(sr, si, h, false);
    const float *wr = g_rwr[lg], *wi = g_rwi[lg];
    re[0] = sr[0] + si[0], im[0] = 0, re[h] = sr[0] - si[0], im[h] = 0;
    for (int k = 1; k < h; ++k) {
        const float ar = sr[k], ai = si[k], br = sr[h - k], bi = -si[h - k];  // Z[k], conj(Z[h-k])
        const float er = 0.5f * (ar + br), ei = 0.5f * (ai + bi);              // even samples' spectrum
        const float dr = 0.5f * (ar - br), di = 0.5f * (ai - bi);              // i * odd samples' spectrum
        // X = E + w * O, O = D / i = (di, -dr)
        re[k] = er + wr[k] * di + wi[k] * dr, im[k] = ei - wr[k] * dr + wi[k] * di;
    }
}

// re/im: n/2 + 1 bins -> x = n * (inverse DFT)
static inline void irfft(int lg, const float *re, const float *im, float *x, float *sr, float *si) {
    const int h = 1 << (lg - 1);
    const uint16_t *rv = g_rev[lg];
    const float *wr = g_rwr[lg], *wi = g_rwi[lg];
    sr[0] = re[0] + re[h], si[0] = re[0] - re[h];
    for (int k = 1; k < h; ++k) {
        const float ar = re[k], ai = im[k], br = re[h - k], bi = -im[h - k];  // X[k], conj(X[h-k])
        const float er = ar + br, ei = ai + bi, dr = ar - br, di = ai - bi;
        // Z = E + i * conj(w) * D, conj(w) = (wr, -wi)
        const float pr = wr[k] * dr + wi[k] * di, pi = wr[k] * di - wi[k] * dr;
        sr[rv[k]] = er - pi, si[rv[k]] = ei + pr;
    }
    cfft(sr, si, h, true);
    for (int k = 0; k < h; ++k) x[2 * k] = sr[k], x[2 * k + 1] = si[k];
}

// vDSP_conv with unit strides and a forward filter: c[i] = sum_k a[i + k] * f[k]. Tap-outer order so it vectorizes.
static inline void corr(const float *a, const float *f, float *c, long n, long p) {
    for (long i = 0; i < n; i++) c[i] = 0;
    for (long k = 0; k < p; k++) {
        const float fk = f[k], *x = a + k;
        for (long i = 0; i < n; i++) c[i] += fk * x[i];
    }
}
}  // namespace fbfft
