// ---------------------------------------------------------------- stage 6: beats+ render for slowed-down slices
//
// Port of the offline prototype's `beats+ --loop backforth` (engine/proto, render "14"), used only for clips whose
// Tail is Beats+ (tail 3) when the clip is slowed down with onset slicing. Param `mode`: bfplus (default) | bf | fwd | stock.
//
//  - The source is split at 120 Hz with a zero-phase FIR whose response is the prototype's forward+backward
//    Butterworth-2, |H|^2 = 1/(1+(f/fc)^4) (impulse in closed form, +-20 ms). It runs on the source side: LF is
//    computed once per source frame into a ring (we read the source ahead, so the FIR's lookahead costs nothing);
//    HF = source - LF at the same position, so the bands add back exactly.
//  - LF: one continuous Signalsmith Stretch per worker (60 ms blocks / 15 ms hop at the device rate), fed from the
//    LF ring at the clock position plus outputSeekLength ahead, so its output lines up with the slot clock.
//  - HF: Beats back-and-forth. Each segment plays verbatim from its onset (1 ms raised-cosine pre-roll) and fills
//    the rest of its slot by mirroring between its end and the start of its last 35 %, 5-15 ms smooth turns. At a
//    slot the new hit is at full gain while the outgoing voice fades out over 3 ms on top. fwd = loop forward with
//    correlation-placed seams instead; bf/fwd without "plus" run the same on the full band, no stretcher.
//
// Source access: the worker's own sample fetch (fetch(this+0x18 cache, src, pos 32.32, channel) -> float, 16-tap
// polyphase), which refills the cache's 64k-frame rings from src in 0x800-frame chunks as positions move ahead;
// the rings (cache+0x10 + ch*0x40000, index = source frame & 0xffff, frames written at cache+8) are read directly
// for the FIR. The original still runs every block into a private buffer (its state stays valid for fallback);
// its output is passed through unchanged whenever anything does not fit.

#define SIGNALSMITH_USE_ACCELERATE 1
#include "signalsmith-stretch/signalsmith-stretch.h"
#include <Accelerate/Accelerate.h>
#include <mach/mach_time.h>

constexpr int HN = 1 << 17;     // HF history frames per worker (2.7 s at 48 kHz)
constexpr int SEGMAX = HN / 2 - 512;
// largest block we handle: the stock render (6.1.7, 0x101b1c280) renders into two 1024-frame stack arrays without a
// bound check, so the host never sends more; anything bigger goes to the original untouched
constexpr int MAXN = 1024;
constexpr int64_t POSMAX = (int64_t)1 << 61;  // 2^29 source frames (3 h at 48 kHz): positions beyond are garbage
constexpr int64_t AHEADMAX = 2 * 65536;       // frames the cache may be refilled ahead in one call (refill stalls)
constexpr int NVOICE = 6;       // workers handled at once; more fall back to stock
constexpr int LFN = 1 << 16;    // LF ring, source frames
constexpr int FIRH = 4096;      // max FIR half length
constexpr int CHUNK = 4096;     // FIR frames per vDSP_conv call
constexpr int SEEKMAX = 16384;  // stretcher seek input frames


struct FakeOut {                // what the writer reads: ring size (floats, pow2), write index, ring, 2x2+ matrix
    int32_t size, w;
    float *buf;
    double m[8];
};
static_assert(sizeof(FakeOut) == 0x50, "writer layout");

enum { M_STOCK, M_FWD, M_BF, M_BFPLUS };

// A segment's fill, a small state machine over history indices (frames, wrapped by HN). Normal frames read h[q]
// and step q by dir; a join mixes h[pa + da*tk] out and h[pb + db*tk] in over X frames. Same joins as the
// prototype: forward seam E-X.. into S0-X.., top turn E-X.. into its mirror E-1.., bottom turn S0+X-1.. into S0..
struct Loop {
    int mode = M_BF;
    uint32_t E = 0, S0 = 0, X = 2, q = 0, pa = 0, pb = 0;
    int dir = 1, da = 1, db = 1;
    int32_t tk = -1;            // frames into the current join, -1 none
    bool coh = false;           // equal-gain joins (correlated seam halves), else equal power
    bool placed = false;        // forward loop start searched
    uint32_t Lp = 8;            // looped length before place_forward moves S0
    bool guarded = false;       // tail_guard applied (E moved before the next hit's attack)
    bool decd = false;          // dec computed (at the first join, history is complete then)
    float dec = 0;              // fill decay per frame (<= 0), param tail_decay x the looped part's log-level slope
};

struct Seg {                    // one slot's HF voice
    bool on = false;
    int64_t start = 0, next = 0;  // source onset, next onset (32.32)
    uint32_t seg0 = 0, len = 0;   // history index of the onset, verbatim frames
    int32_t j = 0, hc = 0;        // frames since the onset (negative in the pre-roll), history computed up to
    int32_t ending = -1;          // frames since the next slot started (fade out), -1 not yet
    // beats+: source LF verbatim from the onset (kick body), then a fade into the continuous stretched LF
    float vw = 1, env = 0, mx = 0;  // verbatim LF weight, its power envelope (5 ms), its peak
    float mn = 1e30f;               // lowest envelope since 45 ms (lf_rise)
    int32_t vfade = -1;             // frames into the fade, -1 not started
    float S = 1;                  // slot length, output frames
    Loop lp;
};

