package io.github.fatyzzz.transients.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Offline onset detector, no Bitwig types. Two algorithms share the seven knobs (see README): Classic (class Classic) and
 * Spectral (here). Spectral chain: mono mix, band limit (24 dB/oct high and low cut), then two onset functions per hop (log-magnitude spectral flux, half-wave rectified, and envelope rise in
 * dB) combined, adaptive threshold (local median + sensitivity-scaled local mean), level gate (Threshold - Gain dB
 * relative to the band-limited peak) and Classic's fast/slow envelope ratio, peak picking, backtrack to the attack start on a sample-accurate envelope,
 * retrigger hold, Reduce (keep the strongest R/500), strength 0..2. Both then apply Offset.
 */
public final class Detector {
    private Detector() {}

    /** Flux of a broadband step to -40 dBFS (after Gain) is about 0.1 of this: the ODF scale when nothing is louder. */
    static final double ABS_FLUX_FLOOR = 0.25;
    /** How far back the flux reference looks, seconds. */
    static final double MEM_S = 0.01, MEM_LO_S = 0.03;
    /**
     * Low band only: a neighbour bin counts in the flux reference this much (log magnitude) weaker. At 0 the +-1 bin
     * spread also hides new partials of a legato bass note a bin from an old one; without the spread a fade-out's
     * leakage reads as an onset. 0.1..0.2 handles both.
     */
    static final double MARGIN = 0.15;
    /** FFT size of the low-band pass (at 1/8 of the rate for 44.1/48 kHz). */
    static final int LO_N = 256;
    /** Where the low-band pass hands over to the main one; below 0.4 of the low pass's Nyquist. */
    static final double SPLIT_HZ = 2000;
    private static final double SILENT_DB = -120;
    /**
     * The flux and level-rise scale was tuned with the signal boosted by the old default Gain (3.6 dB). Gain now only
     * lowers the gate, so that boost stays as a constant; the gate is relative to the peak, so it cancels there.
     */
    static final double PRESCALE = Math.pow(10, 3.6 / 20);
    /** Weight of the level rise in the onset function (the rest is flux). */
    static final double RW = 0.35;

    public static final int SPECTRAL = 0, CLASSIC = 1;
    /** Band edges of the per-band envelope checks: low band below BAND_LO_HZ, high band above BAND_HI_HZ. */
    static final double BAND_LO_HZ = 300, BAND_HI_HZ = 3000;
    /** A peak that passes the envelope ratio only in the low or high band also needs this level rise in some band, dB. */
    static final double BAND_RISE_DB = 4;
    /** Within this long after an onset (but after Retrig), a new one needs this level rise above 3 kHz: flams yes, decays no. */
    static final double DOUBLE_MS = 40, DOUBLE_DB = 6;
    /** A band-rescued attack must be within SHARE_DB of the loudest band and fall SETTLE_DB by 40..80 ms: hits, not air or swells. */
    static final double SHARE_DB = 16, SETTLE_DB = 3;

    /**
     * The parameters, in the REAPER detector's units and with its code defaults, except Reduce 500 (keep all; 1..500 keeps
     * the strongest R/500). offsetMs moves every onset.
     */
    public static final class Params {
        public int algorithm = SPECTRAL;
        public double lowCut = 199, highCut = 20000, gainDb = 3.6, thresholdDb = -37, sensitivity = 6.4,
                retrigMs = 12, reduce = 500, offsetMs = 0;
    }

    /** time: seconds from the start of the audio; strength: 0..2 (Bitwig's onset strength range). */
    public record Onset(double time, double strength) {}

    /** channels: one or more equally long channels of float PCM (-1..1). */
    public static List<Onset> detect(float[][] channels, int sampleRate, Params p) {
        int n = channels.length == 0 ? 0 : channels[0].length;
        if (n < 64 || sampleRate <= 0) return List.of();
        List<Onset> on = p.algorithm == CLASSIC ? Classic.detect(channels, sampleRate, p) : spectral(channels, n, sampleRate, p);
        double off = clamp(p.offsetMs, -1000, 1000) / 1000, len = n / (double) sampleRate;
        if (off == 0) return on;
        List<Onset> out = new ArrayList<>(on.size());
        for (Onset o : on) if (o.time() + off >= 0 && o.time() + off < len) out.add(new Onset(o.time() + off, o.strength()));
        return out;
    }

