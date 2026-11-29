package io.github.fatyzzz.trim;

import io.github.fatyzzz.transients.core.Detector;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Align to kick grid", an explicit request (off by default): put the kicks exactly on the event's beat grid by moving
 * its content start. The grid is the event's own tempo (its warp map, what bars and beats are in the arranger), counted
 * from the content start after the codec gap and silence trim. Kicks are low-band onsets (all strong transients when
 * they give no grid), each at its attack start to the sample. Their offset from the grid (beat, 8th or 16th, whichever
 * fits) is fitted over the whole file with a drift term and taken at bar 13.1, so that kick lands on its line even when
 * the tempo is a hair off. Plain Java, no Bitwig names.
 */
final class GridAlign {
    private GridAlign() {}

    /** Longest audio analysed (s); audio kept for the loudness check of a cut (s). */
    static final double READ_S = 600, HEAD_S = 4;
    /**
     * Onsets within TOL (s) of the fit count as on the grid. A grid needs MIN_ON of them and far more than chance: in a
     * dense mix most hits land off the lines, so it is the count over what evenly spread onsets would put there (Z sigma).
     */
    static final double TOL = 0.001, Z = 5;
    static final int MIN_ON = 8;
    /** The anchor: bar 13.1 in 4/4. A cut above QUIET_DB (dBFS peak) is music. Drift over DRIFT_S is reported. */
    static final double ANCHOR = 48, QUIET_DB = -50, DRIFT_S = 0.002;
    /** Kicks this little early with no audio before the start are on the grid (the 13.1 target is +-0.1 ms). */
    static final double ON_GRID = 0.0001;
    /**
     * Steadiness: local tempo of the onsets in WIN_S windows every HOP_S. A window fits the event tempo when it is within
     * STEADY_TOL of it or of a related tempo (RATIOS: the window fit may lock on half, 3/4, 5/4, ... of the beat). Two
     * windows in a row that don't fit and agree with each other (a new tempo) end the steady part at the first of them;
     * a first section shorter than MIN_SECTION beats is not aligned at all.
     */
    static final double WIN_S = 20, HOP_S = 10, STEADY_TOL = 0.012, MIN_SECTION = 64;
    /** Windows within WANDER_NEAR of the event tempo spread over more than WANDER (window periods are good to ~0.5 %). */
    static final double WANDER_NEAR = 0.04, WANDER = 0.025;
    private static final double[] RATIOS = {0.5, 2.0 / 3, 0.75, 0.8, 1, 1.25, 4.0 / 3, 1.5, 2};
    /** The event's own warp map changes tempo by more than this (a tempo map in its markers): no single grid. */
    static final double MAP_TOL = 0.002;

    /**
     * Onsets of a track (s from the file start, at their attack start) and weights: kicks, and all transients for when
     * the kicks give no grid. head: peak level per ms of the first HEAD_S, for the loudness of a cut.
     */
    record Kicks(double[] t, double[] w, double[] allT, double[] allW, float[] head) {}

    /**
     * bpm: event tempo at the start; unit: grid line spacing in beats; x: the kicks' offset from it at bar 13.1 (s,
     * + late); on/n: kicks within TOL of the fit / kicks used; all: the fallback to all transients was used; spread: the
     * median distance of those from the fit (s); drift: how far the fit moves from the first to the last kick (s);
     * before/after: the 13.1 kick's offset from its line before/after (s, NaN: no kick there); shift: content start
     * change (s, NaN: none); beats: the same in content beats; cutDb: peak of what got cut (dBFS, NaN: nothing); why;
     * section: "" when the tempo is steady, else which first part the kicks came from.
     */
    record Result(double bpm, double unit, double x, int on, int n, boolean all, double spread, double drift,
                  double before, double after, double shift, double beats, double cutDb, String why, String section) {
        String log() {
            return section + text();
        }

        private String text() {
            if (Double.isNaN(x)) return "skipped, " + why;
            String grid = unit == 1 ? "" : unit == 0.5 ? " (8ths)" : " (16ths)";
            String s = String.format(Locale.ROOT, "%s at %.3f BPM were %+.2f ms%s (%d of %d on the grid, spread %.2f ms)",
                    all ? "transients" : "kicks", bpm, x * 1000, grid, on, n, spread * 1000);
            if (Double.isNaN(shift)) s += ", left alone: " + why;
            else if (shift >= 0) s += String.format(Locale.ROOT, ", trimmed %.2f ms (%s)", shift * 1000,
                    Double.isNaN(cutDb) ? "nothing cut" : String.format(Locale.ROOT, "cut part peaks at %.0f dBFS", cutDb));
            else s += String.format(Locale.ROOT, ", started %.2f ms earlier", -shift * 1000);
            if (!Double.isNaN(shift) && !why.isEmpty()) s += " " + why;
            s += Double.isNaN(before) ? "; no kick at 13.1" : String.format(Locale.ROOT, "; kick at 13.1 was %+.2f ms, %s %+.2f ms",
                    before * 1000, Double.isNaN(shift) ? "stays" : "now", (Double.isNaN(shift) ? before : after) * 1000);
            return s;
        }
    }