struct Voice {
    std::atomic<void *> self{nullptr};
    std::atomic<uint64_t> last{0};  // uptime ns of the last render, idle slots get reused (workers die silently)
    std::atomic<int> st_sr{0}, want_sr{0};  // stretcher configured for / requested sample rate (logger configures)
    // held for the whole render and while the logger reconfigures the stretcher: a voice is never used by two threads
    // (a reclaimed voice whose old worker resumes, or configure() freeing buffers under process()); try-lock only
    std::atomic<bool> busy{false};
    std::atomic<bool> fresh{false}, rst{false};  // claimed by a new worker / its worker was reset (read under busy)
    signalsmith::stretch::SignalsmithStretch<float> *st = nullptr;
    bool init = false, broken = false;
    int slow = 0;               // consecutive quarter seconds over the CPU budget
    double tused = 0;           // seconds spent / frames rendered in the current budget window
    int tframes = 0;
    int64_t texp = 0;           // clock expected at the next block
    int mode = M_BFPLUS;
    int sr2 = 0, fh = 0;        // FIR for this source rate, half length
    float fir[2 * FIRH + 1];
    int64_t lfw = 0;            // LF ring valid up to (source frame, exclusive)
    int64_t c0 = 0;             // clock at init (32.32)
    int64_t outf = 0, fed = 0;  // output frames since init, stretcher input frames fed
    bool hf_saved = false;
    float hf_ga = 0, hf_gb = 0;
    int seekLen = 0, lead = 0;  // stretcher input frames read ahead: seek length, extra lead (param lf_lead, ms)
    uint32_t w = 0;             // history allocation counter
    Seg sv[2];
    int cur = 0;                // index of the current slot's voice in sv
    float hl[HN], hr[HN];
    float ll[HN], lr[HN];       // the LF removed from hl/hr (beats+), same indices
    float ks[MAXN];             // per output frame: weight of the stretched LF (1 - verbatim weights)
    float senv = 0;             // stretched LF power envelope (5 ms)
    float lf[2][LFN];
    float scratch[CHUNK + 2 * FIRH + 8], conv[CHUNK];
    float in[2][SEEKMAX], lo[2][MAXN];
    float io[2 * MAXN], l[MAXN], r[MAXN];
};
static Voice g_voice[NVOICE];
static std::atomic<uint64_t> g_own{0}, g_loops{0}, g_slots{0}, g_faked{0};
static bool elog_rt_broken = false;  // set by the audio thread, logged by the logger
static std::atomic<uint64_t> g_finit{0}, g_fok{0}, g_fjump{0}, g_fhist{0}, g_flf{0}, g_fnext{0};
// invalid input or state seen by the audio thread (the block played stock instead); the logger prints them
enum { F_ARGS, F_STATE, F_RANGE, F_BUSY, F_NAN, F_COUNT };
static const char *const FNAME[F_COUNT] = {"args", "state", "range", "busy", "nan"};
static std::atomic<uint64_t> g_fault[F_COUNT];
static void fault(int why) { g_fault[why].fetch_add(1, std::memory_order_relaxed); }
static bool pos_ok(int64_t p) { return p >= 0 && p < POSMAX; }

static Voice *voice_for(void *self, bool claim) {
    uint64_t now = clock_gettime_nsec_np(CLOCK_UPTIME_RAW);
    for (Voice &v : g_voice)
        if (v.self.load(std::memory_order_acquire) == self) {
            v.last.store(now, std::memory_order_relaxed);
            return &v;
        }
    if (!claim) return nullptr;
    for (Voice &v : g_voice) {
        void *e = v.self.load(std::memory_order_acquire);
        // signed: another thread may have stamped `last` after we read `now`; unsigned, that wrapped to "idle for
        // ages" and the voice was taken from under a worker rendering it (the 2026-11-29 engine crashes)
        if (e && (int64_t)(now - v.last.load(std::memory_order_relaxed)) < 5000000000LL) continue;
        if (v.self.compare_exchange_strong(e, self)) {
            v.last.store(now, std::memory_order_relaxed);
            v.fresh.store(true, std::memory_order_release);
            return &v;
        }
    }
    return nullptr;
}

// Logger thread / install: (re)configure stretchers. One device rate at a time, so as soon as any worker asks for a
// rate, every slot is configured for it (a new worker then finds its stretcher ready instead of rendering stock
// until the next logger pass, which would be most of an offline bounce). The rate is remembered across launches.
static int g_dev_sr = 0;
static void configure_stretchers(int default_sr, const char *remember) {
    if (!g_dev_sr) {
        FILE *f = fopen(remember, "r");
        if (!f || fscanf(f, "%d", &g_dev_sr) != 1 || g_dev_sr < 22050 || g_dev_sr > 192000) g_dev_sr = default_sr;
        if (f) fclose(f);
    }
    for (Voice &v : g_voice) {
        int w = v.want_sr.exchange(0, std::memory_order_acq_rel);
        if (w && w != g_dev_sr) {
            g_dev_sr = w;
            if (FILE *f = fopen(remember, "w")) fprintf(f, "%d\n", w), fclose(f);
        }
    }
    for (Voice &v : g_voice) {
        if (!v.st) v.st = new signalsmith::stretch::SignalsmithStretch<float>(12345);
        int want = g_dev_sr;
        if (v.st_sr.load(std::memory_order_acquire) == want) continue;
        if (v.busy.exchange(true, std::memory_order_acquire)) continue;  // rendering now: next pass
        v.st_sr.store(0, std::memory_order_release);  // not usable while it changes
        v.st->configure(2, want * 60 / 1000, want * 15 / 1000);
        v.st_sr.store(want, std::memory_order_release);
        v.busy.store(false, std::memory_order_release);
        elog("stretcher %p configured for %d Hz", (void *)&v, want);
    }
}

