// Fuzzer for the Beats+ render (engine.cpp + beats.h) under ASan/UBSan, with the host modelled from the 6.1.7
// engine and every host precondition asserted:
//   fetch  0x101b1cc68(cache, src, pos 32.32, ch): ch must be 0/1; refills the 64k rings in 0x800-frame chunks from
//          the reader's sequential cursor until idx+9 <= written (no upper bound on the loop: a far-ahead position
//          spins the audio thread), then reads ring[(idx-7..idx+8) & 0xffff].
//   writer 0x101b12ca4(out, n, L, R): writes n stereo frames into out's ring (masked); n must be what the host asked for.
//   orig   the stock render: advances the slot clock, keeps START/NEXT, fetches like a voice, writes n frames.
//   fuzz [seconds] [seed]            random tempos/ratios/sr pairs/blocks/jumps/onsets
//   fuzz --wav in.wav [seconds]      the same driven by a real file's onsets (crash scenario: 48k project, 44.1k file)
#define FATYZZZ_HARNESS 1
#define FATYZZZ_STAGE 6
#define LOG_PATH "/tmp/beatsplus-fuzz.log"
#include "../engine.cpp"

#include <cmath>
#include <fstream>
#include <random>
#include <string>
#include <vector>

#define CHECK(c, ...) do { if (!(c)) { fprintf(stderr, "FAIL %s:%d %s: ", __FILE__, __LINE__, #c); fprintf(stderr, __VA_ARGS__); fputc('\n', stderr); abort(); } } while (0)

static std::vector<float> g_src[2];
static long g_len = 0;
static std::vector<int64_t> g_on;      // onset vector (whole source frames), as the src exposes it
static int g_expect_n = -1;            // frames the host asked for in the current render call
static long g_written_frames = 0;      // frames the current render call wrote to the real out
static void *g_real_out = nullptr;
static std::atomic<uint64_t> g_fetches{0}, g_chunks{0};
static std::mt19937_64 rng;

static double urand(double a, double b) { return std::uniform_real_distribution<double>(a, b)(rng); }
static long irand(long a, long b) { return std::uniform_int_distribution<long>(a, b)(rng); }

// reader cursor (src+0x40040 in the host); the cache's written count follows it
static int64_t &cursor(void *src) { return *(int64_t *)((uint8_t *)src + 0x40040); }

static float model_fetch(void *cache, void *src, int64_t pos, int ch) {
    g_fetches++;
    CHECK(ch == 0 || ch == 1, "channel %d", ch);
    uint8_t *c = (uint8_t *)cache;
    int64_t &w = *(int64_t *)(c + 8);
    int64_t idx = pos >> 32;
    // the host loops 0x800 frames at a time with no limit; more than ~3 s of source in one call is a stall
    CHECK(idx + 9 - w < 3 * 65536, "fetch %lld frames ahead of the cache (written %lld)", (long long)(idx + 9 - w), (long long)w);
    int guard = 0;
    while (idx + 9 > w) {
        CHECK(++guard < 100, "fetch refill loop");
        int64_t cur = cursor(src);
        for (int k = 0; k < 2; k++) {
            float *rg = (float *)(c + 0x10 + ((uintptr_t)k << 18));
            for (int i = 0; i < 0x800; i++) {
                int64_t f = cur + i;  // sample blocks outside the file read as zeros
                rg[(w + i) & 0xffff] = f >= 0 && f < g_len ? g_src[k][(size_t)f] : 0.0f;
            }
        }
        cursor(src) = cur + 0x800;
        w += 0x800;
        g_chunks++;
    }
    const float *rg = (const float *)(c + 0x10 + ((uintptr_t)ch << 18));
    double u = (double)(uint32_t)pos / 4294967296.0;
    float acc = 0;
    for (int k = -7; k <= 8; k++) acc += rg[(idx + k) & 0xffff] * (k == 0 ? (float)(1 - u) : k == 1 ? (float)u : 0.0f);
    return acc;
}

struct RealOut {
    int32_t size, w;
    float *buf;
    double m[8];
    int64_t extra;
};

static void model_writer(void *out, int n, const float *l, const float *r) {
    CHECK(out == g_real_out || out != nullptr, "null out");
    CHECK(n >= 1, "writer n=%d", n);
    RealOut *o = (RealOut *)out;
    CHECK((o->size & (o->size - 1)) == 0 && 2 * n <= o->size, "writer n=%d ring %d", n, o->size);
    for (int i = 0; i < n; i++) {
        CHECK(std::isfinite(l[i]) && std::isfinite(r[i]), "non-finite sample at %d", i);
        o->buf[o->w & (o->size - 1)] = l[i];
        o->buf[(o->w + 1) & (o->size - 1)] = r[i];
        o->w += 2;
    }
    if (out == g_real_out) g_written_frames += n;
}

