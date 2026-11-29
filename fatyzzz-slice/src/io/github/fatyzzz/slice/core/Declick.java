package io.github.fatyzzz.slice.core;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Slice boundary planning, no Bitwig types. Times are seconds: output time (where a slice plays) and source time
 * (where in the file). The caller maps them to beats.
 *
 * <p>Slice mode plays slot k = [t[k], t[k+1]) from source s[k] at normal speed. At a boundary the engine switches the
 * voice's source instantly. Three cases, by where the outgoing slice is at that moment:
 * <ul>
 *   <li>continuous (played length within 0.1 ms of the slice length, the tempo matches the file): the switch lands
 *       on the same sample, nothing is heard and nothing is done (the old fixed dip made a thump here);</li>
 *   <li>cut (sped up / next slice moved earlier): the outgoing tail is still sounding. It fades out with a raised
 *       cosine 3/4 of its LF period long, ending at the switch;</li>
 *   <li>gap (slowed down / next slice moved later): the outgoing audio runs out first, at the next onset. With tail
 *       mode None it fades out over its LF period, ending on the LF zero crossing before that onset.</li>
 * </ul>
 * The incoming slice starts at full gain: the outgoing one is already silent at the switch, and any fade-in would dull
 * the attack. Only a ramp of at most 0.3 ms that keeps 95% of the attack's first-1 ms level, when its first sample is far from zero
 * (0.05 ms, a step, otherwise). Without low end
 * every fade-out is the minimum (2 ms), so hats stay crisp.
 *
 * <p>With a Grain or Ping-pong tail the engine fills a gap with loops of the slice's end. The fill is left at full
 * gain (a decay there only made more holes and chops) and fades out over at most FILL_FADE right before the switch,
 * where the next hit masks it.
 */
public final class Declick {
    private Declick() {}

    static final double EPS = 1e-9, CONTINUOUS = 1e-4, ATTACK = 0.005;
    static final double STEP = 0.00005, RAMP = 0.0003; // incoming slice: a step (2 samples) or the longest ramp allowed
    static final double RISE = 2; // an attack: the 5 ms after it 6 dB above the 5 ms before
    // a cut fades over 3/4 of an LF period ending right at the switch: searching back for a zero crossing first left
    // holes of up to 40 ms before every hit at 1.25x (the raised cosine already ends at zero gain with zero slope)
    static final double CUT_FADE = 0.75;
    static final double FILL_FADE = 0.005; // the loop fill's fade-out at the switch: no longer, or it chops the groove
    static final int SHAPE_POINTS = 8; // envelope segments per fade (the engine ramps linearly between points)

    /**
     * Settings. fixed > 0: a fixed fade of that length on both sides of every non-continuous boundary, no zero
     * crossings. minFade/maxFade: the auto clamp. envelope: Transient Envelope 0..1 (1 = off). tailNone: the slice
     * tail mode is None (the engine leaves silence after a slice's audio runs out).
     */
    public record Opts(double fixed, double minFade, double maxFade, double envelope, boolean tailNone) {
        public static Opts auto(double maxFade, double envelope, boolean tailNone) {
            return new Opts(0, 0.002, Math.max(0.002, maxFade), envelope, tailNone);
        }
    }

    /** One envelope point: time, gain. */
    public record Pt(double t, double v) {}

    /**
     * A gain window: 1 until a0, raised-cosine fade to 0 at a1, 0 until b0, raised-cosine fade back to 1 at b1.
     * A raised cosine starts and ends with zero slope, so neither end of a fade has a corner (a click). Fading to
     * silence, not crossing into another signal, so equal-power curves (which end on a slope) don't apply.
     */
    public record Win(double a0, double a1, double b0, double b1) {
        public double value(double x) {
            if (x <= a0) return 1;
            if (x < a1) return shape((a1 - x) / (a1 - a0));
            if (x < b0) return 0; // at b0 the fade-in starts at shape(0) = 0, or full gain with no fade-in
            if (x < b1) return shape((x - b0) / (b1 - b0));
            return 1;
        }

        void knots(TreeSet<Double> out) {
            for (int i = 0; i <= SHAPE_POINTS; i++) {
                out.add(a0 + (a1 - a0) * i / SHAPE_POINTS);
                out.add(b0 + (b1 - b0) * i / SHAPE_POINTS);
            }
        }

        public double fadeOut() { return a1 - a0; }
        public double fadeIn() { return b1 - b0; }
    }

    /** 0 -> 0, 1 -> 1, zero slope at both ends. */
    static double shape(double u) {
        return 0.5 - 0.5 * Math.cos(Math.PI * Math.max(0, Math.min(1, u)));
    }