static inline uint32_t hx(uint32_t i) { return i & (HN - 1); }
static inline float rcos(float u) { return 0.5f - 0.5f * __builtin_cosf(3.14159265f * u); }

// Crossfade gains at u in (0, 1): equal-gain raised cosine for coherent signals, else equal power on a raised-cosine
// time base (plain sin/cos has a slope corner at the ends, which is audible as a tick).
static inline void xfade(float u, bool coh, float *go, float *gi) {
    float v = rcos(u);
    if (coh) { *gi = v; *go = 1 - v; }
    else { *gi = __builtin_sinf(1.5707964f * v); *go = __builtin_cosf(1.5707964f * v); }
}

// Normalised correlation (mean included, so value, slope and DC must all match) of n frames from a and from b.
static float ncorr(const Voice *v, uint32_t a, uint32_t b, uint32_t n) {
    float xy = 0, xx = 0, yy = 0;
    for (uint32_t i = 0; i < n; i++) {
        float x = v->hl[hx(a + i)] + v->hr[hx(a + i)], y = v->hl[hx(b + i)] + v->hr[hx(b + i)];
        xy += x * y, xx += x * x, yy += y * y;
    }
    return xy / __builtin_sqrtf(xx * yy + 1e-20f);
}

// Least-squares slope of ln(5 ms RMS) of the mono history over [a, a + n), per frame, clamped to
// [-ln(1000) per 50 ms, 0]. Same as decaySlope() in engine/proto/proto.cpp.
static float decay_slope(const Voice *v, uint32_t a, uint32_t n, int sr) {
    uint32_t F = sr / 200 > 0 ? sr / 200 : 1, k = n / F;
    if (k < 3) return 0;
    double sx = 0, sy = 0, sxx = 0, sxy = 0;
    for (uint32_t i = 0; i < k; i++) {
        double e = 0;
        for (uint32_t f = 0; f < F; f++) {
            uint32_t q = hx(a + i * F + f);
            double m = 0.5 * (v->hl[q] + v->hr[q]);
            e += m * m;
        }
        double x = (i + 0.5) * F, y = __builtin_log(__builtin_sqrt(e / F) + 1e-12);
        sx += x, sy += y, sxx += x * x, sxy += x * y;
    }
    double s = (k * sxy - sx * sy) / (k * sxx - sx * sx), lo = -__builtin_log(1000.0) / (0.05 * sr);
    return (float)(s < lo ? lo : s > 0 ? 0 : s);
}

static double hrms(const Voice *v, uint32_t a, uint32_t n) {
    double e = 0;
    for (uint32_t i = 0; i < n; i++) {
        uint32_t q = hx(a + i);
        double m = 0.5 * (v->hl[q] + v->hr[q]);
        e += m * m;
    }
    return __builtin_sqrt(e / (n ? n : 1)) + 1e-12;
}

// tail_guard G ms: the next hit's attack often starts a few ms before its onset; looping it would repeat it. The
// first 1 ms frame in the last G ms whose RMS is over twice the 10 ms before them becomes the loop end (never before
// 60 % of the segment). Needs the history up to len. Same as guardEnd() in engine/proto/proto.cpp.
static void guard_end(Voice *v, Seg &g, int sr) {
    Loop &p = g.lp;
    p.guarded = true;
    uint32_t F = sr / 1000 > 0 ? sr / 1000 : 1, G = (uint32_t)(prm(P_TAIL_GUARD) + 0.5f) * F;
    if (G + 10 * F > g.len || g.len - G - 10 * F < g.len * 6 / 10) return;
    uint32_t a = g.seg0 + g.len - G;
    double base = hrms(v, a - 10 * F, 10 * F);
    for (uint32_t f = a; f + F <= g.seg0 + g.len; f += F)
        if (hrms(v, f, F) > 2 * base + 1e-5) {
            p.E = f;
            p.S0 = f - p.Lp;
            return;
        }
}

// ---- source side

struct Src {
    void *self, *src;
    uint8_t *cache;
    int64_t written() const { return *(const int64_t *)(cache + 8); }
    const float *ring(int c) const { return (const float *)(cache + 0x10 + ((uintptr_t)c << 18)); }
    // make frames up to idx (inclusive) available; false if the cache cannot hold [lo, idx]
    bool ensure(int64_t lo, int64_t idx) const {
        int64_t w0 = written();
        if (idx < 0 || idx > (POSMAX >> 32) || lo > idx || idx + 9 - w0 > AHEADMAX) { fault(F_RANGE); return false; }
        if (idx + 9 > w0) g_fetch(cache, src, (idx - 8) << 32, 0);
        int64_t w = written();
        return idx < w && lo >= w - 65536 + 16;
    }
};

