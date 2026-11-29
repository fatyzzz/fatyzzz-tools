package io.github.fatyzzz.trim;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Where each event's edge goes. Bitwig-free, so the self-test covers the stem rules. */
final class TrimPlan {
    private TrimPlan() {}

    /**
     * One event's edge. edge: its start (or end) on the timeline; target: where the first (last) sound plus margin
     * is, NaN when the event is silent; gapSec: the silence between edge and target, in seconds of audio; fade:
     * it has a fade on that edge.
     */
    record Ev(double edge, double target, double gapSec, boolean fade) {}

    /**
     * Which events a late check result goes to (GapHooks.late): an event and its copies made while the check ran. The
     * placed ones when any is placed (the unplaced source of a placed copy is never placed itself), else all of them
     * (not placed yet, or a drag in the air). So each final event gets it once.
     */
    static <T> List<T> lateTargets(List<T> events, java.util.function.Predicate<T> placed) {
        List<T> p = events.stream().filter(placed).toList();
        return p.isEmpty() ? events : p;
    }

    /** A planned content offset change (NaN: none) changes the event: only then does a late result open an undo step. */
    static boolean changes(double from, double to) {
        return !Double.isNaN(to) && to != from;
    }

    /** Edges closer than this count as the same (stems imported together), in beats. */
    static final double SAME_EDGE = 1e-6;

    /**
     * The new edge per event, NaN where it stays. Together (not separate): events whose edge is the same form a
     * group trimmed to one point, the earliest first sound (start) or latest last sound (end) among them, so their
     * edges stay aligned. A group (or a single event) is left alone when any member has a fade on that edge, or the
     * shortest silence is under minGapSec. Silent events are never trimmed. Edges only move inwards.
     */
    static double[] plan(List<Ev> evs, boolean start, boolean separate, double minGapSec) {
        double[] out = new double[evs.size()];
        java.util.Arrays.fill(out, Double.NaN);
        Map<Object, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < evs.size(); i++) {
            Object key = separate ? (Object) i : Math.round(evs.get(i).edge() / SAME_EDGE);
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
        }
        for (List<Integer> g : groups.values()) {
            double target = Double.NaN, gap = Double.POSITIVE_INFINITY;
            boolean fade = false;
            for (int i : g) {
                Ev e = evs.get(i);
                fade |= e.fade();
                if (Double.isNaN(e.target())) continue;
                target = Double.isNaN(target) ? e.target() : start ? Math.min(target, e.target()) : Math.max(target, e.target());
                gap = Math.min(gap, e.gapSec());
            }
            if (fade || Double.isNaN(target) || gap < minGapSec) continue;
            for (int i : g) {
                Ev e = evs.get(i);
                if (!Double.isNaN(e.target()) && (start ? target > e.edge() : target < e.edge())) out[i] = target;
            }
        }
        return out;
    }
}
