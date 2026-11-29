package io.github.fatyzzz.audioquantize.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Onset-based audio quantize, no Bitwig types. All positions are timeline beats. {@link #buildMap} turns onsets into a
 * monotonic time map (source beat -> target beat, identity outside [lo, hi]); {@link #apply} uses that map to move a
 * list of warp markers. The same map applied to several events keeps them phase-locked.
 */
public final class AudioQuantCore {
    private AudioQuantCore() {}

    static final double EPS = 1e-6;

    /**
     * Default catch window for Stretch events, % of half a grid step. 80: a 30 ms push at 140 BPM (0.07 beat, 56 % of
     * half a 1/16, plus Bitwig's onset lag) still moves; 100 there sent near-midway hits against the stretch limit
     * (8.0 ms mean error vs 5.4 on the demo loop). Slice events catch every hit, see AudioQuantizer.params.
     */
    public static final int DEFAULT_CATCH = 80;

    /**
     * Fallback Auto warp mode (Material decides when the file decodes): percussive with 3.6+ of Bitwig's onsets a second, else sustained
     * (Stretch). Measured live on Bitwig's onsets (test/aq_auto.py): drum loops 4.2 to 8.7 a second (a 70 BPM hat
     * loop the fewest), vocal loops 0.5 to 3.2, pads 0.2 to 0.8. Bitwig scales onset strengths to the strongest, and
     * vocals and drums had the same spread there, so only the count helps. fatyzzz-slice's Auto tail
     * (slice/core/Tail.java) was tried as the reference: it picks Beats+ for vocal loops too (fine for a tail, not
     * for this). A file under a quarter second counts as a quarter second, so a one-shot with one hit is percussive.
     * A sparse drum loop (half-time, under 3.6 onsets a second) gets Elastique Pro here, so it's only the fallback.
     */
    public static boolean percussive(int onsets, double seconds) {
        return onsets / Math.max(seconds, 0.25) >= 3.6;
    }

    /** One detected onset: position in beats, Bitwig strength (0..1). */
    public record Onset(double beat, double strength) {}

    /** One map point: a source position and where it goes. */
    public record Point(double src, double dst) {}

    /** A warp marker: content position in beats and the audio time (seconds) pinned there. */
    public record Marker(double beat, double seconds) {}

    /** The position dSeconds of audio away from beat (negative = earlier), in beats. */
    public interface Timebase {
        double offset(double beat, double dSeconds);
    }

    /** Grid lines, as Bitwig's klW: nearest line (MgQ), next line strictly after (unz), previous strictly before (byf). */
    public interface Grid {
        double nearest(double x);
        double next(double x);
        double prev(double x);
    }

    /**
     * Bitwig's swung grid fG(step, swing): the union of lines every 2*step and the same lines shifted by
     * step + swing*step*2/3 (fG.&lt;init&gt;: new SZu(2s) and new GoC(that, s + swing*s*2/3)). swing 0 = straight.
     */
    public static Grid swungGrid(double step, double swing) {
        double period = 2 * step, odd = step + swing * step * 2 / 3;
        return new Grid() {
            double[] around(double x) {
                long k = (long) Math.floor(x / period);
                double[] l = new double[8];
                for (int i = 0; i < 4; i++) {
                    l[2 * i] = (k + i - 2) * period;
                    l[2 * i + 1] = (k + i - 2) * period + odd;
                }
                java.util.Arrays.sort(l);
                return l;
            }

            public double nearest(double x) {
                double best = Double.NaN;
                for (double l : around(x)) if (Double.isNaN(best) || Math.abs(l - x) <= Math.abs(best - x)) best = l;
                return best;
            }

            public double next(double x) {
                for (double l : around(x)) if (l > x) return l;
                throw new IllegalStateException();
            }

            public double prev(double x) {
                double[] l = around(x);
                for (int i = l.length - 1; i >= 0; i--) if (l[i] < x) return l[i];
                throw new IllegalStateException();
            }
        };
    }

    /**
     * strength 0..1 (Bitwig's dialog amount times ours); humanize: Bitwig's humanize, a seeded random of
     * +-humanize/48 beat per grid line; catchWindow 0..1 (fraction of half the gap around the line; 1 = any distance);
     * cut: Bitwig's sensitivity cut (an onset must be stronger than 1 - sensitivity); minRel 0..1: an onset must also
     * reach cut + minRel*(strongest - cut); preSec/postSec: anchor distances (0 = no anchor); maxStretch &gt;= 1: no
     * segment gets longer or shorter than this ratio; deadZoneSec: hits closer than this to their line stay (still
     * pinned); maxMoveSec: no hit moves farther (0 = no limit); flamBeats: hits closer than this move as one, led by
     * the strongest (0 = off); smart: order-preserving DP matching instead of nearest line.
     */
    public record Params(double strength, double humanize, double catchWindow, double cut, double minRel,
                         double preSec, double postSec, double maxStretch, double deadZoneSec, double maxMoveSec,
                         double flamBeats, boolean smart) {}

    /** Onsets that pass both strength filters, sorted by position. */
    public static List<Onset> strong(List<Onset> onsets, Params p) {
        double max = Double.NEGATIVE_INFINITY;
        for (Onset o : onsets) if (o.strength() > p.cut()) max = Math.max(max, o.strength());
        double thr = p.cut() + p.minRel() * (max - p.cut());
        List<Onset> out = new ArrayList<>();
        for (Onset o : onsets) if (o.strength() > p.cut() && o.strength() >= thr - EPS) out.add(o);
        out.sort(Comparator.comparingDouble(Onset::beat));
        return out;
    }

    /** A flam group: hits that move rigidly together, led by the strongest. line NaN: not on a line. */
    static final class Group {
        final List<Double> hits = new ArrayList<>();
        Onset lead;
        double line = Double.NaN;
        boolean pinned; // stays where it is, but gets markers so its neighbours can't drag it
        double delta;
        double pre = Double.NaN, post = Double.NaN;
        double at; // where the lead is judged for matching: see ONSET_LAG_SEC

        double first() { return hits.get(0); }
        double last() { return hits.get(hits.size() - 1); }
        boolean used() { return pinned || !Double.isNaN(line); }

        List<Double> points() {
            List<Double> pts = new ArrayList<>();
            if (!Double.isNaN(pre)) pts.add(pre);
            pts.addAll(hits);
            if (!Double.isNaN(post)) pts.add(post);
            return pts;
        }
    }

    /** Hits closer than flamBeats to the previous one join its group. */
    static List<Group> groups(List<Onset> hits, double flamBeats) {
        List<Group> out = new ArrayList<>();
        Group g = null;
        for (Onset o : hits) {
            if (g == null || o.beat() - g.last() >= flamBeats - EPS || flamBeats <= 0) {
                g = new Group();
                out.add(g);
            }
            g.hits.add(o.beat());
            if (g.lead == null || o.strength() > g.lead.strength()) g.lead = o;
        }
        for (Group h : out) h.at = h.lead.beat();
        return out;
    }

    /** Half the smaller gap next to a line. */
    static double half(Grid grid, double line) {
        return Math.min(line - grid.prev(line), grid.next(line) - line) / 2;
    }

    /**
     * Nearest: each lead goes to its nearest line, beyond the catch window it is pinned; one winner per line by
     * strength*(1-dist/half)^2, losers ride along. Public for the tests.
     */
    static void matchNearest(List<Group> gs, Params p, Grid grid) {
        Map<Double, Group> winner = new HashMap<>();
        Map<Group, Double> score = new HashMap<>();
        for (Group g : gs) {
            double x = g.at, line = grid.nearest(x), h = half(grid, line), d = Math.abs(x - line);
            if (d > p.catchWindow() * h + EPS) { g.pinned = true; continue; }
            double prox = Math.max(0, 1 - d / h), sc = g.lead.strength() * prox * prox;
            score.put(g, sc);
            Group have = winner.get(line);
            if (have == null || sc > score.get(have)) winner.put(line, g);
        }
        for (var e : winner.entrySet()) e.getValue().line = e.getKey();
    }

    /**
     * Bitwig reports an onset about 5 ms after the attack starts (the demo loop's nudged hits: 4-9 ms), so a hit is
     * matched as if that much earlier; it decides near-midway hits the way they sound (a +25 ms push at 140 BPM
     * reported 0.125 beat late went to the line after). Markers still go on the reported onset.
     */
    static final double ONSET_LAG_SEC = 0.004;

    static final double LAMBDA = 4, KAPPA = 0.3, RHO = 0.5;
    static final int LOOKBACK = 16;

    /**
     * Smart: order-preserving DP over leads that pass the catch window (the others are pinned). Candidates: the
     * nearest line and the second nearest. cost = (dist/half)^2 - LAMBDA*s, skip = -LAMBDA*KAPPA*s (s normalised to
     * the strongest), plus RHO*((offset - previous offset)/half)^2 between consecutive matched hits (drift penalty).
     * Lines strictly increase with the hits; a skipped hit takes its nearest line if that keeps the order, else rides
     * along.
     */
    static void matchSmart(List<Group> gs, Params p, Grid grid) {
        List<Group> c = new ArrayList<>();
        double maxS = 0;
        for (Group g : gs) {
            double x = g.at, line = grid.nearest(x);
            if (Math.abs(x - line) > p.catchWindow() * half(grid, line) + EPS) { g.pinned = true; continue; }
            c.add(g);
            maxS = Math.max(maxS, g.lead.strength());
        }
        int n = c.size();
        if (n == 0) return;
        double[][] line = new double[n][2], u = new double[n][2], off = new double[n][2], hf = new double[n][2];
        double[] skip = new double[n], skipPrefix = new double[n + 1];
        for (int i = 0; i < n; i++) {
            double x = c.get(i).at, l1 = grid.nearest(x), h = half(grid, l1);
            double l2 = x >= l1 ? grid.next(l1) : grid.prev(l1);
            double s = maxS > 0 ? c.get(i).lead.strength() / maxS : 1;
            line[i][0] = l1; line[i][1] = l2;
            for (int k = 0; k < 2; k++) {
                u[i][k] = (line[i][k] - x) / h; // signed, in halves
                off[i][k] = x - line[i][k];
                hf[i][k] = h;
            }
            skip[i] = -LAMBDA * KAPPA * s;
            skipPrefix[i + 1] = skipPrefix[i] + skip[i];
            u[i][0] = u[i][0] * u[i][0] - LAMBDA * s; // reuse as the match cost
            u[i][1] = Math.abs(u[i][1]) > 2 + EPS ? Double.POSITIVE_INFINITY : u[i][1] * u[i][1] - LAMBDA * s;
        }
        double[][] best = new double[n][2];
        int[][] from = new int[n][2]; // -1: start; else i'*2+k'
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < 2; k++) {
                best[i][k] = Double.POSITIVE_INFINITY;
                if (u[i][k] == Double.POSITIVE_INFINITY) continue;
                double b = skipPrefix[i];
                int f = -1;
                for (int j = Math.max(0, i - LOOKBACK); j < i; j++) {
                    for (int q = 0; q < 2; q++) {
                        if (best[j][q] == Double.POSITIVE_INFINITY || line[j][q] >= line[i][k] - EPS) continue;
                        double dr = (off[i][k] - off[j][q]) / hf[i][k];
                        double v = best[j][q] + skipPrefix[i] - skipPrefix[j + 1] + RHO * dr * dr;
                        if (v < b) { b = v; f = j * 2 + q; }
                    }
                }
                best[i][k] = b + u[i][k];
                from[i][k] = f;
            }
        }
        double total = skipPrefix[n];
        int end = -1;
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < 2; k++) {
                double v = best[i][k] + skipPrefix[n] - skipPrefix[i + 1];
                if (v < total - 1e-12) { total = v; end = i * 2 + k; }
            }
        }
        while (end >= 0) {
            int i = end / 2, k = end % 2;
            c.get(i).line = line[i][k];
            end = from[i][k];
        }
        // A skipped hit whose nearest line no neighbour took gets it: riding along left it between two lines (the
        // demo's +25 ms push at beat 13.87 stayed 30 ms off, Bitwig's quantize snaps it).
        double prevLine = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            Group g = c.get(i);
            if (!Double.isNaN(g.line)) { prevLine = g.line; continue; }
            double l = line[i][0], nextLine = Double.POSITIVE_INFINITY;
            for (int j = i + 1; j < n; j++) if (!Double.isNaN(c.get(j).line)) { nextLine = c.get(j).line; break; }
            if (l > prevLine + EPS && l < nextLine - EPS) { g.line = l; prevLine = l; }
        }
    }

    /**
     * The time map for these onsets, inside (lo, hi): qualifying hits grouped into flams, matched to lines, each
     * group moved strength of the way (dead zone, max move, humanize), with rigid pre/post anchors, stretch clamped.
     * Every matched or pinned hit is a point, moved or not. Returns the points sorted by source, including (lo, lo)
     * and (hi, hi).
     */
    public static List<Point> buildMap(List<Onset> onsets, Params p, Grid grid, Timebase tb, double lo, double hi) {
        if (!(hi > lo)) throw new IllegalArgumentException("bad range");
        List<Onset> hits = new ArrayList<>();
        for (Onset o : strong(onsets, p)) if (o.beat() > lo + EPS && o.beat() < hi - EPS) hits.add(o);
        List<Group> all = groups(hits, p.flamBeats());
        for (Group g : all) g.at = tb.offset(g.lead.beat(), -ONSET_LAG_SEC);
        if (p.smart()) matchSmart(all, p, grid); else matchNearest(all, p, grid);
        List<Group> gs = new ArrayList<>();
        for (Group g : all) if (g.used()) gs.add(g);

        for (Group g : gs) {
            if (g.pinned) continue;
            double x = g.lead.beat(), full = g.line - x;
            double dead = Math.abs(tb.offset(x, p.deadZoneSec()) - x);
            if (Math.abs(full) < dead - EPS) continue; // already tight: leave it, but pinned
            double d = p.strength() * full;
            if (p.humanize() != 0) {
                d += (new Random(Double.doubleToLongBits(g.line)).nextDouble() - 0.5) / 24 * p.humanize();
            }
            if (p.maxMoveSec() > 0) {
                double lim = Math.abs(tb.offset(x, p.maxMoveSec()) - x);
                d = Math.max(-lim, Math.min(lim, d));
            }
            g.delta = d;
        }

        // Anchors for moving groups, only where the segment to the neighbour leaves room for both plus 5 ms.
        if (p.preSec() > 0 || p.postSec() > 0) {
            for (int i = 0; i < gs.size(); i++) {
                Group g = gs.get(i);
                if (g.pinned) continue;
                double left = i > 0 ? gs.get(i - 1).last() : lo, right = i + 1 < gs.size() ? gs.get(i + 1).first() : hi;
                double room = p.preSec() + p.postSec() + 0.005;
                if (p.preSec() > 0 && g.first() - left >= tb.offset(left, room) - left - EPS) g.pre = tb.offset(g.first(), -p.preSec());
                if (p.postSec() > 0 && right - g.last() >= tb.offset(g.last(), room) - g.last() - EPS) g.post = tb.offset(g.last(), p.postSec());
            }
            for (int i = 0; i < gs.size(); i++) { // never past a neighbour or the range
                Group g = gs.get(i);
                double left = i > 0 ? end(gs.get(i - 1)) : lo, right = i + 1 < gs.size() ? gs.get(i + 1).first() : hi;
                if (!(g.pre > left + EPS && g.pre < g.first() - EPS)) g.pre = Double.NaN;
                if (!(g.post < right - EPS && g.post > g.last() + EPS)) g.post = Double.NaN;
            }
            for (int i = 0; i + 1 < gs.size(); i++) {
                Group a = gs.get(i), b = gs.get(i + 1);
                double bStart = Double.isNaN(b.pre) ? b.first() : b.pre;
                if (!Double.isNaN(a.post) && a.post >= bStart - EPS) a.post = Double.NaN;
            }
        }

        // Clamp: halve the deltas next to any bad segment until every segment is within the ratio (identity is).
        double maxR = Math.max(1, p.maxStretch());
        for (int pass = 0; ; pass++) {
            List<Point> pts = new ArrayList<>();
            List<Group> owner = new ArrayList<>();
            pts.add(new Point(lo, lo));
            owner.add(null);
            for (Group g : gs) {
                for (double s : g.points()) { pts.add(new Point(s, s + g.delta)); owner.add(g); }
            }
            pts.add(new Point(hi, hi));
            owner.add(null);
            List<Group> shrink = new ArrayList<>();
            Group weak = null;
            boolean dropped = false;
            for (int i = 0; i + 1 < pts.size(); i++) {
                double ds = pts.get(i + 1).src() - pts.get(i).src();
                double r = (pts.get(i + 1).dst() - pts.get(i).dst()) / ds;
                if (!(r <= maxR + 1e-9 && r >= 1 / maxR - 1e-9)) {
                    // A short gap between two anchors: drop the anchors first, halving would leave both hits off
                    // the grid (two opposite 1/64 moves 45 ms apart broke 150 % and stopped both halfway).
                    Group a = owner.get(i), b = owner.get(i + 1);
                    if (a != null && a != b && pts.get(i).src() == a.post) { a.post = Double.NaN; dropped = true; }
                    if (b != null && a != b && pts.get(i + 1).src() == b.pre) { b.pre = Double.NaN; dropped = true; }
                    if (dropped) continue;
                    // Two hits too close for both moves: the weaker one rides along instead of both stopping
                    // halfway (a ghost note 0.1 beat before a snare pulled the snare 3 ms off its line).
                    // (only a clearly worse fit: two equal hits still share the clamp)
                    if (a != null && b != null && a != b && weak == null) {
                        double fa = fit(a, grid), fb = fit(b, grid);
                        if (fa < fb / 2) weak = a; else if (fb < fa / 2) weak = b;
                    }
                    if (owner.get(i) != null) shrink.add(owner.get(i));
                    if (owner.get(i + 1) != null) shrink.add(owner.get(i + 1));
                }
            }
            if (dropped) continue;
            if (shrink.isEmpty()) return pts;
            if (weak != null) { gs.remove(weak); continue; }
            for (Group g : new java.util.HashSet<>(shrink)) g.delta = pass >= 60 ? 0 : g.delta / 2;
        }
    }

    /** How well a group sits on its line: strength * (1 - dist/half)^2, pinned groups by strength alone. */
    private static double fit(Group g, Grid grid) {
        if (Double.isNaN(g.line)) return g.lead.strength();
        double prox = Math.max(0, 1 - Math.abs(g.at - g.line) / half(grid, g.line));
        return g.lead.strength() * prox * prox;
    }

    private static double end(Group g) {
        return Double.isNaN(g.post) ? g.last() : g.post;
    }

    /** The map at x: linear between points, identity outside them. */
    public static double map(List<Point> map, double x) {
        if (map.isEmpty() || x <= map.get(0).src() || x >= map.get(map.size() - 1).src()) return x;
        for (int i = 0; i + 1 < map.size(); i++) {
            Point a = map.get(i), b = map.get(i + 1);
            if (x <= b.src()) return a.dst() + (x - a.src()) * (b.dst() - a.dst()) / (b.src() - a.src());
        }
        return x;
    }

    /** The interior map points that move. */
    public static List<Point> moved(List<Point> map) {
        List<Point> out = new ArrayList<>();
        for (int i = 1; i + 1 < map.size(); i++) if (Math.abs(map.get(i).dst() - map.get(i).src()) > EPS) out.add(map.get(i));
        return out;
    }

    /** Converts a content beat of one event to the audio second it currently plays (its warp). */
    public interface Warp {
        double secondsAt(double contentBeat);
    }

    /**
     * Bitwig's edge markers (Tjg "Stretch Note Start" path): a marker at the content end unless one sits exactly
     * there, the same at the content start; seconds from the event's current warp. Sorted by beat.
     */
    public static List<Marker> withEdges(List<Marker> markers, double start, double end, Warp warp) {
        List<Marker> out = new ArrayList<>(markers);
        if (out.stream().noneMatch(m -> Math.abs(m.beat() - end) < EPS)) out.add(new Marker(end, warp.secondsAt(end)));
        if (out.stream().noneMatch(m -> Math.abs(m.beat() - start) < EPS)) out.add(new Marker(start, warp.secondsAt(start)));
        out.sort(Comparator.comparingDouble(Marker::beat));
        return out;
    }

    /**
     * New warp markers of one event. Every map point inside the event's markers becomes a marker, moved or not, so
     * pinned hits and the ends of a shared (phase-locked) range stay exactly where the map puts them. markers: its
     * current markers (content beats, sorted, the first and last stay); origin: timeline beat of content beat 0;
     * keepInterior: false drops the user's interior markers instead of moving them along. Throws if the result
     * would not be strictly increasing in beats and seconds (e.g. reversed audio).
     */
    public static List<Marker> apply(List<Point> map, List<Marker> markers, double origin, Warp warp,
                                     boolean keepInterior) {
        if (markers.size() < 2) throw new IllegalStateException("event has fewer than two warp markers");
        Marker first = markers.get(0), last = markers.get(markers.size() - 1);
        List<Marker> out = new ArrayList<>();
        out.add(first);
        List<Double> taken = new ArrayList<>();
        for (Point pt : map) {
            double c = pt.src() - origin;
            if (c <= first.beat() + EPS || c >= last.beat() - EPS) continue;
            out.add(new Marker(pt.dst() - origin, warp.secondsAt(c)));
            taken.add(c);
        }
        if (keepInterior) {
            for (int i = 1; i + 1 < markers.size(); i++) {
                Marker m = markers.get(i);
                double c = m.beat();
                boolean dup = false;
                for (double t : taken) if (Math.abs(t - c) < 1e-4) dup = true;
                if (!dup) out.add(new Marker(map(map, c + origin) - origin, m.seconds()));
            }
        }
        out.add(last);
        out.sort(Comparator.comparingDouble(Marker::seconds));
        for (int i = 0; i + 1 < out.size(); i++) {
            if (!(out.get(i + 1).beat() > out.get(i).beat() + EPS && out.get(i + 1).seconds() > out.get(i).seconds() + 1e-7)) {
                throw new IllegalStateException("warp markers would cross at " + out.get(i));
            }
        }
        if (out.get(0) != first || out.get(out.size() - 1) != last) throw new IllegalStateException("ends moved");
        return out;
    }
}