    /** Kicks (low-band onsets with a full-band one at them) and all transients of audio, each at its attack start. */
    static Kicks kicks(float[][] ch, int sr) {
        Detector.Params all = new Detector.Params(), low = new Detector.Params();
        all.lowCut = low.lowCut = 20;
        low.highCut = 150;
        all.sensitivity = low.sensitivity = 8; // more hits than the default: a kick under a dense mix must not be missed
        // the two passes side by side: a long song must be done before Bitwig places the event (one undo step)
        java.util.concurrent.CompletableFuture<List<Detector.Onset>> lowJob =
                java.util.concurrent.CompletableFuture.supplyAsync(() -> Detector.detect(ch, sr, low));
        List<Detector.Onset> a = Detector.detect(ch, sr, all), k = lowJob.join();
        // a kick is a full-band onset with a low-band one just after: the low band's own attack time lags (filter smear)
        List<Detector.Onset> kicks = new ArrayList<>();
        int j = 0;
        for (Detector.Onset o : a) {
            while (j < k.size() && k.get(j).time() < o.time() - 0.003) j++;
            if (j < k.size() && k.get(j).time() <= o.time() + 0.025) kicks.add(o);
        }
        int n = ch.length == 0 ? 0 : ch[0].length, ms = Math.max(1, sr / 1000);
        float[] head = new float[(int) Math.min(n / ms, HEAD_S * 1000)];
        for (int i = 0; i < head.length * ms; i++) for (float[] c : ch) head[i / ms] = Math.max(head[i / ms], Math.abs(c[i]));
        return new Kicks(attacks(ch, sr, kicks), weights(kicks), attacks(ch, sr, a), weights(a), head);
    }

    /** The onsets of several files that play together (stems) as one: all hits, the loudest head per ms. */
    static Kicks merge(List<Kicks> ks) {
        java.util.function.Function<java.util.function.Function<Kicks, double[]>, double[]> cat =
                g -> ks.stream().flatMapToDouble(k -> java.util.Arrays.stream(g.apply(k))).toArray();
        int len = 0;
        for (Kicks k : ks) len = Math.max(len, k.head().length);
        float[] head = new float[len];
        for (Kicks k : ks) for (int i = 0; i < k.head().length; i++) head[i] = Math.max(head[i], k.head()[i]);
        return new Kicks(cat.apply(Kicks::t), cat.apply(Kicks::w), cat.apply(Kicks::allT), cat.apply(Kicks::allW), head);
    }

    private static double[] attacks(float[][] ch, int sr, List<Detector.Onset> o) {
        double[] t = new double[o.size()];
        for (int i = 0; i < t.length; i++) t[i] = attack(ch, sr, (int) Math.round(o.get(i).time() * sr)) / (double) sr;
        return t;
    }