// Zero-phase low-pass FIR, |H|^2 = 1/(1+(f/120)^4): h(t) = wc/(2 sqrt2) e^-a (cos a + sin a), a = wc|t|/sqrt2.
static void make_fir(Voice *v, int sr2) {
    const double wc = 2 * 3.14159265358979 * 120.0, s2 = 1.4142135623731;
    int H = sr2 / 50;  // 20 ms: tail below 3e-5
    if (H > FIRH) H = FIRH;
    double sum = 0;
    for (int k = -H; k <= H; k++) {
        double a = wc * (k < 0 ? -k : k) / sr2 / s2;
        double h = std::exp(-a) * (std::cos(a) + std::sin(a));
        v->fir[k + H] = (float)h;
        sum += h;
    }
    for (int k = 0; k <= 2 * H; k++) v->fir[k] = (float)(v->fir[k] / sum);
    v->fh = H;
    v->sr2 = sr2;
}

// LF ring up to source frame `upto` (exclusive).
static bool ensure_lf(Voice *v, const Src &s, int64_t upto) {
    if (upto <= v->lfw) return true;
    if (upto - v->lfw > LFN / 2) return false;
    const int H = v->fh;
    if (!s.ensure(v->lfw - H, upto + H)) return false;
    while (v->lfw < upto) {
        int m = (int)(upto - v->lfw < CHUNK ? upto - v->lfw : CHUNK);
        for (int c = 0; c < 2; c++) {
            const float *rg = s.ring(c);
            int64_t a = v->lfw - H;
            for (int i = 0; i < m + 2 * H; i++) v->scratch[i] = a + i < 0 ? 0.0f : rg[(a + i) & 0xffff];
            vDSP_conv(v->scratch, 1, v->fir, 1, v->conv, 1, m, 2 * H + 1);  // symmetric: correlation = convolution
            float *d = v->lf[c];
            for (int i = 0; i < m; i++) d[(v->lfw + i) & (LFN - 1)] = v->conv[i];
        }
        v->lfw += m;
    }
    return true;
}

static inline float lf_at(const Voice *v, int c, int64_t pos) {
    int64_t i = pos >> 32;
    float f = (float)(uint32_t)pos * 2.3283064e-10f;
    return v->lf[c][i & (LFN - 1)] * (1 - f) + v->lf[c][(i + 1) & (LFN - 1)] * f;
}

// History of a segment up to frame `upto` (exclusive): source at start + j*ratio, minus LF when split.
static bool ensure_hist(Voice *v, const Src &s, Seg &g, int32_t upto, int64_t rfx) {
    if (upto > (int32_t)g.len) upto = g.len;
    if (upto <= g.hc) return true;
    int64_t p0 = g.start + (int64_t)g.hc * rfx, p1 = g.start + (int64_t)upto * rfx;
    if (!s.ensure((p0 >> 32) - 8, (p1 >> 32) + 9)) return false;
    bool split = v->mode == M_BFPLUS;
    if (split && !ensure_lf(v, s, (p1 >> 32) + 2)) return false;
    if (split && (p0 >> 32) < v->lfw - LFN + 4) return false;
    for (int32_t j = g.hc; j < upto; j++) {
        int64_t p = g.start + (int64_t)j * rfx;
        float L = g_fetch(s.cache, s.src, p, 0), R = g_fetch(s.cache, s.src, p, 1);
        uint32_t k = hx(g.seg0 + j);
        if (split) {
            float a = lf_at(v, 0, p), b = lf_at(v, 1, p);
            L -= a, R -= b;
            v->ll[k] = a, v->lr[k] = b;
        }
        v->hl[k] = L;
        v->hr[k] = R;
    }
    g.hc = upto;
    return true;
}

// ---- HF voices

static int64_t next_onset(void *src, int64_t pos) {
    const int64_t *b = *(int64_t *const *)((uint8_t *)src + 0x40048), *e = *(int64_t *const *)((uint8_t *)src + 0x40050);
    if (!b || e < b || e - b > 100000) return INT64_MIN;  // not an onset vector
    for (const int64_t *p = b; p < e; p++)  // elements are whole source frames, like the render's search
        if (*p > (pos >> 32)) {
            if (*p >= (POSMAX >> 32)) { fault(F_STATE); return INT64_MIN; }
            return *p << 32;
        }
    return INT64_MAX;
}

static void seg_start(Voice *v, Seg &g, int64_t start, int64_t next, int64_t x4, int64_t rfx, int PR, int sr, int mode) {
    // a slice longer than the history splits into equal parts (proto --max-seg): the next part starts at a virtual
    // onset, next_onset() from there finds the real one again
    if (next != INT64_MAX && (uint64_t)((next - start) / rfx) > (uint64_t)SEGMAX) {
        uint64_t k = ((uint64_t)((next - start) / rfx) + SEGMAX - 1) / SEGMAX;
        next = start + (int64_t)((uint64_t)(next - start) / k);
    }
    g.on = true;
    g.start = start;
    g.next = next;
    uint64_t len = next == INT64_MAX ? SEGMAX : (uint64_t)((next - start) / rfx);
    g.len = len > (uint64_t)SEGMAX ? SEGMAX : (uint32_t)len;
    g.S = next == INT64_MAX ? 1e9f : (float)((double)(next - start) / (double)x4);
    g.seg0 = v->w + PR + 64;
    v->w = g.seg0 + g.len;
    g.j = -PR;
    g.hc = -PR;
    g.ending = -1;
    g.mn = 1e30f;
    g.vw = 1, g.env = 0, g.mx = 0, g.vfade = mode == M_BFPLUS ? -1 : 1 << 30;
    // loop: the last 35 % (prototype loop-frac), joins a quarter of it, 5..15 ms
    Loop &p = g.lp;
    p.mode = mode == M_FWD ? M_FWD : M_BF;
    float frac = prm(P_LOOP_FRAC) < 0.1f ? 0.1f : prm(P_LOOP_FRAC) > 0.5f ? 0.5f : prm(P_LOOP_FRAC);
    uint32_t Lp = (uint32_t)(g.len * frac + 0.5f);
    if (Lp < 8) Lp = 8;
    uint32_t X = Lp / 4, lo = (uint32_t)sr / 200, hi = (uint32_t)sr * 15 / 1000;
    X = X < lo ? lo : X > hi ? hi : X;
    if (X > Lp / 2 - 1) X = Lp / 2 - 1;
    if (X < 2) X = 2;
    p.E = g.seg0 + g.len;
    p.S0 = p.E - Lp;
    p.X = X;
    p.q = g.seg0;
    p.dir = 1;
    p.tk = -1;
    p.coh = false;
    p.placed = p.mode != M_FWD || g.len < 4 * X;
    p.decd = false;
    p.guarded = prm(P_TAIL_GUARD) <= 0;
    p.Lp = Lp;
    p.dec = 0;
    g_slots.fetch_add(1, std::memory_order_relaxed);
}