    private static List<Onset> spectral(float[][] channels, int n, double sr, Params p) {
        // 1. mono (non-finite samples as silence), fixed pre-scale, band limit. Causal on purpose: a forward+backward
        // (zero-phase) pass was tried and moved backtracked onsets about 0.6 ms early (the backward pass rings before the
        // attack), with no gain in mean timing error and an extra onset in the legato bass test.
        float[] x = mono(channels, n);
        for (int i = 0; i < n; i++) x[i] *= (float) PRESCALE;
        double nyq = sr / 2;
        if (p.lowCut > 1 && p.lowCut < nyq * 0.9) { biquad(x, sr, p.lowCut, true); biquad(x, sr, p.lowCut, true); }
        // nearer Nyquist the flux bins alone do it
        if (p.highCut < nyq * 0.8) { biquad(x, sr, p.highCut, false); biquad(x, sr, p.highCut, false); }
        double peak = 0;
        for (float v : x) peak = Math.max(peak, Math.abs(v));

        // 2. envelope, instant attack, 5 ms release: places attacks
        float[] env = new float[n];
        double rel = Math.exp(-1 / (0.005 * sr)), e = 0;
        for (int i = 0; i < n; i++) {
            double a = Math.abs(x[i]);
            e = a > e ? a : e * rel;
            env[i] = (float) e;
        }

        // 3. per-hop onset functions. N: the power of two nearest to 10.7 ms (512 at 44.1 and 48 kHz), so both rates
        // see the same spectra; hop about 5.3 ms. Frame f covers samples [f*hop, f*hop+N).
        int N = pow2(sr * 0.0107), hop = N / 2;
        int frames = Math.max(3, (n - N) / hop + 1);
        // below SPLIT_HZ at 1/8 of the rate with a 4x longer window (~43 ms, ~23 Hz bins), ending where the main window
        // ends: resolves bass and chord partials, so legato pitch changes show up and close partials don't beat. Above
        // it the short window keeps clicks and hats sharp.
        int dec = N / 64;
        double split = Math.max(p.lowCut, Math.min(p.highCut, SPLIT_HZ));
        double[] flux = flux(x, sr, N, hop, 0, frames, split, p.highCut, MEM_S);
        double[] fluxLo = flux(decimate(x, sr, dec), sr / dec, LO_N, hop / dec, N / dec - LO_N, frames, p.lowCut, split, MEM_LO_S);
        for (int f = 0; f < frames; f++) flux[f] += fluxLo[f];
        normalize(flux, ABS_FLUX_FLOOR);

        // level: peak over the last 20 ms of each frame (a whole period of 50 Hz, so bass ripple doesn't wobble it);
        // rise: dB above the level of the two frames before, above 6 dB, capped at 30
        int L = Math.max(1, (int) Math.ceil(0.020 * sr / hop));
        double[] blockPk = new double[frames + N / hop], level = new double[frames], rise = new double[frames];
        for (int bI = 0; bI < blockPk.length; bI++)
            for (int i = bI * hop, end = Math.min(n, i + hop); i < end; i++) blockPk[bI] = Math.max(blockPk[bI], Math.abs(x[i]));
        for (int f = 0; f < frames; f++) {
            int last = f + N / hop - 1;
            double pk = 0;
            for (int bI = Math.max(0, last - L + 1); bI <= last; bI++) pk = Math.max(pk, blockPk[bI]);
            level[f] = 20 * Math.log10(pk + 1e-6);
            double before = Math.min(f < 1 ? SILENT_DB : level[f - 1], f < 2 ? SILENT_DB : level[f - 2]);
            rise[f] = clamp(level[f] - before - 6, 0, 24) / 24;
        }
        double[] odf = new double[frames];
        for (int f = 0; f < frames; f++) odf[f] = (1 - RW) * flux[f] + RW * rise[f];

        // 4. adaptive threshold: median + lambda * mean over +-~100 ms; sensitivity 1..10 maps lambda 2.0..0.2
        int w = Math.max(3, (int) Math.round(0.1 * sr / hop));
        double sens = clamp(p.sensitivity, 1, 10);
        double lambda = 2.0 - (sens - 1) * 0.2;
        double floor = 0.03 * (11 - sens) / 10; // ODF is 0..1 after normalising
        double[] thr = adaptive(odf, w, lambda, floor);

        // 5. peaks above the threshold, gated by level (Threshold - Gain dB below the band peak), backtracked to the attack start
        double gate = Classic.gate(peak, p.thresholdDb, p.gainDb);
        // and Classic's envelope ratio: fast (1/10 ms) over slow (7/15 ms) envelope must exceed ratio(Sensitivity) within
        // -5..+10 ms of the attack; drops level swells that the flux takes for onsets. Checked on the whole band and on the
        // bands below 300 Hz and above 3 kHz: a hat over a pad or its own open tail, or a kick under a vocal, only shows a
        // jump in its own band. A band-only pass also needs a 4 dB level rise in some band, so noise and grain textures,
        // whose envelopes flicker, don't pass. On the corpus benchmark this found about 10 % more of the hits in mixes.
        double ratio = Classic.ratio(p.sensitivity);
        float[] fr = new float[n];
        envRatio(x, sr, fr);
        int back = (int) (0.020 * sr), slope = Math.max(1, (int) (0.001 * sr)), ahead = (int) (0.005 * sr);
        List<double[]> cand = new ArrayList<>(); // {sample, height}
        for (int f = 0; f < frames - 1; f++) {
            double v = odf[f], prev = f == 0 ? 0 : odf[f - 1];
            if (v <= thr[f] || v < prev || v < odf[f + 1] || v == prev) continue;
            int from = Math.max(slope, f * hop - hop), to = Math.min(n - 1, f * hop + N);
            int s = from;
            double best = -1;
            for (int i = from; i < to; i++) {
                double d = env[i] - env[i - slope];
                if (d > best) { best = d; s = i; }
            }
            double top = 0;
            for (int i = s; i < Math.min(n, s + ahead); i++) top = Math.max(top, env[i]);
            if (top < gate) continue;
            double rmax = 0; // the Classic ratio condition, near the attack: whole band, else low/high band plus a level rise
            for (int k = Math.max(0, s - ahead); k < Math.min(n, s + 2 * ahead); k++) rmax = Math.max(rmax, fr[k]);
            if (rmax <= ratio) {
                double[] bc = bands(x, sr, s, 0);
                // the whole-band envelope is someone else's here (a pad under a hat): place the attack on the band's own
                int at = bc[0] > ratio && bc[1] >= BAND_RISE_DB ? bandAttack(x, sr, from, to, bc[3] > 0, back, slope, ahead) : -1;
                boolean hiBand = at < 0 || bc[3] > 0;
                // the pad's own ripple may have put s off the hit: check again where the band above 3 kHz itself rises
                if (at < 0) {
                    int q = bandAttack(x, sr, from, to, true, back, slope, ahead);
                    double[] bq = bands(x, sr, q, 0);
                    if (bq[0] > ratio && bq[1] >= BAND_RISE_DB) at = q;
                }
                if (at >= 0) {
                    double[] sh = shape(x, sr, at, hiBand);
                    if (sh[0] < -SHARE_DB || sh[1] > -SETTLE_DB) at = -1;
                }
                if (at >= 0) cand.add(new double[] {at, v - thr[f] * 0.5});
                continue;
            }
            int lo = Math.max(0, s - back);
            double base = Double.MAX_VALUE;
            for (int i = lo; i <= s; i++) base = Math.min(base, env[i]);
            double lvl = base + 0.1 * (top - base);
            int i = s;
            while (i > lo && env[i - 1] > lvl) i--;
            double h = v - thr[f] * 0.5;
            cand.add(new double[] {i, h});
        }
        if (cand.isEmpty()) return List.of();
        cand.sort((a, b) -> Double.compare(a[0], b[0]));

        // 6. retrigger hold: after an onset, ignore others for retrigMs (a later one wins only if twice as strong); up to
        // DOUBLE_MS a new one also needs a DOUBLE_DB rise above 3 kHz, so flams (10..30 ms) count and decays don't retrigger
        double hold = clamp(p.retrigMs, 0, 2000) * sr / 1000;
        List<double[]> kept = new ArrayList<>();
        for (double[] c : cand) {
            if (!kept.isEmpty()) {
                double[] last = kept.get(kept.size() - 1);
                if (c[0] - last[0] < hold || (c[0] - last[0] < DOUBLE_MS * sr / 1000 && bands(x, sr, (int) c[0], (int) last[0])[2] < DOUBLE_DB)) {
                    if (c[1] > 2 * last[1]) kept.set(kept.size() - 1, c);
                    continue;
                }
            }
            kept.add(c);
        }

        // 7. strength: the peak over the 15 ms after the onset (ranks hits by level; the ODF height squeezed a 33 dB range
        // of hits into 2.0..1.24), then Reduce keeps the strongest reduce/500 of them
        double[] st = new double[kept.size()];
        double max = 0;
        for (int a = 0; a < st.length; a++) max = Math.max(max, st[a] = peakAfter(env, (int) kept.get(a)[0], sr, 15));
        boolean[] keep = reduce(st, p.reduce);
        List<Onset> out = new ArrayList<>(kept.size());
        for (int a = 0; a < st.length; a++) if (keep[a]) out.add(new Onset(kept.get(a)[0] / sr, strength(st[a], max)));
        return out;
    }