    /**
     * The attack start near sample c (the detector's onset), where a user sees the hit start on the waveform: first
     * where the energy of the next 2 ms rises most over the 2 ms before (searched 8 ms before to 4 ms after; floor
     * -70 dBFS so noise in silence is no jump), then the first sample from 1 ms before that where the waveform bends more
     * (second difference) than anywhere in the 2 ms before it (the pre-hit floor), then back down a soft attack.
     */
    static int attack(float[][] ch, int sr, int c) {
        int n = ch[0].length, W = Math.max(8, sr / 500), a = Math.max(W, c - sr * 8 / 1000), b = Math.min(n - W, c + sr * 4 / 1000);
        if (b <= a) return c;
        double[] e = new double[b - a + 2 * W + 1]; // cumulative energy from a - W
        for (int i = 0; i < e.length - 1; i++) {
            double v = 0;
            for (float[] x : ch) v += (double) x[a - W + i] * x[a - W + i];
            e[i + 1] = e[i] + v / ch.length;
        }
        double floor = W * 1e-7, best = Double.NEGATIVE_INFINITY;
        int at = c;
        for (int i = a; i < b; i++) {
            int k = i - a + W;
            double r = Math.log(e[k + W] - e[k] + floor) - Math.log(e[k] - e[k - W] + floor);
            if (r > best) { best = r; at = i; }
        }
        // the change of slope at each sample: a hit bends the waveform at once, a bass or a tail under it only slowly
        int ms = Math.max(1, sr / 1000), lo = Math.max(2, at - 3 * ms), from = Math.max(lo + 1, at - ms);
        double fl = 0;
        for (int i = lo; i < from; i++) fl = Math.max(fl, Math.abs(step(ch, i)));
        int s = at;
        for (int i = from; i < Math.min(n, at + W + ms); i++) if (Math.abs(step(ch, i)) > 4 * fl + 1e-5) { s = i; break; }
        double v = step(ch, s);
        for (int i = s - 1, end = Math.max(lo, s - ms / 2); i >= end; i--) { // back down a soft attack to where it starts rising
            double u = step(ch, i);
            if (u * v <= 0 || Math.abs(u) >= Math.abs(step(ch, i + 1)) || Math.abs(u) <= 2 * fl + 1e-6) break;
            s = i;
        }
        return s;
    }

    private static double step(float[][] ch, int i) {
        double v = 0;
        for (float[] x : ch) v += x[i] - 2 * x[i - 1] + x[i - 2];
        return v / ch.length;
    }