static int64_t onset_after(int64_t pos) {
    for (int64_t o : g_on) if (o > (pos >> 32)) return o >= (1LL << 30) ? INT64_MAX : o < 0 ? 0 : o << 32;
    return INT64_MAX;
}

// the stock render, reduced to what the hook and beats.h depend on
static int64_t model_orig(void *self, void *src, void *out, int n, int64_t x4, float ratio, float) {
    CHECK(n >= 1, "orig n=%d", n);
    RealOut *o = (RealOut *)out;
    CHECK(2 * n <= o->size, "orig n=%d ring %d", n, o->size);
    int64_t t = at<int64_t>(self, T_CLK);
    const int64_t rfx = (int64_t)((double)ratio * 4294967296.0 + 0.5);
    float l[8192], r[8192];
    for (int i = 0; i < n && i < 8192; i++) {
        if (t == 0) t = 1;
        int64_t nx = at<int64_t>(self, NEXT);
        if (nx != INT64_MAX && nx != 0 && t >= nx) {
            put<int64_t>(self, START, nx);
            put<int64_t>(self, A_POS, nx);
            put<int64_t>(self, NEXT, onset_after(nx));
        } else if (nx == 0) {
            put<int64_t>(self, NEXT, onset_after(t));
        }
        int64_t a = at<int64_t>(self, A_POS);
        l[i] = model_fetch((uint8_t *)self + 0x18, src, a < 0 ? 0 : a, 0);
        r[i] = model_fetch((uint8_t *)self + 0x18, src, a < 0 ? 0 : a, 1);
        put<int64_t>(self, A_POS, a + rfx);
        t += x4;
    }
    put<int64_t>(self, T_CLK, t);
    model_writer(out, n, l, r);
    return 0;
}

// reset/seek: the host restarts the slot at `pos` (transport jump or loop): clock 0, reader and cache at pos
static void model_seek(void *self, void *src, int64_t pos) {
    reset_hook(self);
    int64_t f = (pos >> 32) - 64;
    if (f < 0) f = 0;
    put<int64_t>(self, T_CLK, pos);
    put<int64_t>(self, A_POS, pos);
    int64_t st = 0;
    for (int64_t o : g_on) if (o >= 0 && o < (1LL << 30) && (o << 32) <= pos) st = o << 32;
    put<int64_t>(self, START, st);
    put<int64_t>(self, NEXT, onset_after(pos));
    *(int64_t *)((uint8_t *)self + 0x18 + 8) = f;
    cursor(src) = f;
}

static void model_reset(void *self) { put<int64_t>(self, T_CLK, 0); }

// the logger thread: reconfigures stretchers whenever a voice asks for another device rate, here constantly, so a
// configure() racing a render on the same voice shows up as a heap use-after-free under ASan
static std::atomic<bool> g_stop{false};
static void *configurer(void *) {
    std::mt19937 r(7);
    static const int R[] = {44100, 48000, 96000};
    while (!g_stop.load()) {
        g_voice[r() % NVOICE].want_sr.store(R[r() % 3]);
        configure_stretchers(48000, "/tmp/beatsplus-fuzz-sr");
        usleep(200 + r() % 2000);
    }
    return nullptr;
}

static bool readWav(const char *path, int &sr) {
    std::ifstream f(path, std::ios::binary);
    if (!f) return false;
    std::vector<uint8_t> b((std::istreambuf_iterator<char>(f)), {});
    auto u16 = [&](size_t i) { return b[i] | (b[i + 1] << 8); };
    auto u32 = [&](size_t i) { return uint32_t(b[i] | (b[i + 1] << 8) | (b[i + 2] << 16) | (uint32_t(b[i + 3]) << 24)); };
    int tag = 0, ch = 0, bits = 0;
    size_t data = 0, dlen = 0;
    for (size_t i = 12; i + 8 <= b.size();) {
        uint32_t n = u32(i + 4);
        if (!memcmp(&b[i], "fmt ", 4)) {
            tag = u16(i + 8), ch = u16(i + 10), sr = (int)u32(i + 12), bits = u16(i + 22);
            if (tag == 0xFFFE) tag = u16(i + 32);
        } else if (!memcmp(&b[i], "data", 4)) data = i + 8, dlen = std::min<size_t>(n, b.size() - data);
        i += 8 + n + (n & 1);
    }
    if (!data || !ch) return false;
    int bps = bits / 8;
    size_t frames = dlen / (bps * ch);
    for (int c = 0; c < 2; c++) g_src[c].resize(frames);
    for (size_t i = 0; i < frames; i++)
        for (int c = 0; c < 2; c++) {
            const uint8_t *p = &b[data + (i * ch + (c < ch ? c : 0)) * bps];
            float v;
            if (tag == 3 && bits == 32) memcpy(&v, p, 4);
            else if (bits == 24) v = (float)(int32_t((p[0] << 8) | (p[1] << 16) | (uint32_t(p[2]) << 24)) / 2147483648.0);
            else if (bits == 16) v = int16_t(p[0] | (p[1] << 8)) / 32768.f;
            else return false;
            g_src[c][i] = v;
        }
    return true;
}