    /**
     * The band checks around sample s, computed locally (80 ms of filter warm-up; candidates are few, so no band-length
     * arrays): {largest fast/slow envelope ratio of the low (4th-order low pass at BAND_LO_HZ) and high (high pass at
     * BAND_HI_HZ) bands over -5..+10 ms, largest level rise of low, mid and high in dB, rise of the high band alone}. Rise:
     * mean power over the 10 ms from s against the 15..2 ms before it, but not before from (the previous onset, so its own
     * attack doesn't count; the double test uses the high band only, as low and mid take a bass note's first cycles to settle).
     */
    static double[] bands(float[] x, double sr, int s, int from) {
        int n = x.length, a1 = Math.max(0, s - (int) (0.002 * sr)), a0 = Math.min(a1 - 1, Math.max(from, s - (int) (0.015 * sr)));
        a0 = Math.max(0, a0);
        int b1 = Math.min(n, s + (int) (0.010 * sr)), r0 = Math.max(0, s - (int) (0.005 * sr));
        Bq l1 = new Bq(sr, BAND_LO_HZ, false), l2 = new Bq(sr, BAND_LO_HZ, false), h1 = new Bq(sr, BAND_HI_HZ, true), h2 = new Bq(sr, BAND_HI_HZ, true);
        Env el = new Env(sr), eh = new Env(sr);
        double[] pre = new double[3], post = new double[3];
        double rb = 0;
        boolean high = true;
        for (int i = Math.max(0, a0 - (int) (0.080 * sr)); i < b1; i++) {
            double lo = l2.step(l1.step(x[i])), hi = h2.step(h1.step(x[i])), mid = x[i] - lo - hi;
            double rl = el.ratio(lo), rh = eh.ratio(hi);
            if (i >= r0 && Math.max(rl, rh) > rb) { rb = Math.max(rl, rh); high = rh >= rl; }
            double[] acc = i >= a0 && i < a1 ? pre : i >= s ? post : null;
            if (acc != null) { acc[0] += lo * lo; acc[1] += mid * mid; acc[2] += hi * hi; }
        }
        double rise = -99, np = Math.max(1, a1 - a0), nq = Math.max(1, b1 - s), hiRise = 0;
        for (int b = 0; b < 3; b++) {
            double d = 10 * Math.log10((post[b] / nq + 1e-12) / (pre[b] / np + 1e-12));
            rise = Math.max(rise, d);
            if (b == 2) hiRise = d;
        }
        return new double[] {rb, rise, hiRise, high ? 1 : 0};
    }

