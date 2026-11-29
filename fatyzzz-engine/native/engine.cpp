// Injected into BitwigAudioEngine via DYLD_INSERT_LIBRARIES.
// Stage 2: resolve Slice2TimeStrechWorker's vtable from RTTI and check its signature.
// Stage 3: swap vtable slot 3 (render) for a passthrough wrapper that records its arguments into a lock-free ring.
// Stage 4: also wrap slot 2 (reset), log worker state, read tuning parameters from a file (sr_scale).
// Stage 6: Beats+ render for slowed-down onset slices whose Tail is Beats+ (tail 3); tails 0/1/2 stay stock.
#include <mach-o/dyld.h>
#include <mach-o/getsect.h>
#include <mach/mach.h>
#include <pthread.h>
#include <atomic>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <sys/stat.h>
#include <unistd.h>

#ifndef FATYZZZ_STAGE
#define FATYZZZ_STAGE 4
#endif

#ifndef LOG_PATH
#define LOG_PATH "/tmp/fatyzzz-engine.log"
#endif

static void elog(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
static void elog(const char *fmt, ...) {
    FILE *f = fopen(LOG_PATH, "a");
    if (!f) return;
    fprintf(f, "[%ld pid=%d] ", (long)time(nullptr), (int)getpid());
    va_list ap;
    va_start(ap, fmt);
    vfprintf(f, fmt, ap);
    va_end(ap);
    fputc('\n', f);
    fclose(f);
}

// Engine map (writer, fetch, the 21 field offsets): shipped map, else the cached runtime map, else built at load
// (maps/runtime_map.h). Compiled into this file so the arm64 slice builds from engine.cpp alone (build.sh);
// the prebuilt x86_64 slice has its own map-checked resolver.
#if defined(__aarch64__) && !defined(FATYZZZ_HARNESS)
#define FATYZZZ_ENGINE_MAP 1
#include <dlfcn.h>
#include "maps/native_maps.cpp"
#include "maps/runtime_map.cpp"
#endif

// ---------------------------------------------------------------- resolver

struct Range {
    uintptr_t lo = 0, hi = 0;
    bool has(uintptr_t a) const { return a >= lo && a < hi; }
};

static Range section(const mach_header_64 *h, const char *seg, const char *sect) {
    unsigned long size = 0;
    uint8_t *p = getsectiondata(h, seg, sect, &size);
    Range r;
    if (p) { r.lo = (uintptr_t)p; r.hi = r.lo + size; }
    return r;
}

struct Image {
    const mach_header_64 *h = nullptr;
    intptr_t slide = 0;
    Range text, tconst, dconst;
};

// Returns the vtable address point (first virtual) and the number of entries pointing into __text, or nullptr.
static uintptr_t *find_vtable(const Image &img, const char *mangled, int *nentries) {
    size_t len = strlen(mangled) + 1;  // match the terminating NUL too
    uintptr_t name = 0;
    for (uintptr_t p = img.tconst.lo; p + len <= img.tconst.hi; p++) {
        if (memcmp((const void *)p, mangled, len) == 0 && (p == img.tconst.lo || ((const char *)p)[-1] == 0)) {
            name = p;
            break;
        }
    }
    if (!name) { elog("resolve %s: name not in __TEXT,__const", mangled); return nullptr; }
    uintptr_t *lo = (uintptr_t *)img.dconst.lo, *hi = (uintptr_t *)img.dconst.hi;
    uintptr_t typeinfo = 0;
    for (uintptr_t *q = lo + 1; q < hi; q++)
        if (*q == name) { typeinfo = (uintptr_t)(q - 1); break; }  // typeinfo = {vptr, name, ...}
    if (!typeinfo) { elog("resolve %s: no typeinfo pointing at name %#lx", mangled, name); return nullptr; }
    for (uintptr_t *q = lo + 1; q + 1 < hi; q++) {
        // vtable = {offset_to_top = 0, typeinfo, virtuals...}; a derived typeinfo's base pointer fails the text check
        if (*q != typeinfo || q[-1] != 0 || !img.text.has(q[1])) continue;
        int n = 0;
        while (q + 1 + n < hi && img.text.has(q[1 + n])) n++;
        *nentries = n;
        elog("resolve %s: name=%#lx typeinfo=%#lx vtable=%#lx (unslid %#lx) entries=%d", mangled, name, typeinfo,
             (uintptr_t)(q + 1), (uintptr_t)(q + 1) - img.slide, n);
        return q + 1;
    }
    elog("resolve %s: no vtable for typeinfo %#lx", mangled, typeinfo);
    return nullptr;
}

static uint32_t insn(uintptr_t a) { return *(const uint32_t *)a; }

// Index of the first instruction in [from, from+count) with (insn & mask) == val, or -1.
static int find_insn(uintptr_t fn, int from, int count, uint32_t val, uint32_t mask) {
    for (int i = from; i < from + count; i++)
        if ((insn(fn + 4 * i) & mask) == val) return i;
    return -1;
}

static bool check_render(uintptr_t fn) {
    bool stp = insn(fn) == 0x6db63bef;                               // stp d15,d14,[sp,#-0xa0]!
    int chk = find_insn(fn, 0, 64, 0x52841a09, 0xffffffff);          // mov w9,#0x20d0 (chkstk size)
    int sr = find_insn(fn, 0, 128, 0xb9801000, 0xffffffe0);          // ldrsw xN,[x0,#0x10] (sample rate)
    int lo = sr < 0 ? -1 : find_insn(fn, sr, 8, 0x5290a3e0, 0xffffffe0);   // mov wN,#0x851f
    int hi = lo < 0 ? -1 : find_insn(fn, lo, 4, 0x72aa3d60, 0xffffffe0);   // movk wN,#0x51eb,lsl#16
    elog("render check: stp=%d chkstk@%d ldrsw_sr@%d magic_lo@%d magic_hi@%d", stp, chk, sr, lo, hi);
    return stp && chk >= 0 && sr >= 0 && lo >= 0 && hi >= 0;
}

static uintptr_t *g_vt = nullptr;  // Slice2TimeStrechWorker vtable, set on PASS
// Output writer the render ends with: writer(out, n, L, R) (slice-classes.md, 6.1.7 at 0x101b12ca4). Null unless
// its first 16 bytes match, then stage 6 may write through it.
typedef void (*WriterFn)(void *out, int n, const float *l, const float *r);
static WriterFn g_writer = nullptr;
// Sample fetch: fetch(this+0x18 cache, src, pos 32.32, channel) -> float (see beats.h). Null unless verified.
typedef float (*FetchFn)(void *cache, void *src, int64_t pos, int ch);
static FetchFn g_fetch = nullptr;

static bool resolve() {
    Image img;
    uint32_t n = _dyld_image_count();
    for (uint32_t i = 0; i < n; i++) {
        const mach_header *h = _dyld_get_image_header(i);
        if (h && h->filetype == MH_EXECUTE) {
            img.h = (const mach_header_64 *)h;
            img.slide = _dyld_get_image_vmaddr_slide(i);
            elog("main image #%u %s header=%p slide=%#lx", i, _dyld_get_image_name(i), (const void *)h, img.slide);
            break;
        }
    }
    if (!img.h) { elog("FAIL: no MH_EXECUTE image"); return false; }
    img.text = section(img.h, "__TEXT", "__text");
    img.tconst = section(img.h, "__TEXT", "__const");
    img.dconst = section(img.h, "__DATA_CONST", "__const");
    if (!img.text.lo || !img.tconst.lo || !img.dconst.lo) { elog("FAIL: missing sections"); return false; }

    int ns = 0, ni = 0;
    uintptr_t *vs = find_vtable(img, "N3flt4core22Slice2TimeStrechWorkerE", &ns);
    uintptr_t *vi = find_vtable(img, "N3flt4core29InterpolatingTimeStrechWorkerE", &ni);
    if (!vs || !vi) { elog("FAIL: vtable not resolved"); return false; }
    for (int i = 0; i < ns; i++) elog("  slot[%d] = %#lx (unslid %#lx)", i, vs[i], vs[i] - img.slide);
    bool ok_n = ns == 5;
    bool ok0 = insn(vs[0]) == 0xd65f03c0 && vs[1] == vs[0] + 4;  // [0] is a lone 4-byte ret
    bool ok1 = (insn(vs[1]) & 0xfc000000) == 0x14000000;            // [1] b operator delete
    bool ok4 = ni > 4 && vs[4] == vi[4];                            // [4] shared with Interpolating
    bool ok3 = check_render(vs[3]);
    bool pass = ok_n && ok0 && ok1 && ok3 && ok4;
    elog("signature: entries5=%d ret0=%d b1=%d render3=%d shared4=%d -> %s", ok_n, ok0, ok1, ok3, ok4,
         pass ? "PASS" : "FAIL");
    if (pass) g_vt = vs;
    return pass;
}

#ifdef FATYZZZ_ENGINE_MAP
// Sets g_writer/g_fetch from the engine map whose vtable is the one resolve() checked and whose field offsets are
// the ones this file is compiled for (enum below, beats.h's 0x10/0x18/0x40088). One log line either way.
static bool load_engine_map() {
    const nm::Offsets expect = {
        {"worker.sample_rate", 0x10},        {"worker.source_cache", 0x18},        {"worker.state", 0x80000},
        {"worker.state.clock", 0x803f0},     {"worker.state.pos_a", 0x803f8},      {"worker.state.pos_c", 0x80400},
        {"worker.state.pos_b", 0x80408},     {"worker.state.loop_start", 0x80410}, {"worker.state.end_a", 0x80418},
        {"worker.state.fast_a", 0x80420},    {"worker.state.fast_b", 0x80421},     {"worker.state.gate", 0x80422},
        {"worker.state.gain_a", 0x80424},    {"worker.state.gain_b", 0x80428},     {"worker.state.next", 0x80430},
        {"worker.state.start", 0x80438},     {"worker.state.tail", 0x80440},       {"worker.state.b_on", 0x80444},
        {"worker.state.tail_on", 0x80445},   {"worker.state.c_on", 0x80446},       {"source.slice_mode", 0x40088},
    };
    Dl_info di{};
    dladdr((void *)&load_engine_map, &di);
    std::string lib = di.dli_fname ? di.dli_fname : "", maps;
    const char *env = getenv("FATYZZZ_ENGINE_MAPS");
    if (env && *env) maps = env;
    else if (lib.find('/') != std::string::npos) maps = lib.substr(0, lib.find_last_of('/')) + "/maps";
    const char *home = getenv("HOME");
    std::string cache = home ? std::string(home) + "/Library/Application Support/fatyzzz-engine/maps" : "";
    nm::Engine e = nm::Engine::live();
    nm::Selected s;
    std::vector<std::string> log;
    nm::EngineId id{e.ok() ? nm::bitwig_version_near(e.image().path()) : "", ""};
    bool ok = nm::select_engine_map(e, maps, cache, expect, id, &s, &log) &&
              s.res.slot("Slice2TimeStrechWorker", 3) == (uint64_t)g_vt[3] &&
              s.res.slot("Slice2TimeStrechWorker", 2) == (uint64_t)g_vt[2];
    if (ok) {
        g_writer = (WriterFn)s.res.function("writer");
        g_fetch = (FetchFn)s.res.function("fetch");
        elog("engine map %s: %s (%s) in %.1f ms", s.key.c_str(), s.source.c_str(), s.file.c_str(), s.total_ms);
    } else {
        std::string why = log.empty() ? "vtable differs from the checked one" : log.back();
        for (size_t i = log.size(); i-- > 0;)  // the last problem line explains it best
            if (log[i].compare(0, 4, "  - ") == 0) { why = log[i].substr(4); break; }
        elog("engine map: none for this build (%s), stock Slice", why.c_str());
    }
    return ok;
}
#endif

// ---------------------------------------------------------------- stage 3/4: render + reset hooks

typedef int64_t (*RenderFn)(void *self, void *src, void *out, int n, int64_t x4, float ratio, float semi);
typedef void (*ResetFn)(void *self);
static RenderFn g_orig = nullptr;
static ResetFn g_orig_reset = nullptr;

// Worker fields (6.1.7), see slice-classes.md "Render state". All 32.32 positions are source frames.
enum : uintptr_t {
    W = 0x80000,
    T_CLK = W + 0x3f0,       // slot clock: += x4 per output frame (0 = not started)
    A_POS = W + 0x3f8,       // voice A (current slice) read position, += ratio per frame
    C_POS = W + 0x400,       // voice C (tail, plays backwards), -= ratio per frame
    B_POS = W + 0x408,       // voice B (incoming slice, starts 10 ms before its onset)
    LOOP_START = W + 0x410,  // tail loop turn point
    A_END = W + 0x418,       // where A stops = next - 10 ms
    FAST_A = W + 0x420,      // ratio >= 1.2 (two-tap read + low-pass cascade) for A/C
    FAST_B = W + 0x421,      // same, latched for B
    GATE = W + 0x422,        // tail None: A fades out, no C
    GAIN_A = W + 0x424,      // float, 5 ms ramps
    GAIN_B = W + 0x428,      // float, 10 ms linear fade-in of B
    NEXT = W + 0x430,        // next slice boundary (INT64_MAX = none)
    START = W + 0x438,       // current slice start
    TAIL = W + 0x440,        // int: 0 none, 1 grain, 2 ping-pong
    B_ON = W + 0x444,        // byte: B fading in
    TAIL_ON = W + 0x445,     // byte: A reached its end, tail handling active
    C_ON = W + 0x446,        // byte: C (backwards voice) playing
};

template <class T> static T at(void *p, uintptr_t off) { return *(const T *)((const uint8_t *)p + off); }
template <class T> static void put(void *p, uintptr_t off, T v) { *(T *)((uint8_t *)p + off) = v; }

// Optional parameters from ~/Library/Application Support/fatyzzz-engine/params (key=value lines), read by the logger
// thread into atomics; the audio thread only loads them. No file or missing keys = the defaults, which are the tuned
// Beats+ render (nothing needs to be set to enable it; render=0 turns it off).
// render: 0 stock, 1 private-buffer round trip, 2 Beats-style render (stage 6); envelope: 0..100 slot fade
// (-1 = auto per mode); overlap: outgoing voice fades out on top of the new hit (ms); loop_frac: looped end part;
// mode: stock | fwd | bf | bfplus (0..3, names accepted)
enum { P_SR_SCALE, P_TRACE, P_RENDER, P_ENVELOPE, P_OVERLAP, P_LOOP_FRAC, P_MODE, P_LF_LEAD, P_HOSTFIX, P_LF_HOLD, P_LF_DROP, P_LF_FADE, P_TAIL_DECAY, P_TAIL_GUARD, P_PREROLL, P_LF_RISE, P_COUNT };
static const char *const PNAME[P_COUNT] = {"sr_scale", "trace", "render", "envelope", "overlap", "loop_frac", "mode", "lf_lead", "hostfix", "lf_hold", "lf_drop", "lf_fade", "tail_decay", "tail_guard", "preroll", "lf_rise"};
// defaults = best A/B on the test loop at 110/140 (progress.md); lf_hold/lf_drop/lf_fade 400/0.05/40 fixed kick pitch drift
// corpus bench (engine/proto/test/corpus, 2026-11-28): lf_hold 10000 / lf_drop 0 (the kick's own LF through its
// segment), tail_decay 1, tail_guard 12, preroll 4
static const float PDEF[P_COUNT] = {1.0f, 0.0f, 2.0f, -1.0f, 3.0f, 0.35f, 3.0f, 0.0f, 0.0f, 10000.0f, 0.0f, 40.0f, 1.0f, 12.0f, 4.0f, 0.0f};
static std::atomic<float> g_p[P_COUNT];
static float prm(int i) { return g_p[i].load(std::memory_order_relaxed); }

struct Rec {
    void *self;
    int32_t kind;  // 0 render, 1 reset
    int32_t n, sr, sr2, tail, mode, path;
    int64_t x4, t, a, b, c, loop, aend, next, start;
    float ratio, semi, ga, gb;
    uint8_t f[6];  // 0x420 0x421 0x422 0x444 0x445 0x446
};

// Bounded MPMC ring (Vyukov): several engine threads may render; the logger thread is the only consumer.
constexpr uint32_t RING = 8192;
struct Slot {
    std::atomic<uint32_t> seq;
    Rec rec;
};
static Slot g_ring[RING];
static std::atomic<uint32_t> g_head{0}, g_tail{0};
static std::atomic<uint64_t> g_calls{0}, g_dropped{0}, g_resets{0}, g_scaled{0};

static void ring_push(const Rec &r) {
    uint32_t pos = g_head.load(std::memory_order_relaxed);
    for (;;) {
        Slot &s = g_ring[pos % RING];
        int32_t d = (int32_t)(s.seq.load(std::memory_order_acquire) - pos);
        if (d == 0) {
            if (g_head.compare_exchange_weak(pos, pos + 1, std::memory_order_relaxed)) {
                s.rec = r;
                s.seq.store(pos + 1, std::memory_order_release);
                return;
            }
        } else if (d < 0) {
            g_dropped.fetch_add(1, std::memory_order_relaxed);  // full: drop, never wait
            return;
        } else {
            pos = g_head.load(std::memory_order_relaxed);
        }
    }
}

static bool ring_pop(Rec *out) {
    uint32_t pos = g_tail.load(std::memory_order_relaxed);
    Slot &s = g_ring[pos % RING];
    if ((int32_t)(s.seq.load(std::memory_order_acquire) - (pos + 1)) < 0) return false;
    *out = s.rec;
    s.seq.store(pos + RING, std::memory_order_release);
    g_tail.store(pos + 1, std::memory_order_relaxed);
    return true;
}

static void snapshot(Rec &r, void *self, void *src) {
    r.self = self;
    r.sr = at<int32_t>(self, 0x10);
    r.sr2 = at<int32_t>(self, 0xc);
    r.tail = at<int32_t>(self, TAIL);
    r.mode = src ? at<int32_t>(src, 0x40088) : -1;
    r.t = at<int64_t>(self, T_CLK);
    r.a = at<int64_t>(self, A_POS);
    r.c = at<int64_t>(self, C_POS);
    r.b = at<int64_t>(self, B_POS);
    r.loop = at<int64_t>(self, LOOP_START);
    r.aend = at<int64_t>(self, A_END);
    r.next = at<int64_t>(self, NEXT);
    r.start = at<int64_t>(self, START);
    r.ga = at<float>(self, GAIN_A);
    r.gb = at<float>(self, GAIN_B);
    for (int i = 0; i < 3; i++) r.f[i] = at<uint8_t>(self, FAST_A + i);
    for (int i = 0; i < 3; i++) r.f[3 + i] = at<uint8_t>(self, B_ON + i);
}

#if FATYZZZ_STAGE >= 6
#include "beats.h"
#endif

// Beats+ = tail 3 (written by the Java side into the event's packed bits 6-7). Stock has no tail 3, so the worker is
// shown Ping-pong (2) during every original call: its bookkeeping and our fallback audio are Ping-pong. Tails 0/1/2
// always go straight to the original.
static int64_t render_beats(void *self, void *src, void *out, int n, int64_t x4, float ratio, float semi, Rec &r);

static int64_t render_hook(void *self, void *src, void *out, int n, int64_t x4, float ratio, float semi) {
    Rec r;
    r.kind = 0;
    r.n = n;
    r.x4 = x4;
    r.ratio = ratio;
    r.semi = semi;
    snapshot(r, self, src);
    g_calls.fetch_add(1, std::memory_order_relaxed);
    if (r.tail != 3) {
        r.path = 0;
        ring_push(r);
        return g_orig(self, src, out, n, x4, ratio, semi);
    }
    put<int32_t>(self, TAIL, 2);
    int64_t ret = render_beats(self, src, out, n, x4, ratio, semi, r);
    put<int32_t>(self, TAIL, 3);
    return ret;
}

static int64_t render_beats(void *self, void *src, void *out, int n, int64_t x4, float ratio, float semi, Rec &r) {
#if FATYZZZ_STAGE >= 6
    int64_t ret = 0;
    if (prm(P_RENDER) > 0.5f && own_render(self, src, out, n, x4, ratio, semi, &ret)) {
        r.path = 2;
        ring_push(r);
        return ret;
    }
#endif
    float k = prm(P_SR_SCALE);
    if (k != 1.0f && k >= 0.25f && k <= 8.0f && r.sr > 0) {
        // the render derives its 10 ms crossfade, 5 ms fades and 20 ms start window from this+0x10 only
        r.path = 1;
        ring_push(r);
        g_scaled.fetch_add(1, std::memory_order_relaxed);
        put<int32_t>(self, 0x10, (int32_t)(r.sr * k));
        int64_t ret = g_orig(self, src, out, n, x4, ratio, semi);
        put<int32_t>(self, 0x10, r.sr);
        return ret;
    }
    r.path = 0;
    ring_push(r);
    return g_orig(self, src, out, n, x4, ratio, semi);
}

static void reset_hook(void *self) {
    Rec r{};
    r.kind = 1;
    snapshot(r, self, nullptr);
    g_resets.fetch_add(1, std::memory_order_relaxed);
    ring_push(r);
#if FATYZZZ_STAGE >= 6
    if (Voice *v = voice_for(self, false)) v->rst.store(true, std::memory_order_release);
#endif
    bool bp = r.tail == 3;
    if (bp) put<int32_t>(self, TAIL, 2);
    g_orig_reset(self);
    if (bp) put<int32_t>(self, TAIL, 3);
}

static double fx(int64_t v) { return v == INT64_MAX ? -1.0 : (double)v / 4294967296.0; }

static void fmt_rec(char *buf, size_t sz, const Rec &r) {
    if (r.kind == 1) {
        snprintf(buf, sz, "reset self=%p t=%.3f a=%.3f next=%.3f tail=%d", r.self, fx(r.t), fx(r.a), fx(r.next), r.tail);
        return;
    }
    snprintf(buf, sz,
             "render self=%p n=%d x4=%.6f ratio=%.4f semi=%.3f sr=%d/%d tail=%d mode=%d path=%d t=%.3f a=%.3f b=%.3f "
             "c=%.3f loop=%.3f aend=%.3f start=%.3f next=%.3f ga=%.3f gb=%.3f f=%d%d%d%d%d%d",
             r.self, r.n, fx(r.x4), r.ratio, r.semi, r.sr, r.sr2, r.tail, r.mode, r.path, fx(r.t), fx(r.a), fx(r.b),
             fx(r.c), fx(r.loop), fx(r.aend), fx(r.start), fx(r.next), r.ga, r.gb, r.f[0], r.f[1], r.f[2], r.f[3],
             r.f[4], r.f[5]);
}

static char g_params_path[1024], g_rate_path[1024];

static void load_params(bool force) {
    static time_t mtime = 0;
    struct stat st;
    bool have = stat(g_params_path, &st) == 0;
    time_t m = have ? st.st_mtime : 0;
    if (!force && m == mtime) return;
    mtime = m;
    float v[P_COUNT];
    for (int i = 0; i < P_COUNT; i++) v[i] = PDEF[i];
    if (FILE *f = have ? fopen(g_params_path, "r") : nullptr) {
        char line[256];
        while (fgets(line, sizeof line, f)) {
            char *eq = strchr(line, '=');
            if (!eq) continue;
            *eq = 0;
            for (int i = 0; i < P_COUNT; i++)
                if (strcmp(line, PNAME[i]) == 0) {
                    static const char *const MN[4] = {"stock", "fwd", "bf", "bfplus"};
                    char *val = eq + 1;
                    val[strcspn(val, " \t\r\n")] = 0;
                    v[i] = strtof(val, nullptr);
                    for (int k = 0; k < 4; k++)
                        if (strcmp(val, MN[k]) == 0) v[i] = (float)k;
                }
        }
        fclose(f);
    }
    char msg[512];
    int off = 0;
    for (int i = 0; i < P_COUNT; i++) {
        g_p[i].store(v[i], std::memory_order_relaxed);
        off += snprintf(msg + off, sizeof msg - off, " %s=%g", PNAME[i], v[i]);
    }
    elog("params:%s", msg);
}

struct Self {
    void *p;
    time_t first, last;
    uint64_t calls, resets;
};

static void *logger(void *) {
    // Rate limit: one line per 250 ms (the newest render), every reset, a self table every 5 s; trace=1 writes
    // every record to /tmp/fatyzzz-engine-trace.log (capped).
    Rec r, last{};
    bool have = false;
    uint64_t since = 0, lines = 0, traced = 0;
    Self selves[64] = {};
    char buf[768];
    for (int tick = 1;; tick++) {
        usleep(250 * 1000);
        load_params(false);
#if FATYZZZ_STAGE >= 6
        configure_stretchers(48000, g_rate_path);
#endif
        bool trace = prm(P_TRACE) > 0.5f;
        FILE *tf = trace && traced < 200000 ? fopen("/tmp/fatyzzz-engine-trace.log", "a") : nullptr;
        time_t now = time(nullptr);
        while (ring_pop(&r)) {
            Self *s = nullptr;
            for (auto &e : selves)
                if (e.p == r.self) { s = &e; break; }
            if (!s)
                for (auto &e : selves)
                    if (!e.p) {
                        e = {r.self, now, now, 0, 0};
                        s = &e;
                        elog("new self=%p (%s)", r.self, r.kind ? "reset" : "render");
                        break;
                    }
            if (s) {
                s->last = now;
                (r.kind ? s->resets : s->calls)++;
            }
            if (tf) {
                fmt_rec(buf, sizeof buf, r);
                fprintf(tf, "%s\n", buf);
                traced++;
            }
            if (r.kind == 1) {
                if (lines < 4000) { fmt_rec(buf, sizeof buf, r); elog("%s", buf); lines++; }
            } else {
                last = r;
                have = true;
                since++;
            }
        }
        if (tf) fclose(tf);
        if (have && lines < 4000) {
            fmt_rec(buf, sizeof buf, last);
            elog("%s (+%llu calls)", buf, (unsigned long long)since);
            have = false;
            since = 0;
            lines++;
        }
        if (tick % 20 == 0) {
            for (auto &e : selves) {
                if (!e.p) continue;
                if (now - e.last > 10) {
                    elog("idle self=%p calls=%llu resets=%llu lived=%lds", e.p, (unsigned long long)e.calls,
                         (unsigned long long)e.resets, (long)(e.last - e.first));
                    e.p = nullptr;
                }
            }
            if (g_calls.load() > 0)
                elog("stats calls=%llu resets=%llu scaled=%llu dropped=%llu", (unsigned long long)g_calls.load(),
                     (unsigned long long)g_resets.load(), (unsigned long long)g_scaled.load(),
                     (unsigned long long)g_dropped.load());
#if FATYZZZ_STAGE >= 6
            if (g_own.load() > 0)
                elog("stats own=%llu loops=%llu slots=%llu faked=%llu", (unsigned long long)g_own.load(),
                     (unsigned long long)g_loops.load(), (unsigned long long)g_slots.load(),
                     (unsigned long long)g_faked.load());
            if (elog_rt_broken) elog("CPU budget exceeded: a worker fell back to stock");
            {
                char fb[160];
                int fo = 0;
                uint64_t tot = 0;
                for (int i = 0; i < F_COUNT; i++) {
                    uint64_t c = g_fault[i].load(std::memory_order_relaxed);
                    tot += c;
                    fo += snprintf(fb + fo, sizeof fb - fo, " %s=%llu", FNAME[i], (unsigned long long)c);
                }
                if (tot) elog("faults (blocks played stock):%s", fb);
            }
            elog("fails init=%llu ok=%llu jump=%llu hist=%llu lf=%llu next=%llu", (unsigned long long)g_finit.load(),
                 (unsigned long long)g_fok.load(), (unsigned long long)g_fjump.load(), (unsigned long long)g_fhist.load(),
                 (unsigned long long)g_flf.load(), (unsigned long long)g_fnext.load());
#endif
        }
    }
    return nullptr;
}

static bool disabled() {
    if (getenv("FATYZZZ_ENGINE_DISABLED")) return true;
    const char *home = getenv("HOME");
    if (!home) return false;
    char path[1024];
    snprintf(path, sizeof path, "%s/Library/Application Support/fatyzzz-engine/disabled", home);
    struct stat st;
    return stat(path, &st) == 0;
}

// ~/Library/Application Support/fatyzzz-engine/status: "hooked" once render+reset are swapped, else "stock ...".
// The Java side sends Beats+ as tail 3 only when this file says hooked and is newer than the engine start, so a
// kill-switched, failed or missing hook plays Beats+ clips as plain Ping-pong.
static void status(const char *s) {
    const char *home = getenv("HOME");
    if (!home) return;
    char path[1024];
    snprintf(path, sizeof path, "%s/Library/Application Support/fatyzzz-engine", home);
    mkdir(path, 0755);
    strlcat(path, "/status", sizeof path);
    if (FILE *f = fopen(path, "w")) fprintf(f, "%s pid=%d\n", s, (int)getpid()), fclose(f);
}

static void install_hook() {
    if (disabled()) { elog("kill switch present: render not hooked"); return; }
    for (uint32_t i = 0; i < RING; i++) g_ring[i].seq.store(i, std::memory_order_relaxed);
    if (const char *home = getenv("HOME")) {
        snprintf(g_params_path, sizeof g_params_path, "%s/Library/Application Support/fatyzzz-engine/params", home);
        snprintf(g_rate_path, sizeof g_rate_path, "%s/Library/Application Support/fatyzzz-engine/device_rate", home);
    }
    load_params(true);
    uintptr_t *slot = &g_vt[3];
    vm_size_t page = (vm_size_t)getpagesize();
    vm_address_t base = (vm_address_t)&g_vt[2] & ~(page - 1);
    vm_size_t len = ((vm_address_t)&g_vt[3] + 8 - base + page - 1) & ~(page - 1);  // slots 2 and 3 may straddle
    kern_return_t kr = vm_protect(mach_task_self(), base, len, false, VM_PROT_READ | VM_PROT_WRITE);
    if (kr != KERN_SUCCESS)
        kr = vm_protect(mach_task_self(), base, len, false, VM_PROT_READ | VM_PROT_WRITE | VM_PROT_COPY);
    if (kr != KERN_SUCCESS) { elog("vm_protect RW failed: %d, not hooked", kr); return; }
    g_orig = (RenderFn)*slot;
    g_orig_reset = (ResetFn)g_vt[2];
    pthread_t t;
    if (pthread_create(&t, nullptr, logger, nullptr) != 0) {
        elog("logger thread failed, not hooked");
    } else {
        pthread_detach(t);
        __atomic_store_n(&g_vt[2], (uintptr_t)&reset_hook, __ATOMIC_RELEASE);
        __atomic_store_n(slot, (uintptr_t)&render_hook, __ATOMIC_RELEASE);
        status("hooked");
    }
    kern_return_t kr2 = vm_protect(mach_task_self(), base, len, false, VM_PROT_READ);
    elog("render+reset hooked: render orig=%p hook=%p reset orig=%p hook=%p (restore RO kr=%d)", (void *)g_orig,
         (void *)&render_hook, (void *)g_orig_reset, (void *)&reset_hook, kr2);
}

#ifndef FATYZZZ_HARNESS  // test/harness.cpp includes this file with mocked host functions
__attribute__((constructor)) static void fatyzzz_engine_init() {
    elog("loaded: images=%u stage=%d", _dyld_image_count(), FATYZZZ_STAGE);
    status("stock: not hooked");
    if (!resolve()) return;  // FAIL: do nothing further
#if defined(FATYZZZ_ENGINE_MAP) && FATYZZZ_STAGE >= 6
    // Beats+ writes through the map's writer/fetch and fields; without a map the render stays unhooked
    if (!load_engine_map()) { status("stock: no engine map"); return; }
#endif
    if (FATYZZZ_STAGE >= 3) install_hook();
}
#endif
