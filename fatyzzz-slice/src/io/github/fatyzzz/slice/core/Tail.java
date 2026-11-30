package io.github.fatyzzz.slice.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Auto pick of the Slice tail for a file, from its Lf view. No Bitwig types.
 *
 * <p>Features (see {@link Features}): duration, hit count (energy rising 6 dB within 30 ms on a 20 ms RMS envelope,
 * long enough that a 45 Hz sub's ripple isn't read as hits), bright hits (the same on the first difference), the
 * whole file's low-end share (below 150 Hz), and the
 * decay time T60 of the strongest hit's slice (Schroeder backward integral, slope between -5 and -25 dB).
 * Thresholds come from the folder labels of a 145-file UK drum pack (slice/test/TailPack.java):
 *
 * <ul>
 *   <li>A loop (4+ hits over 2.4 s or more, or any file of 6 s or more: a bass line can hold its notes). Every drum and
 *       bass loop of the pack is a loop by this rule (fewest: 8 hits / 3.4 s), no one-shot is (most hits: 7 in 2.0 s).
 *       Split by one question, does it have clear hits:
 *       <ul>
 *         <li>Clear hits (2 or more a second, counted on the full band or on the signal's first difference, so a stab
 *             over a held bass line counts): {@link #DRUM_LOOP} (BEATS_PLUS: Live-style Beats render of a slowed
 *             loop). Drum, stab, chord and plucked bass loops alike. Pack: every drum loop has 2.19 or more, the vocal
 *             loop 1.72, the long FX 0.18, so 2 sits in the gap.
 *         <li>No clear hits, with a low body (low-end share 25% or more: a held bass line; FX/vocals are 6% or
 *             less): PINGPONG, as for an 808, so the sub keeps its phase.
 *         <li>Anything else (pads, vocals, drones, FX sweeps): GRAIN, like Ableton's Loop Forward.
 *       </ul>
 *   <li>A one-shot with a low body (low-end share 10% or more: kicks, 808s, bass; snares, hats and claps stay under
 *       5%, the most distorted 808 is 16%) that rings (T60 0.5 s or more; low-bodied percussion rings at most 0.39 s,
 *       the shortest 808 0.74 s): PINGPONG. Back-and-forth playback joins without a jump and a low tone keeps its
 *       phase; overlapping grains of a sine beat against each other and make the sub wobble.
 *   <li>Any other one-shot that rings 1.5 s or more (FX, reverb; the longest snare, hat or perc rings 1.17 s): GRAIN.
 *   <li>Everything else, short dry hits: NONE, a tail would only add noise or a buzz.
 * </ul>
 */
public final class Tail {
    /** BEATS_PLUS: fatyzzz Slice+'s render, saved as Ping-pong + grain size Large (plays as Ping-pong without that mod). */
    public static final int NONE = 0, GRAIN = 1, PINGPONG = 2, BEATS_PLUS = 3, UNKNOWN = -1;
    public static final String[] NAMES = {"None", "Grain", "Ping-pong", "Beats+"};

    static final double HOP = 0.005;

    private Tail() {}

    /** Hit frames (HOP each) of a full-band RMS envelope with the given peak. */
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

    /** The hits as source seconds, each moved to the first sample above 10% of its 10 ms peak (the attack's start). */
    public static double[] onsets(Lf a) {
        int hop = Math.max(1, (int) Math.round(HOP * a.sr)), n = a.mono.length / hop;
        double[] env = new double[n];
        double peak = 0;
        for (int i = 0; i < n; i++) {
            double f = 0;
            for (int j = i * hop; j < (i + 1) * hop; j++) f += a.mono[j] * a.mono[j];
            peak = Math.max(peak, env[i] = Math.sqrt(f / hop));
        }
        List<Integer> on = hits(env, peak);
        double[] out = new double[on.size()];
        for (int k = 0; k < out.length; k++) {
            int i0 = Math.max(0, (on.get(k) - 1) * hop), i1 = Math.min(a.mono.length, i0 + 3 * hop);
            double m = 0;
            for (int i = i0; i < i1; i++) m = Math.max(m, Math.abs(a.mono[i]));
            int i = i0;
            while (i < i1 - 1 && Math.abs(a.mono[i]) < 0.1 * m) i++;
            out[k] = i / (double) a.sr;
        }
        return out;
    }