    /**
     * Shape of a band-rescued attack in 5 ms RMS blocks, {share, decay} dB. share: the rescued band's loudest block in the
     * 15 ms from the attack against the loudest block of any band (a hat masked by a pad is near the top, a pad's own air
     * or bow noise sits 20+ dB under its body). decay: the band's mean 40..80 ms after against that block (a hit falls
     * back, a swell keeps going).
     */
    static double[] shape(float[] x, double sr, int at, boolean high) {
        int n = x.length, h = Math.max(1, (int) (0.005 * sr)), w0 = Math.max(0, at - (int) (0.080 * sr)), e = Math.min(n, at + 16 * h);
        Bq l1 = new Bq(sr, BAND_LO_HZ, false), l2 = new Bq(sr, BAND_LO_HZ, false), h1 = new Bq(sr, BAND_HI_HZ, true), h2 = new Bq(sr, BAND_HI_HZ, true);
        double[][] blk = new double[3][16];
        for (int i = w0; i < e; i++) {
            double lo = l2.step(l1.step(x[i])), hi = h2.step(h1.step(x[i])), mid = x[i] - lo - hi;
            if (i < at) continue; // the filters run in from 80 ms before
            int k = (i - at) / h;
            blk[0][k] += lo * lo; blk[1][k] += mid * mid; blk[2][k] += hi * hi;
        }
        double[] o = blk[high ? 2 : 0];
        double own = 0, all = 0, after = 0;
        for (int k = 0; k < 3; k++) { own = Math.max(own, o[k]); for (double[] bb : blk) all = Math.max(all, bb[k]); }
        for (int k = 8; k < 16; k++) after += o[k] / 8;
        return new double[] {10 * Math.log10((own + 1e-20) / (all + 1e-20)), 10 * Math.log10((after + 1e-20) / (own + 1e-20))};
    }