    /** Fade-out length for audio ending around source time s: one LF period, the minimum without low end. */
    static double fadeOut(Lf lf, double s, Opts o) {
        if (o.fixed > 0) { // fixed is for the highs: a 2 ms fade on a bass stops it with a click
            double p = lf == null || !lf.hasLow(s) ? Double.NaN : lf.period(s);
            return Double.isNaN(p) ? o.fixed : Math.max(o.fixed, Math.min(o.maxFade, p / 4));
        }
        if (lf == null) return Math.min(o.maxFade, Math.max(o.minFade, 0.005)); // not analysed (yet): a safe middle
        double p = lf.period(s);
        return !lf.hasLow(s) || Double.isNaN(p) ? o.minFade : clamp(p, o.minFade, o.maxFade);
    }

    /**
     * Fade-in length for audio starting at source time s: a step on a near-zero sample, else the longest ramp up to
     * 0.3 ms that keeps 97% of the 1 ms attack's level. 0.3 ms unanalysed.
     */
    static double fadeIn(Lf lf, double s, Opts o) {
        double a = autoFadeIn(lf, s, o);
        return o.fixed > 0 ? Math.min(o.fixed, a) : a; // Fixed too: a 2 ms fade-in took half of every attack's first ms
    }

    static double autoFadeIn(Lf lf, double s, Opts o) {
        if (lf == null) return RAMP;
        if (lf.nearZero(s)) return STEP;
        if (!lf.attack(s, RISE)) { // inside a held note: starting it at full gain is a click, there's no attack to keep
            double p = lf.period(s);
            return lf.hasLow(s) && !Double.isNaN(p) ? clamp(p / 4, o.minFade, o.maxFade) : o.minFade;
        }
        return lf.ramp(s, RAMP);
    }

    /** Fade-in for a part starting on an LF zero crossing: a quarter period with low end (it ends inside the pre-roll). */
    static double fadeInAtZero(Lf lf, double s, Opts o) {
        if (o.fixed > 0 || lf == null || !lf.hasLow(s)) return fadeIn(lf, s, o);
        double p = lf.period(s);
        return Double.isNaN(p) ? o.minFade : clamp(p / 4, o.minFade, o.maxFade);
    }

    /** The LF zero crossing at or before source time s within reach; s itself without low end or crossing. */
    static double zero(Lf lf, double s, double reach, Opts o) {
        if (lf == null || o.fixed > 0 || !(reach > 0) || !lf.hasLow(s)) return s;
        double z = lf.zeroBefore(s, reach);
        return Double.isNaN(z) ? s : z;
    }

    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** The Transient Envelope's fade-out length over a slice sounding for len seconds (at least 5 ms of attack kept). */
    static double envelopeFade(double len, Opts o) {
        return o.envelope < 1 ? Math.max(0, (1 - o.envelope) * len - ATTACK) : 0;
    }

    /**
     * Gain windows for one Slice-mode event. t: slot starts (output seconds; t[0] = the event start), s: their source
     * starts, end: the event end. lf: the file's LF view, null when not analysed. At most one window per boundary,
     * plus the last slice's Transient Envelope.
     */
    public static List<Win> windows(double[] t, double[] s, double end, Lf lf, Opts o) {
        List<Win> out = new ArrayList<>();
        int n = t.length;
        for (int j = 1; j < n; j++) {
            double pt = t[j - 1], ps = s[j - 1], b = t[j], ns = s[j], next = j + 1 < n ? t[j + 1] : end;
            if (!(b > pt + EPS && b < end - EPS)) continue;
            double played = ps + (b - pt); // the outgoing source position at the switch
            double d = played - ns, in = Math.min(fadeIn(lf, ns, o), (next - b) / 2);
            double te, fo;
            if (Math.abs(d) < CONTINUOUS) {
                if (o.envelope >= 1) continue; // seamless: leave it alone
                te = b;
                fo = 0;
                in = Math.min(o.minFade, in);
            } else if (d < 0 || !o.tailNone) {
                // cut, or the engine's grain/ping-pong fill runs up to the switch: fade out by the switch
                double z = d < 0 ? played : ns;
                te = b;
                // the fill: one short fade (2 ms measured clickier on the real loop, longer ones chop)
                fo = o.fixed > 0 ? fadeOut(lf, z, o) : d < 0 ? Math.max(o.minFade, (lf == null ? 1 : CUT_FADE) * fadeOut(lf, z, o)) : Math.min(o.maxFade, FILL_FADE);
            } else {
                // gap: the outgoing audio runs out at its source end ns (output pt + ns - ps)
                double z = zero(lf, ns, Math.min(o.maxFade, (ns - ps) / 2), o);
                te = pt + (z - ps);
                fo = fadeOut(lf, z, o);
            }
            if (te <= pt + EPS) { te = b; fo = Math.min(o.minFade, (b - pt) / 2); }
            fo = Math.max(Math.min(fo, (te - pt) / 2), envelopeFade(te - pt, o));
            if (!(fo > 0) && !(in > 0)) continue;
            out.add(new Win(te - fo, te, b, b + in));
        }
        if (n > 0 && end > t[n - 1] + EPS) {
            double fo = envelopeFade(end - t[n - 1], o); // the last slice decays into the event end
            if (fo > 0) out.add(new Win(end - fo, end, end, end));
        }
        return out;
    }

