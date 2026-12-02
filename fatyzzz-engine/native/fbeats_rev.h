// F-Beats for a reversed clip: the engine hands the source as a reversed stream. Each slice of it is turned round,
// stretched FORWARD with fz (fbeats.h, cold start: the slice begins with its own attack) into a ring of rendered
// slices, and that is played backwards. Rendering runs ahead of the playback at an even pace; where two slices meet
// (the earlier one's attack, then the end of the slice before it) the attack is crossfaded over XF frames with the
// same frames as the other slice rendered them past its end, so the LF band cannot step.
// The fz State is used for one slice at a time; nothing is allocated.
#pragma once
#include "fbeats.h"

namespace fb {
constexpr int RCAP = 1 << 18, RCM = RCAP - 1, CTXN = 16384, RQ = 256;
constexpr int RSLOT = 32768, RSRC = 60000, ROUT = 120000;  // longest slice: ring frames / source frames / output frames

struct RevIo {
    void *ctx;
    // make stream frames [a, b) readable until the next call (b - a <= RSLOT); false = not now
    bool (*hold)(void *ctx, i64 a, i64 b);
    bool (*read)(void *ctx, i64 f0, int m, float *l, float *r);  // inside the held range
    const i64 *onb, *one;  // onsets as the engine gives them: source frames relative to the stream start, <= 0 here
    i64 origin;            // source frame of stream frame 0
    double srcPerFrame;
};

struct Rev {
    i64 a, len, T, done, at;   // slice in production: stream frame, length (0 = none), output frames, rendered, ring index
    i64 w;                     // ring index after the last complete slice
    i64 left, lead;            // frames left of the playing slice; frames of the complete slices after it
    i64 skip;                  // start only: frames played as silence while the first slice was being rendered
    i64 grow;                  // start only: longest slice allowed next (the first ones are short, see revBegin)
    i64 x4s, yint;
    double yplan;
    uint32_t qw, qr;
    int ci, ctxn, ctxnNext;    // context: which of ctx[], frames valid in it, frames valid in the other one
    i64 on2[2];
    struct S { i64 at, T; } q[RQ];
    float ctx[2][2][CTXN];     // the head of the slice rendered before (what follows this one in forward time)
};

struct RevCtx { const RevIo *io; Rev *v; };
// last block, for the log: rendered frames, ingested frames, slices begun, context frames read, must, rem, slack
static i64 g_rv[8];
static bool revRead(void *ctx, i64 f0, int m, float *l, float *r) {
    const RevCtx &x = *(const RevCtx *)ctx;
    Rev &v = *x.v;
    int i = 0;
    if (f0 < v.len) {  // forward frame f = stream frame a + len - 1 - f
        const int k = int(std::min<i64>(m, v.len - f0));
        if (!x.io->read(x.io->ctx, v.a + v.len - f0 - k, k, l, r)) return false;
        std::reverse(l, l + k), std::reverse(r, r + k);
        i = k;
    }
    for (; i < m; ++i) {
        const i64 j = f0 + i - v.len;
        l[i] = j < v.ctxn ? v.ctx[v.ci][0][j] : 0, r[i] = j < v.ctxn ? v.ctx[v.ci][1][j] : 0;
    }
    return true;
}

static void revReset(Rev *v) { memset((void *)v, 0, offsetof(Rev, ctx)); }

static bool revBegin(State *s, Rev *v, const RevIo &io, double q) {
    const int ch = s->ch, sr = s->sr;
    const i64 a = v->a, mn = sr * 25 / 1000;
    i64 b = a + RSLOT;
    if (io.onb && io.one > io.onb && io.one - io.onb < 100000)
        for (const i64 *o = io.one - 1; o >= io.onb; --o) {
            const i64 u = std::llround((-double(*o) - double(io.origin)) / io.srcPerFrame);
            if (u > a + mn) { b = u; break; }
        }
    // Nothing can play before a whole slice is rendered, so after a start the stream is cut into pieces of 2048,
    // 4096, ... frames up to the first real slice boundary: sound after ~2 blocks instead of a slice later.
    if (v->grow < 2048) v->grow = 2048;
    if (b - a > v->grow + mn) b = a + v->grow;
    v->grow = std::min<i64>(2 * v->grow, RSLOT);
    const i64 mx = std::max<i64>(1024, std::min<i64>({RSLOT, i64(RSRC / io.srcPerFrame), i64(ROUT * q)}));
    const i64 k = (b - a + mx - 1) / mx, len = (b - a) / k;
    if (!io.hold(io.ctx, a, a + len)) return false;
    v->yplan += double(len) / q;
    const i64 T = std::max<i64>(64, std::llround(v->yplan) - v->yint);
    v->yint += T;
    // the head of this slice is the context of the next one; shorter than CTXN: the old context follows it
    const int nh = int(std::min<i64>(len, CTXN)), o = v->ci ^ 1;
    for (int j = CTXN - 1; j >= nh; --j)
        for (int c = 0; c < 2; ++c) v->ctx[o][c][j] = j - nh < v->ctxn ? v->ctx[v->ci][c][j - nh] : 0;
    v->ctxnNext = std::min<int>(CTXN, nh + v->ctxn);
    v->len = len;
    g_rv[3] += nh;
    RevCtx rc{&io, v};
    for (int j = 0; j < nh; j += 2048)
        if (!revRead(&rc, j, std::min(2048, nh - j), v->ctx[o][0] + j, v->ctx[o][1] + j)) return v->len = 0, v->yint -= T, v->yplan -= double(len) / q, false;
    v->on2[0] = len, v->on2[1] = len + sr * 60 / 1000;
    v->T = T, v->done = 0, v->at = v->w, v->x4s = std::llround(double(len) / double(T) * 4294967296.0);
    reset(s, ch, sr);
    return true;
}

// one block of the reversed clip. q = stream frames per output frame. false = nothing rendered
// shortcut: slices already rendered keep their tempo, a tempo change is heard up to ~0.5 s + one slice later
static bool revRender(State *s, Rev *v, float *buf, const RevIo &io, int n, double q, float *L, float *R) {
    const int ch = s->ch, sr = s->sr, XF = std::max(8, sr * 6 / 1000), LEAD = sr / 2;
    RevCtx rc{&io, v};
    i64 budget = n + n / 4;
    i64 wb = i64(n) * (v->qw ? 1500 : 3000);  // work units (~ns) for this block
    for (i64 &x : g_rv) x = 0;
    float l[512], r[512];
    for (int guard = 0; guard < 100000; ++guard) {
        const i64 slack = v->left + v->lead - XF - n;  // output frames until the next slice must be complete
        const bool must = slack < 0;
        if (!v->len) {
            if (!must && v->lead >= LEAD) break;
            const i64 used = v->qw != v->qr ? v->w - v->q[v->qr & (RQ - 1)].at : 0;
            if (used + ROUT + 2 * XF + 64 > RCAP || v->qw - v->qr >= RQ - 1) break;  // ring full: cannot be `must` by the sizes
            ++g_rv[2];
            if (!revBegin(s, v, io, q)) {
                if (must) return false;
                break;
            }
        }
        const i64 rem = v->T + XF - v->done;
        // start: nothing can play before the whole first slice is there; it is rendered at 3x real time and the
        // frames due meanwhile stay silent (instead of one block that takes longer than its own duration)
        const bool cold = v->qw == 0;
        i64 m = cold ? std::min(rem, budget + 2 * i64(n)) : must ? rem : std::min(rem, std::max(budget, rem * n / std::max<i64>(n, slack)));
        if (m <= 0) break;
        if (must) g_rv[4] = 1, g_rv[5] = rem, g_rv[6] = slack;
        Io fio{&rc, revRead, v->on2, v->on2 + 2, 0, 1.0, v->len + CTXN, v->T + XF};
        // the first block of a slice needs all of its source split into bands: do that at the same even pace
        const i64 needW = v->len + sr * 3 / 20;
        if (s->W < needW) {
            const i64 w0 = s->W;
            if (!ingest(s, fio, std::min(needW, w0 + 8 * m))) return false;
            const i64 used = (s->W - w0) / 8;
            g_rv[1] += s->W - w0;
            budget -= used, m -= used;
            if (s->W < needW) {
                if (must && !cold) continue;
                break;
            }
        }
        // a slice's planning (LF splice search) is due before its first frames: pace by work, not by frames
        const bool paced = !must || cold;
        bool stop = false;
        while (m > 0) {
            const int k = int(std::min<i64>(m, 512));
            if (paced) {
                const bool ok = prep(s, fio, v->x4s, k, wb);
                wb -= s->work;
                if (!ok && s->work > 0) { stop = true; break; }  // no work left to do ahead: render finishes it
            }
            if (!render(s, fio, k, v->x4s, l, r)) return false;
            wb -= s->work;
            for (int i = 0; i < k; ++i) {
                buf[(v->at + v->done + i) & RCM] = l[i];
                if (ch == 2) buf[RCAP + ((v->at + v->done + i) & RCM)] = r[i];
            }
            v->done += k, m -= k, budget -= k, g_rv[0] += k;
        }
        if (v->done >= v->T + XF) {
            v->q[v->qw & (RQ - 1)] = Rev::S{v->at, v->T};
            if (v->qw == v->qr) v->left = std::max<i64>(1, v->T - v->skip); else v->lead += v->T;
            ++v->qw, v->w = v->at + v->T + XF, v->a += v->len, v->len = 0, v->ci ^= 1, v->ctxn = v->ctxnNext;
        } else if (paced)
            break;
        if (stop) break;
    }
    if (v->qw == 0) {
        v->skip += n;
        memset(L, 0, n * sizeof(float)), memset(R, 0, n * sizeof(float));
        return true;
    }
    if (v->left + v->lead < n) return false;
    for (int i = 0; i < n; ++i) {
        const Rev::S &S = v->q[v->qr & (RQ - 1)];
        const i64 j = v->left - 1;
        float x0 = buf[(S.at + j) & RCM], x1 = ch == 2 ? buf[RCAP + ((S.at + j) & RCM)] : x0;
        if (j < XF && v->qw - v->qr >= 2) {  // the attack: fade to how the next slice rendered these frames
            const Rev::S &N = v->q[(v->qr + 1) & (RQ - 1)];
            const float w = (j + 0.5f) / XF;
            const i64 p = N.at + N.T + j;
            x0 = w * x0 + (1 - w) * buf[p & RCM];
            x1 = ch == 2 ? w * x1 + (1 - w) * buf[RCAP + (p & RCM)] : x0;
        }
        L[i] = x0, R[i] = x1;
        if (--v->left == 0) {
            ++v->qr;
            v->left = v->q[v->qr & (RQ - 1)].T, v->lead -= v->left;
        }
    }
    return true;
}
}  // namespace fb