static void begin_join(Loop &p, uint32_t pa, int da, uint32_t pb, int db) {
    p.pa = pa, p.da = da, p.pb = pb, p.db = db, p.tk = 0;
}

// forward loop start: best normalised correlation of the X frames before s with the segment's last X (+-10 ms)
static void place_forward(Voice *v, Seg &g, int sr) {
    Loop &p = g.lp;
    uint32_t Lp = p.E - p.S0, R = (uint32_t)sr / 100 < Lp / 4 ? (uint32_t)sr / 100 : Lp / 4;
    float bc = -2;
    uint32_t best = p.S0;
    for (uint32_t s = p.E - Lp - R; s != p.E - Lp + R + 1; s++) {
        if (s - p.X < g.seg0 + g.len / 4 || p.E - s < 2 * p.X) continue;
        float c = ncorr(v, s - p.X, p.E - p.X, p.X);
        if (c > bc) bc = c, best = s;
    }
    p.S0 = best;
    p.coh = bc > 0.7f;
    p.placed = true;
    g_loops.fetch_add(1, std::memory_order_relaxed);
}

// One HF sample of a segment voice at its frame j >= 0 (verbatim, then the fill); advances the loop.
static void loop_sample(Voice *v, Seg &g, float *L, float *R, int sr) {
    Loop &p = g.lp;
    if (p.tk < 0) {
        if (p.dir > 0 && p.q == p.E - p.X) {
            if (!p.placed) place_forward(v, g, sr);
            if (!p.decd) {
                float k = prm(P_TAIL_DECAY);
                p.dec = k > 0 ? k * decay_slope(v, p.E - p.Lp, p.Lp, sr) : 0;
                p.decd = true;
            }
            if (p.mode == M_FWD) begin_join(p, p.E - p.X, 1, p.S0 - p.X, 1);
            else begin_join(p, p.E - p.X, 1, p.E - 1, -1);
        } else if (p.dir < 0 && p.q == p.S0 + p.X - 1) {
            begin_join(p, p.S0 + p.X - 1, -1, p.S0, 1);
        }
    }
    if (p.tk >= 0) {
        float go, gi;
        xfade((float)(p.tk + 1) / (p.X + 1), p.coh, &go, &gi);
        uint32_t ra = p.pa + p.da * p.tk, rb = p.pb + p.db * p.tk, qa = hx(ra), qb = hx(rb);
        if (p.dec < 0) {  // material re-read late gets quieter: exp(dec * (output offset - source offset))
            go *= __builtin_expf(p.dec * (float)(g.j - (int32_t)(ra - g.seg0)));
            gi *= __builtin_expf(p.dec * (float)(g.j - (int32_t)(rb - g.seg0)));
        }
        *L = v->hl[qa] * go + v->hl[qb] * gi;
        *R = v->hr[qa] * go + v->hr[qb] * gi;
        if (++p.tk < (int32_t)p.X) return;
        p.tk = -1;
        if (p.mode == M_FWD) p.q = p.S0, p.dir = 1;
        else if (p.da > 0) p.q = p.E - 1 - p.X, p.dir = -1;
        else p.q = p.S0 + p.X, p.dir = 1;
        return;
    }
    uint32_t q = hx(p.q);
    float gq = p.dec < 0 ? __builtin_expf(p.dec * (float)(g.j - (int32_t)(p.q - g.seg0))) : 1.0f;
    *L = v->hl[q] * gq;
    *R = v->hr[q] * gq;
    p.q += p.dir;
}

// ---- render

static void passthrough(Voice *v, void *out, int n, int frames) {
    int m = frames < n ? frames : n;
    for (int i = 0; i < m; i++) { v->l[i] = v->io[2 * i]; v->r[i] = v->io[2 * i + 1]; }
    if (m > 0) g_writer(out, m, v->l, v->r);
}

