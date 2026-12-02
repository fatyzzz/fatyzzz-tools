// F-Beats on warp mode id 4 (STRETCH_SUBBANDS_24): MK2TimeStretchWorker<24,2> / <24,1> render + reset replaced
// Included by engine.cpp. The hooks are the same on every platform (the object
// layout is the same); the checks and the vtable swap are per platform: arm64 macOS at the end of this
// file, x86-64 in the prebuilt libraries.
// The stock render is never called for these workers: the fz state (fbeats.h) lives in the worker's own zeroed POD
// block this+0x80060, which only the stock render/fill would write. Source through Slice's fetch on the embedded
// reader this+0x18, output through the same writer. Any failed check at load = both classes stay stock.
#pragma once
#include "fbeats_rev.h"

namespace fbh {
// The factory zeroes this+0x80050.. (0x2a00128 stereo / 0x18000c8 mono), but the first 8 bytes are live: the
// pointer array of the filterbank object at this+0x80030, which the reader's destructor frees. Start behind it.
constexpr uintptr_t POD = 0x80060;
constexpr size_t POD_BYTES[2] = {0x2a00128 - 0x10, 0x18000c8 - 0x10};
static_assert(sizeof(fb::State) + 64 <= POD_BYTES[1], "fz state must fit the mono worker's block");

struct Cls {
    uintptr_t *vt;
    RenderFn orig;
    ResetFn orig_reset;
};
static Cls g_cls[2];  // 0 stereo, 1 mono
static std::atomic<uint64_t> g_blocks{0}, g_resets{0}, g_silent{0}, g_raw{0}, g_restart{0}, g_bad{0}, g_ns{0}, g_frames{0};
static std::atomic<uint32_t> g_maxus{0};
static std::atomic<uint64_t> g_kns[4], g_kfr[4];
static std::atomic<int64_t> g_hold[4];
static int64_t g_rvmax[9];  // fb::g_rv of the worst reversed block (logger only; a torn read garbles one line)
static std::atomic<uint32_t> g_mx[2][2];  // worst block, us: [reversed][first 16 blocks after a start]
// first block after a reset, for the log (written by the audio thread, read by the logger; a torn read only garbles a line)
struct Dbg { std::atomic<uint32_t> seq; int64_t v[12]; float f[3]; int non; int64_t on[1024]; uint64_t raw[8][32]; };
static Dbg g_dbg;

struct Ctx {
    uint8_t *cache;
    void *src;
    int64_t base, rfx;  // 32.32: source position of ring frame 0, source frames per ring frame
};
static inline int64_t written(const uint8_t *cache) { return *(const int64_t *)(cache + 8); }

// frames [f0, f0+m) of the stream at the engine rate; the reader ring is refilled sequentially by fetch itself
static bool read_src(void *ctx, int64_t f0, int m, float *l, float *r) {
    const Ctx &c = *(const Ctx *)ctx;
    const int64_t p0 = c.base + f0 * c.rfx, p1 = p0 + (int64_t)(m - 1) * c.rfx, hi = (p1 >> 32) + 10;
    int64_t w = written(c.cache);
    if (p0 < 0 || hi > ((int64_t)1 << 29) || hi - w > 2 * 65536) return false;
    if (hi > w) g_fetch(c.cache, c.src, (p1 >> 32) << 32, 0), w = written(c.cache);
    if (hi > w || (p0 >> 32) - 10 < w - 65536 + 16) return false;  // pages not loaded / fell out of the ring
    if (c.rfx == ((int64_t)1 << 32) && !(p0 & 0xffffffff)) {
        const float *L = (const float *)(c.cache + 0x10), *R = (const float *)(c.cache + 0x40010);
        for (int i = 0; i < m; i++) l[i] = L[((p0 >> 32) + i) & 0xffff], r[i] = R[((p0 >> 32) + i) & 0xffff];
        return true;
    }
    for (int i = 0; i < m; i++) {
        l[i] = g_fetch(c.cache, c.src, p0 + i * c.rfx, 0);
        r[i] = g_fetch(c.cache, c.src, p0 + i * c.rfx, 1);
    }
    return true;
}

static inline fb::State *state(void *self) { return (fb::State *)((uint8_t *)self + POD); }
// what does not belong to fb::State, right behind it in the same block
struct Extra {
    int64_t rfx, base, org;  // org = sample frame the stream starts at (src+0x40080 before the first read)
    uint32_t dbg, nblk, pf;
};
static inline Extra *extra(void *self) { return (Extra *)((uint8_t *)self + POD + ((sizeof(fb::State) + 15) & ~(size_t)15)); }
// reversed clips: the queue of rendered slices and its ring (one channel for the mono worker), behind Extra
static inline fb::Rev *rev(void *self) { return (fb::Rev *)((uint8_t *)extra(self) + 64); }
static inline float *revbuf(void *self) { return (float *)((uint8_t *)rev(self) + ((sizeof(fb::Rev) + 15) & ~(size_t)15)); }
constexpr size_t FIXED = ((sizeof(fb::State) + 15) & ~(size_t)15) + 64 + ((sizeof(fb::Rev) + 15) & ~(size_t)15) + 0x10;
static_assert(sizeof(Extra) <= 64, "Extra");
static_assert(FIXED + 2 * fb::RCAP * sizeof(float) <= POD_BYTES[0] && FIXED + fb::RCAP * sizeof(float) <= POD_BYTES[1], "reverse ring must fit");

// reversed stream: make [a, b) of it sit in the reader ring (fetch refills 0x800 frames per call, in order)
static bool hold_src(void *ctx, int64_t a, int64_t b) {
    const Ctx &c = *(const Ctx *)ctx;
    const int64_t lo = ((c.base + a * c.rfx) >> 32) - 10, hi = ((c.base + b * c.rfx) >> 32) + 10;
    g_hold[0] = a, g_hold[1] = b, g_hold[2] = written(c.cache), g_hold[3]++;
    if (lo < 0 && a > 0) return false;
    if (hi > ((int64_t)1 << 29) || hi - lo > 65536 - 64) return false;
    int64_t w = written(c.cache);
    for (int i = 0; i < 64 && w < hi; i++) {
        g_fetch(c.cache, c.src, (hi - 10) << 32, 0), ++fb::g_rv[7];
        const int64_t w2 = written(c.cache);
        if (w2 <= w) return false;  // pages not loaded
        w = w2;
    }
    return w >= hi && lo >= w - 65536 + 16;
}
// inside the held range: never refills
static bool read_held(void *ctx, int64_t f0, int m, float *l, float *r) {
    const Ctx &c = *(const Ctx *)ctx;
    const int64_t p0 = c.base + f0 * c.rfx, p1 = p0 + (int64_t)(m - 1) * c.rfx, w = written(c.cache);
    if (p0 < 0 || (p1 >> 32) + 10 > w || (p0 >> 32) - 10 < w - 65536 + 16) return false;
    if (c.rfx == ((int64_t)1 << 32) && !(p0 & 0xffffffff)) {
        const float *L = (const float *)(c.cache + 0x10), *R = (const float *)(c.cache + 0x40010);
        for (int i = 0; i < m; i++) l[i] = L[((p0 >> 32) + i) & 0xffff], r[i] = R[((p0 >> 32) + i) & 0xffff];
        return true;
    }
    for (int i = 0; i < m; i++) {
        l[i] = g_fetch(c.cache, c.src, p0 + i * c.rfx, 0);
        r[i] = g_fetch(c.cache, c.src, p0 + i * c.rfx, 1);
    }
    return true;
}

static void do_reset(void *self, int ch) {
    int sr = at<int32_t>(self, 0x10);
    if (sr < 22050 || sr > 192000) sr = 48000;
    fb::reset(state(self), ch, sr);
    fb::revReset(rev(self));
    *extra(self) = Extra{0, 0, -1, 0, 0, 0};
}

template <int I> static void reset_hook(void *self) {
    g_cls[I].orig_reset(self);  // zeroes the reader's frame count: fetch restarts at the new stream start
    do_reset(self, 2 - I);
    g_resets.fetch_add(1, std::memory_order_relaxed);
}

template <int I> static int64_t render_hook(void *self, void *src, void *out, int n, int64_t x4, float ratio, float) {
    float L[1024], R[1024];
    if (n < 1 || n > 1024 || !src) return 0;
    const uint64_t t0 = cpu_ns();
    fb::State *s = state(self);
    Extra *e = extra(self);
    const int ch = 2 - I;
    if (s->magic != fb::MAGIC || s->ch != ch) do_reset(self, ch);
    Ctx c{(uint8_t *)self + 0x18, src, e->base, 0};
    const bool reversed = at<uint8_t>(src, 0x40078) != 0;
    if (e->org < 0) {
        e->org = written(c.cache) == 0 ? at<int64_t>(src, 0x40080) : 0;
        // Reversed clip: the sample read (0x1025dd7d8, flag = src+0x40078) turns each block round and counts its
        // position from the END of the sample (element i of a read at p = frame len-p-2-i), but the start task
        // stores the forward frame here: left alone the worker reads past the sample (silence). Start the reversed
        // stream at that frame instead.
        if (reversed && written(c.cache) == 0) {
            void *holder = at<void *>(src, 0x40060), *sample = holder ? at<void *>(holder, 0x20) : nullptr;
            const int64_t len = sample ? at<int64_t>(sample, 0xa28) : 0;
            if (len > 0 && len < ((int64_t)1 << 31) && e->org >= 0 && e->org <= len)
                *(int64_t *)((uint8_t *)src + 0x40080) = len - 2 - e->org;
        }
    }
    const int64_t rfx = (int64_t)((double)ratio * 4294967296.0 + 0.5);
    // fz range: read speed (rate conversion x pitch) 1/4..4, stretch 1/4..4, forward; outside = plain resampled read
    const bool ok = ratio > 0.25f && ratio < 4.0f && x4 > rfx / 4 && x4 < rfx * 4;
    bool done = false;
    if (ok) {
        if (e->rfx != rfx) {  // start, or the pitch moved: the rings are in engine-rate frames, start them over here
            const int64_t pos = !e->rfx ? 0 : reversed ? e->base + rev(self)->a * e->rfx : e->base + s->pos;
            const int64_t org = e->org;
            if (e->rfx) do_reset(self, ch), g_restart.fetch_add(1, std::memory_order_relaxed);
            e->rfx = rfx, e->base = pos, e->org = org;
        }
        c.base = e->base, c.rfx = rfx;
        const int64_t *onb = *(int64_t *const *)((uint8_t *)src + 0x40048), *one = *(int64_t *const *)((uint8_t *)src + 0x40050);
        const bool slices = at<int32_t>(src, 0x40088) == 0 && onb && one >= onb && one - onb < 100000;
        if (reversed) {
            // the stream runs backwards through the sample from src.start; onsets are relative to that frame
            // read ahead of the slice in production, one refill (0x800 frames) per 512 output frames: a whole slice
            // read at once when it is begun costs milliseconds in one block
            if ((e->pf += n) >= 512) {
                e->pf -= 512;
                const int64_t lim = ((c.base + rev(self)->a * rfx) >> 32) + 65536 - 0x800 - 64, w = written(c.cache);
                if (w + 0x800 <= lim && w + 0x800 < ((int64_t)1 << 29)) g_fetch(c.cache, src, (w + 0x400) << 32, 0);
            }
            fb::RevIo io{&c, hold_src, read_held, slices ? onb : nullptr, slices ? one : nullptr, e->base >> 32, (double)ratio};
            done = fb::revRender(s, rev(self), revbuf(self), io, n, (double)x4 / (double)rfx, L, R);
        } else {
            fb::Io io{&c, read_src, slices ? onb : nullptr, slices ? one : nullptr, e->base >> 32, (double)ratio};
            done = fb::render(s, io, n, x4, L, R);
        }
        if (done) {
            float a = 0;
            for (int i = 0; i < n; i++) a += L[i] * L[i] + R[i] * R[i];
            if (!(a < 1e12f)) do_reset(self, ch), done = false, g_bad.fetch_add(1, std::memory_order_relaxed);  // NaN / runaway
        }
        if (!e->dbg) {
            e->dbg = 1;
            g_dbg.v[0] = (int64_t)(uintptr_t)self, g_dbg.v[1] = n, g_dbg.v[2] = x4, g_dbg.v[3] = slices ? one - onb : -1;
            for (int i = 0; i < 4; i++) g_dbg.v[4 + i] = slices && one - onb > i ? onb[i] : -1;
            g_dbg.v[8] = e->org, g_dbg.v[9] = at<uint8_t>(src, 0x40078), g_dbg.v[10] = at<int32_t>(src, 0x40088);
            g_dbg.v[11] = at<int32_t>(self, 0xc) | ((int64_t)at<int32_t>(self, 0x10) << 32);
            g_dbg.non = slices ? (int)std::min<int64_t>(1024, one - onb) : 0;
            for (int i = 0; i < g_dbg.non; i++) g_dbg.on[i] = onb[i];
            memcpy(g_dbg.raw[g_dbg.seq.load(std::memory_order_relaxed) & 7], (uint8_t *)src + 0x40040, 256);
            g_dbg.f[0] = ratio, g_dbg.f[1] = done, g_dbg.f[2] = ch;
            g_dbg.seq.fetch_add(1, std::memory_order_release);
        }
        if (!done) g_silent.fetch_add(1, std::memory_order_relaxed);
    } else {
        // shortcut: outside the fz range (reverse rate, extreme stretch) the clip plays repitched, no stretch
        int64_t &pos = s->pos;
        const int64_t hi = ((e->base + pos + (int64_t)n * x4) >> 32) + 10;
        if (x4 > 0 && hi < ((int64_t)1 << 29) && hi - written(c.cache) < 2 * 65536) {
            for (int i = 0; i < n; i++) {
                L[i] = g_fetch(c.cache, src, e->base + pos + i * x4, 0);
                R[i] = g_fetch(c.cache, src, e->base + pos + i * x4, 1);
            }
            pos += (int64_t)n * x4, done = true, e->rfx = -1;  // fz starts over from here when the range is back
        }
        g_raw.fetch_add(1, std::memory_order_relaxed);
    }
    if (!done) memset(L, 0, n * sizeof(float)), memset(R, 0, n * sizeof(float));
    const uint64_t tw = cpu_ns();
    g_writer(out, n, L, R);
    const uint64_t dt = cpu_ns() - t0;
    g_ns.fetch_add(dt, std::memory_order_relaxed), g_frames.fetch_add(n, std::memory_order_relaxed);
    const int kind = (reversed ? 2 : 0) + (rfx != ((int64_t)1 << 32) ? 1 : 0);
    g_kns[kind].fetch_add(tw - t0, std::memory_order_relaxed), g_kfr[kind].fetch_add(n, std::memory_order_relaxed);
    g_blocks.fetch_add(1, std::memory_order_relaxed);
    const uint32_t us = (uint32_t)(dt / 1000);
    if (us > g_maxus.load(std::memory_order_relaxed)) g_maxus.store(us, std::memory_order_relaxed);
    std::atomic<uint32_t> &mx = g_mx[reversed][e->nblk < 16];
    if (us > mx.load(std::memory_order_relaxed)) {
        mx.store(us, std::memory_order_relaxed);
        if (reversed && e->nblk >= 16) memcpy(g_rvmax, fb::g_rv, sizeof fb::g_rv), g_rvmax[8] = n;
    }
    e->nblk++;
    return 0;
}

// logger thread, every 5 s
static void log_stats() {
    static uint32_t seen = 0;
    static uint64_t lns = 0, lfr = 0;
    uint32_t q = g_dbg.seq.load(std::memory_order_acquire);
    if (q != seen) {
        seen = q;
        const int64_t *v = g_dbg.v;
        elog("fbeats start self=%p n=%lld x4=%.6f ratio=%.4f ok=%d onsets=%lld [%lld %lld %lld %lld] src.start=%lld reverse=%lld "
             "slice_mode=%lld sr=%d/%d ch=%d (starts so far %u)", (void *)(uintptr_t)v[0], (long long)v[1], (double)v[2] / 4294967296.0,
             g_dbg.f[0], (int)g_dbg.f[1], (long long)v[3], (long long)v[4], (long long)v[5], (long long)v[6], (long long)v[7],
             (long long)v[8], (long long)v[9], (long long)v[10], (int)(v[11] & 0xffffffff), (int)(v[11] >> 32), (int)g_dbg.f[2], q);
        if (access("/tmp/fatyzzz-fbeats-debug", F_OK) == 0)
            for (uint32_t k = q > 4 ? q - 4 : 0; k < q; k++) {
                char b[1200]; int o = 0;
                for (int i = 0; i < 32; i++) o += snprintf(b + o, sizeof b - o, "%llx ", (unsigned long long)g_dbg.raw[k & 7][i]);
                elog("fbeats src+0x40040 (start %u): %s", k + 1, b);
            }
        // the onsets of the last started clip, source frames (for offline comparison with the prototype)
        if (FILE *f = fopen("/tmp/fatyzzz-fbeats-onsets.txt", "w")) {
            for (int i = 0; i < g_dbg.non; i++) fprintf(f, "%lld\n", (long long)g_dbg.on[i]);
            fclose(f);
        }
    }
    if (g_hold[3].exchange(0))
        elog("fbeats reverse hold [%lld, %lld) written %lld", (long long)g_hold[0].load(), (long long)g_hold[1].load(), (long long)g_hold[2].load());
    const uint64_t ns = g_ns.load(), fr = g_frames.load();
    if (fr != lfr) {
        elog("fbeats blocks=%llu resets=%llu silent=%llu raw=%llu restart=%llu bad=%llu cpu=%.0f ns/frame (last 5 s) max block=%u us",
             (unsigned long long)g_blocks.load(), (unsigned long long)g_resets.load(), (unsigned long long)g_silent.load(),
             (unsigned long long)g_raw.load(), (unsigned long long)g_restart.load(), (unsigned long long)g_bad.load(),
             (double)(ns - lns) / (double)(fr - lfr), g_maxus.exchange(0));
        elog("fbeats worst block us: forward steady %u start %u, reversed steady %u start %u", g_mx[0][0].exchange(0), g_mx[0][1].exchange(0),
             g_mx[1][0].exchange(0), g_mx[1][1].exchange(0));
        if (g_rvmax[8])
            elog("fbeats worst reversed block: n=%lld rendered=%lld ingested=%lld begun=%lld ctx=%lld must=%lld rem=%lld slack=%lld fetches=%lld",
                 (long long)g_rvmax[8], (long long)g_rvmax[0], (long long)g_rvmax[1], (long long)g_rvmax[2], (long long)g_rvmax[3],
                 (long long)g_rvmax[4], (long long)g_rvmax[5], (long long)g_rvmax[6], (long long)g_rvmax[7]), g_rvmax[8] = 0;
        static uint64_t kn[4], kf[4];  // render only (without the writer), per kind of clip
        double k[4];
        for (int i = 0; i < 4; i++) {
            const uint64_t x = g_kns[i].load(), y = g_kfr[i].load();
            k[i] = y != kf[i] ? (double)(x - kn[i]) / (double)(y - kf[i]) : 0, kn[i] = x, kf[i] = y;
        }
        elog("fbeats render ns/frame by clip: forward %.0f, forward resampled %.0f, reversed %.0f, reversed resampled %.0f", k[0], k[1], k[2], k[3]);
        lns = ns, lfr = fr;
    }
}

#ifdef FATYZZZ_ARM64
// Signature of one MK2 class (fbeats-worker.md 6): 5 slots, slot 4 = Slice's no-op, render = the known prologue + its
// chkstk constant + ends in the writer, reset touches reader+8 and only state above the POD block.
static bool has(uintptr_t fn, int count, uint32_t val, uint32_t mask = 0xffffffff) { return find_insn(fn, 0, count, val, mask) >= 0; }
static bool calls(uintptr_t fn, int count, uintptr_t target) {
    for (int i = 0; i < count; i++) {
        uint32_t w = insn(fn + 4 * i);
        if ((w & 0xfc000000) != 0x94000000) continue;
        int64_t off = (int64_t)((int32_t)(w << 6) >> 6) * 4;
        if (fn + 4 * i + off == target) return true;
    }
    return false;
}
static bool check(const Image &img, int I, const char *rtti, uintptr_t *slice_vt) {
    int n = 0;
    uintptr_t *vt = find_vtable(img, rtti, &n);
    if (!vt) return false;
    const bool five = n == 5, shared = five && vt[4] == slice_vt[4];
    const uintptr_t rs = vt[2], rd = vt[3];
    // render size: slots are laid out in order, the next function starts the reader's code; scan a fixed window
    const bool pro = insn(rd) == (I ? 0x6db733ed : 0x6db63bef);  // stp d13,d12,[sp,#-0x90]! / stp d15,d14,[sp,#-0xa0]!
    const bool chk = I ? has(rd, 64, 0x52824809) && has(rd, 64, 0x72a00089)    // mov w9,#0x1240; movk w9,#4,lsl#16
                       : has(rd, 64, 0x52845e09) && has(rd, 64, 0x72a00109);   // mov w9,#0x22f0; movk w9,#8,lsl#16
    const bool srl = has(rd, 160, 0xb9801000, 0xfffffc00);                     // ldrsw xN,[xM,#0x10] (engine rate)
    const bool wr = calls(rd, I ? 800 : 1000, (uintptr_t)g_writer);
    const bool r20 = has(rs, 48, 0xf900101f);                                   // str xzr,[x0,#0x20]
    const bool hi = has(rs, 48, I ? 0x72a03100 : 0x72a05500, 0xffffffe0);       // movk wN,#0x188 / #0x2a8, lsl#16
    elog("fbeats check %s: entries5=%d shared4=%d prologue=%d chkstk=%d rate=%d writer=%d reset20=%d resetHigh=%d",
         I ? "mono" : "stereo", five, shared, pro, chk, srl, wr, r20, hi);
    if (!(five && shared && pro && chk && srl && wr && r20 && hi)) return false;
    g_cls[I].vt = vt;
    return true;
}

// The source fields the hook reads (and src+0x40080, which it writes for a reversed clip) as the reader's block read
// uses them, and the sample length in the sample read it calls.
static bool check_reader(const Image &img) {
    int n = 0;
    uintptr_t *vt = find_vtable(img, "N3flt4core25AbstractTimeStretchEngine6ReaderE", &n);
    if (!vt || n < 3) { elog("fbeats check reader: no vtable"); return false; }
    const uintptr_t rb = vt[2];
    const bool base = has(rb, 160, 0x91410000, 0xfffffc00);   // add xS,xN,#0x40,lsl#12
    const bool rev = has(rb, 160, 0x3940e001, 0xfffffcff);   // ldrb w1,[xS,#0x38]  (src+0x40078)
    const bool st = has(rb, 160, 0xf9402003, 0xfffffcff);    // ldr x3,[xS,#0x40]   (src+0x40080)
    const bool smp = has(rb, 160, 0xf9401000, 0xfffffc00);   // ldr xT,[xH,#0x20]   (holder -> sample)
    bool len = false;                                        // a callee loads sample+0xa28
    for (int i = 0; i < 160 && !len; i++) {
        uint32_t w = insn(rb + 4 * i);
        if ((w & 0xfc000000) != 0x94000000) continue;
        uintptr_t t = rb + 4 * i + (int64_t)((int32_t)(w << 6) >> 6) * 4;
        if (t >= img.text.lo && t + 4 * 130 <= img.text.hi) len = has(t, 130, 0xf9451400, 0xfffffc00);
    }
    elog("fbeats check reader: base=%d reverse=%d start=%d sample=%d length=%d", base, rev, st, smp, len);
    return base && rev && st && smp && len;
}

// once writer and fetch are proven: both classes or none
static bool install(const Image &img, uintptr_t *slice_vt) {
    if (!g_writer || !g_fetch) return false;
    if (getenv("FATYZZZ_FBEATS_DISABLED")) { elog("fbeats: disabled by env"); return false; }
    if (!check_reader(img) || !check(img, 0, "N3flt4core20MK2TimeStretchWorkerILi24ELi2EEE", slice_vt) ||
        !check(img, 1, "N3flt4core20MK2TimeStretchWorkerILi24ELi1EEE", slice_vt)) {
        elog("fbeats: checks failed, warp mode 4 stays stock");
        return false;
    }
    fb::global_init();
    const vm_size_t page = (vm_size_t)getpagesize();
    for (int I = 0; I < 2; I++) {
        uintptr_t *vt = g_cls[I].vt;
        vm_address_t base = (vm_address_t)&vt[2] & ~(page - 1);
        vm_size_t len = ((vm_address_t)&vt[3] + 8 - base + page - 1) & ~(page - 1);
        kern_return_t kr = vm_protect(mach_task_self(), base, len, false, VM_PROT_READ | VM_PROT_WRITE);
        if (kr != KERN_SUCCESS) kr = vm_protect(mach_task_self(), base, len, false, VM_PROT_READ | VM_PROT_WRITE | VM_PROT_COPY);
        if (kr != KERN_SUCCESS) {
            elog("fbeats: vm_protect failed (%d)%s", kr, I ? ", stereo stays hooked" : "");
            return I > 0;
        }
        g_cls[I].orig = (RenderFn)vt[3], g_cls[I].orig_reset = (ResetFn)vt[2];
        __atomic_store_n(&vt[2], (uintptr_t)(I ? &reset_hook<1> : &reset_hook<0>), __ATOMIC_RELEASE);
        __atomic_store_n(&vt[3], (uintptr_t)(I ? &render_hook<1> : &render_hook<0>), __ATOMIC_RELEASE);
        vm_protect(mach_task_self(), base, len, false, VM_PROT_READ);
    }
    elog("fbeats: hooked MK2<24,2> %p and MK2<24,1> %p, state %zu bytes", (void *)g_cls[0].vt, (void *)g_cls[1].vt, sizeof(fb::State));
    return true;
}
#endif  // FATYZZZ_ARM64
}  // namespace fbh
