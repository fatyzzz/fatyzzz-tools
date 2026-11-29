package io.github.fatyzzz.trackpad.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleUnaryOperator;

/**
 * Soft snap ("magnetic detents") for one trackpad value edit. Detent positions are in drag units (the value Bitwig's
 * drag dPz accumulates), motion in drag pixels, k = drag units per pixel.
 *
 * <p>A move that crosses a detent stops exactly on it; the rest of that move and every following one pile up in a hold
 * until they pass zone x weight pixels (either direction), then only the excess moves on, so the release never jumps.
 * Scrolling faster than the flick speed (averaged over about {@link #SPEED_NS}) and inertia pass straight through (and
 * drop a hold). Fine (Shift) never snaps.
 * One instance per edit, UI thread.
 */
public final class Snap {
    /** Weight of the main detent (0 dB, center, default value): its hold is this much longer. */
    public static final double STRONG = 1.5;
    /** Detents closer than this many zones (in pixels) are thinned out, strongest kept: never a wall of detents. */
    static final double MIN_GAP_ZONES = 2;
    /** Snap setting values. */
    public static final int OFF = 0, VOLUME_PAN = 1, ALL = 2;

    private final double[] at, weight;
    private final double zonePx, flickPxPerNs;
    /** Time constant of the scroll speed estimate. */
    public static final long SPEED_NS = 50_000_000L;

    private int held = -1;
    private double acc, recent;
    private long lastNs;
    private boolean caught;
    private int crossings, snaps;
    private String missed;

    /** pos/w: detents and weights in any order; k: drag units per pixel; flickPxPerNs: faster moves pass through. */
    public Snap(double[] pos, double[] w, double k, double zonePx, double flickPxPerNs) {
        this.zonePx = zonePx;
        this.flickPxPerNs = flickPxPerNs;
        Integer[] order = new Integer[pos.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Double.compare(w[b], w[a])); // strongest first, stable
        List<double[]> kept = new ArrayList<>();
        for (int i : order) {
            boolean room = true;
            for (double[] d : kept) room &= Math.abs(d[0] - pos[i]) / k >= MIN_GAP_ZONES * zonePx;
            if (room) kept.add(new double[] {pos[i], w[i]});
        }
        kept.sort((a, b) -> Double.compare(a[0], b[0]));
        at = new double[kept.size()];
        weight = new double[kept.size()];
        for (int i = 0; i < at.length; i++) {
            at[i] = kept.get(i)[0];
            weight[i] = kept.get(i)[1];
        }
    }

    /** The detents left after thinning, ascending. */
    public double[] positions() {
        return at.clone();
    }

    /**
     * One move from drag position p by px pixels at time now. Returns the pixels to pass on. After a catch
     * ({@link #caught()}) the returned pixels reach {@link #heldAt()}; set the drag there exactly instead.
     */
    public double move(double p, double px, double k, long now, boolean fine) {
        return move(p, px, k, now, fine, false);
    }

    /** coast: the move comes from inertia (momentum phase), which always passes through like a flick. */
    public double move(double p, double px, double k, long now, boolean fine, boolean coast) {
        caught = false;
        // leaky sum of recent |px| (time constant SPEED_NS): events bunched into one UI frame don't look fast
        recent = recent * (lastNs == 0 ? 0 : Math.exp(-Math.max(0, now - lastNs) / (double) SPEED_NS)) + Math.abs(px);
        lastNs = now;
        boolean fast = coast || recent / SPEED_NS > flickPxPerNs;
        if (held >= 0) {
            if (fine || fast) {
                held = -1;
                return px;
            }
            acc += px;
            double z = zonePx * weight[held];
            if (Math.abs(acc) <= z) return 0;
            held = -1;
            return acc - Math.copySign(z, acc); // continue from the detent with the excess only
        }
        double q = p + px * k;
        int hit = -1;
        if (px > 0) {
            for (int i = 0; i < at.length && hit < 0; i++) if (at[i] > p && at[i] <= q) hit = i;
        } else if (px < 0) {
            for (int i = at.length - 1; i >= 0 && hit < 0; i--) if (at[i] < p && at[i] >= q) hit = i;
        }
        if (hit < 0) return px;
        crossings++;
        if (fine || fast) {
            missed = fine ? "shift" : coast ? "momentum" : "too fast";
            return px;
        }
        double to = (at[hit] - p) / k, z = zonePx * weight[hit];
        acc = Math.max(-z / 2, Math.min(z / 2, px - to)); // a coarse event's leftover counts, at most half the hold
        held = hit;
        caught = true;
        snaps++;
        return to;
    }