    /**
     * Where the content start goes for audio whose onsets are k, on an event whose warp map is beatOf (s -> content
     * beat) / secOf (back), its content start now at origin (s).
     */
    static Result analyse(Kicks k, DoubleUnaryOperator beatOf, DoubleUnaryOperator secOf, double origin) {
        double b0 = beatOf.applyAsDouble(origin), bpm = 60 * (beatOf.applyAsDouble(origin + 1) - b0);
        // a tempo map in the event's warp markers (fatyzzz-tempo's Tempo changes, or Bitwig's own): its beats already
        // follow the music, and one content shift can't fit several tempos
        double lo = bpm, hi = bpm, end = origin;
        for (double v : k.allT()) end = Math.max(end, v);
        for (double s = origin; s < end; s += 1) {
            double local = 60 * (beatOf.applyAsDouble(s + 1) - beatOf.applyAsDouble(s));
            lo = Math.min(lo, local);
            hi = Math.max(hi, local);
        }
        if (hi / lo - 1 > MAP_TOL) return new Result(bpm, 1, Double.NaN, 0, 0, false, 0, 0, Double.NaN, Double.NaN, Double.NaN, 0, Double.NaN,
                String.format(Locale.ROOT, "the event has a tempo map (%.2f to %.2f BPM in its warp markers), its beats follow it", lo, hi), "");
        // only a steady tempo has one grid: with tempo changes, at most the first section (its kicks, at the event tempo)
        double until = steadyUntil(k, beatOf, b0, bpm);
        String section = "";
        if (until < Double.POSITIVE_INFINITY) {
            double beats = beatOf.applyAsDouble(until) - b0;
            if (beats < MIN_SECTION) return new Result(bpm, 1, Double.NaN, 0, 0, false, 0, 0, Double.NaN, Double.NaN, Double.NaN, 0, Double.NaN,
                    String.format(Locale.ROOT, "tempo not steady: the onsets leave %.3f BPM after %.1f s (tempo changes or wanders), "
                            + "first section under %.0f bars", bpm, until, MIN_SECTION / 4), "");
            k = before(k, until);
            section = String.format(Locale.ROOT, "first section only (to %.1f s, the tempo changes after it): ", until);
        }
        Fit f = fit(k.t(), k.w(), beatOf, b0, bpm);
        boolean all = false;
        if (!f.ok()) {
            Fit g = fit(k.allT(), k.allW(), beatOf, b0, bpm);
            if (g.ok()) { f = g; all = true; }
        }
        double spb = 60 / bpm, x = f.x * spb;
        if (!f.ok()) return new Result(bpm, f.unit, Double.NaN, f.on, f.n, false, 0, 0, Double.NaN, Double.NaN, Double.NaN, 0, Double.NaN,
                f.n == 0 ? "no onsets" : String.format(Locale.ROOT, "no kick grid at %.3f BPM (best: %d of %d onsets within %.0f ms, needs %d)",
                        bpm, f.on, f.n, TOL * 1000, f.need()), section);
        double anchorOff = Double.isNaN(f.anchor) ? Double.NaN : (f.anchor - ANCHOR) * spb;
        // the fit's own residuals: kicks that walk off the grid mean no single tempo fits, so no shift fits all of them
        if (Math.abs(f.drift * spb) > DRIFT_S) return new Result(bpm, f.unit, x, f.on, f.n, all, f.spread * spb, f.drift * spb,
                anchorOff, Double.NaN, Double.NaN, 0, Double.NaN, String.format(Locale.ROOT,
                        "kicks drift %+.1f ms from first to last: the tempo is not steady", f.drift * spb * 1000), section);
        // kicks early and the file has no audio before the start: the next grid line, if the cut part is quiet
        double beats = f.x, to = secOf.applyAsDouble(b0 + beats), cut = Double.NaN;
        String why = "";
        // Bitwig's warp map clamps beats before the file start to 0 s, so landing on 0 while going earlier is before it too
        boolean noAudio = to < 0 || beats < 0 && to <= 0;
        if (noAudio && x > -ON_GRID) return new Result(bpm, f.unit, x, f.on, f.n, all, f.spread * spb, f.drift * spb,
                anchorOff, Double.NaN, Double.NaN, 0, Double.NaN,
                String.format(Locale.ROOT, "on the grid within %.1f ms", ON_GRID * 1000), section);
        if (noAudio) {
            beats += f.unit;
            to = secOf.applyAsDouble(b0 + beats);
            why = String.format(Locale.ROOT, "(kicks early, no audio before the start: to the next %s line)", f.unit == 1 ? "beat" : "grid");
        }
        if (to > origin) cut = peakDb(k.head(), origin, to);
        double shift = to - origin;
        if (f.x < 0 && to > origin && !(cut <= QUIET_DB)) {
            shift = Double.NaN;
            why = String.format(Locale.ROOT, "kicks early and no audio before the start; trimming %.1f ms to the next line would cut music (peak %s dBFS)",
                    (to - origin) * 1000, Double.isNaN(cut) ? "unknown" : String.format(Locale.ROOT, "%.0f", cut));
        }
        double before = Double.NaN, after = Double.NaN;
        if (!Double.isNaN(f.anchor)) {
            before = (f.anchor - ANCHOR) * spb;
            after = wrap(f.anchor - (Double.isNaN(shift) ? 0 : beats), f.unit) * spb;
        }
        return new Result(bpm, f.unit, x, f.on, f.n, all, f.spread * spb, f.drift * spb, before, after, shift,
                Double.isNaN(shift) ? 0 : beats, cut, why, section);
    }

