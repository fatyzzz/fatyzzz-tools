// F-Beats: streaming port of the offline `fz` stretch.
//
// Same algorithm, block by block, no allocation: the whole state is one POD struct that lives in the worker's own
// zeroed block (MK2TimeStretchWorker<24,*> this+0x80060). All work is lazy and in output order:
//  - the source is read ahead (Io::read) into rings: three zero-phase bands (forward biquad with state, backward
//    biquad restarted over each chunk with a warm-up margin), band mono, prefix sums of mono^2 (every RMS envelope
//    is a difference of two of them);
//  - LF band: the splice planner is a resumable state machine (one step = a slice of one correlation search), the
//    renderer plays pieces between splices with crossfades and the envelope gain;
//  - MID/HF bands: one voice per slot, one phase-vocoder frame per step (vDSP real FFT);
//  - every band adds into one output ring and says until which output frame it is final; render() runs steps until
//    all are final for the block, then some more within a work budget (so the load is even).
// Departures from the offline code (which sees the whole file as a loop): the stream starts cold (silence before
// frame 0, slot 0 is always a lock), the LF peak used for thresholds is a running maximum, slot times are fixed
// when a slot is first planned (tempo changes reach the output up to ~2 slots later), a splice is never placed
// behind what was already declared final (counted in State::forced).
#pragma once
#if defined(__APPLE__) && !defined(FB_PORTABLE)
#include <Accelerate/Accelerate.h>
#define FB_ACCELERATE 1
#else
#include "fbeats_fft.h"  // every other platform: portable FFT and correlation
#endif
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstddef>
#include <cstring>

