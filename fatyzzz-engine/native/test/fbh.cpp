// Offline harness for F-Beats (fbeats.h): fbh in.wav out.wav --ratio R --onsets F [--block 512] [--mono 1] [--reps N]
// Renders the wav block by block like the engine would (source read through a mock), prints CPU time per output
// second and the worst block.
#include <unistd.h>
#include "../fbeats_rev.h"
#include <fstream>
#include <string>
#include <vector>
#include <ctime>
#include <cstdio>
#include <cstdlib>

static std::vector<float> g_src[2];
static long g_len;
static bool rd(void *, fb::i64 f0, int m, float *l, float *r) {
    for (int i = 0; i < m; ++i) {
        long j = long((f0 + i) % g_len);  // the file is a loop, as in the offline prototype
        l[i] = g_src[0][j], r[i] = g_src[1][j];
    }
    return true;
}
static bool readWav(const char *path, int &sr) {
    std::ifstream f(path, std::ios::binary);
    if (!f) return false;
    std::vector<uint8_t> b((std::istreambuf_iterator<char>(f)), {});
    auto u16 = [&](size_t i) { return unsigned(b[i] | (b[i + 1] << 8)); };
    auto u32 = [&](size_t i) { return unsigned(u16(i) | (u16(i + 2) << 16)); };
    size_t p = 12;
    int fmt = 0, ch = 0, bits = 0;
    while (p + 8 <= b.size()) {
        std::string id(b.begin() + p, b.begin() + p + 4);
        size_t n = u32(p + 4);
        if (id == "fmt ") fmt = u16(p + 8), ch = u16(p + 10), sr = u32(p + 12), bits = u16(p + 22);
        if (id == "data") {
            size_t fr = n / (ch * bits / 8);
            for (int c = 0; c < 2; ++c) g_src[c].resize(fr);
            for (size_t i = 0; i < fr; ++i)
                for (int c = 0; c < ch && c < 2; ++c) {
                    const uint8_t *q = &b[p + 8 + (i * ch + c) * (bits / 8)];
                    float v = 0;
                    if (fmt == 3) memcpy(&v, q, 4);
                    else if (bits == 16) v = int16_t(q[0] | (q[1] << 8)) / 32768.f;
                    else if (bits == 24) v = (int32_t((q[0] << 8) | (q[1] << 16) | (q[2] << 24)) >> 8) / 8388608.f;
                    else if (bits == 32) v = int32_t(u32(q - b.data())) / 2147483648.f;
                    g_src[c][i] = v;
                }
            if (ch == 1) g_src[1] = g_src[0];
            g_len = long(fr);
            return true;
        }
        p += 8 + n + (n & 1);
    }
    return false;
}
static void writeWav(const char *path, const std::vector<float> &l, const std::vector<float> &r, int sr) {
    std::ofstream f(path, std::ios::binary);
    uint32_t n = uint32_t(l.size()), d = n * 8;
    auto w32 = [&](uint32_t v) { f.write((char *)&v, 4); };
    auto w16 = [&](uint16_t v) { f.write((char *)&v, 2); };
    f.write("RIFF", 4), w32(36 + d), f.write("WAVEfmt ", 8), w32(16), w16(3), w16(2), w32(sr), w32(sr * 8), w16(8), w16(32);
    f.write("data", 4), w32(d);
    for (uint32_t i = 0; i < n; ++i) f.write((char *)&l[i], 4), f.write((char *)&r[i], 4);
}
// reversed clip: the stream is the file backwards (once, silence after it), as the engine hands it over
static bool rdRev(void *, fb::i64 f0, int m, float *l, float *r) {
    for (int i = 0; i < m; ++i) {
        long j = g_len - 1 - long(f0 + i);
        l[i] = j >= 0 && j < g_len ? g_src[0][j] : 0, r[i] = j >= 0 && j < g_len ? g_src[1][j] : 0;
    }
    return true;
}
static bool holdRev(void *, fb::i64, fb::i64) { return true; }
static double cpu() { timespec t; clock_gettime(CLOCK_THREAD_CPUTIME_ID, &t); return t.tv_sec + t.tv_nsec * 1e-9; }