    /**
     * Where the onsets stop being at the event's tempo bpm (beatOf: its warp map, b0 = beatOf(origin)): the start of
     * the first of two windows in a row that are positively at another tempo: their local tempo (period of all onsets)
     * fits neither bpm nor a related one, a 1 ms grid fits at that tempo and none at bpm. Windows that don't tell
     * (a break, sparse or melodic parts: no grid at their local tempo either) neither break nor end a run.
     * 0 when the windows near bpm wander (live playing). +inf when the whole read is steady.
     * shortcut: a change by exactly one of RATIOS (120 -> 150) looks steady here; the fit's drift check is the backstop.
     */
    static double steadyUntil(Kicks k, DoubleUnaryOperator beatOf, double b0, double bpm) {
        if (k.allT().length == 0 || !(bpm > 0)) return Double.POSITIVE_INFINITY;
        double end = 0, missAt = Double.NaN;
        for (double v : k.allT()) end = Math.max(end, v);
        List<Double> near = new ArrayList<>(); // local tempos around bpm itself: their spread tells a wandering tempo
        for (double x = 0; x == 0 || x + WIN_S / 2 <= end; x += HOP_S) {
            Kicks win = within(k, x, x + WIN_S);
            double p = period(win.allT(), win.allW(), Double.NaN);
            if (Double.isNaN(p)) continue; // too few onsets to tell
            double local = 60 / p, off = Double.POSITIVE_INFINITY;
            for (double r : RATIOS) off = Math.min(off, Math.abs(local / (bpm * r) - 1));
            if (Math.abs(local / bpm - 1) <= WANDER_NEAR) near.add(local);
            if (off <= STEADY_TOL) { missAt = Double.NaN; continue; }
            if (gridAt(win, beatOf, b0, bpm) || !gridNear(win, local)) continue; // can't tell
            if (!Double.isNaN(missAt)) return missAt;
            missAt = x;
        }
        if (near.size() >= 4) { // live playing: no stable section at all (10th to 90th percentile of the windows)
            java.util.Collections.sort(near);
            double lo = near.get(near.size() / 10), hi = near.get(near.size() - 1 - near.size() / 10);
            if (hi / lo - 1 > WANDER) return 0;
        }
        return Double.POSITIVE_INFINITY;
    }

    /** A 1 ms grid at tempo bpm holds k's kicks, or all its onsets. */
    private static boolean gridAt(Kicks k, DoubleUnaryOperator beatOf, double b0, double bpm) {
        return fit(k.t(), k.w(), beatOf, b0, bpm).ok() || fit(k.allT(), k.allW(), beatOf, b0, bpm).ok();
    }

    /** A grid within 0.4 % of tempo bpm (a window's period is that rough) holds k's kicks or onsets. */
    private static boolean gridNear(Kicks k, double bpm) {
        for (int i = -20; i <= 20; i++) {
            double b = bpm * (1 + i * 0.0002); // 0.02 % steps: at most 1 ms off at the ends of a 20 s window
            if (gridAt(k, t -> t * b / 60, 0, b)) return true;
        }
        return false;
    }

    /** k with only the onsets before s (seconds from the file start). */
    static Kicks before(Kicks k, double s) {
        return within(k, Double.NEGATIVE_INFINITY, s);
    }

    /** k with only the onsets in [from, to) (seconds from the file start). */
    static Kicks within(Kicks k, double from, double to) {
        java.util.function.BiFunction<double[], double[], double[][]> cut = (t, w) -> {
            int n = 0;
            for (double v : t) if (v >= from && v < to) n++;
            double[][] o = new double[2][n];
            for (int i = 0, j = 0; i < t.length; i++) if (t[i] >= from && t[i] < to) { o[0][j] = t[i]; o[1][j++] = w[i]; }
            return o;
        };
        double[][] a = cut.apply(k.t(), k.w()), b = cut.apply(k.allT(), k.allW());
        return new Kicks(a[0], a[1], b[0], b[1], k.head());
    }

    /** x: offset at the anchor (beats); drift: over the kicks (beats); anchor: the 13.1 kick's beat from the start (NaN: none). */
    private record Fit(double unit, double x, double drift, int on, int n, double expect, double spread, double anchor) {
        int need() { return (int) Math.max(MIN_ON, Math.ceil(expect + Z * Math.sqrt(expect))); }
        boolean ok() { return on >= need(); }
    }

