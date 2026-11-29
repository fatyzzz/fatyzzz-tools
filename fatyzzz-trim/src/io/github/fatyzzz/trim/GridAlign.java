package io.github.fatyzzz.trim;

import io.github.fatyzzz.transients.core.Detector;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Align to kick grid": a whole-track delay X (double-encoded MP3, export latency) moves every transient by the same
 * X, so the onsets of a song sit X late on the 1/16 grid that starts at the event start. Tempo is fitted to the onsets
 * (to ~0.001 BPM, so offsets don't drift), each onset's offset from its nearest 1/16 line is taken (on-beat and 8th
 * positions only: swung 16ths are late by the swing), and the strength-weighted histogram's peak is X, its share of
 * onsets within 1 ms the confidence. Kicks alone must give the same X, with a run of consecutive kicks on it. Plain
 * Java, no Bitwig names.
 */
final class GridAlign {
    private GridAlign() {}

    /** Accepted shifts (from 2 ms: originals sit up to ~2 ms late from detector latency), agreement within, analysed length, shortest file. */
    static final double MIN_MS = 2, MAX_MS = 30, TOL_MS = 1, READ_S = 120, MIN_S = 30;
    /** Shares of onsets (strength-weighted) and of kicks within TOL of X; fewest kicks there; run of kicks on X. */
    static final double SHARE = 0.6, KICK_SHARE = 0.6;
    static final int MIN_KICKS = 16, RUN = 8, RUN_BEATS = 16;

    /**
     * bpm: fitted tempo; x: dominant offset (s, onsets late on the grid); share: weighted share of on-beat/8th onsets
     * within TOL of x; kickX, kickShare, kicksOn: the same for kicks alone (kicksOn: count within TOL); run: longest
     * run of consecutive kicks within TOL of x, runBeats its length in beats; swing: the odd-16th peak (s). shift:
     * what to apply (s), 0 when not; why: the reason.
     */
    record Result(double bpm, double x, double share, int onsets, double kickX, double kickShare, int kicksOn, int run,
                  double runBeats, double swing, double shift, String why) {
        String log() {
            return String.format(java.util.Locale.ROOT, "grid %.3f BPM, X %+.2f ms (%.0f%% of %d onsets), kicks %+.2f ms (%.0f%%, %d, run %d over %.0f beats)%s: %s",
                    bpm, x * 1000, share * 100, onsets, kickX * 1000, kickShare * 100, kicksOn, run, runBeats,
                    Double.isNaN(swing) ? "" : String.format(java.util.Locale.ROOT, ", swing %+.1f ms", swing * 1000), why);
        }
    }

    private static final Pattern NAME_BPM = Pattern.compile("(?i)(?<![0-9.])(\\d{2,3}(?:\\.\\d+)?)\\s*[-_ ]?bpm");

    /** A tempo in the file name ("Song 128bpm.wav", "128 BPM"), or NaN. */
    static double nameBpm(String name) {
        Matcher m = NAME_BPM.matcher(name);
        double v = m.find() ? Double.parseDouble(m.group(1)) : Double.NaN;
        return v >= 60 && v <= 200 ? v : Double.NaN;
    }

    /** Onsets of audio: all transients (full band) and kicks (below 150 Hz), from fatyzzz-transients' detector. */
    static Result measure(float[][] ch, int sr, double originSec, double bpmHint) {
        int n = ch.length == 0 ? 0 : ch[0].length;
        if (n < MIN_S * sr) return none("shorter than " + (int) MIN_S + " s");
        Detector.Params all = new Detector.Params();
        all.lowCut = 20;
        Detector.Params low = new Detector.Params();
        low.lowCut = 20;
        low.highCut = 150;
        List<Detector.Onset> a = Detector.detect(ch, sr, all), k = Detector.detect(ch, sr, low);
        // a kick is a full-band onset with a low-band one just after: the low band's own attack time lags (filter smear)
        List<Detector.Onset> kicks = new java.util.ArrayList<>();
        int j = 0;
        for (Detector.Onset o : a) {
            while (j < k.size() && k.get(j).time() < o.time() - 0.003) j++;
            if (j < k.size() && k.get(j).time() <= o.time() + 0.025) kicks.add(o);
        }
        return analyse(times(a), weights(a), times(kicks), weights(kicks), originSec, bpmHint);
    }

    /** The offset logic on onset lists (seconds, strengths); kicks also fix the tempo. */
    static Result analyse(double[] t, double[] w, double[] kt, double[] kw, double origin, double bpmHint) {
        if (kt.length < MIN_KICKS) return none("only " + kt.length + " kicks");
        double P = period(kt, kw, t, w, bpmHint);
        if (Double.isNaN(P)) return none("no tempo");
        double[] on = peak(t, w, origin, P, 0), kick = peak(kt, kw, origin, P, 0), sw = peak(t, w, origin, P, 1);
        double x = on[0];
        int[] run = run(kt, origin, P, x);
        double swing = sw[1] > 0.3 && Math.abs(sw[0] - x) > 0.003 ? sw[0] : Double.NaN;
        String why;
        double ms = x * 1000;
        if (ms < MIN_MS || ms > MAX_MS) why = "on the grid or a musical offset, left alone";
        else if (on[1] < SHARE) why = "onsets don't agree enough";
        else if (Math.abs(kick[0] - x) > TOL_MS / 1000 || kick[1] < KICK_SHARE || kick[2] < MIN_KICKS) why = "kicks don't confirm it";
        else if (run[0] < RUN || run[1] < RUN_BEATS) why = "no long run of kicks on it";
        else why = "shifted";
        return new Result(60 / P, x, on[1], (int) on[3], kick[0], kick[1], (int) kick[2], run[0], run[1], swing,
                why.equals("shifted") ? x : 0, why);
    }

    private static Result none(String why) {
        return new Result(Double.NaN, 0, 0, 0, 0, 0, 0, 0, 0, Double.NaN, 0, why);
    }

    /**
     * Beat period (s): coarse by the circular resultant of all onsets and kicks over 70..180 BPM (the slowest tempo near
     * the best, as hits on every beat score as high on half the period; around the name's tempo when given), then least squares of
     * all onsets near the 8th grid (Tukey weights, 5 ms narrowing to 1.5 ms) for the exact tempo. NaN when no grid.
     */
    static double period(double[] kt, double[] kw, double[] t, double[] w, double bpmHint) {
        double[] tt = concat(t, kt), ww = concat(w, kw);
        double T = Math.max(1, t[t.length - 1] - t[0]);
        double step = 0.25 * 120 / T; // a quarter beat of drift over the analysed part at 120 BPM
        double lo = Double.isNaN(bpmHint) ? 70 : bpmHint * 0.98, hi = Double.isNaN(bpmHint) ? 180 : bpmHint * 1.02;
        int m = (int) ((hi - lo) / step) + 1;
        double[] r = new double[m];
        double best = 0;
        for (int i = 0; i < m; i++) best = Math.max(best, r[i] = resultant(tt, ww, 60 / (lo + i * step)));
        double b0 = lo;
        for (int i = 0; i < m; i++) if (r[i] >= 0.85 * best) { b0 = lo + i * step; break; }
        for (int round = 0; round < 4; round++) { // refine
            double bb = b0, rb = -1;
            for (int i = 0; i <= 100; i++) {
                double b = b0 - step + 2 * step * i / 100, v = resultant(tt, ww, 60 / b);
                if (v > rb) { rb = v; bb = b; }
            }
            b0 = bb;
            step /= 25;
        }
        double P = 60 / b0, E = P / 2; // fit on 8ths: on-beat and off-beat hits, no swung 16ths
        double a = mode(tt, ww, 0, E);
        double c = 0.005;
        for (int it = 0; it < 20; it++) {
            double s0 = 0, s1 = 0, s2 = 0, y0 = 0, y1 = 0;
            for (int i = 0; i < tt.length; i++) {
                double nn = Math.round((tt[i] - a) / E), res = tt[i] - a - E * nn;
                if (Math.abs(res) >= c) continue;
                double q = 1 - (res / c) * (res / c), wt = q * q * ww[i];
                s0 += wt; s1 += wt * nn; s2 += wt * nn * nn; y0 += wt * tt[i]; y1 += wt * tt[i] * nn;
            }
            double det = s0 * s2 - s1 * s1;
            if (s0 <= 0 || det <= 0) return Double.NaN;
            a = (y0 * s2 - y1 * s1) / det;
            E = (s0 * y1 - s1 * y0) / det;
            c = Math.max(0.0015, c * 0.85);
        }
        return 2 * E;
    }

    /** |sum w e^(2 pi i t / P)| / sum w. */
    private static double resultant(double[] t, double[] w, double P) {
        double re = 0, im = 0, s = 0;
        for (int i = 0; i < t.length; i++) {
            double ph = 2 * Math.PI * t[i] / P;
            re += w[i] * Math.cos(ph); im += w[i] * Math.sin(ph); s += w[i];
        }
        return s > 0 ? Math.hypot(re, im) / s : 0;
    }

    /** The most common phase of t mod E (0.25 ms bins, weighted, +-1 ms triangle), as an offset from origin in (-E/2, E/2]. */
    private static double mode(double[] t, double[] w, double origin, double E) {
        int nb = Math.max(4, (int) (E / 0.00025));
        double[] h = new double[nb];
        for (int i = 0; i < t.length; i++) h[(int) Math.floorMod((long) Math.floor((t[i] - origin) / E * nb), nb)] += w[i];
        int best = 0;
        double bv = -1;
        for (int i = 0; i < nb; i++) {
            double v = 0;
            for (int d = -4; d <= 4; d++) v += (5 - Math.abs(d)) * h[Math.floorMod(i + d, nb)]; // triangle: centred on a cluster
            if (v > bv) { bv = v; best = i; }
        }
        return wrap((best + 0.5) / nb * E, E);
    }

    /**
     * Offsets from the nearest 1/16 line of the grid from origin, for onsets on even 16ths (parity 0: beats and 8ths)
     * or odd ones (parity 1). Returns {x, weighted share within TOL of x, count within TOL, count of onsets used}; x is the
     * weighted histogram peak (0.25 ms bins, +-1 ms triangle), refined to the weighted mean of the hits within TOL.
     */
    static double[] peak(double[] t, double[] w, double origin, double P, int parity) {
        double S = P / 4, tol = TOL_MS / 1000;
        int nb = (int) Math.round(S / 0.00025);
        double[] h = new double[nb], off = new double[t.length];
        boolean[] use = new boolean[t.length];
        double sum = 0;
        for (int i = 0; i < t.length; i++) {
            long j = Math.round((t[i] - origin) / S);
            off[i] = t[i] - origin - j * S;
            use[i] = Math.floorMod(j, 2) == parity;
            if (!use[i]) continue;
            sum += w[i];
            h[Math.floorMod((int) Math.floor((off[i] + S / 2) / S * nb), nb)] += w[i];
        }
        if (sum <= 0) return new double[] {0, 0, 0, 0};
        int best = 0;
        double bv = -1;
        for (int i = 0; i < nb; i++) {
            double v = 0;
            for (int d = -4; d <= 4; d++) v += (5 - Math.abs(d)) * h[Math.floorMod(i + d, nb)]; // triangle: centred on a cluster
            if (v > bv) { bv = v; best = i; }
        }
        double x = (best + 0.5) / nb * S - S / 2;
        for (int it = 0; it < 3; it++) { // weighted mean of the hits within TOL
            double s = 0, sw = 0;
            for (int i = 0; i < t.length; i++) if (use[i] && Math.abs(off[i] - x) <= tol) { s += w[i] * off[i]; sw += w[i]; }
            if (sw > 0) x = s / sw;
        }
        double in = 0, cnt = 0, all = 0;
        for (int i = 0; i < t.length; i++) {
            if (!use[i]) continue;
            all++;
            if (Math.abs(off[i] - x) <= tol) { in += w[i]; cnt++; }
        }
        return new double[] {x, in / sum, cnt, all};
    }

    /** Longest run of consecutive kicks within TOL of x on the 1/16 grid: {kicks, beats spanned}. */
    static int[] run(double[] kt, double origin, double P, double x) {
        double S = P / 4, tol = TOL_MS / 1000;
        int best = 0, len = 0, start = 0;
        double span = 0;
        for (int i = 0; i < kt.length; i++) {
            double o = kt[i] - origin;
            if (Math.abs(o - Math.round(o / S) * S - x) <= tol) {
                if (len++ == 0) start = i;
                if (len > best) { best = len; span = (kt[i] - kt[start]) / P; }
            } else len = 0;
        }
        return new int[] {best, (int) Math.round(span)};
    }

    static double wrap(double v, double P) {
        return v - P * Math.floor(v / P + 0.5);
    }

    private static double[] times(List<Detector.Onset> o) {
        return o.stream().mapToDouble(Detector.Onset::time).toArray();
    }

    /** Strength squared: strong hits (kicks, snares) weigh more than hats, which are often swung or humanized. */
    private static double[] weights(List<Detector.Onset> o) {
        return o.stream().mapToDouble(x -> x.strength() * x.strength()).toArray();
    }

    private static double[] concat(double[] a, double[] b) {
        double[] c = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, c, a.length, b.length);
        return c;
    }
}
