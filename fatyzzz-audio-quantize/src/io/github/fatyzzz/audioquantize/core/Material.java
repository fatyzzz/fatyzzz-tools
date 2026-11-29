package io.github.fatyzzz.audioquantize.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Auto warp mode for a RAW event, from its decoded audio (mono, any rate): is the material percussive or chopped
 * (drum loops at any tempo, percussion, one-shots, vocal chops, stabs: Beats+) or sustained (sung phrases, pads,
 * strings, held synths: Elastique Pro)? How fast hits come doesn't matter. No Bitwig types.
 *
 * <p>Features, on a 5 ms grid with a 20 ms RMS window; a hit is the envelope rising 6 dB within 30 ms, above -26 dB
 * of its peak, 50 ms after the previous one (as fatyzzz-slice's Tail):
 * <ul>
 *   <li>decay: how far each hit falls (dB) before the next one or within 200 ms, on the first difference (weighs the
 *       top end, so a kick's ringing body doesn't hide the hats), the 25th percentile over hits. Drums and chops fall
 *       away, a sung or held note doesn't;
 *   <li>gaps: share of the active part (first to last frame within 30 dB of the peak) in short silences, runs up to
 *       0.5 s more than 30 dB down: the room between chops and dry hits (not the pauses between sung phrases);
 *   <li>punch: how far the loudest 5 % of the first-difference frames stand above the median one (dB): spectral flux
 *       at onsets against between them;
 *   <li>fast: share of hits whose attack (1 ms RMS, 10 % to 90 % of the hit's peak) takes under 8 ms; a hit at the
 *       file's very start counts as slow (a loop cut in at full level isn't an attack);
 *   <li>ln of the duration (s): a one-shot is short;
 *   <li>tonal (rule only): median over frames of the best normalized autocorrelation at 60..400 Hz. Sung notes and
 *       pads are pitched (0.7..0.9), breaks are noise and hits (about 0.4).
 * </ul>
 *
 * Score: a fixed logistic model on all but tonal, fitted on the tune half of the labelled set (test/auto_eval: drum
 * loops, breaks, one-shots, vocal chops, sung vocals, pads, from test-audio and the sample drive). The threshold (1.0
 * on the fitted logit, folded into B0) is the lowest that keeps every sustained group on the tune half at least as
 * right as the previous model. Percussive at score 0 or more, or dense: breaks with no room between hits (low decay,
 * no gaps) score low, so 4+ hits a second with 30 %+ fast attacks and little pitch is Beats+ whatever the score.
 * Tried and dropped (no gain on held-out): tonal and zero-crossing rate as score features, the plain hit rate.
 */
public final class Material {
    private Material() {}

    static final double HOP = 0.005;

    /** dur s, hit count (full band), decay dB, gaps share, punch dB, fast share, tonal (0..1). */
    public record Features(double dur, int hits, double decay, double gaps, double punch, double fast, double tonal) {}

    // test/auto_eval/fit.py with its defaults prints these exactly (and checks them)
    static final double B0 = 0.00988, W_DECAY = 0.134, W_GAPS = 10.5, W_PUNCH = 0.0368, W_LOGDUR = -1.5, W_FAST = 3.6;
    static final double DENSE_RATE = 4, DENSE_FAST = 0.3, DENSE_TONAL = 0.5;

    public static double score(Features f) {
        return B0 + W_DECAY * f.decay + W_GAPS * f.gaps + W_PUNCH * f.punch + W_FAST * f.fast + W_LOGDUR * Math.log(f.dur);
    }

    /** Beats+ (true) or Elastique Pro (false). Silent or under 40 ms: a click, percussive. */
    public static boolean percussive(float[] mono, int sr) {
        Features f = features(mono, sr);
        return f == null || percussive(f);
    }

    public static boolean percussive(Features f) {
        return score(f) >= 0 || f.hits / f.dur >= DENSE_RATE && f.fast >= DENSE_FAST && f.tonal < DENSE_TONAL;
    }

    /**
     * The samples from second from to second to, or mono itself when that range is unusable or covers 95 % of the
     * file or more (a looped event plays past the end: clamped).
     */
    public static float[] part(float[] mono, int sr, double from, double to) {
        long a = Math.max(0, Math.round(from * sr)), b = Math.min(mono.length, Math.round(to * sr));
        if (!(from == from && to == to) || b - a < 0.04 * sr || b - a >= 0.95 * mono.length) return mono;
        return Arrays.copyOfRange(mono, (int) a, (int) b);
    }

    /** The features; null for a silent file or one under 40 ms. */
    public static Features features(float[] mono, int sr) {
        int hop = Math.max(1, (int) Math.round(HOP * sr)), n = mono.length / hop;
        if (n < 8) return null;
        double[] e = new double[n], d = new double[n];
        for (int i = 0; i < n; i++) {
            for (int j = i * hop; j < (i + 1) * hop; j++) {
                double dx = j > 0 ? mono[j] - mono[j - 1] : 0;
                e[i] += mono[j] * mono[j];
                d[i] += dx * dx;
            }
        }
        double[] env = smooth(e, hop), denv = smooth(d, hop);
        double peak = max(env);
        if (peak < 1e-4) return null;
        List<Integer> on = hits(env, peak);

        int first = 0, last = n - 1;
        while (env[first] < 0.03 * peak) first++;
        while (env[last] < 0.03 * peak) last--;
        int quiet = 0, run = 0;
        for (int i = first; i <= last + 1; i++) {
            if (i <= last && env[i] < 0.03 * peak) { run++; continue; }
            if (run <= 100) quiet += run;
            run = 0;
        }
        return new Features(mono.length / (double) sr, on.size(), decay(denv, hits(denv, max(denv))), quiet / (double) (last - first + 1), punch(d),
                fast(mono, sr, on), tonal(mono, sr, env, peak));
    }

    /** Median over frames within 30 dB of the peak (40 ms, every 20 ms, at a quarter of the rate) of the best normalized autocorrelation at 60..400 Hz. */
    static double tonal(float[] mono, int sr, double[] env, double peak) {
        int q = 4, r = sr / q, n = mono.length / q;
        double[] x = new double[n];
        for (int i = 0; i < n; i++) for (int j = 0; j < q; j++) x[i] += mono[i * q + j];
        int len = (int) (0.04 * r), step = (int) (0.02 * r), lo = r / 400, hi = r / 60;
        List<Double> v = new ArrayList<>();
        for (int a = 0; a + len + hi < n; a += step) {
            int f = (int) ((a * q + len * q / 2) / (HOP * sr));
            if (f >= env.length || env[f] < 0.03 * peak) continue;
            double best = 0;
            for (int lag = lo; lag <= hi; lag++) {
                double xy = 0, xx = 0, yy = 0;
                for (int i = a; i < a + len; i++) { xy += x[i] * x[i + lag]; xx += x[i] * x[i]; yy += x[i + lag] * x[i + lag]; }
                if (xx > 0 && yy > 0) best = Math.max(best, xy / Math.sqrt(xx * yy));
            }
            v.add(best);
        }
        if (v.isEmpty()) return 0;
        v.sort(null);
        return v.get(v.size() / 2);
    }

    /** 20 ms RMS (4 frames) of per-frame energies. */
    static double[] smooth(double[] e, int hop) {
        int n = e.length;
        double[] env = new double[n];
        for (int i = 0; i < n; i++) {
            double s = 0;
            int c = 0;
            for (int j = Math.max(0, i - 2); j <= Math.min(n - 1, i + 1); j++, c++) s += e[j];
            env[i] = Math.sqrt(s / c / hop);
        }
        return env;
    }

    static double max(double[] v) {
        double m = 0;
        for (double x : v) m = Math.max(m, x);
        return m;
    }

    /** Hit frames (fatyzzz-slice Tail.hits): 6 dB over the low of the 30 ms before, above 5 % of the peak, 50 ms apart. */
    static List<Integer> hits(double[] env, double peak) {
        List<Integer> on = new ArrayList<>();
        for (int i = 0; i < env.length; i++) {
            if (env[i] < 0.05 * peak) continue;
            double min = Double.MAX_VALUE;
            for (int j = Math.max(0, i - 6); j < i; j++) min = Math.min(min, env[j]);
            boolean first = on.isEmpty(), rise = i == 0 || env[i] > 2 * min;
            if ((first || rise) && (first || i - on.get(on.size() - 1) >= 10)) on.add(i);
        }
        return on;
    }

    /** 25th percentile over hits of the drop (dB, at most 40) from the hit's 30 ms peak to the low before the next hit or 200 ms on. */
    static double decay(double[] env, List<Integer> on) {
        int n = env.length, m = on.size();
        if (m == 0) return 0;
        double[] drop = new double[m];
        for (int k = 0; k < m; k++) {
            int h = on.get(k), pk = h;
            for (int i = h; i < Math.min(n, h + 6); i++) if (env[i] > env[pk]) pk = i;
            int end = Math.min(n, Math.min(h + 40, k + 1 < m ? on.get(k + 1) : n));
            double min = env[pk];
            for (int i = pk + 1; i < end; i++) min = Math.min(min, env[i]);
            drop[k] = Math.min(40, 20 * Math.log10(env[pk] / Math.max(min, env[pk] * 0.01)));
        }
        Arrays.sort(drop);
        return drop[m / 4];
    }

    /** How far the loudest 5 % of first-difference frames stand above the median one (dB), frames within 50 dB of the top. */
    static double punch(double[] d) {
        double floor = max(d) * 1e-5;
        double[] act = Arrays.stream(d).filter(v -> v > floor).sorted().toArray();
        if (act.length < 4) return 0;
        return 10 * Math.log10(act[(int) Math.round(0.95 * (act.length - 1))] / act[(act.length - 1) / 2]);
    }

    /**
     * Share of hits with an attack under 8 ms: on a 1 ms RMS envelope from 20 ms before the hit to 60 ms after, from
     * the start of the run above 10 % of the peak to the first frame at 90 %.
     */
    static double fast(float[] mono, int sr, List<Integer> on) {
        if (on.isEmpty()) return 0;
        int w = Math.max(1, sr / 1000), fast = 0;
        for (int h : on) {
            int c = (int) Math.round(h * HOP * 1000) - 20, n = 80;
            if (c < 0) continue; // a hit at the file's start: a loop cut in at full level isn't an attack
            double[] f = new double[n];
            double top = 0;
            int pk = 0;
            for (int i = 0; i < n; i++) {
                int a = (c + i) * w;
                if (a + w > mono.length) break;
                for (int j = a; j < a + w; j++) f[i] += mono[j] * mono[j];
                f[i] = Math.sqrt(f[i] / w);
                if (f[i] > top) { top = f[i]; pk = i; }
            }
            int lo = pk;
            while (lo > 0 && f[lo - 1] >= 0.1 * top) lo--;
            int hi = lo;
            while (hi < pk && f[hi] < 0.9 * top) hi++;
            if (hi - lo < 8) fast++;
        }
        return fast / (double) on.size();
    }
}