    /**
     * Attack start on one band (high: above BAND_HI_HZ, else below BAND_LO_HZ), as the main path does on the whole band:
     * steepest 1 ms rise of an instant-attack 5 ms-release envelope in [from, to), back to 10 % of the way from the
     * minimum over the back samples before it up to the peak over the ahead samples after it.
     */
    static int bandAttack(float[] x, double sr, int from, int to, boolean high, int back, int slope, int ahead) {
        int n = x.length, w0 = Math.max(0, from - back - slope - (int) (0.080 * sr)), w1 = Math.min(n, to + ahead);
        float[] e = new float[w1 - w0];
        Bq q1 = new Bq(sr, high ? BAND_HI_HZ : BAND_LO_HZ, high), q2 = new Bq(sr, high ? BAND_HI_HZ : BAND_LO_HZ, high);
        double rel = Math.exp(-1 / (0.005 * sr)), env = 0;
        for (int i = w0; i < w1; i++) {
            double a = Math.abs(q2.step(q1.step(x[i])));
            env = a > env ? a : env * rel;
            e[i - w0] = (float) env;
        }
        int s = from;
        double best = -1;
        for (int i = Math.max(from, w0 + slope); i < Math.min(to, w1); i++) {
            double d = e[i - w0] - e[i - w0 - slope];
            if (d > best) { best = d; s = i; }
        }
        double top = 0, base = Double.MAX_VALUE;
        for (int i = s; i < Math.min(w1, s + ahead); i++) top = Math.max(top, e[i - w0]);
        int lo = Math.max(w0, s - back);
        for (int i = lo; i <= s; i++) base = Math.min(base, e[i - w0]);
        double lvl = base + 0.1 * (top - base);
        int i = s;
        while (i > lo && e[i - 1 - w0] > lvl) i--;
        return i;
    }