// simple spectral-flux-free onset picker: 5 ms energy rises over 2x the previous 20 ms, >= 25 ms apart
static std::vector<int64_t> wav_onsets(int sr) {
    std::vector<int64_t> on{0};
    int F = sr / 200;
    std::vector<double> e(g_len / F + 1, 0);
    for (long i = 0; i < g_len; i++) e[i / F] += g_src[0][i] * g_src[0][i] + g_src[1][i] * g_src[1][i];
    for (size_t k = 4; k < e.size(); k++) {
        double prev = (e[k - 1] + e[k - 2] + e[k - 3] + e[k - 4]) / 4;
        long f = (long)k * F;
        if (e[k] > 2 * prev + 1e-6 && f > on.back() + sr / 40) on.push_back(f);
    }
    return on;
}

static void random_source() {
    g_len = irand(1, 4) == 1 ? irand(64, 4000) : irand(20000, 1200000);
    for (int c = 0; c < 2; c++) {
        g_src[c].resize((size_t)g_len);
        for (long i = 0; i < g_len; i++) g_src[c][(size_t)i] = (float)(std::sin(i * 0.01 * (c + 1)) * 0.5 * ((i % 7000) < 300 ? 1.0 : 0.2));
    }
}

static void random_onsets() {
    g_on.clear();
    int kind = (int)irand(0, 9);
    if (kind == 0) return;  // empty vector
    long cnt = kind == 1 ? 1 : irand(2, 400);
    int64_t p = kind == 2 ? irand(-100, 100) : 0;
    for (long i = 0; i < cnt; i++) {
        g_on.push_back(p);
        int64_t step = irand(0, 6) == 0 ? irand(0, 3) : irand(1, 6) == 1 ? irand(70000, 400000) : irand(200, 30000);
        p += step;
    }
    if (kind == 3) std::shuffle(g_on.begin(), g_on.end(), rng);  // not sorted
    if (kind == 4) g_on.push_back(g_len);
    if (kind == 5) g_on.push_back(INT64_MAX >> 30);  // absurd far-away onset
}

// THREADS=k: k workers (more than NVOICE) rendering at once on their own threads, as Bitwig renders tracks in
// parallel; each plays the onset vector at 48 kHz from a 44.1 kHz source, slowed down, with loop jumps and pauses
struct TArg {
    int id;
    double seconds;
    uint64_t seed, calls;
};
static void *tworker(void *p) {
    TArg *a = (TArg *)p;
    std::mt19937_64 r(a->seed);
    void *self = calloc(1, 0x80600), *src = calloc(1, 0x40100);
    std::vector<float> ob(1 << 14);
    RealOut o{1 << 14, 0, ob.data(), {1, 0, 1, 0, 1, 0, 0, 0}, 0};
    put<int32_t>(self, 0x10, 48000);
    put<int32_t>(self, 0xc, 44100);
    put<int32_t>(self, TAIL, 3);
    put<const int64_t *>(src, 0x40048, g_on.data());
    put<const int64_t *>(src, 0x40050, g_on.data() + g_on.size());
    const float ratio = 44100.0f / 48000.0f;
    const int64_t rfx = (int64_t)((double)ratio * 4294967296.0 + 0.5);
    time_t t_end = time(nullptr) + (time_t)a->seconds;
    model_seek(self, src, 0);
    while (time(nullptr) < t_end) {
        int n = r() % 8 == 0 ? 1 + (int)(r() % 1024) : 512;
        int64_t x4 = (int64_t)(rfx * (0.80 + 0.19 * (double)(r() % 1000) / 1000.0));
        if (r() % 300 == 0) model_seek(self, src, (int64_t)(r() % (uint64_t)(g_len > 1 ? g_len : 1)) << 32);
        if (r() % 2000 == 0) usleep(1000 + (useconds_t)(r() % 20000));
        render_hook(self, src, &o, n, x4, ratio, 0.0f);
        a->calls++;
    }
    return nullptr;
}
static int threaded(int k, double seconds, uint64_t seed) {
    if (g_on.empty()) for (int64_t f = 0; f < g_len; f += 5000 + (f * 7919) % 9000) g_on.push_back(f);
    std::vector<pthread_t> th((size_t)k);
    std::vector<TArg> args((size_t)k);
    for (int i = 0; i < k; i++) args[(size_t)i] = {i, seconds, seed + (uint64_t)i, 0}, pthread_create(&th[(size_t)i], nullptr, tworker, &args[(size_t)i]);
    uint64_t calls = 0;
    for (int i = 0; i < k; i++) pthread_join(th[(size_t)i], nullptr), calls += args[(size_t)i].calls;
    for (int i = 0; i < F_COUNT; i++) fprintf(stderr, "%s=%llu ", FNAME[i], (unsigned long long)g_fault[i].load());
    fprintf(stderr, "THREADS_OK threads=%d seconds=%.0f calls=%llu own=%llu\n", k, seconds, (unsigned long long)calls,
            (unsigned long long)g_own.load());
    return 0;
}