    /**
     * The grid offset of onsets t (weights w): positions in beats from the content start b0; the grid line spacing
     * (beat, 8th, 16th) is the coarsest that holds almost as many of them as 16ths do, the offset first the weighted
     * histogram peak, then a robust line over the beat index (Tukey weights, 3 ms narrowing to TOL) taken at ANCHOR.
     */
    private static Fit fit(double[] t, double[] w, DoubleUnaryOperator beatOf, double b0, double bpm) {
        int n = t.length;
        if (n == 0) return new Fit(1, 0, 0, 0, 0, 0, 0, Double.NaN);
        double[] rel = new double[n];
        double sum = 0;
        for (int i = 0; i < n; i++) { rel[i] = beatOf.applyAsDouble(t[i]) - b0; sum += w[i]; }
        double tol = TOL * bpm / 60;
        double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
        for (double r : rel) { lo = Math.min(lo, r); hi = Math.max(hi, r); }
        boolean slope = hi - lo >= 64; // a drift term only over 16 bars or more
        // the drift first (event tempo a hair off the music's: 0.003 BPM is 18 ms over 10 min, smearing any histogram):
        // the slope that stacks the onsets highest on 16ths, up to a 0.02% tempo error, in steps of half a tolerance
        double d = 0, span = Math.max(hi - ANCHOR, ANCHOR - lo), bestV = -1;
        if (slope) for (double e = -2e-4, de = tol / (2 * span); e <= 2e-4; e += de) {
            double v = peak(drifted(rel, e), w, 0.25, tol)[1];
            if (v > bestV) { bestV = v; d = e; }
        }
        double[] dr = drifted(rel, d);
        double[] units = {1, 0.5, 0.25}, peaks = new double[3], shares = new double[3];
        for (int u = 0; u < 3; u++) {
            peaks[u] = peak(dr, w, units[u], tol)[0];
            double in = 0;
            for (int i = 0; i < n; i++) if (Math.abs(wrap(dr[i] - peaks[u], units[u])) <= tol) in += w[i];
            shares[u] = in / sum;
        }
        // over chance (2 tol / U of the weight would land there anyway): the coarsest spacing that holds almost all of it
        for (int k = 0; k < 3; k++) shares[k] -= 2 * tol / units[k];
        int u = shares[0] >= 0.75 * shares[2] ? 0 : shares[1] >= 0.75 * shares[2] ? 1 : 2;
        double U = units[u], x = peaks[u], c = 0.003 * bpm / 60;
        for (int it = 0; it < 25; it++) {
            double s0 = 0, s1 = 0, s2 = 0, y0 = 0, y1 = 0;
            for (int i = 0; i < n; i++) {
                double z = rel[i] - ANCHOR, res = wrap(rel[i] - x - d * z, U);
                if (Math.abs(res) >= c) continue;
                double q = 1 - (res / c) * (res / c), wt = q * q * w[i], y = x + d * z + res;
                s0 += wt; s1 += wt * z; s2 += wt * z * z; y0 += wt * y; y1 += wt * y * z;
            }
            if (s0 <= 0) break;
            double det = s0 * s2 - s1 * s1;
            if (slope && det > 1e-9 * s0 * s2) { x = (y0 * s2 - y1 * s1) / det; d = (s0 * y1 - s1 * y0) / det; }
            else { x = y0 / s0; d = 0; }
            c = Math.max(tol, c * 0.85);
        }
        x = wrap(x, U);
        double best = Double.POSITIVE_INFINITY, anchor = Double.NaN, f = Double.POSITIVE_INFINITY, l = Double.NEGATIVE_INFINITY;
        List<Double> dev = new ArrayList<>();
        int on = 0;
        for (int i = 0; i < n; i++) {
            double res = wrap(rel[i] - x - d * (rel[i] - ANCHOR), U);
            if (Math.abs(res) > tol) continue;
            on++;
            dev.add(Math.abs(res));
            f = Math.min(f, rel[i]);
            l = Math.max(l, rel[i]);
            double a = Math.abs(rel[i] - x - ANCHOR); // the kick on the 13.1 line
            if (a < best && a <= tol) { best = a; anchor = rel[i]; }
        }
        dev.sort(null);
        return new Fit(U, x, on > 1 ? d * (l - f) : 0, on, n, n * 2 * tol / U, dev.isEmpty() ? 0 : dev.get(dev.size() / 2), anchor);
    }

    /** rel with a drift d (beats per beat) around the anchor taken out. */
    private static double[] drifted(double[] rel, double d) {
        double[] r = new double[rel.length];
        for (int i = 0; i < r.length; i++) r[i] = rel[i] - d * (rel[i] - ANCHOR);
        return r;
    }