    static final double LOOP_HITS = 4, LOOP_SEC = 2.4, LONG_SEC = 6, LOW_SHARE = 0.10, LOW_T60 = 0.5, HIGH_T60 = 1.5;
    static final double SHORT_LOOP_HITS = 8, SHORT_LOOP_SEC = 1.5; // a one-bar drum loop or fill
    static final double SHORT_VOX_SEC = 1.3; // a bar at 180 BPM; vocal one-shots run to 1.25 s
    static final double BASS_SHARE = 0.25, HIT_RATE = 2.0, PUNCH = 10, SPARSE_RATE = 0.5, SPARSE_PUNCH = 14, LOW_RISE = 12;
    static final double LOW_HELD = 0.5, NOTE_HELD = 0.6, LONG_SHOT = 1.0;
    static final double ONE_NOTE = 0.7, SOFT_VOICED = 0.6, SOFT_PUNCH = 8;
    static final double GROOVE_RATE = 3.5, GROOVE_PUNCH = 6.5, GROOVE_VOICED = 0.2, GROOVE_MID_HARM = 0.42;
    /** The tail for a loop with clear hits: change this one constant to give them NONE, GRAIN or PINGPONG instead. */
    public static final int DRUM_LOOP = BEATS_PLUS;

    /**
     * What the pick looks at: seconds, hits (20 ms RMS), low-end energy share, T60 of the strongest hit's slice (s),
     * bright hits (the same on the signal's first difference, which weighs the top end: a stab's attack over a held
     * bass line that keeps the full-band level flat).
     */
    public record Features(double dur, int hits, double lowShare, double t60, int brightHits, double punch, double held, double rise, double voiced, double mode, double midHarm,
                           int syllables, double endDb) {
        public boolean loop() {
            return hits >= LOOP_HITS && dur >= LOOP_SEC || dur >= LONG_SEC || hits >= SHORT_LOOP_HITS && dur >= SHORT_LOOP_SEC;
        }

        /**
         * Clear hits: HIT_RATE or more a second (full-band or bright) that stand out (punch PUNCH dB), or sparse hits
         * (SPARSE_RATE a second: a snare-only stem at 100 BPM) standing out by SPARSE_PUNCH dB. A booming kick loop
         * rings into the next hit (low punch); with a low body, hits rising LOW_RISE dB out of that ring count too.
         */
        /** Dense soft hits with no pitch, even in the formant band: brushes, shakers, a lo-fi or filtered drum loop. */
        public boolean noisyGroove() {
            return Math.max(hits, brightHits) / dur >= GROOVE_RATE && punch >= GROOVE_PUNCH && voiced < GROOVE_VOICED && midHarm < GROOVE_MID_HARM;
        }

        /**
         * A short loop Tail's loop() misses (a 1 or 2 bar vocal or melodic phrase, under 6 s, too few hits): 1.3 s or
         * more, voiced (40% of frames or more), little low end, held (sounding 40% of its length), two or more
         * syllables or hits, and still sounding at its end (last 150 ms within 25 dB of the top), unlike a hit
         * decaying away. Stretch only (Tail keeps its pick). On the corpus: 112 of the 231 short vocal loop cuts that
         * were one-shots, no vocal or fx one-shot, 0 of 684 drum one-shots (still 0 with every threshold loosened by about 10%).
         */
        public boolean shortLoop() {
            return !loop() && dur >= SHORT_VOX_SEC && voiced >= 0.4 && lowShare < 0.3 && held >= 0.4 * dur
                    && Math.max(syllables, Math.max(hits, brightHits)) >= 2 && endDb >= -25;
        }

        /** A loop Tail Auto gives DRUM_LOOP and Stretch Auto calls DRUMS (one rule for both). */
        public boolean drumLoop() {
            return loop() && (clearHits() || noisyGroove());
        }

        /**
         * A drum loop by its hits that is played notes: plucked bass, stabs, piano, guitar. Tail keeps DRUM_LOOP for these
         * (Beats+ suits any loop with clear hits); Stretch sends them to MELODIC (Elastique Pro), as Slice would chop
         * the notes. A fixed logistic score over the features: pitched (voiced, varying pitch) and held notes against
         * punch, rate, low body and steep rises; fitted on the tune half of the corpus's drum-loop picks
         * (held-out half: 155 of 224 melodic loops back, 43 of 591 drum loops lost).
         */
        public boolean pitched() {
            double rate = Math.max(hits, brightHits) / dur;
            return 0.39 - 0.123 * punch + 4.36 * voiced + 0.34 * mode - 1.35 * midHarm - 1.92 * lowShare + 2.41 * held / dur
                    - 0.305 * Math.log(1 + rise) - 1.05 * Math.log(Math.max(rate, 1e-3)) + 2.86 * voiced * (1 - mode) > 0;
        }

        public boolean clearHits() {
            double rate = Math.max(hits, brightHits) / dur;
            return rate >= HIT_RATE && (punch >= PUNCH || lowShare >= BASS_SHARE && rise >= LOW_RISE)
                    || rate >= SPARSE_RATE && punch >= SPARSE_PUNCH;
        }
    }