    /** Classic's fast (1/10 ms) and slow (7/15 ms) envelopes, streaming. */
    static final class Env {
        final double aF, rF, aS, rS;
        double fa, sl;

        Env(double sr) {
            aF = Math.exp(-1 / (sr * 0.001)); rF = Math.exp(-1 / (sr * 0.010)); aS = Math.exp(-1 / (sr * 0.007)); rS = Math.exp(-1 / (sr * 0.015));
        }

        /** Feeds one sample, returns fast / slow. */
        double ratio(double v) {
            double a = Math.abs(v);
            fa = a + (fa < a ? aF : rF) * (fa - a);
            sl = a + (sl < a ? aS : rS) * (sl - a);
            return fa / Math.max(sl, 1e-12);
        }
    }

    /** fr = fast/slow envelope ratio of x. */
    private static void envRatio(float[] x, double sr, float[] fr) {
        Env e = new Env(sr);
        for (int i = 0; i < x.length; i++) fr[i] = (float) e.ratio(x[i]);
    }

    /** Peak of |v| over the ms milliseconds from i on (15 ms is MK Slicer's velocity window). */
    static double peakAfter(float[] v, int i, double sr, double ms) {
        double m = 0;
        for (int j = Math.max(0, i), e = Math.min(v.length, i + (int) (ms / 1000 * sr)); j < e; j++) m = Math.max(m, Math.abs(v[j]));
        return m;
    }

    static double peakAfter(double[] v, int i, double sr, double ms) {
        double m = 0;
        for (int j = Math.max(0, i), e = Math.min(v.length, i + (int) (ms / 1000 * sr)); j < e; j++) m = Math.max(m, Math.abs(v[j]));
        return m;
    }

    /** 0..2 for Bitwig: sqrt of the value relative to the strongest, so its Onset Sensitivity spreads usefully. */
    static double strength(double v, double max) {
        return clamp(max > 0 ? 2 * Math.sqrt(Math.max(0, v) / max) : 2, 0.02, 2); // clamp maps NaN to 0.02
    }

    /**
     * Reduce, both algorithms: keeps the strongest r/500 of the onsets (at least one, ties kept), time order unchanged.
     * r is rounded and clamped to 1..500; with one onset or none it keeps everything.
     */
    public static boolean[] reduce(double[] strength, double r) {
        int n = strength.length;
        boolean[] keep = new boolean[n];
        Arrays.fill(keep, true);
        if (n <= 1) return keep;
        double f = Math.min(Math.max(1, Math.floor(r + 0.5)) / 500, 1);
        int k = (int) clamp(Math.ceil((1 - f) * n), 1, n);
        double[] v = strength.clone();
        Arrays.sort(v);
        for (int i = 0; i < n; i++) keep[i] = strength[i] >= v[k - 1];
        return keep;
    }