static bool init_voice(Voice *v, const Src &s, int64_t t0, int64_t x4, int64_t rfx, int sr, int sr2, int PR) {
    if (v->sr2 != sr2) make_fir(v, sr2);
    v->c0 = t0;
    v->outf = 0;
    v->sv[0].on = v->sv[1].on = false;
    v->cur = 0;
    // current segment from the onset vector: its slot started at clock = its onset
    int64_t next = next_onset(s.src, t0);
    if (next == INT64_MIN) return false;
    int64_t start = at<int64_t>(s.self, START);
    if (!pos_ok(start)) fault(F_STATE), start = t0;
    if (start > t0 || (next != INT64_MAX && start >= next)) start = t0;
    if ((t0 - start) / x4 > 4 * SEGMAX) start = t0;  // far past its onset: start the segment here, no long skip
    int64_t lo = ((start < t0 ? start : t0) >> 32) - 4 * PR - 8;
    v->lfw = lo < 0 ? 0 : lo;
    if (v->mode == M_BFPLUS) {
        const double rate = (double)x4 / (double)rfx;
        v->seekLen = v->st->outputSeekLength((float)rate);
        if (v->seekLen <= 0 || v->seekLen > SEEKMAX) return false;
        int64_t pmax = t0 + (int64_t)v->seekLen * rfx;
        if (!ensure_lf(v, s, (pmax >> 32) + 2)) return false;
        for (int k = 0; k < v->seekLen; k++) {
            int64_t p = t0 + (int64_t)k * rfx;
            v->in[0][k] = lf_at(v, 0, p);
            v->in[1][k] = lf_at(v, 1, p);
        }
        float *ins[2] = {v->in[0], v->in[1]};
        v->st->reset();
        v->st->outputSeek(ins, v->seekLen);
        v->fed = v->seekLen;
        v->lead = (int)(prm(P_LF_LEAD) * sr / 1000.0f * rate);  // in input frames; filled in by the first block
    }
    Seg &g = v->sv[0];
    seg_start(v, g, start, next, x4, rfx, PR, sr, v->mode);
    int32_t j = (int32_t)((t0 - start) / x4);
    // skip ahead to the clock: pre-roll and verbatim frames already passed
    // a first join (or the guard) inside the skip needs the whole segment
    bool all = (int64_t)j + 1 + (int32_t)(g.lp.X + prm(P_TAIL_GUARD) * sr / 1000) >= (int64_t)g.len;
    if (!ensure_hist(v, s, g, all ? (int32_t)g.len : j + 1, rfx)) return false;
    if (all && !g.lp.guarded) guard_end(v, g, sr);
    for (g.j = 0; g.j < j; g.j++) { float a, b; loop_sample(v, g, &a, &b, sr); }
    if (j < 0) g.j = 0;
    v->init = true;
    return true;
}