    /** The features; null for a silent or too short file. */
    public static Features features(Lf a) {
        int hop = Math.max(1, (int) Math.round(HOP * a.sr)), n = a.mono.length / hop;
        if (n < 8) return null;
        double[] e = new double[n], env = new double[n], d = new double[n], denv = new double[n];
        double all = 0, low = 0, peak = 0, dpeak = 0;
        for (int i = 0; i < n; i++) {
            for (int j = i * hop; j < (i + 1) * hop; j++) {
                double x = a.mono[j], dx = j > 0 ? x - a.mono[j - 1] : 0;
                e[i] += x * x;
                d[i] += dx * dx;
                low += a.lf[j] * a.lf[j];
            }
            all += e[i];
        }
        int pk = 0;
        for (int i = 0; i < n; i++) { // 20 ms RMS: one period of a 50 Hz sub, so its ripple doesn't look like hits
            double s = 0, ds = 0;
            int c = 0;
            for (int j = Math.max(0, i - 2); j <= Math.min(n - 1, i + 1); j++, c++) { s += e[j]; ds += d[j]; }
            env[i] = Math.sqrt(s / c / hop);
            dpeak = Math.max(dpeak, denv[i] = Math.sqrt(ds / c / hop));
            if (env[i] > peak) { peak = env[i]; pk = i; }
        }
        if (peak < 1e-4) return null;
        List<Integer> on = hits(env, peak);
        // the strongest hit's slice: to the next hit of at least half its level (-6 dB) 100 ms or more on (closer
        // re-rises are the same sound: a layered kick's body after its click, an 808's distortion). Measured both from
        // the peak and from the hit holding it, the longer wins: in a sustained pad the top frame can sit anywhere,
        // late in the slice; a gated 808 decays from its peak after a held body.
        int hit = 0;
        for (int h : on) if (h <= pk) hit = h;
        int end = n;
        for (int h : on) if (h >= pk + 20 && level(env, h) >= 0.5 * peak) { end = h; break; }
        double t60 = Math.max(t60(e, pk, end), t60(e, hit, end));
        double[] tn = tonal(a.mono, a.sr, false), tm = tonal(a.mono, a.sr, true);
        return new Features(a.mono.length / (double) a.sr, on.size(), low / all, t60, hits(denv, dpeak).size(), Math.max(punch(d), punch(e)), held(env, peak), rise(env, on),
                tn[1], tn[2], tm[0], syllables(env, peak), endDb(env, peak));
    }

    /**
     * Syllables: peaks of the envelope smoothed over 60 ms that rise 6 dB out of the dip before them and fall 6 dB after
     * (the last one may hold to the end), within 20 dB of the top. A sung syllable rises too softly for hits.
     */
    static int syllables(double[] env, double peak) {
        int c = 0;
        double lo = Double.MAX_VALUE, hi = 0;
        boolean up = false;
        for (int i = 0; i < env.length; i++) {
            double v = 0;
            int k = 0;
            for (int j = Math.max(0, i - 6); j <= Math.min(env.length - 1, i + 6); j++, k++) v += env[j];
            v /= k;
            if (!up) {
                lo = Math.min(lo, v);
                if (v >= 2 * lo && v >= 0.1 * peak) { up = true; hi = v; }
            } else {
                hi = Math.max(hi, v);
                if (v <= hi / 2) { c++; up = false; lo = v; }
            }
        }
        return up ? c + 1 : c;
    }

