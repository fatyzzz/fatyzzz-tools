package io.github.fatyzzz.quantize.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Note quantize in plain Java: times in beats, no Bitwig types. Grid lines start at beat 0 of the notes' clip (bar 1),
 * so swing pairs follow the clip's bars, not the project's.
 */
public final class QuantizeCore {
    private QuantizeCore() {}

    private static final double EPS = 1e-9;

    public enum Mode { STARTS_KEEP_LENGTH, STARTS_ONLY, STARTS_AND_ENDS, ENDS_ONLY }

    /** Grid feel: the straight step times this factor. */
    public enum Feel {
        STRAIGHT(1), TRIPLET(2.0 / 3), DOTTED(1.5), QUINTOLE(4.0 / 5), SEPTOLE(4.0 / 7);

        public final double factor;

        Feel(double factor) {
            this.factor = factor;
        }
    }

    /**
     * @param step       grid step in beats (&gt; 0)
     * @param strength   0..1, how far a caught time moves toward its line
     * @param swing      0..4/3, every odd line moves later by swing * step / 2 (0 straight, 2/3 = triplet shuffle;
     *                   above 1 only for Bitwig's dialog Shuffle, whose 100 % is 4/3)
     * @param window     0..1, catch only times within window * step / 2 of their line; 1 catches everything
     * @param minLength  beats; no note this quantize shortens or repairs ends up shorter
     * @param fixOverlaps trim same-pitch overlaps (same lane and channel) left after quantizing
     * @param endStrength 0..1, strength for ends (modes that snap ends)
     * @param humanize   beats; each caught time gets a random offset in [-humanize, +humanize] after snapping, capped
     *                   at step / 2 so a note can't jitter past the neighbouring line (on fine grids this is less than
     *                   Bitwig's 1/48 beat); a time at or after 0 never goes below 0 (the clip start)
     * @param seed       humanize seed: the same notes, values and seed give the same result
     */
    public record Params(double step, double strength, double swing, double window, Mode mode, double minLength,
                         boolean fixOverlaps, double endStrength, double humanize, long seed) {
        public Params {
            if (!(step > 0) || !Double.isFinite(step)) throw new IllegalArgumentException("step must be > 0");
            strength = clamp01(strength);
            endStrength = clamp01(endStrength);
            swing = Double.isNaN(swing) ? 0 : Math.max(0, Math.min(MAX_SWING, swing));
            window = clamp01(window);
            humanize = Double.isFinite(humanize) ? Math.max(0, Math.min(step / 2, humanize)) : 0;
            minLength = Math.max(minLength, 1e-6);
            Objects.requireNonNull(mode);
        }

        /** Same strength for starts and ends, no humanize. */
        public Params(double step, double strength, double swing, double window, Mode mode, double minLength,
                      boolean fixOverlaps) {
            this(step, strength, swing, window, mode, minLength, fixOverlaps, strength, 0, 0);
        }

        public Params withMode(Mode m) {
            return new Params(step, strength, swing, window, m, minLength, fixOverlaps, endStrength, humanize, seed);
        }

        /** Sets both start and end strength. */
        public Params withStrength(double s) {
            return new Params(step, s, swing, window, mode, minLength, fixOverlaps, s, humanize, seed);
        }
    }

    /** Bitwig's Shuffle at 100 % puts the off-beat 2/3 of a step late (fG: step * (1 + 2/3 * shuffle)). */
    public static final double MAX_SWING = 4.0 / 3;

    /** lane: anything that separates notes which can't overlap each other (the clip); compared with equals. */
    public record In(double start, double end, int pitch, int channel, Object lane) {}

    public record Out(double start, double end) {}

    /** Host edit steps that turn a note into its result, for a host whose move keeps the length. */
    public record Steps(boolean move, boolean setEnd) {}

    /** move: the start changes; setEnd: the end differs from where a length-keeping move (or no move) leaves it. */
    public static Steps steps(double oldStart, double oldEnd, double newStart, double newEnd) {
        boolean move = Math.abs(newStart - oldStart) > EPS;
        boolean setEnd = move ? Math.abs((newEnd - newStart) - (oldEnd - oldStart)) > EPS
                : Math.abs(newEnd - oldEnd) > EPS;
        return new Steps(move, setEnd);
    }