// Only called for Beats+ clips (tail 3 from the Java side; the hook shows the worker Ping-pong while it runs).
static bool own_render(void *self, void *src, void *out, int n, int64_t x4, float ratio, float semi, int64_t *ret) {
    if (!g_writer || !g_fetch || !src) return false;
    if (n < 1 || n > MAXN) { fault(F_ARGS); return false; }
    const int sr = at<int32_t>(self, 0x10), sr2 = (int)(sr * ratio + 0.5f);  // source frames per second
    const int mode = (int)(prm(P_MODE) + 0.5f);
    // signature gate: pure sample-rate conversion (no pitch), slow-down, onset slicing, Grain/Ping-pong tail
    if (mode == M_STOCK || mode > M_BFPLUS) return false;
    // ratio = per-frame read step of the voices (1 for tempo-only stretching at matching rates), semi = pitch
    if (sr < 22050 || sr > 192000 || sr2 < 8000 || sr2 > 192000 || semi != 0.0f || !(ratio > 0.5f && ratio < 1.2f))
        return false;
    const int64_t rfx = (int64_t)((double)ratio * 4294967296.0 + 0.5);
    if (x4 < rfx / 4 || x4 >= rfx) return false;  // 0.25 <= rate < 1
    if (at<int32_t>(src, 0x40088) != 0) return false;  // onset slicing only
    Voice *v = voice_for(self, true);
    if (!v) return false;
    if (v->busy.exchange(true, std::memory_order_acquire)) { fault(F_BUSY); return false; }
    struct Unlock { Voice *v; ~Unlock() { v->busy.store(false, std::memory_order_release); } } unlock{v};
    if (v->self.load(std::memory_order_acquire) != self) { fault(F_BUSY); return false; }  // taken over meanwhile
    if (v->fresh.exchange(false, std::memory_order_acq_rel)) v->init = false, v->broken = false;
    if (v->rst.exchange(false, std::memory_order_acq_rel)) v->init = false;
    if (v->broken) return false;
    const bool plus = mode == M_BFPLUS;
    if (plus && v->st_sr.load(std::memory_order_acquire) != sr) {
        v->want_sr.store(sr, std::memory_order_release);  // the logger configures it; stock until then
        return false;
    }
    const uint64_t tstart = mach_absolute_time();
    const int64_t t0 = at<int64_t>(self, T_CLK);

    // the original keeps its state current; its audio is our fallback
    FakeOut fo{2 * MAXN, 0, v->io, {1, 0, 1, 0, 1, 0, 0, 0}};
    if (v->hf_saved) put<float>(self, GAIN_A, v->hf_ga), put<float>(self, GAIN_B, v->hf_gb), v->hf_saved = false;
    *ret = g_orig(self, src, &fo, n, x4, ratio, semi);
    g_own.fetch_add(1, std::memory_order_relaxed);
    if (prm(P_HOSTFIX) > 0.5f) {  // experiment: does the host read the voice gains?
        v->hf_ga = at<float>(self, GAIN_A), v->hf_gb = at<float>(self, GAIN_B), v->hf_saved = true;
        put<float>(self, GAIN_A, 1.0f);
        if (prm(P_HOSTFIX) > 1.5f) put<float>(self, GAIN_B, 1.0f);
    }
    if (t0 != 0 && !pos_ok(t0)) fault(F_RANGE);
    if (fo.w != 2 * n || prm(P_RENDER) < 1.5f || !pos_ok(t0) || t0 == 0) {
        v->init = false;
        passthrough(v, out, n, fo.w / 2);
        return true;
    }
    const int PR = (int)(prm(P_PREROLL) * sr / 1000) > 0 ? (int)(prm(P_PREROLL) * sr / 1000) : 1, FO = (int)(prm(P_OVERLAP) * sr / 1000) > 0 ? (int)(prm(P_OVERLAP) * sr / 1000) : 1;
    Src s{self, src, (uint8_t *)self + 0x18};
    // x4 jitters in its last bits from block to block, so continuity is checked with a 1-frame tolerance
    int64_t dt = t0 - v->texp;
    if (v->init && (v->mode != mode || dt > rfx || dt < -rfx)) v->init = false, g_fjump.fetch_add(1);
    v->texp = t0 + (int64_t)n * x4;  // jump, tempo or mode change
    v->mode = mode;
    if (!v->init && !init_voice(v, s, t0, x4, rfx, sr, sr2, PR)) {
        g_finit.fetch_add(1);
        passthrough(v, out, n, n);
        return true;
    }
    float envp = prm(P_ENVELOPE);
    if (envp < 0) envp = mode == M_FWD ? 60.0f : 100.0f;
    const float env = envp < 0.1f ? 0.001f : envp > 100 ? 1.0f : envp / 100.0f, lenv = __builtin_logf(env);
    const int32_t XM = sr * 15 / 1000 + 4;
    const int32_t VA0 = sr * 45 / 1000, VA1 = (int32_t)(prm(P_LF_HOLD) * sr / 1000), VX = (int32_t)(prm(P_LF_FADE) * sr / 1000) > 0 ? (int32_t)(prm(P_LF_FADE) * sr / 1000) : 1;
    const float ENVK = 1.0f / (sr / 200);

    bool ok = true;
    // LF first (the verbatim kick LF hands over to it when their levels meet): continuous stretch, input = LF at the clock + seekLen ahead
    if (plus) {
        int64_t target = (int64_t)((double)(v->texp - v->c0) / (double)rfx + 0.5) + v->seekLen + v->lead;
        int cnt = (int)(target - v->fed);
        int64_t pmax = v->c0 + (target + 1) * rfx;
        if (cnt < 0 || cnt > SEEKMAX || !ensure_lf(v, s, (pmax >> 32) + 2)) {
            ok = false;
            g_flf.fetch_add(1);
        } else {
            for (int k = 0; k < cnt; k++) {
                int64_t p = v->c0 + (v->fed + k) * rfx;
                v->in[0][k] = lf_at(v, 0, p);
                v->in[1][k] = lf_at(v, 1, p);
            }
            float *ins[2] = {v->in[0], v->in[1]}, *outs[2] = {v->lo[0], v->lo[1]};
            v->st->process(ins, cnt, outs, n);
            v->fed = target;
            const float dbg = prm(P_RENDER);
            if (dbg > 6.5f)  // render=7: the source through the worker's fetch at the clock (diagnostic)
                for (int i = 0; i < n; i++)
                    v->lo[0][i] = g_fetch(s.cache, src, t0 + i * x4, 0), v->lo[1][i] = g_fetch(s.cache, src, t0 + i * x4, 1);
            else if (dbg > 5.5f)  // render=6: the LF ring read at the clock, no stretch (diagnostic)
                for (int i = 0; i < n; i++) v->lo[0][i] = lf_at(v, 0, t0 + i * x4), v->lo[1][i] = lf_at(v, 1, t0 + i * x4);
        }
    }
    // HF: make the history this block reads available, then mix the slot voices
    for (int i = 0; i < n && ok; i++) {
        Seg &c = v->sv[v->cur];
        int64_t clock = t0 + (int64_t)i * x4;
        // the next slot's pre-roll starts PR frames before the clock reaches its onset
        if (c.next != INT64_MAX && !v->sv[v->cur ^ 1].on && clock + (int64_t)PR * x4 >= c.next) {
            int64_t nn = next_onset(src, c.next);
            if (nn == INT64_MIN) { ok = false; g_fnext.fetch_add(1); break; }
            seg_start(v, v->sv[v->cur ^ 1], c.next, nn, x4, rfx, PR, sr, mode);
        }
        float L = 0, R = 0, vsum = 0;
        if (plus) v->senv += (v->lo[0][i] * v->lo[0][i] + v->lo[1][i] * v->lo[1][i] - v->senv) * ENVK;
        for (int k = 0; k < 2; k++) {
            Seg &g = v->sv[k];
            if (!g.on) continue;
            if (g.j == 0 && k != v->cur) {  // the incoming hit reaches its onset: it is the current slot now
                v->sv[v->cur].ending = 0;
                v->cur = k;
            }
            if (g.hc <= g.j + 1 && !ensure_hist(v, s, g, g.j + n - i + XM, rfx)) { ok = false; g_fhist.fetch_add(1); break; }
            float a, b, wgt;
            if (g.j < 0) {
                uint32_t q = hx(g.seg0 + g.j);
                a = v->hl[q], b = v->hr[q];
                wgt = rcos((g.j + PR + 0.5f) / PR);
            } else {
                if (!g.lp.guarded && g.lp.q + g.lp.X + (uint32_t)(prm(P_TAIL_GUARD) * sr / 1000) >= g.lp.E) {
                    if (!ensure_hist(v, s, g, g.len, rfx)) { ok = false; break; }
                    guard_end(v, g, sr);
                }
                if (g.lp.tk < 0 && g.lp.dir > 0 && g.lp.q == g.lp.E - g.lp.X && !ensure_hist(v, s, g, g.len, rfx)) {
                    ok = false;
                    break;
                }
                loop_sample(v, g, &a, &b, sr);
                wgt = env >= 1.0f ? 1.0f : __builtin_expf(lenv * ((float)g.j < g.S ? g.j / g.S : 1.0f));
            }
            float vw = 0;
            if (g.vfade < VX) {  // verbatim LF until it is no louder than the stretched LF (>= 45 ms, <= lf_hold), then a VX fade
                int32_t lim = (int32_t)g.len - VX;
                if (g.j < 0) {
                    vw = wgt;  // pre-roll: rises with the HF pre-roll
                } else {
                    if (g.vfade < 0) {
                        uint32_t q = hx(g.seg0 + g.j);
                        g.env += (v->ll[q] * v->ll[q] + v->lr[q] * v->lr[q] - g.env) * ENVK;
                        if (g.env > g.mx) g.mx = g.env;
                        if (g.j >= VA0 && g.env < g.mn) g.mn = g.env;
                        // lf_rise: the LF rose that far over its low since 45 ms = a new note, the stretched LF plays it
                        bool rise = g.j >= VA0 && prm(P_LF_RISE) > 0 && g.env > prm(P_LF_RISE) * g.mn + 1e-12f;
                        if ((g.j >= VA0 && g.env <= prm(P_LF_DROP) * v->senv) || rise || g.j >= VA1 || g.j >= lim) g.vfade = 0;
                    }
                    vw = g.vfade < 0 ? 1.0f : 1.0f - rcos((g.vfade + 0.5f) / VX);
                    if (g.vfade >= 0) g.vfade++;
                }
                if (g.j < (int32_t)g.len) {
                    uint32_t q = hx(g.seg0 + g.j);
                    a += v->ll[q] * vw / (g.j < 0 ? wgt : 1.0f);
                    b += v->lr[q] * vw / (g.j < 0 ? wgt : 1.0f);
                } else {
                    vw = 0, g.vfade = VX;
                }
            }
            if (g.ending >= 0) {
                float f = 0.5f + 0.5f * __builtin_cosf(3.14159265f * (g.ending + 0.5f) / FO);
                wgt *= f;
                vw *= f;
                if (++g.ending >= FO) g.on = false;
            }
            vsum += vw;
            L += a * wgt;
            R += b * wgt;
            g.j++;
        }
        v->l[i] = L;
        v->r[i] = R;
        v->ks[i] = vsum >= 1.0f ? 0.0f : 1.0f - vsum;
    }
    if (ok && plus) {
        const float dbg = prm(P_RENDER), kh = dbg > 4.5f ? 0.0f : 1.0f, kl = dbg > 3.5f && dbg < 4.5f ? 0.0f : 1.0f;
        for (int i = 0; i < n; i++)  // render=4: HF only, 5: LF only (diagnostics)
            v->l[i] = v->l[i] * kh + v->lo[0][i] * kl * v->ks[i], v->r[i] = v->r[i] * kh + v->lo[1][i] * kl * v->ks[i];
    }
    v->outf += n;
    if (!ok) g_fok.fetch_add(1);
    if (!ok) {  // source not reachable as expected: stock audio, start over next block
        v->init = false;
        passthrough(v, out, n, n);
        return true;
    }
    // CPU budget: more than a quarter of real time for a whole second -> stock for this worker
    static mach_timebase_info_data_t tb;
    if (!tb.denom) mach_timebase_info(&tb);
    v->tused += (double)(mach_absolute_time() - tstart) * tb.numer / tb.denom * 1e-9;
    v->tframes += n;
    if (v->tframes >= sr / 4) {
        v->slow = v->tused > 0.25 * v->tframes / sr ? v->slow + 1 : 0;
        if (v->slow >= 4) v->broken = true, elog_rt_broken = true;
        v->tused = 0;
        v->tframes = 0;
    }
    // anything non-finite or far out of range: stock audio for this worker from now on (the host mutes on NaN)
    float pk = 0;
    for (int i = 0; i < n; i++) pk = __builtin_fmaxf(pk, __builtin_fmaxf(__builtin_fabsf(v->l[i]), __builtin_fabsf(v->r[i])));
    if (!(pk < 8.0f)) {
        fault(F_NAN);
        v->broken = true;
        v->init = false;
        passthrough(v, out, n, n);
        return true;
    }
    if (prm(P_RENDER) > 2.5f && prm(P_RENDER) < 3.5f)  // diagnostic: a ramp tone instead of the audio, to see what the host keeps
        for (int i = 0; i < n; i++) v->l[i] = v->r[i] = 0.05f * __builtin_sinf(6.2831853f * 200.0f * (float)((v->outf - n + i) % sr) / sr);
    g_writer(out, n, v->l, v->r);
    return true;
}