    /** Detents crossed so far (caught or passed), detents caught, and why the last passed one was passed (or null). */
    public int crossings() {
        return crossings;
    }

    public int snaps() {
        return snaps;
    }

    public String missed() {
        return missed;
    }

    /** Whether the last move caught a detent (haptic tick, exact landing). */
    public boolean caught() {
        return caught;
    }

    /** The detent being held, NaN when none. */
    public double heldAt() {
        return held >= 0 ? at[held] : Double.NaN;
    }

    // ---- detent lists (display units -> normalized 0..1)

    /**
     * Round dB values strictly inside (lo, hi): every 1 dB from -12 to +6, every 3 dB from -30 to -12 and above +6,
     * every 6 dB from -60 to -30. The range ends (-inf, the top) already stop the value and need no detent.
     */
    public static double[] volumeDb(double lo, double hi) {
        List<Double> out = new ArrayList<>();
        for (int db = -60; db <= 48; db++) {
            boolean round = db >= -12 && db <= 6 || db % 3 == 0 && (db >= -30 || db > 6) || db % 6 == 0;
            if (round && db > lo && db < hi) out.add((double) db);
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /** Normalized n in [0, 1] where the increasing f reaches target (bisection). */
    public static double inverse(DoubleUnaryOperator f, double target) {
        double lo = 0, hi = 1;
        for (int i = 0; i < 64; i++) {
            double mid = (lo + hi) / 2;
            if (f.applyAsDouble(mid) < target) lo = mid;
            else hi = mid;
        }
        return (lo + hi) / 2;
    }

    /**
     * Detents of a parameter as {normalized positions, weights}. display: the parameter's display value of a
     * normalized position (null when unknown), decibel: its display unit is dB, defaultN: normalized default (NaN when
     * unknown), mode: {@link #VOLUME_PAN} or {@link #ALL}.
     */
    public static double[][] detents(DoubleUnaryOperator display, boolean decibel, double defaultN, int mode) {
        List<double[]> d = new ArrayList<>();
        double lo = display == null ? Double.NaN : display.applyAsDouble(0);
        double hi = display == null ? Double.NaN : display.applyAsDouble(1);
        boolean rising = lo < hi; // false for NaN: no display-based detents
        if (mode == OFF) return new double[2][0];
        if (rising && decibel) {
            for (double db : volumeDb(lo, hi)) d.add(new double[] {inverse(display, db), db == 0 ? STRONG : 1});
        } else if (rising && lo < 0 && hi > 0 && Math.abs(lo + hi) <= 1e-9 * Math.max(-lo, hi)) {
            d.add(new double[] {inverse(display, 0), STRONG}); // pan / bipolar: center
        } else if (mode == ALL) {
            for (double n : new double[] {0.25, 0.5, 0.75}) d.add(new double[] {n, 1});
        }
        if (mode == ALL && defaultN > 0 && defaultN < 1) {
            d.removeIf(x -> Math.abs(x[0] - defaultN) < 1e-9);
            d.add(new double[] {defaultN, STRONG});
        }
        double[][] r = new double[2][d.size()];
        for (int i = 0; i < d.size(); i++) {
            r[0][i] = d.get(i)[0];
            r[1][i] = d.get(i)[1];
        }
        return r;
    }
}