    /**
     * Log-magnitude spectral flux per frame, half-wave rectified, against the bin-wise max of the previous MEM_S
     * seconds of frames (+-1 bin), so partials whose leakage wobbles from hop to hop (low notes, vibrato, beating chord
     * tones) don't read as onsets. Frame f's window starts at offset + f*hop; outside the signal is silence. Mean over
     * the bins in [lowHz, highHz].
     */
    private static double[] flux(float[] x, double sr, int N, int hop, int offset, int frames, double lowHz, double highHz, double memS) {
        int n = x.length;
        if (highHz <= lowHz) return new double[frames];
        int kLo = Math.max(1, (int) Math.floor(lowHz * N / sr)), kHi = Math.min(N / 2, (int) Math.ceil(highHz * N / sr));
        if (kHi <= kLo) kHi = Math.min(N / 2, kLo + 1);
        if (kHi <= kLo) kLo = kHi - 1;
        double[] win = new double[N];
        for (int i = 0; i < N; i++) win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / N);
        Fft fft = new Fft(N);
        double[] re = new double[N], im = new double[N], cur = new double[N / 2 + 2], out = new double[frames];
        double[][] past = new double[Math.max(1, (int) Math.round(memS * sr / hop))][N / 2 + 2];
        double binNorm = 1000.0 / N;
        // two real frames per complex FFT: frame f in re, frame f+1 in im, split by conjugate symmetry
        for (int f = 0; f < frames; f += 2) {
            int o = offset + f * hop, o2 = o + hop;
            for (int i = 0; i < N; i++) {
                re[i] = (o + i >= 0 && o + i < n ? x[o + i] : 0) * win[i];
                im[i] = (f + 1 < frames && o2 + i >= 0 && o2 + i < n ? x[o2 + i] : 0) * win[i];
            }
            fft.transform(re, im);
            for (int pass = 0; pass < 2 && f + pass < frames; pass++) {
                double fl = 0;
                for (int k = kLo; k <= kHi; k++) {
                    int j = (N - k) & (N - 1);
                    double ar, ai;
                    if (pass == 0) { ar = (re[k] + re[j]) * 0.5; ai = (im[k] - im[j]) * 0.5; }
                    else { ar = (im[k] + im[j]) * 0.5; ai = (re[j] - re[k]) * 0.5; }
                    cur[k] = fastLn(1 + binNorm * Math.sqrt(ar * ar + ai * ai));
                }
                for (int k = kLo; k <= kHi; k++) {
                    double r = 0;
                    for (double[] q : past) r = Math.max(r, q[k]);
                    double dd = cur[k] - r;
                    if (dd > 0) fl += dd;
                }
                double[] t = past[past.length - 1]; // the oldest becomes the newest: this frame spread over +-1 bin
                System.arraycopy(past, 0, past, 1, past.length - 1);
                past[0] = t;
                for (int k = kLo; k <= kHi; k++) t[k] = Math.max(cur[k], Math.max(cur[k - 1], cur[k + 1]) - (N == LO_N ? MARGIN : 0));
                out[f + pass] = fl / (kHi - kLo + 1);
            }
        }
        return out;
    }

    /** Means of d samples, then a 4th-order low pass at 0.35 of the new rate. */
    private static float[] decimate(float[] x, double sr, int d) {
        float[] out = new float[(x.length + d - 1) / d];
        for (int i = 0; i < x.length; i++) out[i / d] += x[i] / d;
        biquad(out, sr / d, 0.35 * sr / d, false);
        biquad(out, sr / d, 0.35 * sr / d, false);
        return out;
    }

    private static double[] adaptive(double[] odf, int w, double lambda, double floor) {
        int m = odf.length;
        double[] thr = new double[m], buf = new double[2 * w + 1], pre = new double[m + 1];
        for (int i = 0; i < m; i++) pre[i + 1] = pre[i] + odf[i];
        // shortcut: median by sorting each window (O(m w log w)); fine for w ~ 20, upgrade to a sliding median if w grows
        for (int i = 0; i < m; i++) {
            int a = Math.max(0, i - w), b = Math.min(m - 1, i + w), len = b - a + 1;
            System.arraycopy(odf, a, buf, 0, len);
            Arrays.sort(buf, 0, len);
            thr[i] = buf[len / 2] + lambda * (pre[b + 1] - pre[a]) / len + floor;
        }
        return thr;
    }

    /** ln(x) for x >= 1, about 1e-4 relative error: exponent plus a polynomial on the mantissa. */
    static double fastLn(double x) {
        long bits = Double.doubleToRawLongBits(x);
        int ex = (int) ((bits >>> 52) & 0x7ff) - 1023;
        double m = Double.longBitsToDouble((bits & 0x000fffffffffffffL) | 0x3ff0000000000000L); // 1..2
        double t = (m - 1) / (m + 1), t2 = t * t;
        return ex * 0.6931471805599453 + 2 * t * (1 + t2 * (1 / 3.0 + t2 * (0.2 + t2 / 7.0)));
    }

    /** Divides by the largest value, but never by less than floor, so near-silent leakage isn't blown up to 1. */
    private static void normalize(double[] v, double floor) {
        double max = floor;
        for (double d : v) max = Math.max(max, d);
        for (int i = 0; i < v.length; i++) v[i] /= max;
    }

    /** Mean of the channels; their difference when they mostly cancel (L = -R). Non-finite samples count as 0. */
    static float[] mono(float[][] ch, int n) {
        float[] x = new float[n];
        if (ch.length >= 2) {
            double mid = 0, side = 0;
            for (int i = 0; i < n; i++) {
                double l = fin(ch[0][i]), r = fin(ch[1][i]);
                mid += (l + r) * (l + r);
                side += (l - r) * (l - r);
            }
            if (side > 4 * mid) {
                for (int i = 0; i < n; i++) x[i] = (fin(ch[0][i]) - fin(ch[1][i])) / 2;
                return x;
            }
        }
        for (float[] c : ch) for (int i = 0; i < n; i++) x[i] += fin(c[i]) / ch.length;
        return x;
    }

    /** The power of two nearest to v (at least 256). */
    static int pow2(double v) {
        return 1 << Math.max(8, (int) Math.round(Math.log(v) / Math.log(2)));
    }

    static float fin(float v) {
        return Float.isFinite(v) ? v : 0;
    }

    /** Also maps NaN to lo. */
    static double clamp(double v, double lo, double hi) {
        return v >= lo ? (v <= hi ? v : hi) : lo;
    }

    /** RBJ Butterworth (Q = 1/sqrt2) high or low pass, in place. */
    private static void biquad(float[] x, double sr, double fc, boolean high) {
        Bq q = new Bq(sr, fc, high);
        for (int i = 0; i < x.length; i++) x[i] = (float) q.step(x[i]);
    }

    /** One RBJ Butterworth section, streaming. */
    static final class Bq {
        final double b0, b1, b2, a1, a2;
        double x1, x2, y1, y2;

        Bq(double sr, double fc, boolean high) {
            double w0 = 2 * Math.PI * fc / sr, cs = Math.cos(w0), al = Math.sin(w0) / (2 * Math.sqrt(0.5)), a0 = 1 + al;
            b0 = (high ? (1 + cs) / 2 : (1 - cs) / 2) / a0; b1 = (high ? -(1 + cs) : 1 - cs) / a0; b2 = b0;
            a1 = -2 * cs / a0; a2 = (1 - al) / a0;
        }

        double step(double in) {
            double y = b0 * in + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = in; y2 = y1; y1 = y;
            return y;
        }
    }

    /** Iterative radix-2 complex FFT with precomputed twiddles. */
    static final class Fft {
        final int n;
        final int[] rev;
        final double[] cos, sin;

        Fft(int n) {
            this.n = n;
            rev = new int[n];
            int bits = Integer.numberOfTrailingZeros(n);
            for (int i = 0; i < n; i++) rev[i] = Integer.reverse(i) >>> (32 - bits);
            cos = new double[n / 2];
            sin = new double[n / 2];
            for (int i = 0; i < n / 2; i++) { cos[i] = Math.cos(2 * Math.PI * i / n); sin[i] = -Math.sin(2 * Math.PI * i / n); }
        }

        void transform(double[] re, double[] im) {
            for (int i = 0; i < n; i++) {
                int j = rev[i];
                if (j > i) { double t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
            }
            for (int size = 2; size <= n; size <<= 1) {
                int half = size >> 1, step = n / size;
                for (int s = 0; s < n; s += size) {
                    for (int k = 0, t = 0; k < half; k++, t += step) {
                        int a = s + k, b = a + half;
                        double wr = cos[t], wi = sin[t];
                        double xr = re[b] * wr - im[b] * wi, xi = re[b] * wi + im[b] * wr;
                        re[b] = re[a] - xr; im[b] = im[a] - xi;
                        re[a] += xr; im[a] += xi;
                    }
                }
            }
        }
    }
}
