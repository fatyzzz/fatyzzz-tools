package io.github.fatyzzz.tempo.core;

import java.util.ArrayList;
import java.util.List;

/**
 * "Tempo changes: Project tempo" (README): the project tempo automation that makes an event with warp markers play at
 * stretch ratio 1 everywhere, so the audio isn't stretched and every beat of the track is a beat of the project.
 * A model of what Bitwig's own Apply Tempo Curve to Arranger writes (master.lbk, macOS 6.1.7), which the mod calls
 * (Project): for each warp segment inside the event, a point at each end holding the segment's tempo (its
 * beats over its minutes), so the tempo is a step function, steps on the markers. Steady sections are one flat segment,
 * ramps a step per beat where the fitted curve moves, jumps one step. Here for the self-test, point counts and the
 * beat error report.
 */
public final class ProjectTempo {
    private ProjectTempo() {}

    /**
     * The points {project beat, bpm} for an event at lane beat start, len beats long, playing warp mk (content beat,
     * seconds) from content beat offset (content beat offset plays at start). As lbk: segments starting before the event
     * give their tempo to its start, the last tempo holds to its end.
     */
    public static double[][] points(double[][] mk, double start, double offset, double len) {
        List<double[]> out = new ArrayList<>();
        double end = start + len, prev = 0;
        boolean started = false, closed = false;
        for (int i = 0; i + 1 < mk.length; i++) {
            double p0 = mk[i][0] - offset + start, p1 = mk[i + 1][0] - offset + start;
            if (p0 > end) break;
            double min = (mk[i + 1][1] - mk[i][1]) / 60, bpm = (mk[i + 1][0] - mk[i][0]) / min;
            if (min <= 0) continue;
            if (p0 >= start) {
                if (!started && p0 > start) { // not with our maps: their first marker is content beat 0
                    out.add(new double[] {start, prev});
                    out.add(new double[] {p0, prev});
                }
                out.add(new double[] {p0, bpm});
                started = true;
            }
            if (started && p1 <= end) {
                out.add(new double[] {p1, bpm});
                if (p1 == end) {
                    closed = true;
                    break;
                }
            }
            prev = bpm;
        }
        if (mk.length > 0) {
            if (!started) out.add(new double[] {start, prev});
            if (!closed) out.add(new double[] {end, prev});
        }
        return out.toArray(new double[0][]);
    }

    /** Seconds from the first point to project beat p, tempo linear in beats between points (flat or a step in ours). */
    public static double seconds(double[][] pts, double p) {
        double t = 0;
        for (int i = 0; i + 1 < pts.length && p > pts[i][0]; i++) {
            double x0 = pts[i][0], x1 = Math.min(pts[i + 1][0], p), v0 = pts[i][1];
            if (x1 <= x0) continue;
            double v1 = v0 + (pts[i + 1][1] - v0) * (x1 - x0) / (pts[i + 1][0] - x0);
            t += Math.abs(v1 - v0) < 1e-12 ? 60 * (x1 - x0) / v0 : 60 * (x1 - x0) / (v1 - v0) * Math.log(v1 / v0);
        }
        double[] last = pts[pts.length - 1];
        if (p > last[0]) t += 60 * (p - last[0]) / last[1];
        return t;
    }

    /** Seconds in the file at content beat x on the piecewise-linear warp (as Bitwig plays it), beyond the ends extended. */
    public static double secAt(double[][] mk, double x) {
        int i = 1;
        while (i < mk.length - 1 && mk[i][0] < x) i++;
        double[] a = mk[i - 1], b = mk[i];
        return a[1] + (b[1] - a[1]) * (x - a[0]) / (b[0] - a[0]);
    }

    /**
     * The worst gap, in seconds, between where the project's tempo puts a whole content beat of the event and where the
     * warp plays it (both from the event start), over all whole beats inside the event.
     */
    public static double maxBeatError(double[][] mk, double start, double offset, double len) {
        double[][] pts = points(mk, start, offset, len);
        double zero = secAt(mk, offset), worst = 0;
        for (double b = Math.ceil(offset); b <= offset + len; b++)
            worst = Math.max(worst, Math.abs(seconds(pts, b - offset + start) - (secAt(mk, b) - zero)));
        return worst;
    }

    /**
     * Why an import may not set the project tempo by itself (null: it may). maps: the different tempo maps with tempo
     * changes the import brings; automated: the project tempo already has automation; others: other audio events on the
     * event's track overlap it (Bitwig's write would follow them too); onTimeline: the event plays on a track's timeline
     * (not in a launcher clip).
     */
    /**
     * How many songs these maps (with tempo changes) are: stems of one song are mapped one by one and may differ a little,
     * so two maps are one song with the same joins and each section's tempo within 1 %.
     */
    public static int songs(List<TempoMap.Result> maps) {
        List<TempoMap.Result> seen = new ArrayList<>();
        for (TempoMap.Result m : maps) if (seen.stream().noneMatch(s -> sameSong(s, m))) seen.add(m);
        return seen.size();
    }

    static boolean sameSong(TempoMap.Result a, TempoMap.Result b) {
        if (a.sections().size() != b.sections().size() || !a.joins().equals(b.joins())) return false;
        for (int i = 0; i < a.sections().size(); i++) {
            double x = a.sections().get(i).bpm(), y = b.sections().get(i).bpm();
            if (Math.abs(x - y) > 0.01 * Math.min(x, y)) return false;
        }
        return true;
    }

    public static String refusal(int maps, boolean automated, boolean onTimeline, int others) {
        if (maps > 1) return "this import brings " + maps + " files with tempo changes";
        if (!onTimeline) return "the file went into a launcher clip";
        if (automated) return "the project tempo already has automation";
        if (others > 0) return "other audio on the track overlaps the new event";
        return null;
    }
}