    /** Gain of all windows at x. */
    public static double gain(List<Win> wins, double x) {
        double g = 1;
        for (Win w : wins) g *= w.value(x);
        return g;
    }

    /** Windows whose fades stay clear of the event's own fade-in/out (Bitwig's fade already covers those). */
    public static List<Win> outsideFades(List<Win> wins, double start, double end, double fadeIn, double fadeOut) {
        List<Win> out = new ArrayList<>();
        for (Win w : wins) if (w.a0() >= start + fadeIn - EPS && w.b1() <= end - fadeOut + EPS) out.add(w);
        return out;
    }

    /**
     * Bitwig's envelope times the windows, at every breakpoint of both inside the envelope's own span. Sorted;
     * Bitwig's points stay, multiplied.
     */
    public static List<Pt> merge(List<Pt> stock, List<Win> wins) {
        if (wins.isEmpty() || stock.isEmpty()) return stock;
        double t0 = stock.get(0).t(), t1 = stock.get(stock.size() - 1).t();
        TreeSet<Double> all = new TreeSet<>();
        for (Win w : wins) w.knots(all);
        List<Pt> out = new ArrayList<>();
        for (int i = 0; i < stock.size(); i++) {
            Pt p = stock.get(i);
            add(out, p.t(), p.v() * gain(wins, p.t()));
            if (i + 1 == stock.size()) break;
            Pt q = stock.get(i + 1);
            double lo = Math.max(p.t(), t0) + EPS, hi = Math.min(q.t(), t1) - EPS;
            if (!(hi > lo)) continue;
            for (double x : all.subSet(lo, true, hi, true)) {
                add(out, x, (p.v() + (q.v() - p.v()) * (x - p.t()) / (q.t() - p.t())) * gain(wins, x));
            }
        }
        return out;
    }

    private static void add(List<Pt> out, double t, double v) {
        if (!out.isEmpty()) {
            Pt last = out.get(out.size() - 1);
            if (Math.abs(last.t() - t) < EPS && Math.abs(last.v() - v) < EPS) return;
        }
        out.add(new Pt(t, v));
    }

    /**
     * One RAW part of a split event (seconds): output start/end, source start, fades (Bitwig's own event fades).
     * start may lie before the slot start: the pre-roll back to the LF zero crossing before the onset.
     */
    public record Part(double start, double end, double src, double fadeIn, double fadeOut) {}

    /**
     * RAW parts for "Slice to Events with Fades". Each cut moves back from the onset to the LF zero crossing before
     * it (pre-roll, never after the onset, only where there's low end), so the kick body is never split mid-cycle
     * and the onset still plays at its slot start. Per join: continuous (the previous part's audio reaches the next
     * part's start exactly) gets no fade, which plays seamless; a gap ends the previous part at its zero-crossing
     * source end with a fade of one LF period; an overlap ends it on its last LF zero crossing before the next part,
     * same fade. Events on a lane can't overlap, so there's no true crossfade. Part 0's fade-in and the last part's
     * fade-out are reported as 0: the caller keeps Bitwig's own there.
     */
    public static List<Part> parts(double[] t, double[] s, double end, Lf lf, Opts o) {
        int n = t.length;
        double[] st = new double[n], src = new double[n];
        st[0] = t[0];
        src[0] = s[0];
        for (int j = 1; j < n; j++) {
            double reach = Math.min(o.maxFade, Math.min(s[j] - s[j - 1], t[j] - t[j - 1]) / 2);
            src[j] = zero(lf, s[j], reach, o);
            st[j] = t[j] - (s[j] - src[j]);
        }
        List<Part> out = new ArrayList<>();
        double fi = 0;
        for (int k = 0; k < n; k++) {
            double e, fo = 0, fiNext = 0;
            if (k + 1 == n) {
                e = end;
            } else {
                double natural = st[k] + (src[k + 1] - src[k]), next = st[k + 1];
                if (Math.abs(natural - next) < CONTINUOUS) {
                    e = next;
                } else {
                    double z;
                    if (natural < next) {
                        e = natural;
                        z = src[k + 1];
                    } else {
                        double at = src[k] + (next - st[k]);
                        z = zero(lf, at, o.maxFade, o);
                        e = next - (at - z);
                        if (e <= st[k] + EPS) { e = next; z = at; }
                    }
                    fo = fadeOut(lf, z, o);
                    fiNext = fadeInAtZero(lf, src[k + 1], o);
                }
                fo = Math.max(fo, envelopeFade(e - st[k], o));
            }
            double half = (e - st[k]) / 2, pre = t[k] - st[k];
            if (pre > 0) fi = Math.min(fi, Math.max(pre, 0.0005)); // the fade-in ends before the onset: attack untouched
            out.add(new Part(st[k], e, src[k], Math.min(fi, half), Math.min(fo, half)));
            fi = fiNext;
        }
        return out;
    }
}