int main(int argc, char **argv) {
    if (argc < 3) return 1;
    double ratio = 110.0 / 140.0, ratio2 = 0;
    int block = 512, mono = 0, reps = 1, rev = 0;
    std::string onsets;
    for (int i = 3; i + 1 < argc; i += 2) {
        std::string k = argv[i];
        if (k == "--ratio") ratio = atof(argv[i + 1]);
        else if (k == "--ratio2") ratio2 = atof(argv[i + 1]);  // tempo change half way
        else if (k == "--block") block = atoi(argv[i + 1]);
        else if (k == "--mono") mono = atoi(argv[i + 1]);
        else if (k == "--reps") reps = atoi(argv[i + 1]);
        else if (k == "--rev") rev = atoi(argv[i + 1]);
        else if (k == "--onsets") onsets = argv[i + 1];
    }
    int sr = 0;
    if (!readWav(argv[1], sr)) { fprintf(stderr, "cannot read %s\n", argv[1]); return 1; }
    std::vector<fb::i64> on;
    std::ifstream f(onsets);
    for (double t; f >> t;) {
        long s = std::lround(t * sr);
        if (s < g_len - std::lround(0.025 * sr)) on.push_back(s);
    }
    for (size_t i = 0, k = on.size(); i < 3 * k; ++i) on.push_back(on[i] + g_len);  // more laps of the loop
    if (on.empty() || on[0] > 0) for (int lap = 1; lap < 4; ++lap) on.push_back(lap * g_len);
    std::sort(on.begin(), on.end());
    fb::global_init();
    fb::State *s = (fb::State *)calloc(1, sizeof(fb::State));
    fprintf(stderr, "state %.1f MB\n", sizeof(fb::State) / 1048576.0);
    fb::Io io{nullptr, rd, on.data(), on.data() + on.size(), 0, 1.0};
    long outLen = std::lround(g_len / ratio);
    std::vector<fb::i64> onr;
    for (fb::i64 o : on) if (o < g_len) onr.push_back(o - (g_len - 1));
    fb::Rev *rv = (fb::Rev *)calloc(1, sizeof(fb::Rev));
    std::vector<float> rbuf(2 * fb::RCAP);
    fb::RevIo rio{nullptr, holdRev, rdRev, onr.data(), onr.data() + onr.size(), 0, 1.0};
    std::vector<float> L, R;
    double tot = 0, worst = 0, worst2 = 0, workSum = 0;
    long forced = 0;
    for (int rep = 0; rep < reps; ++rep) {
        L.assign(outLen, 0), R.assign(outLen, 0);
        fb::reset(s, mono ? 1 : 2, sr), fb::revReset(rv);
        uint32_t spSeen = 0;
        for (long y = 0; y < outLen; y += block) {
            int n = int(std::min<long>(block, outLen - y));
            double r = ratio2 > 0 && y > outLen / 2 ? ratio2 : ratio;
            double t0 = cpu();
            if (rev) fb::revRender(s, rv, rbuf.data(), rio, n, r, &L[y], &R[y]);
            else fb::render(s, io, n, fb::i64(std::llround(r * 4294967296.0)), &L[y], &R[y]);
            double dt = cpu() - t0;
            tot += dt, worst = std::max(worst, dt), workSum += s->work;
            if (y >= 8 * block) worst2 = std::max(worst2, dt);
            if (getenv("FB_PACE")) usleep(useconds_t(1e6 * n / sr * 0.9));  // real-time duty cycle: cold caches, idle core between blocks
            if (getenv("FB_BLOCKS")) printf("B %ld %.3f %lld\n", y, dt * 1e3, (long long)s->work);
            if (getenv("FB_SPLICES"))
                for (; spSeen < s->lf.spW; ++spSeen) {
                    const fb::Splice &q = s->lf.sp[spSeen & (fb::NSP - 1)];
                    printf("%lld seamL d=%lld X=%d c=%.3f planned@%ld\n", q.y, q.d, q.X, q.c, y);
                }
        }
        forced = s->forced;
    }
    writeWav(argv[2], L, R, sr);
#ifdef FB_PROF
    for (int k = 0; k < 16; ++k)
        for (int m = 0; m < 2; ++m)
            if (fb::g_pn[k][m]) fprintf(stderr, "prof kind %2d mand %d: n %6ld sum %7.1f ms max %6.3f ms\n", k, m, fb::g_pn[k][m], fb::g_psum[k][m] * 1e3, fb::g_pmax[k][m] * 1e3);
#endif
    double sec = double(outLen) * reps / sr;
    fprintf(stderr, "work %.0f units = %.2f ns each; worst block after the first 8: %.3f ms\n", workSum, tot * 1e9 / workSum, worst2 * 1e3);
    fprintf(stderr, "FBH cpu %.3f s for %.2f s = %.2f%% of one core; worst block %.3f ms (block %.2f ms); forced %ld\n", tot, sec,
            100 * tot / sec, worst * 1e3, 1e3 * block / sr, forced);
    return 0;
}
