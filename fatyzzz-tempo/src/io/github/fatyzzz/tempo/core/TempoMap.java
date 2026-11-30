package io.github.fatyzzz.tempo.core;

import io.github.fatyzzz.transients.core.AudioDecoder;
import io.github.fatyzzz.transients.core.Detector;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * A long file's tempo over time (README "Tempo changes"), after the import's single tempo is decided: local tempo in
 * WIN_S windows every HOP_S (onset phase coherence, one octave-consistent path through all windows), split into stable
 * sections (at least MIN_BARS bars within +-STABLE) joined by ramps or jumps, or flagged as drifting ("variable").
 * For a file with tempo changes it gives warp markers (content beat, seconds): each section is one straight line fitted
 * to its beats, a jump has a marker per beat, a ramp's beats come from one smooth monotonic tempo curve fitted to its
 * onsets (fitRamp: no wobble, never past the two sections' tempos; a marker per beat where the tempo moves), and beats
 * are counted on across the joins, so every beat of the file lands on a whole beat of the event's grid. No Bitwig types.
 */
public final class TempoMap {
    private TempoMap() {}

    public enum Kind {
        /** One tempo all through (the import's decision stands). */
        STEADY,
        /** Stable sections at different tempos: warp markers. */
        CHANGES,
        /** Wanders without stable sections (live playing): no single exact tempo, no markers. */
        VARIABLE,
        /** Too little pulse to tell. */
        UNKNOWN
    }

    /** bpm over [from, to] seconds; first: the time of a beat of its grid (phase). */
    public record Section(double bpm, double from, double to, double first) {}

    /**
     * kind; sections in time order; joins[i]: how section i goes to i+1 ("ramp", "jump", "change"); lo/hi: the local
     * tempo range (5th/95th percentile of the windows); markers: {beat, seconds} rows for CHANGES, else null.
     */
    public record Result(Kind kind, List<Section> sections, List<String> joins, double lo, double hi, double[][] markers) {
        /** One tempo for the whole file that may be called exact (a whole BPM when snapped). */
        public boolean single() {
            return kind == Kind.STEADY;
        }

        /** The event's tempo: the first section's (so the start lines up), never rounded; -1 when none. */
        public double first() {
            return sections.isEmpty() ? -1 : sections.get(0).bpm();
        }

        /**
         * The one tempo an event gets with Tempo changes Off (README "Tempo changes"), so the track's start lines up with
         * the project grid. For CHANGES: the first section at least FIRST_MIN_S and FIRST_MIN_BEATS long (a beatless intro
         * before it doesn't count; a shorter one gives way to the next), a whole BPM when within SNAP_TOL and snapping. The
         * author's tempo (ACID tag, file name: usually the main section's) stays when within AUTHOR_TOL of it. Else, and
         * for any other kind, the import's tempo (imported, -1 if none) stands.
         */
        public double eventTempo(double imported, boolean author, boolean snap) {
            if (kind != Kind.CHANGES) return imported;
            for (Section s : sections) {
                double len = s.to() - s.from();
                if (len < FIRST_MIN_S || len * s.bpm() / 60 < FIRST_MIN_BEATS) continue;
                if (author && imported > 0 && Math.abs(imported / s.bpm() - 1) <= AUTHOR_TOL) return imported;
                double whole = Math.rint(s.bpm());
                return snap && Math.abs(s.bpm() - whole) <= SNAP_TOL ? whole : s.bpm();
            }
            return imported;
        }

        /** Text for the disk cache (MapHooks): one field per line, doubles as Double.toString (exact round trip); parse reads it. */
        public String toText() {
            StringBuilder b = new StringBuilder("kind ").append(kind).append("\nrange ").append(lo).append(' ').append(hi).append('\n');
            for (Section s : sections) b.append("section ").append(s.bpm()).append(' ').append(s.from()).append(' ').append(s.to()).append(' ').append(s.first()).append('\n');
            for (String j : joins) b.append("join ").append(j).append('\n');
            if (markers != null) {
                b.append("markers\n");
                for (double[] x : markers) b.append("marker ").append(x[0]).append(' ').append(x[1]).append('\n');
            }
            return b.toString();
        }

        /** "tempo map: 140.00 (0:00–1:42) → ramp → 172.00 (1:58–3:30)", "variable tempo 99–103", ... */
        public String log() {
            switch (kind) {
                case VARIABLE: return String.format(Locale.ROOT, "variable tempo %.0f–%.0f", Math.floor(lo), Math.ceil(hi));
                case UNKNOWN: return "tempo map: no clear pulse";
                default:
            }
            StringBuilder b = new StringBuilder(kind == Kind.STEADY ? "tempo map: steady " : "tempo map: ");
            for (int i = 0; i < sections.size(); i++) {
                Section s = sections.get(i);
                if (i > 0) b.append(" → ").append(joins.get(i - 1)).append(" → ");
                b.append(String.format(Locale.ROOT, "%.2f (%s–%s)", s.bpm(), clock(s.from()), clock(s.to())));
            }
            return b.toString();
        }
    }

    /** Result.toText back; IllegalArgumentException when it isn't one. */
    public static Result parse(String text) {
        Kind kind = null;
        double lo = Double.NaN, hi = Double.NaN;
        List<Section> sections = new ArrayList<>();
        List<String> joins = new ArrayList<>();
        List<double[]> marks = null;
        try {
            for (String line : text.split("\n")) {
                String[] w = line.trim().split(" ");
                switch (w[0]) {
                    case "kind" -> kind = Kind.valueOf(w[1]);
                    case "range" -> { lo = Double.parseDouble(w[1]); hi = Double.parseDouble(w[2]); }
                    case "section" -> sections.add(new Section(Double.parseDouble(w[1]), Double.parseDouble(w[2]), Double.parseDouble(w[3]), Double.parseDouble(w[4])));
                    case "join" -> joins.add(w[1]);
                    case "markers" -> marks = new ArrayList<>();
                    case "marker" -> marks.add(new double[] {Double.parseDouble(w[1]), Double.parseDouble(w[2])});
                    case "" -> { }
                    default -> throw new IllegalArgumentException("unknown line " + line);
                }
            }
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not a tempo map: " + e, e);
        }
        if (kind == null || Double.isNaN(hi) || joins.size() != Math.max(0, sections.size() - 1)) throw new IllegalArgumentException("incomplete tempo map");
        return new Result(kind, List.copyOf(sections), List.copyOf(joins), lo, hi, marks == null ? null : marks.toArray(new double[0][]));
    }

    /** eventTempo: the shortest first section it takes; the author's tempo within this of it stays; the whole-BPM snap. */
    public static final double FIRST_MIN_S = 20, FIRST_MIN_BEATS = 16, AUTHOR_TOL = 0.03;
    /** 0.02 BPM is 13 ms over a 110 s section at 172: still on the grid by ear, unlike the import's 0.3 snap. */
    static final double SNAP_TOL = 0.02;

    /** Shorter files aren't mapped: two sections of 8 bars need more than this, and loops are one tempo. */
    public static final double MIN_FILE_S = 30;
    static final double WIN_S = 10, HOP_S = 2.5;
    /** A section's windows stay within +-STABLE of each other's middle; it lasts at least MIN_BARS bars of 4 beats. */
    static final double STABLE = 0.003, MIN_BARS = 8;
    /** Neighbouring sections closer than this are one wandering tempo, not a change. */
    static final double MIN_CHANGE = 0.02;
    /**
     * A drift wider than this (95th/5th percentile of the windows) without sections is "variable": live playing that
     * wanders +-1 % spans 2 %; a steady 114 vocal stem of the corpus read 1.2 % wide.
     */
    static final double DRIFT = 0.015;
    /** Tempo grid of the window scan (ratio per step) and the path's cost per unit of log tempo change. */
    static final double STEP = 1.001, LAMBDA = 50;
    /** A window's peak must stand this far over its median coherence, else it has no pulse of its own. */
    static final double MIN_PEAK = 1.6;

    /** Decodes all of the file, onsets, then of(); null when shorter than MIN_FILE_S. hint: the import's tempo (octave), -1 if none. */
    public static Result detect(File f, AudioDecoder.Source first, double hint, double lo, double hi) throws IOException {
        double sec = Excerpts.seconds(f);
        if (sec > 0 && sec < MIN_FILE_S) return null; // loops and one-shots: no decode
        AudioDecoder.Audio a = AudioDecoder.decode(f, false, first);
        if (a.mono().length < MIN_FILE_S * a.sampleRate()) return null;
        return of(a.mono(), a.sampleRate(), hint, lo, hi);
    }

    /** Onsets and novelty of decoded mono audio, then of(). */
    public static Result of(float[] mono, int sr, double hint, double lo, double hi) {
        List<Detector.Onset> on = Detector.detect(new float[][] {mono}, sr, new Detector.Params());
        double[] t = new double[on.size()], s = new double[on.size()];
        for (int i = 0; i < t.length; i++) { t[i] = on.get(i).time(); s[i] = Math.max(1e-3, on.get(i).strength()); }
        return of(t, s, Tempogram.novelty(mono, sr), mono.length / (double) sr, hint, lo, hi);
    }

    /**
     * The map from onsets (times in seconds, ascending; strengths) of a file of dur seconds; nov: its novelty curve
     * (Tempogram.novelty, may be null) to tell related tempos apart within a section.
     */
    public static Result of(double[] t, double[] s, float[] nov, double dur, double hint, double lo, double hi) {
        double[] v = windows(t, s, dur, hint > 0 ? hint : Tempo.PRIOR_BPM, lo, hi);
        if (nov != null) resolve(v, sections(v), nov, lo, hi);
        List<Integer> valid = new ArrayList<>();
        for (int i = 0; i < v.length; i++) if (!Double.isNaN(v[i])) valid.add(i);
        if (valid.size() < 3) return new Result(Kind.UNKNOWN, List.of(), List.of(), -1, -1, null);
        double[] vv = valid.stream().mapToDouble(i -> v[i]).sorted().toArray();
        double p5 = vv[(int) (0.05 * (vv.length - 1))], p95 = vv[(int) Math.ceil(0.95 * (vv.length - 1))];

        List<int[]> runs = sections(v);
        // windows explained by a section's tempo (within twice the band): a song is its sections plus short joins
        int explained = 0;
        for (int i : valid) for (int[] r : runs) if (Math.abs(v[i] / median(v, r[0], r[1]) - 1) <= 2 * STABLE) { explained++; break; }
        double share = explained / (double) valid.size();
        boolean changes = runs.size() >= 2 && share >= 0.6;
        for (int k = 1; k < runs.size() && changes; k++)
            if (Math.abs(median(v, runs.get(k)[0], runs.get(k)[1]) / median(v, runs.get(k - 1)[0], runs.get(k - 1)[1]) - 1) < MIN_CHANGE) changes = false;
        if (!changes) {
            boolean steady = runs.size() == 1 && share >= 0.6 || runs.size() >= 1 && p95 / p5 - 1 <= DRIFT;
            if (steady) {
                int[] r = runs.get(0);
                if (runs.size() > 1) r = new int[] {runs.get(0)[0], runs.get(runs.size() - 1)[1]};
                Section one = new Section(median(v, r[0], r[1]), 0, dur, 0);
                return new Result(Kind.STEADY, List.of(one), List.of(), p5, p95, null);
            }
            return new Result(p95 / p5 - 1 > DRIFT && smooth(v, p95 / p5 - 1) ? Kind.VARIABLE : Kind.UNKNOWN, List.of(), List.of(), p5, p95, null);
        }
        return grid(t, s, dur, v, runs, p5, p95);
    }

    // ---- local tempo

    static double center(int w) {
        return w * HOP_S + WIN_S / 2;
    }

    /**
     * Local tempo of each window (NaN: too few onsets or no clear peak): coherence over a log tempo grid, one path
     * through all windows that pays LAMBDA per unit of log tempo change (a ramp costs what a jump costs, an octave slip
     * a lot), then refined around the path.
     */
    static double[] windows(double[] t, double[] s, double dur, double hint, double lo, double hi) {
        int n = Math.max(1, (int) Math.floor((dur - WIN_S) / HOP_S) + 1);
        int g = (int) Math.floor(Math.log(hi / lo) / Math.log(STEP)) + 1;
        double[] bpm = new double[g];
        for (int k = 0; k < g; k++) bpm[k] = lo * Math.pow(STEP, k);
        double[][] e = new double[n][g];
        boolean[] ok = new boolean[n];
        int[][] span = new int[n][];
        for (int w = 0; w < n; w++) {
            int a = lower(t, w * HOP_S), b = lower(t, w * HOP_S + WIN_S);
            span[w] = new int[] {a, b};
            if (b - a < 8) continue;
            double[] c = new double[g];
            for (int k = 0; k < g; k++) c[k] = Tempo.coherence(sub(t, a, b), sub(s, a, b), bpm[k]);
            double[] sorted = c.clone();
            Arrays.sort(sorted);
            double med = Math.max(1e-9, sorted[g / 2]), top = sorted[g - 1];
            if (top / med < MIN_PEAK) continue;
            ok[w] = true;
            for (int k = 0; k < g; k++) {
                // octave prior only: tempos within 0.4 octave of the import's are free (a 140 section in a 172 song)
                double oct = Math.max(0, Math.abs(Math.log(bpm[k] / hint) / Math.log(2)) - 0.4);
                e[w][k] = Math.log(c[k] / med + 1e-3) - 4 * oct * oct;
            }
        }
        // Viterbi, transitions within +-10 % per hop
        int band = (int) Math.ceil(Math.log(1.1) / Math.log(STEP));
        double cost = LAMBDA * Math.log(STEP);
        double[] score = e[0].clone();
        int[][] from = new int[n][g];
        for (int w = 1; w < n; w++) {
            double[] next = new double[g];
            for (int k = 0; k < g; k++) {
                double best = Double.NEGATIVE_INFINITY;
                int arg = k;
                for (int j = Math.max(0, k - band); j <= Math.min(g - 1, k + band); j++) {
                    double v = score[j] - cost * Math.abs(k - j);
                    if (v > best) { best = v; arg = j; }
                }
                next[k] = best + e[w][k];
                from[w][k] = arg;
            }
            score = next;
        }
        int k = 0;
        for (int j = 1; j < g; j++) if (score[j] > score[k]) k = j;
        double[] out = new double[n];
        for (int w = n - 1; w >= 0; w--) {
            if (!ok[w]) out[w] = Double.NaN;
            else out[w] = fine(sub(t, span[w][0], span[w][1]), sub(s, span[w][0], span[w][1]), bpm[k], 0.006);
            if (w > 0) k = from[w][k];
        }
        return out;
    }

    /** Best coherence within +-rel of bpm, 0.01 % then 0.001 % steps. */
    static double fine(double[] t, double[] s, double bpm, double rel) {
        double at = bpm, top = -1;
        for (double r = -rel; r <= rel + 1e-12; r += 0.0001) {
            double c = Tempo.coherence(t, s, bpm * (1 + r));
            if (c > top) { top = c; at = bpm * (1 + r); }
        }
        double c0 = at;
        for (double r = -0.0001; r <= 0.0001 + 1e-12; r += 0.00001) {
            double c = Tempo.coherence(t, s, c0 * (1 + r));
            if (c > top) { top = c; at = c0 * (1 + r); }
        }
        return at;
    }

    // ---- sections

    /**
     * Stable runs of windows: maximal stretches whose valid windows stay within +-STABLE of their middle (windows
     * without a pulse don't break a run), at least MIN_BARS bars and 3 windows long; the longest taken first, then
     * neighbours within the band merged. {first window, last window} in time order.
     */
    static List<int[]> sections(double[] v) {
        int n = v.length;
        boolean[] used = new boolean[n];
        List<int[]> out = new ArrayList<>();
        while (true) {
            int[] best = null;
            double bestLen = 0;
            for (int i = 0; i < n; i++) {
                if (used[i] || Double.isNaN(v[i])) continue;
                double mn = v[i], mx = v[i];
                int j = i, last = i, cnt = 1;
                while (j + 1 < n && !used[j + 1]) {
                    double x = v[j + 1];
                    if (!Double.isNaN(x)) {
                        double a = Math.min(mn, x), b = Math.max(mx, x);
                        if (b / a > (1 + STABLE) / (1 - STABLE)) break;
                        mn = a; mx = b; last = j + 1; cnt++;
                    }
                    j++;
                }
                double len = center(last) - center(i) + HOP_S, bars = len * (mn + mx) / 2 / 60 / 4;
                if (cnt >= 3 && bars >= MIN_BARS && len > bestLen) { bestLen = len; best = new int[] {i, last}; }
            }
            if (best == null) break;
            for (int i = best[0]; i <= best[1]; i++) used[i] = true;
            out.add(best);
        }
        out.sort((a, b) -> Integer.compare(a[0], b[0]));
        for (int k = 1; k < out.size(); k++) {
            if (Math.abs(median(v, out.get(k)[0], out.get(k)[1]) / median(v, out.get(k - 1)[0], out.get(k - 1)[1]) - 1) <= STABLE) {
                out.set(k - 1, new int[] {out.get(k - 1)[0], out.get(k)[1]});
                out.remove(k--);
            }
        }
        return out;
    }

    /** Related tempos a section may really be at: onsets alone read some loops a 5:4 or 4:3 off. */
    private static final double[] RELATED = {0.8, 1.25, 0.75, 4 / 3.0};

    /**
     * Each stable run's window tempos re-decided between related tempos by the tempogram of the run's span (its
     * bar-long multiples tell a 140 loop from 175); a related one must score 10 % better. True when one changed.
     */
    static boolean resolve(double[] v, List<int[]> runs, float[] nov, double lo, double hi) {
        boolean any = false;
        for (int[] r : runs) {
            int a = (int) Math.max(0, (center(r[0]) - WIN_S / 2) * Tempogram.FPS);
            int b = (int) Math.min(nov.length, (center(r[1]) + WIN_S / 2) * Tempogram.FPS);
            if (b - a < 8 * Tempogram.FPS) continue;
            double[] acf = Tempogram.circularAcf(Arrays.copyOfRange(nov, a, b));
            double m = median(v, r[0], r[1]), top = Tempogram.score(acf, m), best = 1;
            for (double x : RELATED) {
                double sc = Tempogram.score(acf, m * x);
                if (m * x >= lo && m * x <= hi && sc > 1.1 * top) { top = sc; best = x; }
            }
            if (best == 1) continue;
            for (int w = r[0]; w <= r[1]; w++) v[w] *= best;
            any = true;
        }
        return any;
    }

    /**
     * Playing that wanders moves a little from window to window (the windows overlap); a weak pulse (vocals, pads)
     * jumps around its spread. Corpus: two held-out vocal stems read 1.7 % wide, one of them a steady 114.
     */
    static boolean smooth(double[] v, double spread) {
        List<Double> d = new ArrayList<>();
        for (int i = 1; i < v.length; i++) if (!Double.isNaN(v[i]) && !Double.isNaN(v[i - 1])) d.add(Math.abs(v[i] / v[i - 1] - 1));
        if (d.size() < 4) return false;
        double[] x = d.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        return x[x.length / 2] < 0.25 * spread;
    }

    static double median(double[] v, int a, int b) {
        double[] x = Arrays.stream(v, a, b + 1).filter(d -> !Double.isNaN(d)).sorted().toArray();
        return x.length == 0 ? Double.NaN : x.length % 2 == 1 ? x[x.length / 2] : (x[x.length / 2 - 1] + x[x.length / 2]) / 2;
    }

    // ---- beat grid and markers

    /** Beats of a section: its fitted tempo and phase, then grown beat by beat while the onsets keep to its grid. */
    private record Fit(double bpm, double phase, double from, double to) {
        double period() {
            return 60 / bpm;
        }

        /** Time of the grid beat at or after x (k = 0) / before it (k = -1). */
        double beatAt(double x, int k) {
            return phase + (Math.ceil((x - phase) / period() - 1e-9) + k) * period();
        }
    }

    static Result grid(double[] t, double[] s, double dur, double[] v, List<int[]> runs, double p5, double p95) {
        List<Fit> fits = new ArrayList<>();
        for (int[] r : runs) {
            double from = Math.max(0, center(r[0]) - HOP_S / 2 - (r[0] == 0 ? WIN_S / 2 - HOP_S / 2 : 0));
            double to = Math.min(dur, center(r[1]) + HOP_S / 2 + (r[1] == v.length - 1 ? WIN_S / 2 - HOP_S / 2 : 0));
            fits.add(snap(t, s, fit(t, s, median(v, r[0], r[1]), from, to)));
        }
        for (int k = 0; k < fits.size(); k++) { // real extents, up to the neighbours (the next one's middle until it's done)
            double lim0 = k == 0 ? 0 : fits.get(k - 1).to();
            double lim1 = k == fits.size() - 1 ? dur : (fits.get(k + 1).from() + fits.get(k + 1).to()) / 2;
            fits.set(k, grow(t, s, fits.get(k), lim0, lim1));
        }
        List<Section> secs = new ArrayList<>();
        List<String> joins = new ArrayList<>();
        List<double[]> mk = new ArrayList<>();
        mk.add(new double[] {0, 0});
        Fit a = fits.get(0);
        double end = a.to(); // section edges are beats of their grid (grow)
        double pos = end / a.period(); // beat 0 at 0 s, at the first section's tempo
        mk.add(new double[] {pos, end});
        secs.add(new Section(a.bpm(), fits.size() == 1 ? 0 : first(t, a.from()), a.to(), a.phase()));
        for (int k = 1; k < fits.size(); k++) {
            Fit b = fits.get(k);
            double start = Math.max(b.from(), end + 0.5 * b.period());
            if (start != b.from()) start = b.beatAt(start, 0);
            double[] beats = join(t, s, end, start, a.bpm(), b.bpm());
            beats = pick(beats, a.bpm(), b.bpm(), integral(v, end, start, a.bpm(), b.bpm()));
            int n = beats.length - 1;
            String join = n <= 2 ? "jump" : monotonic(v, a, b) ? "ramp" : "change";
            Ramp fit = join.equals("ramp") && smoothRamps ? fitRamp(t, s, end, start, a.bpm(), b.bpm(), n) : null;
            if (fit != null) beats = fit.beats();
            for (int i = 1; i < n; i++) if (fit == null || !fit.held(i)) mk.add(new double[] {pos + i, beats[i]});
            pos += n;
            mk.add(new double[] {pos, start});
            joins.add(join);
            double e = b.to();
            if (e > start) {
                pos += Math.round((e - start) / b.period());
                mk.add(new double[] {pos, e});
            } else e = start;
            secs.add(new Section(b.bpm(), b.from(), k == fits.size() - 1 ? dur : b.to(), b.phase()));
            a = b;
            end = e;
        }
        if (dur > end) mk.add(new double[] {pos + (dur - end) / a.period(), dur});
        mk.removeIf(m -> m != mk.get(0) && m[1] <= 0); // a section starting on 0 s
        for (int i = 1; i < mk.size(); i++) if (mk.get(i)[0] <= mk.get(i - 1)[0] || mk.get(i)[1] <= mk.get(i - 1)[1]) mk.remove(i--);
        return new Result(Kind.CHANGES, secs, joins, p5, p95, mk.toArray(double[][]::new));
    }

    private static double first(double[] t, double from) {
        return t.length > 0 ? Math.min(from, t[0]) : from;
    }

    /** Is the local tempo between two sections moving one way only (noise aside)? */
    private static boolean monotonic(double[] v, Fit a, Fit b) {
        double sign = Math.signum(b.bpm() - a.bpm()), prev = a.bpm();
        int up = 0, all = 0;
        for (int w = 0; w < v.length; w++) {
            if (Double.isNaN(v[w]) || center(w) <= a.to() || center(w) >= b.from()) continue;
            all++;
            if ((v[w] - prev) * sign >= -0.002 * prev) up++;
            prev = v[w];
        }
        return all == 0 || up >= 0.7 * all;
    }

    /** Tempo and phase of a section from its onsets: coherence near the window tempo, then a weighted line through its beats. */
    static Fit fit(double[] t, double[] s, double bpm, double from, double to) {
        int a = lower(t, from), b = lower(t, to);
        double[] tt = sub(t, a, b), ss = sub(s, a, b);
        bpm = fine(tt, ss, bpm, 0.004);
        double p = 60 / bpm, phase = from, top = Double.NEGATIVE_INFINITY;
        for (double x = 0; x < p; x += 0.0005) {
            double f = Tempo.fit(tt, ss, bpm, from + x);
            if (f > top) { top = f; phase = from + x; }
        }
        for (int it = 0; it < 3; it++) { // least squares on the onsets near the grid's beats
            double sw = 0, sk = 0, st = 0, skk = 0, skt = 0;
            for (int i = 0; i < tt.length; i++) {
                double k = Math.round((tt[i] - phase) / p), d = tt[i] - phase - k * p;
                if (Math.abs(d) > 0.06 * p) continue;
                double w = ss[i];
                sw += w; sk += w * k; st += w * tt[i]; skk += w * k * k; skt += w * k * tt[i];
            }
            double den = sw * skk - sk * sk;
            if (sw <= 0 || Math.abs(den) < 1e-9) break;
            double slope = (sw * skt - sk * st) / den;
            if (Math.abs(slope / p - 1) > 0.004) break;
            phase = (st - slope * sk) / sw;
            p = slope;
        }
        return new Fit(60 / p, phase, from, to);
    }

    /** snap: the rounded tempo may put the section's beats this much further off (RMS, seconds); off for a before/after check. */
    static final double SNAP_S = 0.001;
    static boolean snapSections = true;

    /**
     * A section's tempo as a whole BPM, or a half when that fits clearly better, when its beats fit it about as well as
     * the measured one: the same onsets (those on the measured grid) with the rounded tempo and its own best phase are
     * within SNAP_S RMS of the measured fit. A real 124.6 drifts a beat's tenth within a minute and stays.
     */
    static Fit snap(double[] t, double[] s, Fit f) {
        if (!snapSections) return f;
        double p = f.period();
        List<double[]> on = new ArrayList<>(); // {beat, time, weight}
        for (int i = lower(t, f.from()); i < lower(t, f.to()); i++) {
            double k = Math.round((t[i] - f.phase()) / p);
            if (Math.abs(t[i] - f.phase() - k * p) <= 0.06 * p) on.add(new double[] {k, t[i], s[i]});
        }
        if (on.size() < 16) return f;
        double whole = Math.rint(f.bpm()), half = Math.rint(2 * f.bpm()) / 2;
        double[] m = residual(on, p), w = residual(on, 60 / whole), h = half != whole ? residual(on, 60 / half) : null;
        if (h != null && h[0] <= m[0] + SNAP_S && h[0] < w[0] - SNAP_S) return new Fit(half, h[1], f.from(), f.to());
        if (w[0] <= m[0] + SNAP_S) return new Fit(whole, w[1], f.from(), f.to());
        return f;
    }

    /** {weighted RMS, phase (time of beat 0)}: onsets {beat k, time, weight} from the beats phase + k * p at their best phase. */
    private static double[] residual(List<double[]> on, double p) {
        double sw = 0, sp = 0, e = 0;
        double t0 = on.get(0)[1] - on.get(0)[0] * p; // only for precision: offsets stay small
        for (double[] o : on) { sw += o[2]; sp += o[2] * (o[1] - o[0] * p - t0); }
        double ph = sp / sw;
        for (double[] o : on) { double d = o[1] - o[0] * p - t0 - ph; e += o[2] * d * d; }
        return new double[] {Math.sqrt(e / sw), t0 + ph};
    }

    /**
     * A section's real extent: from its middle, its grid beats outwards while half of the last 8 have an onset within
     * 2.5 % of a beat (sparse patterns skip beats; another tempo's sixteenths hit about 1 in 6), up to lim0/lim1 (the
     * windows' edges are up to half a window off a change).
     */
    static Fit grow(double[] t, double[] s, Fit f, double lim0, double lim1) {
        double p = f.period(), mid = f.beatAt((f.from() + f.to()) / 2, 0), from = mid, to = mid;
        for (int dir : new int[] {1, -1}) {
            boolean[] last = new boolean[8];
            Arrays.fill(last, true);
            for (int k = 1; ; k++) {
                double b = mid + dir * k * p;
                if (dir > 0 ? b > lim1 : b < lim0) break;
                boolean hit = near(t, b, 0.025 * p) >= 0;
                last[k % 8] = hit;
                int miss = 0;
                for (boolean h : last) if (!h) miss++;
                if (miss > 4) break;
                if (hit) { if (dir > 0) to = b; else from = b; }
            }
        }
        return new Fit(f.bpm(), f.phase(), from, to);
    }

    /**
     * Beat times from the last beat of one section (t0) to the first of the next (t1), tracked: each next beat is the
     * strongest onset within 10 % of a beat of where the current period puts it (else the prediction), the period
     * follows the found beats (smoothed, kept between the two sections' tempos), until t1 is the next beat.
     */
    static double[] join(double[] t, double[] s, double t0, double t1, double bpm0, double bpm1) {
        double p0 = 60 / bpm0, p1 = 60 / bpm1, lo = Math.min(p0, p1) * 0.97, hi = Math.max(p0, p1) * 1.03;
        List<Double> out = new ArrayList<>(List.of(t0));
        double x = t0, p = p0;
        while (t1 - x > 1.5 * p) {
            double pred = x + p, tol = 0.1 * p, best = -1, nx = pred;
            for (int i = lower(t, pred - tol); i < t.length && t[i] <= pred + tol; i++) {
                double w = s[i] * (1 - Math.abs(t[i] - pred) / tol);
                if (w > best) { best = w; nx = t[i]; }
            }
            p = Math.max(lo, Math.min(hi, 0.75 * p + 0.25 * (nx - x)));
            out.add(x = nx);
        }
        out.add(t1);
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /**
     * The join's beats. The tracked ones when they arrive at the next section's period (their last two beats within 8 %
     * of it, the last step to its first beat within 25 %) with a count some tempo between the two sections allows: they
     * follow the real curve beat by beat. Else tracking followed another pulse's onsets and lost or gained beats: a
     * smooth ramp with the beats the window tempos add up to over the gap (est), kept to the allowed counts.
     */
    static double[] pick(double[] tracked, double bpm0, double bpm1, double est) {
        int m = tracked.length - 1;
        double t0 = tracked[0], t1 = tracked[m], g = t1 - t0, p1 = 60 / bpm1;
        int lo = Math.max(1, (int) Math.ceil(g * Math.min(bpm0, bpm1) / 60 - 0.25));
        int hi = Math.max(1, (int) Math.floor(g * Math.max(bpm0, bpm1) / 60 + 0.25));
        boolean arrived = m < 3 || Math.abs((tracked[m - 1] - tracked[m - 3]) / 2 / p1 - 1) <= 0.08
                && Math.abs((t1 - tracked[m - 1]) / p1 - 1) <= 0.25;
        if (arrived && m >= lo && m <= hi) return tracked;
        int n = (int) Math.round(est);
        n = lo <= hi ? Math.max(lo, Math.min(hi, n)) : Math.max(1, n);
        return ramp(t0, t1, bpm0, bpm1, n);
    }

    /** Off: ramps keep their tracked beats (test/map/ProjectReport's before/after). */
    static boolean smoothRamps = true;
    /** Ramp shapes tried (g(u) = u + c u (1 - u), monotonic for |c| <= 1); a curved one must cut the cost to QUAD_GAIN of the straight one's. */
    static final double[] SHAPES = {0, -1, -0.75, -0.5, -0.25, 0.25, 0.5, 0.75, 1};
    static final double QUAD_GAIN = 0.7;

    /**
     * A ramp's beats from a smooth tempo curve: bpm0 up to beat s, bpm0 + (bpm1 - bpm0) g((x - s) / (e - s)) up to beat
     * e, then bpm1 (x: beats from t0; s may lie before t0 and e after t1, as the sections often grow a beat or two into
     * the ramp). c: g's curve (0: tempo linear in beats). beats[n] is t1 exactly. medMs/maxMs/matched: detected beats
     * (onsets within 10 % of a beat of a fitted one) against the fit.
     */
    record Ramp(double[] beats, double s, double e, double c, double medMs, double maxMs, int matched) {
        /** Marker i sits inside a held part (the same tempo on both sides of it): not needed. */
        boolean held(int i) {
            return i + 1 <= s || i - 1 >= e;
        }
    }

    /**
     * The smooth curve (Ramp) through a join's onsets from t0 (bpm0's last beat) to t1 (bpm1's first) in n beats: every
     * shape and start s (quarter beats) with e solved so beat n lands on t1, scored by each beat's squared distance to
     * its onset, capped at 4 % of a beat (missing or outlier beats cost the cap), plus 4 capped beats for a tempo step
     * of the whole range at t0 or t1, less for a smaller one (so a gap without onsets gets the plain ramp). Tempo never
     * leaves [bpm0, bpm1] and moves one way. When no curve fits n beats into the gap (n outside what the two tempos
     * allow): ramp().
     */
    static Ramp fitRamp(double[] t, double[] s, double t0, double t1, double bpm0, double bpm1, int n) {
        double pA = 60 / bpm0, pB = 60 / bpm1, gap = t1 - t0, step = 4 * Math.pow(0.04 * gap / n, 2) / Math.abs(bpm1 - bpm0);
        double[] best = null, line = null; // {cost, s, e, c}
        for (double c : SHAPES) {
            double[] f = curve(bpm0, bpm1, c);
            for (double sp = -n; sp <= n - 1; sp += 0.25) {
                double e = solve(gap, pA, pB, n, sp, f);
                if (Double.isNaN(e)) continue;
                double cost = cost(t, s, times(t0, t1, pA, pB, n, sp, e, f), null)
                        + step * (Math.abs(tempo(bpm0, bpm1, c, sp, e, 0) - bpm0) + Math.abs(bpm1 - tempo(bpm0, bpm1, c, sp, e, n)));
                double[] cand = {cost, sp, e, c};
                if (c == 0 && (line == null || cost < line[0] - 1e-12)) line = cand;
                if (best == null || cost < best[0] - 1e-12) best = cand;
            }
        }
        if (best != null && best[3] != 0 && line != null && best[0] > QUAD_GAIN * line[0]) best = line;
        double[] bt = best == null ? ramp(t0, t1, bpm0, bpm1, n) : times(t0, t1, pA, pB, n, best[1], best[2], curve(bpm0, bpm1, best[3]));
        List<Double> d = new ArrayList<>();
        cost(t, s, bt, d);
        double[] r = d.stream().mapToDouble(x -> Math.abs(x) * 1000).sorted().toArray();
        double med = r.length == 0 ? Double.NaN : r[r.length / 2], max = r.length == 0 ? Double.NaN : r[r.length - 1];
        return best == null ? new Ramp(bt, 0, n, 0, med, max, r.length) : new Ramp(bt, best[1], best[2], best[3], med, max, r.length);
    }

    static double tempo(double bpm0, double bpm1, double c, double sp, double e, double x) {
        double u = Math.max(0, Math.min(1, (x - sp) / (e - sp)));
        return bpm0 + (bpm1 - bpm0) * (u + c * u * (1 - u));
    }

    /** The ramp's end e (2 beats or more after sp, at least 1 beat into the gap, at most 2n) that puts beat n gap seconds after beat 0; NaN if none. */
    static double solve(double gap, double pA, double pB, int n, double sp, double[] f) {
        double lo = Math.max(sp + 2, 1), hi = 2.0 * n;
        if (lo >= hi) return Double.NaN;
        double flo = span(pA, pB, n, sp, lo, f) - gap, fhi = span(pA, pB, n, sp, hi, f) - gap;
        if (flo * fhi > 0) return Double.NaN;
        for (int it = 0; it < 50; it++) { // the span moves one way with e
            double m = (lo + hi) / 2, fm = span(pA, pB, n, sp, m, f) - gap;
            if (fm * flo > 0) { lo = m; flo = fm; } else hi = m;
        }
        return (lo + hi) / 2;
    }

    private static final int CURVE_STEPS = 2000;

    /** f[k]: seconds of the ramp part from u = 0 to k / CURVE_STEPS, per beat of its length (trapezoids). */
    static double[] curve(double bpm0, double bpm1, double c) {
        double[] f = new double[CURVE_STEPS + 1];
        double prev = 60 / bpm0;
        for (int k = 1; k <= CURVE_STEPS; k++) {
            double u = k / (double) CURVE_STEPS, p = 60 / (bpm0 + (bpm1 - bpm0) * (u + c * u * (1 - u)));
            f[k] = f[k - 1] + (prev + p) / 2 / CURVE_STEPS;
            prev = p;
        }
        return f;
    }

    /** Seconds from beat sp to beat x on the curve (negative before sp). */
    static double at(double pA, double pB, double x, double sp, double e, double[] f) {
        double u = Math.max(0, Math.min(1, (x - sp) / (e - sp))) * CURVE_STEPS;
        int k = Math.min(CURVE_STEPS - 1, (int) u);
        return (Math.min(x, sp) - sp) * pA + (e - sp) * (f[k] + (f[k + 1] - f[k]) * (u - k)) + Math.max(0, x - e) * pB;
    }

    static double span(double pA, double pB, int n, double sp, double e, double[] f) {
        return at(pA, pB, n, sp, e, f) - at(pA, pB, 0, sp, e, f);
    }

    /** Beat times 0..n of the curve from t0; the last is t1. */
    static double[] times(double t0, double t1, double pA, double pB, int n, double sp, double e, double[] f) {
        double[] out = new double[n + 1];
        double zero = at(pA, pB, 0, sp, e, f);
        for (int i = 0; i <= n; i++) out[i] = t0 + at(pA, pB, i, sp, e, f) - zero;
        out[n] = t1;
        return out;
    }

    /**
     * Sum over the inner beats of the squared distance to the beat's onset (the strongest within 10 % of a beat, nearer
     * ones weighing more, as join picks them), capped at (4 % of a beat)^2; the distances of the found ones go to found.
     */
    static double cost(double[] t, double[] s, double[] bt, List<Double> found) {
        double sum = 0;
        for (int i = 1; i < bt.length - 1; i++) {
            double p = bt[i] - bt[i - 1], tol = 0.1 * p, cap = 0.04 * p, w = -1, d = Double.NaN;
            for (int j = lower(t, bt[i] - tol); j < t.length && t[j] <= bt[i] + tol; j++) {
                double x = s[j] * (1 - Math.abs(t[j] - bt[i]) / tol);
                if (x > w) { w = x; d = t[j] - bt[i]; }
            }
            if (!Double.isNaN(d) && found != null) found.add(d);
            sum += Double.isNaN(d) ? cap * cap : Math.min(d * d, cap * cap);
        }
        return sum;
    }

    /** Beats between t0 and t1 by the window tempos (v, linear between window middles; bpm0/bpm1 where none). */
    static double integral(double[] v, double t0, double t1, double bpm0, double bpm1) {
        double sum = 0, dt = 0.05;
        for (double x = t0 + dt / 2; x < t1; x += dt) {
            double w = (x - center(0)) / HOP_S, bpm = Double.NaN;
            int i = (int) Math.floor(w);
            if (i >= 0 && i + 1 < v.length && !Double.isNaN(v[i]) && !Double.isNaN(v[i + 1])) bpm = v[i] + (v[i + 1] - v[i]) * (w - i);
            if (Double.isNaN(bpm)) bpm = bpm0 + (bpm1 - bpm0) * (x - t0) / (t1 - t0);
            sum += Math.min(dt, t1 - x + dt / 2) * bpm / 60;
        }
        return sum;
    }

    /** n + 1 beat times from t0 to t1, tempo linear in beats from bpm0 to bpm1, time scaled to fit exactly. */
    static double[] ramp(double t0, double t1, double bpm0, double bpm1, int n) {
        double[] u = new double[n + 1];
        for (int i = 1; i <= n; i++) {
            double x0 = (i - 1) / (double) n, x1 = i / (double) n; // seconds of one beat at the mean tempo inside it
            double b = bpm0 + (bpm1 - bpm0) * (x0 + x1) / 2;
            u[i] = u[i - 1] + 60 / b;
        }
        double[] out = new double[n + 1];
        for (int i = 0; i <= n; i++) out[i] = t0 + (t1 - t0) * u[i] / u[n];
        return out;
    }

    // ---- warp markers

    /** Content beat at seconds x on the piecewise-linear warp (as Bitwig plays it between markers), beyond the ends extended. */
    public static double beatAt(double[][] mk, double x) {
        int i = 1;
        while (i < mk.length - 1 && mk[i][1] < x) i++;
        double[] a = mk[i - 1], b = mk[i];
        return a[0] + (b[0] - a[0]) * (x - a[1]) / (b[1] - a[1]);
    }

    /**
     * Which events a late map goes to (MapHooks.late), out of one event and its copies made while the map ran: the placed
     * ones when any is placed (the unplaced source of a placed copy is never placed itself), else all of them (not placed
     * yet, or a drag in the air). So each final event gets the markers once.
     */
    public static <T> List<T> lateTargets(List<T> events, java.util.function.Predicate<T> placed) {
        List<T> p = events.stream().filter(placed).toList();
        return p.isEmpty() ? events : p;
    }

    /** Bitwig's warp rules (Dr3.beI(boolean)): at least 2 markers, the first at beat 0, beats and seconds rising. */
    public static boolean writable(double[][] mk) {
        if (mk == null || mk.length < 2 || mk[0][0] != 0) return false;
        for (int i = 1; i < mk.length; i++) if (!(mk[i][0] > mk[i - 1][0] && mk[i][1] > mk[i - 1][1])) return false;
        return true;
    }

    /**
     * Is the event's warp still the single tempo the import gave it? sec[i]: the warp's seconds at content beat
     * beats[i]; true when they lie on beat * 60 / bpm for one of tempos (Bitwig's at import, or ours), within 0.1 ms.
     */
    public static boolean untouched(double[] beats, double[] sec, double... tempos) {
        for (double bpm : tempos) {
            if (bpm <= 0) continue;
            boolean ok = true;
            for (int i = 0; i < beats.length && ok; i++) ok = Math.abs(sec[i] - beats[i] * 60 / bpm) <= 1e-4;
            if (ok) return true;
        }
        return false;
    }

    // ---- small helpers

    /** First index with t[i] >= x. */
    static int lower(double[] t, double x) {
        int lo = 0, hi = t.length;
        while (lo < hi) {
            int m = (lo + hi) >>> 1;
            if (t[m] < x) lo = m + 1; else hi = m;
        }
        return lo;
    }

    /** Index of the onset nearest x within tol, -1 if none. */
    static int near(double[] t, double x, double tol) {
        int i = lower(t, x - tol), best = -1;
        for (; i < t.length && t[i] <= x + tol; i++) if (best < 0 || Math.abs(t[i] - x) < Math.abs(t[best] - x)) best = i;
        return best;
    }

    /** Index of the strongest onset within tol of x, -1 if none. */
    static int strongest(double[] t, double[] s, double x, double tol) {
        int i = lower(t, x - tol), best = -1;
        for (; i < t.length && t[i] <= x + tol; i++) if (best < 0 || s[i] > s[best]) best = i;
        return best;
    }

    static double[] sub(double[] x, int a, int b) {
        return Arrays.copyOfRange(x, a, b);
    }

    static String clock(double sec) {
        int s = (int) Math.round(sec);
        return s / 60 + ":" + String.format(Locale.ROOT, "%02d", s % 60);
    }
}