    /** Straight step of a 1/denominator note, in beats (a beat is a quarter note), times the feel. */
    public static double step(int denominator, Feel feel) {
        return 4.0 / denominator * feel.factor;
    }

    /**
     * Bitwig's Custom Beat Grid step (fd.beI(IwY) in 6.1.7): rate 2..256 (fC), tuplet 1/3/5/7 (fD); n notes fill
     * the space of 1, 2 or 4 straight ones: 4 * k / (rate * n), k = n &gt;= 4 ? 4 : n &gt;= 2 ? 2 : 1.
     */
    public static double bitwigStep(int rate, int tuplet) {
        int k = tuplet >= 4 ? 4 : tuplet >= 2 ? 2 : 1;
        return 4.0 * k / ((double) rate * tuplet);
    }

    /** Bitwig's humanize (zFE): (random - 0.5) / 24 * amount beats, so amount 1 is at most 1/48 beat either way. */
    public static double bitwigHumanize(double amount) {
        return Math.max(0, amount) / 48;
    }

    static double line(long i, double step, double swing) {
        return i * step + ((i & 1) != 0 ? swing * step / 2 : 0);
    }

    /** The grid line nearest to t; the earlier one on a tie. */
    static double nearest(double t, double step, double swing) {
        long base = (long) Math.floor(t / step);
        double best = line(base - 1, step, swing);
        for (long i = base; i <= base + 2; i++) {
            double l = line(i, step, swing);
            if (Math.abs(l - t) < Math.abs(best - t) - EPS) best = l;
        }
        return best;
    }

    /** t moved toward its line by the start strength, plus jitter; t when it is outside the catch window. */
    static double snap(double t, Params p) {
        return snap(t, p, p.strength, Double.NEGATIVE_INFINITY, 0);
    }

    /** As snap, for an end: a line closer than minLength after the note's start is passed for the next one. */
    static double snap(double t, Params p, double strength, double start, double jitter) {
        double target = nearest(t, p.step, p.swing);
        if (outsideWindow(t, target, p)) return t;
        if (target < start + p.minLength - EPS) {
            target = lineFrom(start + p.minLength, p.step, p.swing);
            if (outsideWindow(t, target, p)) return t; // the pushed line must be in the catch window too
        }
        return (strength >= 1 ? target : t + strength * (target - t)) + jitter;
    }

    /**
     * Humanize offset in [-humanize, +humanize] for one time of one note: a hash of the seed and the note's original
     * start, pitch and channel, so a preview and the apply agree and the result doesn't depend on the selection order.
     */
    static double jitter(Params p, In n, int which) {
        if (p.humanize <= 0) return 0;
        long h = p.seed * 0x9E3779B97F4A7C15L ^ Double.doubleToLongBits(n.start) ^ ((long) n.pitch << 40)
                ^ ((long) n.channel << 52) ^ which;
        return (new java.util.SplittableRandom(h).nextDouble() * 2 - 1) * p.humanize;
    }

    private static boolean outsideWindow(double t, double target, Params p) {
        return p.window < 1 && Math.abs(target - t) > p.window * p.step / 2 + EPS;
    }

    public static List<Out> quantize(List<In> notes, Params p) {
        if (p.strength <= 0 && p.endStrength <= 0) { // as Bitwig: both amounts 0 is a no-op, humanize and repairs too
            List<Out> same = new ArrayList<>(notes.size());
            for (In n : notes) same.add(new Out(n.start, n.end));
            return same;
        }
        double[] s = new double[notes.size()], e = new double[notes.size()];
        for (int i = 0; i < notes.size(); i++) {
            In n = notes.get(i);
            double len = n.end - n.start;
            switch (p.mode) {
                case STARTS_KEEP_LENGTH -> { s[i] = startOf(n, p); e[i] = s[i] + len; }
                case STARTS_ONLY -> { s[i] = startOf(n, p); e[i] = n.end; }
                case STARTS_AND_ENDS -> { s[i] = startOf(n, p); e[i] = endOf(n, p, s[i]); }
                case ENDS_ONLY -> { s[i] = n.start; e[i] = endOf(n, p, s[i]); }
            }
            // A note this shortens below the minimum (an end snapped onto its start) keeps the minimum, or its old
            // length if that was shorter already. A zero or negative input length gets the minimum.
            boolean broken = len <= EPS;
            double keep = broken ? p.minLength : Math.min(p.minLength, len);
            if ((broken || e[i] - s[i] < len - EPS) && e[i] < s[i] + keep) e[i] = s[i] + keep;
        }
        if (p.fixOverlaps) repairOverlaps(notes, s, e, p);
        List<Out> out = new ArrayList<>(notes.size());
        for (int i = 0; i < notes.size(); i++) out.add(new Out(s[i], e[i]));
        return out;
    }