    /** The weighted histogram peak of rel mod U (bins of tol / 4, a triangle of +-tol), in (-U/2, U/2], and its height. */
    private static double[] peak(double[] rel, double[] w, double U, double tol) {
        double bin = tol / 4;
        int nb = Math.max(8, (int) Math.round(U / bin));
        double[] h = new double[nb];
        for (int i = 0; i < rel.length; i++) h[Math.floorMod((int) Math.floor((rel[i] - U * Math.floor(rel[i] / U)) / U * nb), nb)] += w[i];
        int best = 0;
        double bv = -1;
        for (int i = 0; i < nb; i++) {
            double v = 0;
            for (int k = -4; k <= 4; k++) v += (5 - Math.abs(k)) * h[Math.floorMod(i + k, nb)];
            if (v > bv) { bv = v; best = i; }
        }
        return new double[] {wrap((best + 0.5) / nb * U, U), bv};
    }

    /** Peak level (dBFS) of head (per ms) from a to b (s); NaN past what head holds. */
    static double peakDb(float[] head, double a, double b) {
        int i0 = (int) Math.floor(a * 1000), i1 = (int) Math.floor(b * 1000); // up to the hit at b, not into it
        if (i1 > head.length) return Double.NaN;
        double m = 0;
        for (int i = Math.max(0, i0); i < i1; i++) m = Math.max(m, head[i]);
        return 20 * Math.log10(Math.max(m, 1e-10));
    }

    static double wrap(double v, double P) {
        return v - P * Math.floor(v / P + 0.5);
    }

    /** Strength squared: strong hits (kicks, snares) weigh more than hats, which are often swung or humanized. */
    private static double[] weights(List<Detector.Onset> o) {
        return o.stream().mapToDouble(x -> x.strength() * x.strength()).toArray();
    }

    // ---- offline only (corpus harness): a stand-in for the event tempo when there is no Bitwig

    private static final Pattern NAME_BPM = Pattern.compile("(?i)(?<![0-9.])(\\d{2,3}(?:\\.\\d+)?)\\s*[-_ ]?bpm");

    /** A tempo in the file name ("Song 128bpm.wav", "128 BPM"), or NaN. */
    static double nameBpm(String name) {
        Matcher m = NAME_BPM.matcher(name);
        double v = m.find() ? Double.parseDouble(m.group(1)) : Double.NaN;
        return v >= 60 && v <= 200 ? v : Double.NaN;
    }

    /**
     * Beat period (s) fitted to onsets: coarse by the circular resultant over 70..180 BPM (the slowest tempo near the
     * best, as hits on every beat score as high on half the period; around bpmHint when given), then least squares on
     * the 8th grid (Tukey weights, 5 ms narrowing to 1.5 ms). NaN when no grid.
     */
    static double period(double[] t, double[] w, double bpmHint) {
        if (t.length < MIN_ON) return Double.NaN;
        double T = Math.max(1, t[t.length - 1] - t[0]);
        double step = 0.25 * 120 / T; // a quarter beat of drift over the analysed part at 120 BPM
        double lo = Double.isNaN(bpmHint) ? 70 : bpmHint * 0.98, hi = Double.isNaN(bpmHint) ? 180 : bpmHint * 1.02;
        int m = (int) ((hi - lo) / step) + 1;
        double[] r = new double[m];
        double best = 0;
        for (int i = 0; i < m; i++) best = Math.max(best, r[i] = resultant(t, w, 60 / (lo + i * step)));
        double b0 = lo;
        for (int i = 0; i < m; i++) if (r[i] >= 0.85 * best) { b0 = lo + i * step; break; }
        for (int round = 0; round < 4; round++) { // refine
            double bb = b0, rb = -1;
            for (int i = 0; i <= 100; i++) {
                double b = b0 - step + 2 * step * i / 100, v = resultant(t, w, 60 / b);
                if (v > rb) { rb = v; bb = b; }
            }
            b0 = bb;
            step /= 25;
        }
        double E = 30 / b0, a = peak(t, w, E, 0.001)[0], c = 0.005; // fit on 8ths: on-beat and off-beat hits, no swung 16ths
        for (int it = 0; it < 20; it++) {
            double s0 = 0, s1 = 0, s2 = 0, y0 = 0, y1 = 0;
            for (int i = 0; i < t.length; i++) {
                double nn = Math.round((t[i] - a) / E), res = t[i] - a - E * nn;
                if (Math.abs(res) >= c) continue;
                double q = 1 - (res / c) * (res / c), wt = q * q * w[i];
                s0 += wt; s1 += wt * nn; s2 += wt * nn * nn; y0 += wt * t[i]; y1 += wt * t[i] * nn;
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
}