int main(int argc, char **argv) {
    double seconds = 60;
    uint64_t seed = (uint64_t)time(nullptr);
    const char *wav = nullptr;
    int wsr = 0;
    int npos = 0;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "--wav") && i + 1 < argc) wav = argv[++i];
        else if (npos++ == 0) seconds = atof(argv[i]);
        else seed = strtoull(argv[i], nullptr, 10);
    }
    rng.seed(seed);
    if (wav && !readWav(wav, wsr)) { fprintf(stderr, "cannot read %s\n", wav); return 1; }
    if (wav) g_len = (long)g_src[0].size();
    for (int i = 0; i < P_COUNT; i++) g_p[i].store(PDEF[i]);
    g_writer = model_writer;
    g_fetch = model_fetch;
    g_orig = model_orig;
    g_orig_reset = model_reset;
    unlink("/tmp/beatsplus-fuzz-sr");
    configure_stretchers(48000, "/tmp/beatsplus-fuzz-sr");

    const int NSELF = 8;
    void *selves[NSELF], *srcs[NSELF];
    for (int i = 0; i < NSELF; i++) selves[i] = calloc(1, 0x80600), srcs[i] = calloc(1, 0x40100);
    std::vector<float> outbuf(1 << 14);
    RealOut ro{1 << 14, 0, outbuf.data(), {1, 0, 1, 0, 1, 0, 0, 0}, 0};
    g_real_out = &ro;

    // a voice stamped by another thread after our clock read is in use, not idle (the crash)
    if (!getenv("SKIP_STEAL_CHECK")) {
        static char owners[NVOICE];
        uint64_t later = clock_gettime_nsec_np(CLOCK_UPTIME_RAW) + 1000000000ULL;
        for (int i = 0; i < NVOICE; i++) g_voice[i].self.store(&owners[i]), g_voice[i].last.store(later);
        CHECK(voice_for(selves[0], true) == nullptr, "voice taken from a worker that is rendering it");
        for (int i = 0; i < NVOICE; i++) g_voice[i].self.store(nullptr), g_voice[i].last.store(0);
    }
    if (getenv("THREADS")) {
        if (wav) g_on = wav_onsets(wsr); else random_source();
        return threaded(atoi(getenv("THREADS")), seconds, seed);
    }

    pthread_t cth;
    if (!getenv("NO_CONFIGURER")) pthread_create(&cth, nullptr, configurer, nullptr);
    else g_stop.store(true);
    time_t t_end = time(nullptr) + (time_t)seconds;
    uint64_t calls = 0, scen = 0, own = 0;
    while (time(nullptr) < t_end) {
        scen++;
        // scenario: source, onsets, rates
        if (!wav) random_source();
        if (wav) g_on = wav_onsets(wsr); else random_onsets();
        static const int SRS[] = {22050, 32000, 44100, 48000, 88200, 96000, 192000};
        int sr = wav && irand(0, 1) ? 48000 : SRS[irand(0, 6)];
        int sr2 = wav ? wsr : SRS[irand(0, 6)];
        float ratio = irand(0, 3) == 0 ? (float)urand(0.3, 1.5) : (float)sr2 / sr;
        const int64_t rfx = (int64_t)((double)ratio * 4294967296.0 + 0.5);
        // tempo factor: around 1 (the crash case: x4 within a few units of rfx), slowed down, or anything
        double rate = irand(0, 2) == 0 ? 1.0 : irand(0, 1) ? urand(0.25, 1.0) : urand(0.05, 2.0);
        int ws = (int)irand(0, NSELF - 1);
        void *self = selves[ws], *src = srcs[ws];
        put<int32_t>(self, 0x10, sr);
        put<int32_t>(self, 0xc, sr2);
        put<int32_t>(self, TAIL, irand(0, 9) == 0 ? (int32_t)irand(0, 2) : 3);
        put<int32_t>(src, 0x40088, irand(0, 9) == 0 ? 1 : 0);
        put<const int64_t *>(src, 0x40048, g_on.empty() ? nullptr : g_on.data());
        put<const int64_t *>(src, 0x40050, g_on.empty() ? nullptr : g_on.data() + g_on.size());
        for (int k = 0; k < P_COUNT; k++) g_p[k].store(PDEF[k]);
        if (irand(0, 4) == 0) g_p[P_MODE].store((float)irand(0, 4));
        if (irand(0, 6) == 0) g_p[P_RENDER].store((float)irand(0, 8));
        if (irand(0, 6) == 0) g_p[P_LF_LEAD].store((float)urand(-50, 200));
        if (irand(0, 6) == 0) g_p[P_PREROLL].store((float)urand(-5, 50));
        if (irand(0, 6) == 0) g_p[P_OVERLAP].store((float)urand(-5, 50));
        if (irand(0, 6) == 0) g_p[P_LOOP_FRAC].store((float)urand(-1, 2));
        if (irand(0, 6) == 0) g_p[P_TAIL_GUARD].store((float)urand(-5, 100));
        if (irand(0, 6) == 0) g_p[P_LF_HOLD].store((float)urand(-100, 20000));
        if (irand(0, 6) == 0) g_p[P_LF_FADE].store((float)urand(-10, 500));
        if (irand(0, 6) == 0) g_p[P_ENVELOPE].store((float)urand(-2, 150));
        if (irand(0, 6) == 0) g_p[P_HOSTFIX].store((float)irand(0, 2));
        int64_t pos = irand(0, 3) == 0 ? 0 : (int64_t)irand(0, g_len + 1000) << 32;
        model_seek(self, src, pos);
        long blocks = irand(20, 3000);
        int bs = irand(0, 2) == 0 ? 512 : (int)irand(1, 1100);
        for (long b = 0; b < blocks; b++) {
            int n = irand(0, 9) == 0 ? (int)irand(1, irand(0, 20) == 0 ? 8192 : 1024) : bs;
            if (n > 8192) n = 8192;
            int64_t x4 = (int64_t)((double)rfx * rate) + (rate == 1.0 ? irand(-3, 3) : 0);
            if (x4 < 1) x4 = 1;
            if (irand(0, 199) == 0) {  // transport loop: jump back (or anywhere)
                int64_t t = at<int64_t>(self, T_CLK);
                int64_t to = t - ((int64_t)irand(0, 200000) << 32);
                model_seek(self, src, irand(0, 1) && to > 0 ? to : (int64_t)irand(0, g_len) << 32);
            }
            if (irand(0, 499) == 0) model_reset(self);
            if (irand(0, 299) == 0) put<int64_t>(self, START, (int64_t)irand(0, g_len) << 32);  // b < start, odd states
            g_expect_n = n;
            g_written_frames = 0;
            render_hook(self, src, &ro, n, x4, ratio, 0.0f);
            CHECK(g_written_frames == n, "render wrote %ld frames for n=%d (scenario %llu block %ld)", g_written_frames, n,
                  (unsigned long long)scen, b);
            CHECK(at<int32_t>(self, TAIL) <= 3, "tail");
            calls++;
        }
        own = g_own.load();
    }
    g_stop.store(true);
    if (!getenv("NO_CONFIGURER")) pthread_join(cth, nullptr);
    uint64_t faults = 0;
    for (int i = 0; i < F_COUNT; i++) fprintf(stderr, "%s=%llu ", FNAME[i], (unsigned long long)g_fault[i].load()), faults += g_fault[i].load();
    fprintf(stderr, "FUZZ_OK seed=%llu seconds=%.0f scenarios=%llu calls=%llu own=%llu fetches=%llu chunks=%llu init_fail=%llu hist=%llu lf=%llu jump=%llu next=%llu\n",
            (unsigned long long)seed, seconds, (unsigned long long)scen, (unsigned long long)calls, (unsigned long long)own,
            (unsigned long long)g_fetches, (unsigned long long)g_chunks, (unsigned long long)g_finit.load(),
            (unsigned long long)g_fhist.load(), (unsigned long long)g_flf.load(), (unsigned long long)g_fjump.load(),
            (unsigned long long)g_fnext.load());
    return 0;
}