    private static double startOf(In n, Params p) {
        return notBelowZero(n.start, snap(n.start, p, p.strength, Double.NEGATIVE_INFINITY, jitter(p, n, 0)));
    }

    private static double endOf(In n, Params p, double start) {
        return notBelowZero(n.end, snap(n.end, p, p.endStrength, start, jitter(p, n, 1)));
    }

    /** Humanize must not push a time that was in the clip (&gt;= 0) before its start. */
    private static double notBelowZero(double old, double t) {
        return old >= 0 && t < 0 ? 0 : t;
    }

    /**
     * Per lane, channel and pitch, in start order: an earlier note that runs into the next one ends where it starts.
     * Nothing is removed. When the two start (nearly) together, the later one moves to the first grid line at least
     * minLength after the earlier one's start (on the grid, so quantizing again leaves it there).
     */
    static void repairOverlaps(List<In> notes, double[] s, double[] e, Params p) {
        double minLength = p.minLength;
        Map<List<Object>, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < notes.size(); i++) {
            In n = notes.get(i);
            groups.computeIfAbsent(List.of(Objects.requireNonNullElse(n.lane, "-"), n.channel, n.pitch),
                    k -> new ArrayList<>()).add(i);
        }
        for (List<Integer> g : groups.values()) {
            g.sort(Comparator.<Integer>comparingDouble(i -> s[i]).thenComparingInt(i -> i));
            for (int k = 1; k < g.size(); k++) {
                int a = g.get(k - 1), b = g.get(k);
                if (e[a] <= s[b] + EPS) continue;
                if (s[b] - s[a] >= minLength - EPS) {
                    e[a] = s[b];
                    // Ends are on the grid in these modes: the trimmed end too, when that leaves the note long enough.
                    if (p.mode == Mode.STARTS_AND_ENDS || p.mode == Mode.ENDS_ONLY) {
                        double l = lineFrom(s[b], p.step, p.swing);
                        if (l > s[b] + EPS) l = lineBefore(s[b], p.step, p.swing);
                        if (l >= s[a] + minLength - EPS) e[a] = l;
                    }
                } else {
                    double oldS = s[b];
                    s[b] = lineFrom(s[a] + minLength, p.step, p.swing);
                    e[a] = Math.min(e[a], s[b]); // never lengthen a
                    if (p.mode == Mode.STARTS_KEEP_LENGTH) e[b] += s[b] - oldS;
                    boolean endsOnGrid = p.mode == Mode.STARTS_AND_ENDS || p.mode == Mode.ENDS_ONLY;
                    double least = endsOnGrid ? lineFrom(s[b] + minLength, p.step, p.swing) : s[b] + minLength;
                    if (e[b] < least) e[b] = least;
                }
            }
        }
    }

    /** The first grid line at or after t. */
    static double lineFrom(double t, double step, double swing) {
        for (long i = (long) Math.floor(t / step) - 1; ; i++) {
            double l = line(i, step, swing);
            if (l >= t - EPS) return l;
        }
    }

    /** The last grid line before t. */
    static double lineBefore(double t, double step, double swing) {
        for (long i = (long) Math.floor(t / step) + 1; ; i--) {
            double l = line(i, step, swing);
            if (l < t) return l;
        }
    }

    private static double clamp01(double v) {
        return Double.isNaN(v) ? 0 : Math.max(0, Math.min(1, v));
    }
}
