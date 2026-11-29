// Offline harness: runs the real Beats+ render (engine.cpp + beats.h) on a wav with mocked host functions, so the
// native code can be measured and compared with engine/proto without Bitwig.
//   harness in.wav out.wav --ratio R --onsets F [--min-slice 25] [--block 128] [--p name=value ...]
// Mocks: the worker's original render (advances the slot clock by n * x4, keeps START = last onset passed, writes
// silence as its fallback audio), the sample fetch (Bitwig's 64k-frame cache rings refilled in 0x800-frame chunks,
// circular source, linear interpolation), the output writer (appends). Onsets are merged like the proto's
// (first at 0, closer than --min-slice merged) plus one at the loop end. Prints one stats line to stderr;
// frames rendered stock (= silence here) are counted as "fallback".
#define FATYZZZ_HARNESS 1
#define FATYZZZ_STAGE 6
#define LOG_PATH "/tmp/beatsplus-harness.log"
#include "../engine.cpp"

#include <cmath>
#include <fstream>
#include <string>
#include <vector>

static std::vector<float> g_src[2], g_out[2];
static std::vector<int64_t> g_on;
static long g_len = 0;

static float mock_fetch(void *cache, void *, int64_t pos, int ch) {
    uint8_t *c = (uint8_t *)cache;
    int64_t &w = *(int64_t *)(c + 8);
    int64_t f = pos >> 32;
    while (w <= f + 16) {
        for (int k = 0; k < 2; k++) {
            float *rg = (float *)(c + 0x10 + ((uintptr_t)k << 18));
            for (int i = 0; i < 0x800; i++) rg[(w + i) & 0xffff] = g_src[k][(size_t)(((w + i) % g_len + g_len) % g_len)];
        }
        w += 0x800;
    }
    double u = (double)(uint32_t)pos / 4294967296.0;
    auto s = [&](int64_t i) { return g_src[ch][(size_t)((i % g_len + g_len) % g_len)]; };
    return (float)(s(f) * (1 - u) + s(f + 1) * u);
}

static void mock_writer(void *, int n, const float *l, const float *r) {
    g_out[0].insert(g_out[0].end(), l, l + n);
    g_out[1].insert(g_out[1].end(), r, r + n);
}

static int64_t mock_orig(void *self, void *, void *out, int n, int64_t x4, float, float) {
    FakeOut *fo = (FakeOut *)out;
    for (int i = 0; i < 2 * n; i++) fo->buf[i] = 0;
    fo->w = 2 * n;
    int64_t t = at<int64_t>(self, T_CLK) + (int64_t)n * x4;
    put<int64_t>(self, T_CLK, t);
    int64_t st = 0;
    for (int64_t o : g_on) if ((o << 32) <= t) st = o << 32;
    put<int64_t>(self, START, st);
    return 0;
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

static void writeWav(const char *path, int sr) {
    uint32_t n = g_out[0].size(), bytes = n * 8;
    std::ofstream f(path, std::ios::binary);
    auto w32 = [&](uint32_t v) { f.write((const char *)&v, 4); };
    auto w16 = [&](uint16_t v) { f.write((const char *)&v, 2); };
    f.write("RIFF", 4); w32(36 + bytes); f.write("WAVEfmt ", 8); w32(16);
    w16(3); w16(2); w32(sr); w32(sr * 8); w16(8); w16(32);
    f.write("data", 4); w32(bytes);
    for (uint32_t i = 0; i < n; i++) f.write((const char *)&g_out[0][i], 4), f.write((const char *)&g_out[1][i], 4);
}

int main(int argc, char **argv) {
    if (argc < 3) { fprintf(stderr, "harness in.wav out.wav --ratio R --onsets F [--min-slice ms] [--block n] [--p k=v]\n"); return 1; }
    double ratio = 0.785714, minSlice = 25;
    int block = 128;
    std::string onsets;
    for (int i = 0; i < P_COUNT; i++) g_p[i].store(PDEF[i]);
    for (int i = 3; i + 1 < argc; i += 2) {
        std::string k = argv[i];
        if (k == "--ratio") ratio = atof(argv[i + 1]);
        else if (k == "--onsets") onsets = argv[i + 1];
        else if (k == "--min-slice") minSlice = atof(argv[i + 1]);
        else if (k == "--block") block = atoi(argv[i + 1]);
        else if (k == "--p") {
            std::string kv = argv[i + 1];
            size_t e = kv.find('=');
            int j = 0;
            while (j < P_COUNT && kv.substr(0, e) != PNAME[j]) j++;
            if (e == std::string::npos || j == P_COUNT) { fprintf(stderr, "unknown param %s\n", kv.c_str()); return 1; }
            g_p[j].store((float)atof(kv.c_str() + e + 1));
        } else { fprintf(stderr, "unknown option %s\n", k.c_str()); return 1; }
    }
    int sr = 0;
    if (!readWav(argv[1], sr)) { fprintf(stderr, "cannot read %s\n", argv[1]); return 1; }
    g_len = (long)g_src[0].size();
    long ms = std::lround(minSlice * sr / 1000);
    g_on.push_back(0);
    std::ifstream fo(onsets);
    for (double t; fo >> t;) {
        long s = std::lround(t * sr);
        if (s > g_on.back() + ms && s < g_len - ms) g_on.push_back(s);
    }
    g_on.push_back(g_len);

    g_writer = mock_writer;
    g_fetch = mock_fetch;
    g_orig = mock_orig;
    unlink("/tmp/beatsplus-harness-sr");
    configure_stretchers(sr, "/tmp/beatsplus-harness-sr");
    void *self = calloc(1, 0x80600), *src = calloc(1, 0x40100);
    put<int32_t>(self, 0x10, sr);
    put<int64_t>(self, T_CLK, 1);  // 0 means "not started"
    put<const int64_t *>(src, 0x40048, g_on.data());
    put<const int64_t *>(src, 0x40050, g_on.data() + g_on.size());
    const int64_t x4 = (int64_t)std::llround(ratio * 4294967296.0);
    const long total = std::lround(g_len / ratio);
    long fallback = 0;
    for (long done = 0; done < total;) {
        int n = (int)std::min<long>(block, total - done);
        int64_t ret = 0;
        size_t before = g_out[0].size();
        if (!own_render(self, src, nullptr, n, x4, 1.0f, 0.0f, &ret)) {
            FakeOut f{2 * MAXN, 0, g_voice[0].io, {1, 0, 1, 0, 1, 0, 0, 0}};
            mock_orig(self, src, &f, n, x4, 1.0f, 0.0f);
            std::vector<float> z(n, 0.f);
            mock_writer(nullptr, n, z.data(), z.data());
        }
        if (g_out[0].size() != before + n) { fprintf(stderr, "writer got %zu frames for %d\n", g_out[0].size() - before, n); return 1; }
        done += n;
    }
    // stock blocks = the original's (silent) audio was passed through
    fallback = (long)(g_finit.load() + g_fok.load());
    writeWav(argv[2], sr);
    fprintf(stderr, "HARNESS frames=%ld onsets=%zu init_fail=%llu hist_fail=%llu lf_fail=%llu jump=%llu next_fail=%llu fallback_blocks=%ld\n",
            total, g_on.size(), (unsigned long long)g_finit.load(), (unsigned long long)g_fhist.load(),
            (unsigned long long)g_flf.load(), (unsigned long long)g_fjump.load(), (unsigned long long)g_fnext.load(), fallback);
    return 0;
}
