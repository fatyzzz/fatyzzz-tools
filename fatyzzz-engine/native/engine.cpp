// F-Beats engine library: takes over warp mode id 4 (Bitwig's hidden "Stretch HD 24", MK2TimeStretchWorker<24,2> and
// <24,1>) in BitwigAudioEngine with the fz time-stretch (fbeats.h). Loaded by the Java side (../src): macOS
// DYLD_INSERT_LIBRARIES, Linux LD_PRELOAD, Windows DLL injection.
// This file is the whole arm64 macOS library, and the shared core (log, hooks, logger thread, macOS status file and
// kill switch) of the x86-64 ones (Intel Mac, Windows, Linux; shipped prebuilt),
// which define FATYZZZ_HARNESS and bring their own resolver.
// Nothing is swapped unless every check passes: the Slice worker's vtable signature and the engine map (they prove
// the output writer and the sample fetch F-Beats calls; the Slice worker itself is left alone), then both MK2 classes
// and the reader (fbeats_hook.h). A miss leaves the engine stock: clips in mode 4 play Bitwig's own HD 24.
#ifdef __APPLE__
#include <mach-o/dyld.h>
#include <mach-o/getsect.h>
#include <mach/mach.h>
#endif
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

// CPU time of the calling thread, ns (statistics only)
static inline uint64_t cpu_ns() {
#ifdef __APPLE__
    return clock_gettime_nsec_np(CLOCK_THREAD_CPUTIME_ID);
#else
    timespec t;
    clock_gettime(CLOCK_THREAD_CPUTIME_ID, &t);
    return (uint64_t)t.tv_sec * 1000000000ull + (uint64_t)t.tv_nsec;
#endif
}

// Engine map (writer, fetch, the Slice worker's field offsets as evidence): shipped map, else the cached runtime map,
// else built at load (maps/runtime_map.h).
#if defined(__APPLE__) && defined(__aarch64__) && !defined(FATYZZZ_HARNESS)
#define FATYZZZ_ARM64 1
#include <dlfcn.h>
#include "maps/native_maps.cpp"
#include "maps/runtime_map.cpp"
#endif

// Output writer every render ends with: writer(out, n, L, R). Sample fetch of the reader embedded in a worker at
// this+0x18: fetch(cache, src, pos 32.32, channel) -> float. Both null until verified.
typedef void (*WriterFn)(void *out, int n, const float *l, const float *r);
typedef float (*FetchFn)(void *cache, void *src, int64_t pos, int ch);
typedef int64_t (*RenderFn)(void *self, void *src, void *out, int n, int64_t x4, float ratio, float semi);
typedef void (*ResetFn)(void *self);
static WriterFn g_writer = nullptr;
static FetchFn g_fetch = nullptr;

template <class T> static T at(void *p, uintptr_t off) { return *(const T *)((const uint8_t *)p + off); }

#ifdef FATYZZZ_ARM64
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

static uintptr_t *g_vt = nullptr;  // Slice2TimeStrechWorker vtable, set on PASS (never written to)
static Image g_img;                // the engine image resolve() looked at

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
    if (pass) g_vt = vs, g_img = img;
    return pass;
}

// Sets g_writer/g_fetch from the engine map whose vtable is the one resolve() checked and whose field offsets are
// the known ones (worker +0x10 rate, +0x18 reader, source +0x40088: fbeats_hook.h reads the same). One log line either way.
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
        elog("engine map: none for this build (%s), stock engine", why.c_str());
    }
    return ok;
}
#endif  // FATYZZZ_ARM64

#include "fbeats_hook.h"

// every 5 s: one start line per new clip, CPU and fallback counters
static void *logger(void *) {
    for (;;) {
        usleep(5000 * 1000);
        fbh::log_stats();
    }
    return nullptr;
}

static bool start_logger() {
    pthread_t t;
    if (pthread_create(&t, nullptr, logger, nullptr) != 0) return false;
    pthread_detach(t);
    return true;
}

#ifdef __APPLE__
static bool disabled() {
    if (getenv("FATYZZZ_ENGINE_DISABLED")) return true;
    const char *home = getenv("HOME");
    if (!home) return false;
    char path[1024];
    snprintf(path, sizeof path, "%s/Library/Application Support/fatyzzz-engine/disabled", home);
    struct stat st;
    return stat(path, &st) == 0;
}

// ~/Library/Application Support/fatyzzz-engine/status: "hooked fbeats" once mode 4 is taken over, else "stock ...".
// The Java side offers F-Beats in the warp mode menu only while this file says so and is newer than the engine start.
static void status(const char *s) {
    const char *home = getenv("HOME");
    if (!home) return;
    char path[1024];
    snprintf(path, sizeof path, "%s/Library/Application Support/fatyzzz-engine", home);
    mkdir(path, 0755);
    strlcat(path, "/status", sizeof path);
    if (FILE *f = fopen(path, "w")) fprintf(f, "%s pid=%d\n", s, (int)getpid()), fclose(f);
}

#endif

#ifdef FATYZZZ_ARM64
__attribute__((constructor)) static void fatyzzz_engine_init() {
    elog("loaded: images=%u", _dyld_image_count());
    status("stock: not hooked");
    if (!resolve()) return;
    if (!load_engine_map()) { status("stock: no engine map"); return; }
    if (disabled()) { elog("kill switch present: nothing hooked"); status("stock: kill switch"); return; }
    if (!start_logger()) { elog("logger thread failed, nothing hooked"); return; }
    if (fbh::install(g_img, g_vt)) status("hooked fbeats");
    else status("stock: fbeats checks failed");
}
#endif