    /** The level of the last 150 ms before the final 20 ms (a short fade), over the top (dB): a loop cut at its bar line still sounds there. */
    static double endDb(double[] env, double peak) {
        int to = Math.max(1, env.length - 4), from = Math.max(0, to - 30);
        double s = 0;
        for (int i = from; i < to; i++) s += env[i] * env[i];
        return 10 * Math.log10(s / (to - from) / (peak * peak) + 1e-12);
    }

    /**
     * Punch: how far the loud 5% of the first-difference frames stand above the median one (dB), over frames within 50 dB
     * of the top. Drum hits stand out of the gaps between them; pads, vocals and held notes stay near their median.
     */
    static double punch(double[] d) {
        double top = 0;
        for (double v : d) top = Math.max(top, v);
        double floor = top * 1e-5;
        double[] act = java.util.Arrays.stream(d).filter(v -> v > floor).sorted().toArray();
        if (act.length < 4) return 0;
        return 10 * Math.log10(act[(int) Math.round(0.95 * (act.length - 1))] / act[(act.length - 1) / 2]);
    }

    /** Held: seconds the 20 ms envelope stays within 20 dB of its peak (a sung or played note holds, a drum hit decays). */
    static double held(double[] env, double peak) {
        int c = 0;
        for (double v : env) if (v >= 0.1 * peak) c++;
        return c * HOP;
    }

    /** Rise: the median hit's level over the envelope's low in the 30 ms before it (dB). */
    static double rise(double[] env, List<Integer> on) {
        double[] r = new double[on.size()];
        for (int k = 0; k < r.length; k++) {
            int h = on.get(k);
            double min = Double.MAX_VALUE;
            for (int j = Math.max(0, h - 6); j < h; j++) min = Math.min(min, env[j]);
            r[k] = min == Double.MAX_VALUE ? 60 : 20 * Math.log10(level(env, h) / Math.max(min, level(env, h) * 1e-3));
        }
        java.util.Arrays.sort(r);
        return r.length == 0 ? 0 : r[r.length / 2];
    }

    static final double TONAL_SEC = 30, VOICED = 0.6;

