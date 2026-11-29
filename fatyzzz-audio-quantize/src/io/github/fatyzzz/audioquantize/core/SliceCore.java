package io.github.fatyzzz.audioquantize.core;

import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Point;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.DoubleUnaryOperator;

/** Slice planning, no Bitwig types: where to cut one event, where each slice goes, how long it is, its fades. */
public final class SliceCore {
    private SliceCore() {}

    static final double EPS = 1e-9;

    /** One slice: source start, target start, target end, fades (all in beats). */
    public record Slice(double src, double dst, double end, double fadeIn, double fadeOut) {}

    /** Constant lengths, see the other plan. */
    public static List<Slice> plan(double start, double end, List<Point> cuts, double minLen, double fade) {
        return plan(start, end, cuts, x -> minLen, x -> fade);
    }

    /**
     * Slices of the event [start, end): a cut at every cut's src, each slice moved to its cut's dst. A slice never
     * plays past its own audio: it ends at the next slice's dst or after its own source length, whichever is first
     * (a gap is left when the next slice moved later; the last slice keeps its own length). Cuts closer than minLen
     * to the previous cut or the event end are dropped, as are cuts whose target would sit closer than minLen to the
     * previous target (the audio stays in the slice before). A cut within minLen after the start moves the first
     * slice instead. fade goes on both sides of every cut, at most half the slice. minLen and fade: beats at a
     * position (they are fixed times, so their beats depend on the tempo there).
     */
    public static List<Slice> plan(double start, double end, List<Point> cuts, DoubleUnaryOperator minLen,
                                   DoubleUnaryOperator fade) {
        List<Point> sorted = new ArrayList<>(cuts);
        sorted.sort(Comparator.comparingDouble(Point::src));
        double head = start;
        boolean headSet = false;
        List<Point> keep = new ArrayList<>();
        for (Point c : sorted) {
            double min = minLen.applyAsDouble(c.src());
            if (c.src() < start - EPS || c.src() > end - min + EPS) continue;
            if (c.src() < start + minLen.applyAsDouble(start) - EPS) {
                if (!headSet) head = start + c.dst() - c.src();
                headSet = true;
                continue;
            }
            if (!keep.isEmpty() && c.src() - keep.get(keep.size() - 1).src() < min - EPS) continue;
            keep.add(c);
        }
        for (boolean changed = true; changed; ) {
            changed = false;
            double prev = head;
            for (int i = 0; i < keep.size(); i++) {
                if (keep.get(i).dst() - prev < minLen.applyAsDouble(prev) - EPS) { keep.remove(i); changed = true; break; }
                prev = keep.get(i).dst();
            }
        }
        List<Slice> out = new ArrayList<>();
        int n = keep.size() + 1;
        for (int k = 0; k < n; k++) {
            double src = k == 0 ? start : keep.get(k - 1).src(), dst = k == 0 ? head : keep.get(k - 1).dst();
            double own = dst + (k + 1 < n ? keep.get(k).src() : end) - src;
            double e = k + 1 < n ? Math.min(keep.get(k).dst(), own) : own, half = (e - dst) / 2;
            out.add(new Slice(src, dst, e, k > 0 ? Math.min(fade.applyAsDouble(dst), half) : 0,
                    k + 1 < n ? Math.min(fade.applyAsDouble(e), half) : 0));
        }
        return out;
    }
}