namespace fb {
typedef int64_t i64;
constexpr int RN = 1 << 18, RM = RN - 1;   // source rings, frames (5.4 s at 48 kHz)
constexpr int NMAX = 8192, NB = NMAX / 2 + 1, VR = 2 * NMAX, VM = VR - 1;
constexpr int MAXSLOT = 65024, TAILSLOT = 32768, NON = 8192, CH = 2048, MARG = 16384;
constexpr int NSP = 256, NFS = 2048;
constexpr double PI = 3.14159265358979323846;
constexpr uint32_t MAGIC = 0x46425a31;
// prototype defaults (struct P)
constexpr double fzF1 = 180, fzF2 = 3000, fzGrain = 30, fzRise = 1.5, fzPre = 3, fzExact = 0.3, fzRiseW = 0.5,
                 fzCoh = 0.3, fzSpread = 0.5, fzSlackL = 200, fzCohL = 0.8, fzHoldL = 80, fzAheadL = 60, fzBlockM = 46,
                 fzBlockH = 23, fzDecay = 30, fzDecayMin = 6, fzMinRate = 0.15, fzNoise = 1, fzNoise0 = 1.3,
                 fzNoise1 = 2, fzTon = 12, fzTonT = 2, fzSwell = 1.5, fzWarp = 0.45, attMin = 15, attMax = 60,
                 minSlice = 25;

struct Io {
    void *ctx;
    // frames [f0, f0 + m) of the source at the engine rate (already resampled), false = not available now
    bool (*read)(void *ctx, i64 f0, int m, float *l, float *r);
    const i64 *onb, *one;  // onsets, source frames
    i64 origin;            // source frame of stream position 0
    double srcPerFrame;    // source frames per ring frame (sample rate ratio x pitch)
    i64 srcEnd = 0, outEnd = 0;  // != 0: no work ahead of need beyond this ring frame / output frame
};

struct Biquad {
    double b0, b1, b2, a1, a2, z1, z2;
    inline float run(float x) { double y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b2 * x - a2 * y; return float(y); }
};
static inline Biquad butter2(double fc, int sr) {
    double w = 2 * PI * fc / sr, c = std::cos(w), al = std::sin(w) / 1.4142135623730951, a0 = 1 + al;
    Biquad q;
    q.b0 = (1 - c) / 2 / a0, q.b1 = (1 - c) / a0, q.b2 = q.b0, q.a1 = -2 * c / a0, q.a2 = (1 - al) / a0, q.z1 = q.z2 = 0;
    return q;
}

struct Splice { i64 y, off, d; int X; float c; };

struct LFState {
    int phase;  // 0 enter slot, 1 iterate, 2 search F, 3 search X, 4 post
    i64 jj, off, pin, lastX, yFree, floorY, F;
    i64 t, tn, T0, T1, L, S, offEnd, pre1, end;
    bool hardEnd, two, tried, fin;
    double q;
    int it;
    i64 x0, x1, lo, hi, d0, d1, dT, Qa, rem, xEnd, Q;
    int sgn;
    i64 sx, sa, aS, xs, xE, bx, bd;
    double best, bestE, bc, bf;
    int nF;
    uint32_t spW, spR;
    i64 yr;
    double ky0, kx0, ky1, kx1;
    i64 ki;
    i64 nH;
    float pk;
    i64 pkAt;
    uint8_t hard[256];
    double Fc[NFS];
    i64 Fx[NFS];
    Splice sp[NSP];
};

struct Body {
    int bi, N0, X, stage;  // 0 setup, 1 prom, 2 frames, 3 finish
    i64 k, t, T0, tb, yb, ya, ta, A, yz, xz, yR, xR, yL, xL, nfReg, nf, fR, f, xPrev, yPrev, pxc, pK, yfin, fin;
    int N, lg, Hs, nb;
    double cw;
    uint32_t rng;
    double ana[NB], syn[NB], prom[NB], Tm[NB];
    float acc[2][VR], accn[2][VR], ws[VR], tail[2][1024];
};

struct State {
    uint32_t magic;
    int ch, sr;
    bool started, reverse;
    i64 y;            // output frames since reset
    i64 pos;          // engine position 32.32 (source frames)
    i64 W, Win;       // bands valid below W; source ingested below Win
    i64 x4A, yA;      // tempo anchor: rate, output frame
    double uA, q;     // ... ring frame at yA; ring frames per output frame
    int non;
    i64 nT, kPlay;
    i64 work, budget, forced, steps;
    Biquad f1[2], f2[2];
    i64 w1;           // LF band (and `rest`) valid below
    LFState lf;
    Body body[2];
    i64 on[NON];
    i64 Tt[256];
    float win[2 * NMAX];           // Hann windows: N at offset N
    // scratch (one step at a time)
    float xin[2][8192], tf1[2][8192], rest[2][8192], tf2[2][8192];
    float tm[NMAX], sre[NMAX / 2], sim[NMAX / 2], Xr[2][NB], Xi[2][NB], mag[NB], rho[NB], rc[NB], rs[NB], en[NMAX], zr[NB], zi[NB];
    double ph[NB], th[NB], ton[NB], psum[NB + 1], wsum[NB + 1];
    int pkb[NB];
    // rings
    float out[2][RN];
    float band[3][2][RN], mono[3][RN], e0[RN];
    double cs[4][RN];              // prefix sums of mono^2: bands 0..2, full band
};

// call once, not on the audio thread
#ifdef FB_ACCELERATE
static FFTSetup g_fft;
static inline void global_init() { if (!g_fft) g_fft = vDSP_create_fftsetup(13, kFFTRadix2); }
static inline void corr(const float *a, const float *f, float *c, long n, long p) { vDSP_conv(a, 1, f, 1, c, 1, vDSP_Length(n), vDSP_Length(p)); }
#else
static inline void global_init() { fbfft::init(); }
using fbfft::corr;
#endif

// ---------------------------------------------------------------- small helpers
static inline int ms(const State *s, double v) { return int(std::lround(v * s->sr / 1000.0)); }
static inline double csAt(const State *s, int b, i64 i) { return i <= 0 ? 0.0 : s->cs[b][i & RM]; }
// mean square of the band's mono over the centred boxcar of w at i (fzBoxRms squared)
static inline double env2(const State *s, int b, i64 i, i64 w) {
    if (w < 2) w = 2;
    i64 a = i - w / 2;
    double v = (csAt(s, b, a + w) - csAt(s, b, a)) / double(w);
    return v > 0 ? v : 0;
}
static inline float envf(const State *s, int b, i64 i, i64 w) { return float(std::sqrt(env2(s, b, i, w))); }
static inline double rmsW(const State *s, int b, i64 a, i64 z) {
    double v = (csAt(s, b, z) - csAt(s, b, a)) / double(std::max<i64>(1, z - a));
    return std::sqrt(v > 0 ? v : 0) + 1e-12;
}
static inline i64 slotOn(const State *s, i64 k) {
    return k < s->non ? s->on[k] : s->on[s->non - 1] + (k - s->non + 1) * i64(TAILSLOT);
}
static i64 slotT(State *s, i64 k) {
    while (s->nT <= k) {
        i64 j = s->nT;
        // (1e-3 frame of tolerance: the rate is 32.32 fixed point, an exact ratio must not land one frame late)
        i64 T = s->yA + i64(std::ceil((double(slotOn(s, j)) - s->uA) / s->q - 1e-3));
        if (j > 0) T = std::max(T, s->Tt[(j - 1) & 255] + std::max<i64>(ms(s, 10), (slotOn(s, j) - slotOn(s, j - 1)) / 4));
        s->Tt[j & 255] = T, s->nT = j + 1;
    }
    return s->Tt[k & 255];
}
static int attackLen(const State *s, int b, i64 t, i64 L) {
    int M1 = ms(s, 1), peak = 0, st = std::max(1, M1 / 4);
    double best = -1;
    for (int j = 0; j < ms(s, attMax); j += st) {
        double r = rmsW(s, b, t + j, t + j + M1);
        if (r > best) best = r, peak = j;
    }
    return std::max(ms(s, attMin), std::min({peak + ms(s, 10), ms(s, attMax), int(0.6 * L)}));
}
// pre[k]: the attack may start a few ms before its onset (guardEnd over the full band, G = 12 ms)
static i64 preOf(State *s, i64 k) {
    i64 p = ms(s, fzPre);
    if (k <= 0) return p;
    i64 t = slotOn(s, k - 1), tn = slotOn(s, k), F = std::max(1, s->sr / 1000), g = 12 * F, a = tn - g, r = tn;
    if (!(a - 10 * F < t + (tn - t) * 6 / 10)) {
        double base = rmsW(s, 3, a - 10 * F, a);
        for (i64 f = a; f + F <= tn; f += F)
            if (rmsW(s, 3, f, f + F) > 2 * base + 1e-5) { r = f; break; }
    }
    return std::max(p, tn - r);
}
// phase wrap to [-pi, pi]: std::remainder is a slow libm call (10% of the live profile), this differs from it by 1 ulp
static inline double prc(double x, double) { return x - 2 * PI * std::rint(x * (1 / (2 * PI))); }
static inline void fzXf(double u, double c, double &out, double &in) {
    double v = 0.5 - 0.5 * std::cos(PI * u), g = 1 / std::sqrt(1 - 2 * v * (1 - v) * (1 - std::clamp(c, 0.0, 1.0)));
    in = v * g, out = (1 - v) * g;
}
static inline void outAdd(State *s, int c, i64 y, float v) { if (y >= s->y) s->out[c][y & RM] += v; }

// ---------------------------------------------------------------- source ingest + band split
// zero-phase low-pass = forward Butterworth-2 (state kept) then the same filter backward over the new part plus a
// warm-up margin of future samples; high side = input - low side.
static bool ingest(State *s, const Io &io, i64 upto) {
    const int M1 = ms(s, 25), M2 = ms(s, 2), EW = ms(s, 40);
    while (s->W < upto) {
        int m = CH;
        float l[CH], r[CH];
        if (!io.read(io.ctx, s->Win, m, l, r)) return false;
        const int ch = s->ch;
        for (int c = 0; c < ch; ++c) {
            const float *x = c ? r : l;
            for (int i = 0; i < m; ++i) {
                i64 p = s->Win + i;
                s->xin[c][p & 8191] = x[i], s->tf1[c][p & 8191] = s->f1[c].run(x[i]);
            }
        }
        {   // full-band mono prefix sum
            double a = csAt(s, 3, s->Win);
            for (int i = 0; i < m; ++i) {
                float mo = 0;
                if (ch == 2) mo += l[i] / 2, mo += r[i] / 2; else mo = l[i];
                a += double(mo) * mo, s->cs[3][(s->Win + i + 1) & RM] = a;
            }
        }
        s->Win += m, s->work += i64(m) * 25 * ch;
        i64 w1n = std::max<i64>(s->w1, s->Win - M1);
        for (int c = 0; c < ch; ++c) {
            Biquad b = butter2(fzF1, s->sr);
            for (i64 p = s->Win - 1; p >= s->w1; --p) {
                float lo = b.run(s->tf1[c][p & 8191]);
                if (p < w1n) {
                    s->band[0][c][p & RM] = lo;
                    s->rest[c][p & 8191] = s->xin[c][p & 8191] - lo;
                }
            }
            for (i64 p = s->w1; p < w1n; ++p) s->tf2[c][p & 8191] = s->f2[c].run(s->rest[c][p & 8191]);
        }
        i64 Wn = std::max<i64>(s->W, w1n - M2);
        for (int c = 0; c < ch; ++c) {
            Biquad b = butter2(fzF2, s->sr);
            for (i64 p = w1n - 1; p >= s->W; --p) {
                float lo = b.run(s->tf2[c][p & 8191]);
                if (p < Wn) s->band[1][c][p & RM] = lo, s->band[2][c][p & RM] = s->rest[c][p & 8191] - lo;
            }
        }
        for (int b = 0; b < 3; ++b) {
            double a = csAt(s, b, s->W);
            for (i64 p = s->W; p < Wn; ++p) {
                float mo = 0;
                for (int c = 0; c < ch; ++c) mo += s->band[b][c][p & RM] / ch;
                s->mono[b][p & RM] = mo;
                a += double(mo) * mo, s->cs[b][(p + 1) & RM] = a;
            }
        }
        s->w1 = w1n, s->W = Wn;
        // LF envelope ring (40 ms boxcar) and its running peak
        for (i64 p = s->lf.pkAt; p + EW < s->W; ++p) {
            float e = envf(s, 0, p, EW);
            s->e0[p & RM] = e;
            if (e > s->lf.pk) s->lf.pk = e;
            s->lf.pkAt = p + 1;
        }
    }
    return true;
}
// bands, envelopes (up to 40 ms boxcar) valid below u
static inline bool need(State *s, const Io &io, i64 u) { return s->W >= u + ms(s, 45) || ingest(s, io, u + ms(s, 45)); }

// ---------------------------------------------------------------- FFT (true DFT in re/im[0..N/2], inverse returns N*x)
#ifndef FB_ACCELERATE
static inline void rfft(State *s, int lg, const float *x, float *re, float *im) { fbfft::rfft(lg, x, re, im, s->sre, s->sim); }
static inline void irfft(State *s, int lg, const float *re, const float *im, float *x) { fbfft::irfft(lg, re, im, x, s->sre, s->sim); }
#else
static inline void rfft(State *s, int lg, const float *x, float *re, float *im) {
    int h = 1 << (lg - 1);
    DSPSplitComplex z{s->sre, s->sim};
    vDSP_ctoz((const DSPComplex *)x, 2, &z, 1, h);
    vDSP_fft_zrip(g_fft, &z, 1, lg, FFT_FORWARD);
    for (int q = 1; q < h; ++q) re[q] = 0.5f * s->sre[q], im[q] = 0.5f * s->sim[q];
    re[0] = 0.5f * s->sre[0], im[0] = 0, re[h] = 0.5f * s->sim[0], im[h] = 0;
}
static inline void irfft(State *s, int lg, const float *re, const float *im, float *x) {
    int h = 1 << (lg - 1);
    DSPSplitComplex z{s->sre, s->sim};
    memcpy(s->sre, re, h * sizeof(float)), memcpy(s->sim, im, h * sizeof(float));
    s->sim[0] = re[h];
    vDSP_fft_zrip(g_fft, &z, 1, lg, FFT_INVERSE);
    vDSP_ztoc(&z, 1, (DSPComplex *)x, 2, h);
}
#endif

// ---------------------------------------------------------------- MID / HF: verbatim attack + phase-vocoder pass
static const double B_PRE[3] = {8, 1, 0.5}, B_ENVW[3] = {40, 10, 6}, B_ANCX[3] = {6, 4, 2};

static inline void bodyEmit(State *s, Body &v, i64 y, const float *x) {
    if (y < v.yb - v.X) {
        for (int c = 0; c < s->ch; ++c) outAdd(s, c, y, x[c]);
        v.fin = y + 1;
    } else
        for (int c = 0; c < s->ch; ++c) v.tail[c][y - (v.yb - v.X)] = x[c];
}
static inline i64 bodyFy(const Body &v, i64 f) { return f < v.nfReg ? v.yz - 2 * v.Hs + f * v.Hs : v.yb - v.N / 2; }
static inline i64 bodyXAt(const Body &v, i64 y) {
    if (y <= v.yz) return v.xz + (y - v.yz);
    if (y >= v.yR) return v.xR + (y - v.yR);
    double u = double(y - v.yz) / double(v.yR - v.yz);
    if (std::abs(v.cw) > 1e-6) u = (1 - std::exp(-v.cw * u)) / (1 - std::exp(-v.cw));
    return v.xz + std::lround(u * (v.xR - v.xz));
}

// one step; false = source not available
static bool bodyStep(State *s, const Io &io, Body &v) {
    const int b = v.bi, ch = s->ch;
    auto bd = [&](int c, i64 x) -> float { return s->band[b][c][x & RM]; };
    if (v.stage == 0) {
        const i64 k = v.k, k2 = k + 1;
        if (!need(s, io, slotOn(s, k2) + ms(s, 20))) return false;
        const i64 pr2 = preOf(s, k2) + ms(s, B_PRE[b]);
        const i64 t = slotOn(s, k), T0 = slotT(s, k), tb = slotOn(s, k2) - pr2, yb = slotT(s, k2) - pr2;
        const i64 t1 = tb, y1 = yb;
        i64 A = std::clamp<i64>(attackLen(s, b, t, t1 - t), 1, std::max<i64>(1, std::min(t1 - t, y1 - T0) / 2));
        i64 rise = 0;
        {
            i64 EW = ms(s, 20), e1 = t1 - EW / 2 - ms(s, 1), lo = t + A + EW;
            double mn = 1e30;
            for (i64 x = lo; x < e1; ++x) mn = std::min(mn, env2(s, b, x, EW));
            i64 R = e1;
            const double thr = mn * fzSwell * fzSwell;
            while (R > lo && env2(s, b, R - 1, EW) > thr) --R;
            if (R > lo && e1 - R >= ms(s, 5)) rise = std::min(t1 - R, (t1 - t - A) / 2);
        }
        {
            const i64 pr = preOf(s, k) + ms(s, B_PRE[b]);
            i64 EW = ms(s, B_ENVW[b]), e1 = t1 - rise - EW / 2 - ms(s, 1), L = t1 - rise - t, S = y1 - rise - T0;
            double peak = 0, floor = 1e30;
            for (i64 x = t - pr; x <= t + A + EW && x < e1; ++x) peak = std::max(peak, env2(s, b, x, EW));
            for (i64 x = std::max(t + A, e1 - ms(s, 15)); x < e1; ++x) floor = std::min(floor, env2(s, b, x, EW));
            peak = std::sqrt(peak), floor = floor < 1e29 ? std::sqrt(floor) : 1e30;
            double xdb = std::min(fzDecay, 20 * std::log10((float(peak) + 1e-12) / (float(floor) + 1e-12)) - 3);
            if (xdb >= fzDecayMin) {
                float thr = float(peak) * float(std::pow(10.0, -xdb / 20));
                i64 D = e1 - t;
                while (D > A && envf(s, b, t + D - 1, EW) <= thr) --D;
                double mr = fzMinRate, lim = (S > L ? L - mr * S : S - mr * L) / (1 - mr);
                A = std::max(A, std::min(D, i64(lim)));
            }
        }
        v.t = t, v.T0 = T0, v.tb = tb, v.yb = yb, v.A = A, v.ta = t + A, v.ya = T0 + A;
        float x[2];
        memset(v.tail, 0, sizeof v.tail);
        s->work += 10 * std::max<i64>(0, std::min(v.ya, yb) - v.fin) + 30 * (t1 - t);
        for (i64 y = v.fin, y9 = std::min(v.ya, yb); y < y9; ++y) {
            for (int c = 0; c < ch; ++c) x[c] = bd(c, y + t - T0);
            bodyEmit(s, v, y, x);
        }
        i64 room = std::min(yb - v.ya, tb - v.ta);
        int N = v.N0;
        while (N > 32 && 3 * N / 2 > room) N /= 2;
        if (N <= 32 || yb <= v.ya) {
            const i64 n = std::max<i64>(1, tb - t);
            for (i64 y = std::max(v.ya, v.fin); y < yb; ++y) {
                i64 xx = y + t - T0;
                if (xx >= tb) { i64 u = (xx - t) % (2 * n); xx = t + (u < n ? u : 2 * n - 1 - u); }
                for (int c = 0; c < ch; ++c) x[c] = bd(c, xx);
                bodyEmit(s, v, y, x);
            }
            v.stage = 3;
            return true;
        }
        v.N = N, v.Hs = N / 4, v.nb = N / 2 + 1, v.lg = 0;
        while ((1 << v.lg) < N) ++v.lg;
        v.yz = v.ya + N / 4, v.xz = v.ta + N / 4;
        const i64 back = std::max<i64>(N / 2 + v.Hs, std::min(rise, room - N));
        v.yR = yb - back, v.xR = tb - back;
        const double rate = double(v.xR - v.xz) / double(v.yR - v.yz);
        double cw = 0;
        if (rate > 0 && std::abs(1 / rate - 1) > 0.02) {
            double want = std::pow(1 / rate, fzWarp), lo = -8, hi = 8;
            for (int it = 0; it < 40; ++it) {
                cw = (lo + hi) / 2;
                ((std::abs(cw) < 1e-9 ? 1.0 : cw / (1 - std::exp(-cw))) < want ? lo : hi) = cw;
            }
        }
        v.cw = cw;
        i64 first = v.yz - 2 * v.Hs, lim = yb - N / 2;
        v.nfReg = lim > first ? (lim - first + v.Hs - 1) / v.Hs : 0, v.nf = v.nfReg + 1;
        v.fR = 0;
        while (bodyFy(v, v.fR) < v.yR) ++v.fR;
        v.yL = bodyFy(v, v.fR), v.xL = bodyXAt(v, v.yL);
        v.f = 0, v.xPrev = v.yPrev = 0, v.rng = 0x9e3779b9u ^ uint32_t(T0), v.yfin = v.ya;
        v.pxc = t + N / 2, v.pK = 0;
        for (int q = 0; q < v.nb; ++q) v.Tm[q] = 0, v.prom[q] = 0;
        v.stage = 1;
        return true;
    }
    const int N = v.N, nb = v.nb, Hs = v.Hs;
    const float *w = s->win + N;
    if (v.stage == 1) {
        // the hit's own partials: they stand out of the slot's mean spectrum (frames scaled to unit energy)
        int done = 0;
        for (; v.pxc + N / 2 <= v.tb && done < 4; v.pxc += Hs, ++v.pK, ++done) {
            for (int i = 0; i < N; ++i) s->tm[i] = w[i] * s->mono[b][(v.pxc - N / 2 + i) & RM];
            rfft(s, v.lg, s->tm, s->Xr[0], s->Xi[0]);
            double e = 1e-30;
            for (int q = 0; q < nb; ++q) s->mag[q] = s->Xr[0][q] * s->Xr[0][q] + s->Xi[0][q] * s->Xi[0][q], e += s->mag[q];
            for (int q = 0; q < nb; ++q) v.Tm[q] += s->mag[q] / e;
        }
        s->work += done * N;
        if (v.pxc + N / 2 <= v.tb) return true;
        if (v.pK >= 4) {
            const double sigma = 5.6 / std::sqrt(v.pK / 2.0);
            double cs[24];
            for (int q = 0; q < nb; ++q) {
                int m = 0;
                for (int j = std::max(0, q - 10); j < std::min(nb, q + 11); ++j)
                    if (j < q - 2 || j > q + 2) cs[m++] = v.Tm[j];
                std::nth_element(cs, cs + m / 2, cs + m);
                v.prom[q] = 10 * std::log10((v.Tm[q] + 1e-30) / (cs[m / 2] + 1e-30)) / sigma;
            }
        }
        v.stage = 2;
        return true;
    }
    if (v.stage == 2) {
        const i64 yj = bodyFy(v, v.f), xj = bodyXAt(v, yj), f = v.f, fR = v.fR;
        for (int c = 0; c < ch; ++c) {
            for (int i = 0; i < N; ++i) s->tm[i] = w[i] * bd(c, xj - N / 2 + i);
            rfft(s, v.lg, s->tm, s->Xr[c], s->Xi[c]);
        }
        for (int q = 0; q < nb; ++q) {
            float mr = s->Xr[0][q], mi = s->Xi[0][q];
            if (ch == 2) mr += s->Xr[1][q], mi += s->Xi[1][q];
            s->mag[q] = std::sqrt(mr * mr + mi * mi), s->ph[q] = std::atan2(mi, mr);
        }
        const i64 da = xj - v.xPrev, hs = yj - v.yPrev;
        double rs = 0;
        if (f <= 2 || da < 1) {
            for (int q = 0; q < nb; ++q) s->rc[q] = 1, s->rs[q] = 0, v.syn[q] = s->ph[q], s->rho[q] = 0;
        } else {
            int np = 0;
            const float *mag = s->mag;
            for (int q = 2; q + 2 < nb; ++q)
                if (mag[q] > mag[q - 1] && mag[q] > mag[q - 2] && mag[q] >= mag[q + 1] && mag[q] >= mag[q + 2]) s->pkb[np++] = q;
            if (!np) s->pkb[np++] = nb / 2;
            if (f < fR)
                rs = fzNoise * std::clamp((double(hs) / da - fzNoise0) / (fzNoise1 - fzNoise0), 0.0, 1.0)
                     * std::min(1.0, std::min(double(f - 2), double(fR - f)) / 2);
            for (int u = 0; u < np; ++u) s->ton[u] = 1;
            if (rs > 0) {
                float cs[24];
                for (int u = 0; u < np; ++u) {
                    int q = s->pkb[u], m = 0;
                    for (int j = std::max(0, q - 10); j < std::min(nb, q + 11); ++j)
                        if (j < q - 2 || j > q + 2) cs[m++] = mag[j];
                    std::nth_element(cs, cs + m / 2, cs + m);
                    double around = m ? double(cs[m / 2]) * cs[m / 2] / 0.69 : 0;
                    double db = 10 * std::log10((double(mag[q]) * mag[q] + 1e-30) / (around + 1e-30));
                    double tn = std::clamp((db - (fzTon - 3)) / 6, 0.0, 1.0);
                    double pr = std::max(v.prom[q], std::max(v.prom[q - 1], v.prom[q + 1]));
                    s->ton[u] = std::max(tn, std::clamp(pr - (fzTonT - 0.5), 0.0, 1.0));
                }
            }
            const double left = f < fR ? double(fR - f + 1) : 1, rem = f < fR ? double((v.yL - yj) - (v.xL - xj)) : 0;
            for (int u = 0; u < np; ++u) {
                int q = s->pkb[u];
                double om = 2 * PI * q / N, d = prc(s->ph[q] - v.ana[q] - om * da, 2 * PI), wi = om + d / da;
                double nat = v.syn[q] + hs * wi - s->ph[q];
                s->th[u] = prc(nat, 2 * PI) - prc(nat + rem * wi, 2 * PI) / left;
            }
            int u = 0;
            float co = std::cos(float(s->th[0])), si = std::sin(float(s->th[0]));
            for (int q = 0; q < nb; ++q) {
                bool mv = false;
                while (u + 1 < np && 2 * q > s->pkb[u] + s->pkb[u + 1]) ++u, mv = true;
                if (mv) co = std::cos(float(s->th[u])), si = std::sin(float(s->th[u]));
                s->rc[q] = co, s->rs[q] = si, v.syn[q] = s->ph[q] + s->th[u];
                s->rho[q] = float(rs * (1 - s->ton[u]));
            }
        }
        for (int q = 0; q < nb; ++q) v.ana[q] = s->ph[q];
        v.xPrev = xj, v.yPrev = yj;
        double shape = 1;
        const i64 E2 = ms(s, 2);
        if (rs > 0) {
            double a = 0, z = 0;
            for (int i = 0; i < N; ++i) {
                double e2 = env2(s, b, xj - N / 2 + i, E2), ww = double(w[i]) * w[i];
                s->en[i] = float(std::sqrt(e2));
                a += ww * double(s->en[i]) * s->en[i], z += ww;
            }
            shape = 1 / std::sqrt(a / z + 1e-30);
        }
        const i64 ya = v.ya, yb = v.yb, y00 = yj - N / 2;
        const int i0 = int(std::max<i64>(0, ya - y00)), i1 = int(std::min<i64>(N, yb - y00));
        for (int c = 0; c < ch; ++c) {
            float *Xr = s->Xr[c], *Xi = s->Xi[c];
            if (rs > 0) {
                s->psum[0] = 0, s->wsum[0] = 0;
                for (int q = 0; q < nb; ++q) {
                    double wq = s->rho[q] > 0 ? 1 : 0;
                    s->wsum[q + 1] = s->wsum[q] + wq, s->psum[q + 1] = s->psum[q] + wq * (double(Xr[q]) * Xr[q] + double(Xi[q]) * Xi[q]);
                }
                uint32_t r2 = v.rng;
                float *zr = s->zr, *zi = s->zi;
                for (int q = 0; q < nb; ++q) {
                    int a = std::max(0, q - 6), z = std::min(nb, q + 7);
                    double e = std::sqrt((s->psum[z] - s->psum[a]) / std::max(1.0, s->wsum[z] - s->wsum[a]));
                    r2 = r2 * 1664525u + 1013904223u;
                    double c0 = 1 - s->rho[q], m0 = std::sqrt(double(Xr[q]) * Xr[q] + double(Xi[q]) * Xi[q]);
                    float dr = m0 > 0 ? float(Xr[q] / m0) : 1.f, di = m0 > 0 ? float(Xi[q] / m0) : 0.f;
                    float am = float(e * std::sqrt(1 - c0 * c0)), an = float(2 * PI * (r2 >> 8) / 16777216.0);
                    float pr = am * std::cos(an), pi = am * std::sin(an);
                    zr[q] = dr * pr - di * pi, zi[q] = dr * pi + di * pr;
                    if (q == 0 || 2 * q == N) zr[q] = zi[q] = 0;
                }
                if (c + 1 == ch) v.rng = r2;
                irfft(s, v.lg, zr, zi, s->tm);
                const float g = float(shape) / N;
                for (int i = i0; i < i1; ++i) v.accn[c][(y00 + i) & VM] += g * s->en[i] * w[i] * s->tm[i];
            }
            for (int q = 0; q < nb; ++q) {
                float k = 1 - s->rho[q], a = Xr[q], bb = Xi[q];
                Xr[q] = (a * s->rc[q] - bb * s->rs[q]) * k, Xi[q] = (a * s->rs[q] + bb * s->rc[q]) * k;
            }
            irfft(s, v.lg, Xr, Xi, s->tm);
            const float g = 1.f / N;
            for (int i = i0; i < i1; ++i) v.acc[c][(y00 + i) & VM] += g * w[i] * s->tm[i];
        }
        for (int i = i0; i < i1; ++i) v.ws[(y00 + i) & VM] += w[i] * w[i];
        s->work += (rs > 0 ? 16 : 10) * i64(N) * ch;
        // everything no later frame touches is final
        const i64 upto = f + 1 < v.nf ? std::max(v.yfin, std::min(yb, bodyFy(v, f + 1) - N / 2)) : yb;
        float x[2];
        for (i64 y = v.yfin; y < upto; ++y) {
            int j = int(y & VM);
            float wr = v.ws[j], lack = y >= yb - N / 2 ? std::max(0.f, 1.5f - wr) : 0.f;
            float wn = lack > 0 ? 1.5f : std::max(1e-3f, wr), gn = 1 / std::sqrt(0.375f * wn);
            for (int c = 0; c < ch; ++c) {
                x[c] = (v.acc[c][j] + lack * bd(c, v.tb - (yb - y))) / wn + gn * v.accn[c][j];
                v.acc[c][j] = 0, v.accn[c][j] = 0;
            }
            v.ws[j] = 0;
            bodyEmit(s, v, y, x);
        }
        v.yfin = upto;
        if (++v.f >= v.nf) v.stage = 3;
        return true;
    }
    // finish: crossfade this voice's last X frames into the next voice's verbatim head, by their correlation
    {
        const i64 k2 = v.k + 1, t2 = slotOn(s, k2), T2 = slotT(s, k2), X = v.X, y0 = v.yb - X;
        double xy = 0, xx = 0, yy = 0;
        for (i64 i = 0; i < X; ++i)
            for (int c = 0; c < ch; ++c) {
                double u = v.tail[c][i], w2 = bd(c, y0 + i + t2 - T2);
                xy += u * w2, xx += u * u, yy += w2 * w2;
            }
        const double cc = xy / std::sqrt(xx * yy + 1e-20);
        for (i64 i = 0; i < X; ++i) {
            double o, in;
            fzXf((i + 0.5) / X, cc, o, in);
            for (int c = 0; c < ch; ++c) outAdd(s, c, y0 + i, float(o * v.tail[c][i]) + float(in * bd(c, y0 + i + t2 - T2)));
        }
        v.fin = v.yb, v.k = k2, v.stage = 0;
        return true;
    }
}

// ---------------------------------------------------------------- LF: one read head, splices by whole periods
// LF band parameters {xf 20, win 30, gmin 12, grain, gmax 50, tol 12, pre 8, att 40, envw 40, ancx 6, step 8, tonal}
static inline double lfCorr(const State *s, i64 a, i64 c, i64 n, int st) {
    const float *M = s->mono[0];
    double xy = 0, xx = 0, yy = 0;
    for (i64 i = 0; i < n; i += st) { double u = M[(a + i) & RM], v = M[(c + i) & RM]; xy += u * v, xx += u * u, yy += v * v; }
    return xy / std::sqrt(xx * yy + 1e-20);
}
static bool lfHard(State *s, i64 k) {
    LFState &p = s->lf;
    while (p.nH <= k) {
        i64 j = p.nH, o = slotOn(s, j), EW = ms(s, 40), a0 = o - preOf(s, j) - ms(s, 8);
        float post = 0, prev = 0;
        for (i64 i = a0 + EW / 2; i <= o + EW * 3 / 2; ++i) post = std::max(post, i < 0 ? 0.f : s->e0[i & RM]);
        for (i64 i = a0 - 2 * EW; i <= a0 - EW / 2; ++i) prev = std::max(prev, i < 0 ? 0.f : s->e0[i & RM]);
        p.hard[j & 255] = j == 0 || (post > fzRise * prev && post > 0.02f * p.pk);
        p.nH = j + 1;
    }
    return p.hard[k & 255];
}
static inline void lfPush(State *s, i64 y, i64 off, i64 d, i64 X, double c) {
    LFState &p = s->lf;
    p.sp[p.spW & (NSP - 1)] = Splice{y, off, d, int(X), float(c)};
    ++p.spW;
}
// lower bound of where any splice not yet planned can start
static i64 lfFrontier(State *s) {
    LFState &p = s->lf;
    const i64 X = ms(s, 20);
    i64 st = std::min(p.pin + X, p.lastX + X / 2) - p.off - X / 2 - 8, f;
    if (p.phase == 0) {
        if (s->W >= slotOn(s, p.jj) + ms(s, 100) && lfHard(s, p.jj)) f = slotT(s, p.jj);
        else f = std::min({st, p.yFree - 8, slotT(s, p.jj + 1) - ms(s, 21) - 16});
    } else
        f = std::min({st, p.yFree - 8, p.T1 - p.pre1 - 16});
    return p.F = std::max({p.F, p.floorY, f});
}

// one planner step: 0 progressed, 1 source not available
static int lfStep(State *s, const Io &io) {
    LFState &p = s->lf;
    const i64 X = ms(s, 20), W = ms(s, 30), GMIN = ms(s, 12), G = ms(s, fzGrain), GMAX = ms(s, 50), TOL = ms(s, 12);
    const i64 AH = ms(s, fzAheadL), SLACK = ms(s, fzSlackL);
    const int step = 8;
    const float *E = s->e0;
    const double EPS = 1e-4 * p.pk + 1e-9;
    if (p.phase == 0) {
        const i64 k = p.jj, k2 = k + 1;
        if (!need(s, io, slotOn(s, k2) + ms(s, 100))) return 1;
        p.t = slotOn(s, k), p.tn = slotOn(s, k2), p.T0 = slotT(s, k), p.T1 = slotT(s, k2);
        p.L = p.tn - p.t, p.S = p.T1 - p.T0, p.offEnd = p.tn - p.T1;
        const bool hk = lfHard(s, k);
        p.hardEnd = lfHard(s, k2);
        p.pre1 = p.hardEnd ? preOf(s, k2) + ms(s, 8) : 0, p.end = p.tn - p.pre1;
        p.q = double(p.L) / p.S;
        if (hk) {
            i64 A = std::min<i64>(p.L / 2, std::max<i64>(attackLen(s, 0, p.t, p.L), ms(s, 40)));
            p.off = p.t - p.T0, p.pin = p.t + std::max<i64>(0, std::min<i64>(p.L / 2, ms(s, fzHoldL)) - X);
            p.lastX = p.t + A, p.yFree = p.T0;
        } else if (p.q > 1)
            p.lastX = std::max(p.lastX, p.off + p.T0 + std::min<i64>(p.L / 2, ms(s, 40)));
        p.two = p.tried = false, p.it = 0, p.phase = 1;
        return 0;
    }
    if (p.phase == 1) {
        if (p.off == p.offEnd || p.it >= 100000) { p.phase = 4; return 0; }
        ++p.it;
        const i64 Q = p.off - p.offEnd, end = p.end, t = p.t, T0 = p.T0, off = p.off;
        const double q = p.q;
        i64 x0, x1, lo, hi, d0, d1, dT, rem = 0;
        const int sgn = Q > 0 ? 1 : -1;
        bool fin = std::llabs(Q) <= GMAX && !p.two;
        const i64 fl = p.floorY + off + X / 2 + 1;  // nothing starts behind what is final
        if (Q > 0) {
            i64 n = p.two ? 2 : (Q + G - 1) / G;
            dT = fin ? Q : Q / n, rem = fin ? 0 : n - 1;
            d0 = fin ? (p.hardEnd ? Q : std::max(GMIN, Q - TOL)) : std::max(GMIN, dT - TOL);
            d1 = fin ? Q + (p.hardEnd ? 2 : 1) * TOL : std::min(p.two ? Q - GMIN : GMAX, dT + TOL);
            const i64 xa = i64((AH + t - (off + T0) * q) / (1 - q));
            x1 = std::min(end - X / 2 - (Q - dT), xa);
            lo = p.pin + X, hi = end;
            if (lo + d0 > x1 && !fin && !p.two) {
                const i64 GM = 2 * GMAX;
                n = (Q + GM - TOL - 1) / (GM - TOL), dT = Q / n, rem = 0;
                d0 = std::max(GMIN, dT - TOL), d1 = std::min(GM, dT + TOL);
                x1 = std::min(end - X / 2 - (n - 1) * X, xa);
                if (lo + d0 > x1) x1 = std::min(end - X / 2, xa);
            }
            if (lo + d0 > x1 && p.hardEnd) d0 = d1 = dT = std::min(Q, x1 - lo), fin = false;
            if (d0 < 1 || lo + d0 > x1) { p.phase = 4; return 0; }
            x0 = std::max(x1 - SLACK, lo + d0);
        } else {
            i64 n = p.two ? 2 : (-Q + G - 1) / G;
            dT = fin ? -Q : -Q / n, rem = fin ? 0 : n - 1;
            d0 = std::max(std::min(GMIN, dT), dT - TOL);
            d1 = std::min({p.two ? -Q - GMIN : GMAX, dT + TOL, p.hardEnd || q > 1 ? -Q : dT + TOL});
            i64 xb = i64((AH - t + (off + T0) * q) / (q - 1));
            if (q > 1) xb = std::min(xb, end - X - (-Q));
            if (xb + d0 + X / 2 >= end) { p.phase = 4; return 0; }
            x0 = std::max({xb - SLACK, p.pin + X, p.lastX + X / 2});
            x1 = std::max(xb, x0);
            lo = x0, hi = end - X / 2;
        }
        if (x0 < fl) {
            x0 = fl, ++s->forced;
            if (x0 > x1) { p.phase = 4; return 0; }
        }
        if ((d1 - d0) / step + 2 > NFS) d1 = d0 + i64(NFS - 2) * step;
        p.Q = Q, p.x0 = x0, p.x1 = x1, p.lo = lo, p.hi = hi, p.d0 = d0, p.d1 = d1, p.dT = dT, p.sgn = sgn;
        p.Qa = std::llabs(Q), p.rem = rem, p.fin = fin, p.xEnd = end - X / 2;
        p.best = p.bestE = -1e9, p.bf = 1, p.bc = 0, p.bx = p.bd = 0;
        p.xs = std::max<i64>(step, s->sr / 1000), p.xE = 0, p.aS = dT - (dT - d0) / step * step;
        p.nF = 0, p.sa = p.aS, p.sx = x1, p.phase = rem == 1 ? 2 : 3;
#ifdef FB_PROF
        if (getenv("FB_LFDBG")) fprintf(stderr, "LF jj=%lld L=%lld S=%lld hk=%d hardEnd=%d Q=%lld fin=%d two=%d rem=%lld d0=%lld d1=%lld dT=%lld x0=%lld x1=%lld lo=%lld xEnd=%lld\n", (long long)p.jj, (long long)p.L, (long long)p.S, (int)p.hard[p.jj&255], (int)p.hardEnd, (long long)Q, (int)fin, (int)p.two, (long long)rem, (long long)d0, (long long)d1, (long long)dT, (long long)x0, (long long)x1, (long long)lo, (long long)p.xEnd);
#endif
        return 0;
    }
    if (p.phase == 2) {
        // one more splice after this one: how well can it take the lag each choice here leaves
        const i64 r = p.Qa - p.sa;
        double fc = -1;
        i64 fx = p.sgn > 0 ? -(i64(1) << 60) : i64(1) << 60;
        i64 cnt = 0;
        for (i64 x = p.xEnd; x >= p.lo + (p.sgn > 0 ? r : 0); x -= p.xs, ++cnt) {
            if (p.sgn < 0 && x + r > p.hi) continue;
            double c = lfCorr(s, x - W / 2, x - p.sgn * r - W / 2, W, step);
            if (c > fc) fc = c, fx = x;
        }
        s->work += cnt * (W / step) / 5;
        p.Fc[p.nF] = fc, p.Fx[p.nF] = fx, ++p.nF;
        p.sa += step;
        if (p.sa > p.d1) p.phase = 3;
        return 0;
    }
    if (p.phase == 3) {
        const int sgn = p.sgn;
        i64 wk = 0;
        for (int rep = 0; rep < 4 && p.sx >= p.x0; ++rep, p.sx -= p.xs) {
            const i64 x = p.sx;
            // every lag at once: on the grid of `step` the lags are one correlation of two decimated runs
            const int nW = int((W + step - 1) / step), nA = int((p.d1 - p.aS) / step) + 1;
            float *U = s->mag, *Gd = s->tm, *C = s->en;
            double *ps = s->psum, xx = 0;
            if (nA > 0) {
                const i64 base = sgn > 0 ? x - W / 2 - p.aS - i64(nA - 1) * step : x - W / 2 + p.aS;
                const float *M = s->mono[0];
                for (int i = 0; i < nW; ++i) U[i] = M[(x - W / 2 + i64(i) * step) & RM], xx += double(U[i]) * U[i];
                ps[0] = 0;
                for (int m = 0; m < nW + nA - 1; ++m) Gd[m] = M[(base + i64(m) * step) & RM], ps[m + 1] = ps[m] + double(Gd[m]) * Gd[m];
                corr(Gd, U, C, nA, nW);
            }
            // the spread term: its lags r = (Qa - a) / rem are not on the grid; all of them, one phase of 8 at a time
            const i64 r0 = p.rem > 1 ? (p.Qa - p.d1) / p.rem : 0, r1 = p.rem > 1 ? (p.Qa - p.aS) / p.rem : -1;
            const int nR = int(r1 - r0 + 1);
            const bool spreadV = p.rem > 1 && nA > 0 && r0 >= 0 && nR <= 4096;
            wk += i64(nA + (spreadV ? nR : 0)) * nW / 4 + 1500;
            float *Sp = s->rho;
            if (spreadV) {
                const float *M = s->mono[0];
                const i64 b0 = sgn > 0 ? x - W / 2 - r1 : x - W / 2 + r0;
                float *Bp = s->rc, *Cp = s->rs;
                double *pq = s->wsum;
                for (int ph = 0; ph < step && ph < nR; ++ph) {
                    const int nq = (nR - ph + step - 1) / step;
                    pq[0] = 0;
                    for (int m = 0; m < nq + nW - 1; ++m) Bp[m] = M[(b0 + ph + i64(m) * step) & RM], pq[m + 1] = pq[m] + double(Bp[m]) * Bp[m];
                    corr(Bp, U, Cp, nq, nW);
                    for (int n = 0; n < nq; ++n) Sp[ph + n * step] = float(double(Cp[n]) / std::sqrt(xx * (pq[n + nW] - pq[n]) + 1e-20));
                }
            }
            for (i64 a = p.aS; a <= p.d1; a += step) {
                const i64 in = x - sgn * a;
                if (in < p.lo || in > p.hi) continue;
                const int j = int((a - p.aS) / step), nq = sgn > 0 ? nA - 1 - j : j;
                double c = double(C[nq]) / std::sqrt(xx * (ps[nq + nW] - ps[nq]) + 1e-20);
                const i64 early = sgn > 0 ? in : x, later = sgn > 0 ? x : in;
                double fc = 1;
                if (p.rem == 1) {
                    const int fi = int((a - p.aS) / step);
                    fc = sgn * (p.Fx[fi] - (p.Qa - a) * (sgn > 0)) >= sgn * (in + sgn * X) ? p.Fc[fi] : -1;
                }
                double sc = std::min(c, fc) - fzExact * double(std::llabs(a - p.dT)) / double(TOL + 1)
                    - fzRiseW * std::max(0.0, std::log2((E[later & RM] + EPS) / (E[early & RM] + EPS)));
                if (p.rem > 1) {
                    const i64 r = (p.Qa - a) / p.rem;
                    sc += fzSpread * (spreadV ? double(Sp[sgn > 0 ? r1 - r : r - r0]) : lfCorr(s, x - W / 2, x - sgn * r - W / 2, W, step));
                }
                if (sc > p.best) p.best = sc, p.bx = x, p.bd = sgn * a, p.bc = c, p.bf = fc;
                if (p.fin && a == p.dT && c > p.bestE) p.bestE = c, p.xE = x;
            }
        }
        s->work += wk;
        if (p.sx >= p.x0) return 0;
        // search finished
        bool found = p.best > -1e8, exact = false;
        if (found && p.fin && p.bestE > -1e8) {
            double c = lfCorr(s, p.xE - W / 2, p.xE - sgn * p.dT - W / 2, W, 1);
            if (c >= fzCoh || std::llabs(p.bd) == p.dT) p.bx = p.xE, p.bd = sgn * p.dT, p.bc = c, exact = true;
        }
        if (found && !exact)
            for (i64 a = std::llabs(p.bd) - step + 1; a < std::llabs(p.bd) + step; ++a) {  // (the bound moves with bd, as offline)
                const i64 in = p.bx - sgn * a;
                if (a < p.d0 || a > p.d1 || in < p.lo || in > p.hi) continue;
                double c = lfCorr(s, p.bx - W / 2, in - W / 2, W, 2);
                if (c > p.bc) p.bc = c, p.bd = sgn * a;
            }
        s->work += 2 * W;
#ifdef FB_TRACE
        printf("S k=%lld t=%lld T0=%lld Q=%lld x0=%lld x1=%lld lo=%lld hi=%lld d0=%lld d1=%lld dT=%lld rem=%lld fin=%d two=%d he=%d pre1=%lld -> ok=%d bx=%lld bd=%lld bc=%.4f bf=%.4f\n", p.jj, p.t, p.T0, p.Q, p.x0, p.x1, p.lo, p.hi, p.d0, p.d1, p.dT, p.rem, int(p.fin), int(p.two), int(p.hardEnd), p.pre1, int(found), p.bx, p.bd, p.bc, p.bf);
#endif
        if (!found) { p.phase = 4; return 0; }
        if (p.fin && !p.tried && p.Qa >= 2 * GMIN && (p.bd != p.Q || p.bc < fzCoh)) { p.tried = p.two = true, p.phase = 1; return 0; }
        if (p.two && std::min(p.bc, p.bf) < fzCoh) { p.two = false, p.phase = 1; return 0; }
        p.two = false;
        if (p.q > 1 && p.bc < fzCohL) { p.phase = 4; return 0; }
        lfPush(s, p.bx - p.off, p.off - p.bd, p.bd, X, p.bc);
        p.yFree = p.bx - p.off + X / 2;
        p.off -= p.bd, p.pin = p.bx - p.bd;
        p.lastX = sgn > 0 ? p.bx : p.bx - p.bd;
        p.phase = p.fin ? 4 : 1;
        return 0;
    }
    // post: anchor = a short crossfade to the exact offset right before a hard attack starts
    if (p.hardEnd && p.off != p.offEnd) {
        const i64 yE = p.T1 - p.pre1;
        const i64 Xa = std::clamp<i64>(yE - std::max(p.yFree, p.floorY), 8, std::max<i64>(8, ms(s, 6)));
        double c = lfCorr(s, yE - Xa + p.off, yE - Xa + p.offEnd, Xa, 1);
        lfPush(s, yE - Xa / 2, p.offEnd, p.off - p.offEnd, Xa, c);
    }
    ++p.jj, p.phase = 0;
    return 0;
}

static void lfKnot(State *s, i64 ki, double &y, double &x) {
    const i64 k = ki / 2, t = slotOn(s, k), T = slotT(s, k);
    if (ki & 1) {
        i64 L = slotOn(s, k + 1) - t, S = slotT(s, k + 1) - T;
        i64 A = std::min<i64>({L / 2, S / 2, std::max<i64>(attackLen(s, 0, t, L), ms(s, 40))});
        y = double(T + A), x = double(t + A);
    } else {
        i64 pr = preOf(s, k) + ms(s, 8);
        y = double(T - pr), x = double(t - pr);
    }
}
// render the LF band up to `upto` (must not pass the frontier)
static void lfRender(State *s, i64 upto) {
    LFState &p = s->lf;
    const float *g = s->e0;
    const double EPS = 1e-4 * p.pk + 1e-9;
    const int ch = s->ch;
    for (i64 y = p.yr; y < upto; ++y) {
        while (p.ky1 <= y) {
            double ny, nx;
            lfKnot(s, p.ki, ny, nx);
            if (ny <= p.ky1) ny = p.ky1 + 1e-3;
            p.ky0 = p.ky1, p.kx0 = p.kx1, p.ky1 = ny, p.kx1 = nx, ++p.ki;
        }
        const i64 n = std::lround(p.kx0 + (y - p.ky0) * (p.kx1 - p.kx0) / (p.ky1 - p.ky0));
        const double tgt = n < 0 ? 0 : g[n & RM];
        float acc[2] = {0, 0};
        for (uint32_t i = p.spR; i <= p.spW; ++i) {  // piece i: after splice i-1, before splice i
            i64 off = 0;
            double w = 1, o, in;
            if (i > 0) {
                const Splice &a = p.sp[(i - 1) & (NSP - 1)];
                const i64 y0 = a.y - a.X / 2;
                if (y < y0) break;
                off = a.off;
                if (y < y0 + a.X) fzXf((y - y0 + 0.5) / a.X, a.c, o, in), w = in;
            }
            if (i < p.spW) {
                const Splice &z = p.sp[i & (NSP - 1)];
                const i64 y1 = z.y + (z.X - z.X / 2);
                if (y >= y1) { if (i == p.spR) ++p.spR; continue; }
                if (y >= y1 - z.X) fzXf((y - (y1 - z.X) + 0.5) / z.X, z.c, o, in), w *= o;
            }
            const i64 x = y + off;
            w *= std::clamp((tgt + EPS) / ((x < 0 ? 0 : g[x & RM]) + EPS), 0.35, 1.0);
            for (int c = 0; c < ch; ++c) acc[c] += float(w * s->band[0][c][x & RM]);
        }
        for (int c = 0; c < ch; ++c) outAdd(s, c, y, acc[c]);
    }
    if (upto > p.yr) s->work += (upto - p.yr) * 15, p.yr = upto;
}

// ---------------------------------------------------------------- stream
#ifdef FB_PROF  // harness only: time per step kind (0-3 MID stages, 4-7 HF stages, 8-12 LF phases), [1] = mandatory
static double g_pmax[16][2], g_psum[16][2];
static long g_pn[16][2];
static inline double profNow() { timespec t; clock_gettime(CLOCK_THREAD_CPUTIME_ID, &t); return t.tv_sec + t.tv_nsec * 1e-9; }
#define FB_PROF_T0 const double pt0 = profNow();
#define FB_PROF_T1(k, m) { double d = profNow() - pt0; g_psum[k][m] += d, ++g_pn[k][m]; if (d > g_pmax[k][m]) g_pmax[k][m] = d; }
#else
#define FB_PROF_T0
#define FB_PROF_T1(k, m)
#endif
static inline size_t state_bytes() { return sizeof(State); }

// (re)start: everything but the big source rings is cleared; they are only read where ingest has written
static void reset(State *s, int ch, int sr) {
    memset((void *)s, 0, offsetof(State, out));
    memset(s->out, 0, sizeof s->out);
    for (int b = 0; b < 3; ++b) {
        for (int c = 0; c < 2; ++c) memset(&s->band[b][c][RN - MARG], 0, MARG * sizeof(float));
        memset(&s->mono[b][RN - MARG], 0, MARG * sizeof(float));
    }
    memset(&s->e0[RN - MARG], 0, MARG * sizeof(float));
    s->magic = MAGIC, s->ch = ch, s->sr = sr;
    for (int c = 0; c < 2; ++c) s->f1[c] = butter2(fzF1, sr), s->f2[c] = butter2(fzF2, sr);
    for (int N = 64; N <= NMAX; N *= 2)
        for (int i = 0; i < N; ++i) s->win[N + i] = float(0.5 - 0.5 * std::cos(2 * PI * (i + 0.5) / N));
    for (int b = 1; b < 3; ++b) {
        Body &v = s->body[b - 1];
        v.bi = b, v.X = std::max(2, ms(s, B_ANCX[b]));
        int N0 = 64, blk = ms(s, b == 1 ? fzBlockM : fzBlockH);
        while (N0 * 3 < blk * 2 && N0 < NMAX) N0 *= 2;
        v.N0 = N0;
    }
}

static void start(State *s, const Io &io, i64 x4) {
    // slots: first at 0, onsets closer than minSlice merge, longer than MAXSLOT split in equal parts
    s->on[0] = 0, s->non = 1;
    const i64 mn = ms(s, minSlice);
    if (io.onb && io.one > io.onb && io.one - io.onb < 100000)
        for (const i64 *o = io.onb; o < io.one && s->non < NON - 64; ++o) {
            const i64 u = std::llround(double(*o - io.origin) / io.srcPerFrame), a = s->on[s->non - 1];
            if (u <= a + mn) continue;
            const i64 L = u - a, k = (L + MAXSLOT - 1) / MAXSLOT;
            if (k > 60) break;
            for (i64 j = 1; j <= k; ++j) s->on[s->non++] = a + L * j / k;
        }
    s->x4A = x4, s->yA = 0, s->uA = 0;
    s->q = double(x4) / 4294967296.0 / io.srcPerFrame;
    LFState &p = s->lf;
    p.ky0 = -1e18, p.kx0 = 0, p.ky1 = -1e17, p.kx1 = 0;  // first segment is replaced before use
    lfKnot(s, 0, p.ky1, p.kx1), p.ky0 = p.ky1 - 1, p.kx0 = p.kx1 - 1, p.ki = 1;
    s->started = true;
}

// run every band until it is final up to `target`; mandatory = ignore the work budget. false = source missing
static bool advance(State *s, const Io &io, i64 target, bool mandatory) {
    while (slotT(s, s->kPlay + 1) <= target) ++s->kPlay;
    for (int b = 0; b < 2; ++b) {
        Body &v = s->body[b];
        while (v.fin < target && (mandatory || s->work < s->budget)) {
            FB_PROF_T0
            const int kind = b * 4 + v.stage; (void)kind;
            if (!bodyStep(s, io, v)) return false;
            FB_PROF_T1(kind, mandatory)
            ++s->steps;
        }
    }
    LFState &p = s->lf;
    while (lfFrontier(s) < target && (mandatory || s->work < s->budget)) {
        // not yet due, or (one slice of a reversed clip) a slot that starts after everything that is played
        if (p.phase == 0 && (p.jj > s->kPlay + 1 || (io.outEnd && slotT(s, p.jj) >= io.outEnd))) {
            if (!mandatory) break;
            p.floorY = target;
            continue;
        }
        FB_PROF_T0
        const int kind = 8 + p.phase; (void)kind;
        if (lfStep(s, io)) return false;
        FB_PROF_T1(kind, mandatory)
        ++s->steps;
    }
    lfRender(s, std::min(target, p.F));
    return true;
}

// planning only, within `budget` work units: true = the next k frames are final, render(k) has nothing left to plan
static bool prep(State *s, const Io &io, i64 x4, int k, i64 budget) {
    if (!s->started) start(s, io, x4);
    const i64 target = s->y + k;
    s->work = 0, s->budget = budget;
    if (budget > 0 && !advance(s, io, target, false)) return false;
    return s->body[0].fin >= target && s->body[1].fin >= target && lfFrontier(s) >= target;
}

// one block, n <= 1024. x4 = source frames per output frame (32.32). false = nothing rendered (silence), try again
static bool render(State *s, const Io &io, int n, i64 x4, float *L, float *R) {
    if (!s->started) start(s, io, x4);
    // tempo: slots not planned yet follow the new rate from here
    if (std::llabs(x4 - s->x4A) > (s->x4A >> 18)) {
        s->uA = double(s->pos) / 4294967296.0 / io.srcPerFrame, s->yA = s->y, s->x4A = x4;
        s->q = double(x4) / 4294967296.0 / io.srcPerFrame;
    }
    const i64 target = s->y + n;
    s->work = 0;
    bool ok = advance(s, io, target, true);
    if (ok) {
        // ahead of need, a bounded amount per block (work ~ ns): source two longest slots ahead (what the slot after
        // the playing one can ask for), bands a quarter second
        s->budget = i64(n) * 700;
        i64 goal = i64(double(s->pos + i64(n) * x4) / 4294967296.0 / io.srcPerFrame) + 2 * MAXSLOT + ms(s, 150);
        if (io.srcEnd) goal = std::min(goal, io.srcEnd);
        if (s->W < goal) ingest(s, io, std::min(goal, s->W + i64(n * std::max(3.0, 2 * s->q))));
        const i64 ahead = io.outEnd ? std::min(target + s->sr / 4, io.outEnd) : target + s->sr / 4;
        if (s->work < s->budget && ahead > target) advance(s, io, ahead, false);
    }
    if (!ok) {
        memset(L, 0, n * sizeof(float)), memset(R, 0, n * sizeof(float));
        return false;
    }
    for (int i = 0; i < n; ++i) {
        const i64 j = (s->y + i) & RM;
        L[i] = s->out[0][j], s->out[0][j] = 0;
        if (s->ch == 2) R[i] = s->out[1][j], s->out[1][j] = 0; else R[i] = L[i];
    }
    s->y += n, s->pos += i64(n) * x4;
    return true;
}
}  // namespace fb