    /**
     * Pitch view of the first TONAL_SEC: the signal averaged down to about 11 kHz, 46 ms frames every 23 ms, each
     * frame's normalised autocorrelation peak over 60 Hz .. 1 kHz (1 = a steady periodic tone, near 0 = noise, a
     * drum hit); mid: the formant band only (about 300 Hz high-pass, pitch 150 Hz .. 1 kHz). Returns {mean peak over
     * frames within 30 dB of the loudest, share of those frames voiced (peak VOICED or more), share of the voiced
     * frames within a semitone of the most common pitch (1 = one note all along: an 808, a kick)}.
     */
    static double[] tonal(float[] mono, int sr, boolean mid) {
        int k = Math.max(1, (int) Math.round(sr / 11025.0)), r = sr / k;
        int n = (int) Math.min(mono.length / k, (long) (TONAL_SEC * r));
        float[] x = new float[n];
        for (int i = 0; i < n; i++) {
            double v = 0;
            for (int j = 0; j < k; j++) v += mono[i * k + j];
            x[i] = (float) (v / k);
        }
        if (mid) { // minus a 2.7 ms moving average: roughly a 300 Hz high-pass, the formant band without the kick and bass
            int w = Math.max(2, r * 27 / 10000);
            double acc = 0;
            float[] y = new float[n];
            for (int i = 0; i < n; i++) {
                acc += x[i] - (i >= w ? x[i - w] : 0);
                y[i] = (float) (x[i] - acc / Math.min(i + 1, w));
            }
            x = y;
        }
        int len = 512, hop = 256, lo = r / 1000, hi = mid ? r / 150 : r / 60, frames = (n - len - hi) / hop;
        if (frames < 2) return new double[3];
        double[] en = new double[frames], pk = new double[frames];
        int[] lag = new int[frames];
        double top = 0;
        for (int f = 0; f < frames; f++) {
            int o = f * hop;
            for (int i = o; i < o + len; i++) en[f] += x[i] * x[i];
            top = Math.max(top, en[f]);
        }
        for (int f = 0; f < frames; f++) {
            if (en[f] < 1e-3 * top) continue;
            int o = f * hop;
            for (int L = lo; L <= hi; L++) {
                double c = 0, e2 = 0;
                for (int i = o; i < o + len; i++) { c += x[i] * x[i + L]; e2 += x[i + L] * x[i + L]; }
                double v = c / Math.sqrt(en[f] * e2 + 1e-30);
                if (v > pk[f]) { pk[f] = v; lag[f] = L; }
            }
        }
        double sum = 0;
        int act = 0, voiced = 0;
        int[] semis = new int[128];
        for (int f = 0; f < frames; f++) {
            if (en[f] < 1e-3 * top) continue;
            act++;
            sum += pk[f];
            if (pk[f] < VOICED) continue;
            voiced++;
            semis[(int) Math.round(12 * Math.log(r / (double) lag[f] / 27.5) / Math.log(2)) & 127]++;
        }
        int top3 = 0;
        for (int i = 0; i < 128; i++) top3 = Math.max(top3, semis[i] + semis[(i + 1) & 127] + semis[(i + 127) & 127]);
        return new double[] {act == 0 ? 0 : sum / act, act == 0 ? 0 : voiced / (double) act, voiced == 0 ? 0 : top3 / (double) voiced};
    }

    /** A hit's level: the envelope's top in its first 30 ms. */
    static double level(double[] env, int h) {
        double p = 0;
        for (int i = h; i < Math.min(env.length, h + 6); i++) p = Math.max(p, env[i]);
        return p;
    }

    /** Schroeder T60 of e[from..to): 3 times the time the energy still to come takes to fall from -5 to -25 dB. */
    static double t60(double[] e, int from, int to) {
        double[] edc = new double[to - from + 1];
        for (int i = to - 1; i >= from; i--) edc[i - from] = edc[i - from + 1] + e[i];
        int i5 = -1, i25 = to - from;
        for (int i = 0; i < to - from; i++) {
            double db = 10 * Math.log10(edc[i] / edc[0] + 1e-30);
            if (i5 < 0 && db <= -5) i5 = i;
            if (db <= -25) { i25 = i; break; }
        }
        return 3 * (i25 - Math.max(0, i5)) * HOP;
    }

    /** NONE, GRAIN, PINGPONG or BEATS_PLUS; UNKNOWN for a silent file. */
    public static int pick(Lf a) {
        return pick(features(a));
    }

    /** pick on features already taken (Stretch shares them); UNKNOWN for null. */
    public static int pick(Features f) {
        if (f == null) return UNKNOWN;
        if (f.loop()) {
            if (f.drumLoop()) return DRUM_LOOP;
            return f.lowShare >= BASS_SHARE ? PINGPONG : GRAIN; // a held bass line: Ping-pong keeps the sub's phase
        }
        // an 808 holds its note, a kick decays; a kick left long (1 s+) that rings has a tail worth keeping
        // low end on one pitch (808, kick); a short shot with low end wandering in pitch is a voice or a riser instead
        if (f.lowShare >= LOW_SHARE && (f.mode >= ONE_NOTE || f.lowShare >= 0.5 || f.dur >= LOOP_SEC)) return f.held >= LOW_HELD || f.dur >= LONG_SHOT && f.t60 >= LOW_T60 ? PINGPONG : NONE;
        if (f.t60 >= HIGH_T60 || f.held >= NOTE_HELD) return GRAIN; // a ringing FX or a held note (a sung shot)
        return f.voiced >= SOFT_VOICED && f.punch < SOFT_PUNCH ? GRAIN : NONE; // a short sung shot: pitched, no hit
    }
}
