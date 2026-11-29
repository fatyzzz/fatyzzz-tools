package io.github.fatyzzz.tempo.core;

import static io.github.fatyzzz.tempo.core.TempoSelfTest.check;
import static io.github.fatyzzz.tempo.core.TempoSelfTest.hit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** TempoMap on synthetic drums with known beat times (called from TempoSelfTest; main prints the numbers alone). */
public class TempoMapTest {
    static final int SR = 22050;

    public static void main(String[] a) {
        run();
    }

    static void run() {
        segmentation();
        markers();
        // steady songs stay one tempo (and an import's whole BPM stands)
        TempoMap.Result st = map(beats(t -> 128, 200, 0), 0, -1);
        check("map: steady 128 is one tempo: " + st.log(), st.kind() == TempoMap.Kind.STEADY && Math.abs(st.first() - 128) < 0.05);
        TempoMap.Result st2 = map(beats(t -> 174, 300, 0.3), 0, -1);
        check("map: steady 174, starts mid-beat: " + st2.log(), st2.kind() == TempoMap.Kind.STEADY && Math.abs(st2.first() - 174) < 0.05);
        TempoMap.Result j = map(beats(t -> 90.5, 150, 0), 0.003, 90.5);
        check("map: steady 90.5 with 3 ms jitter, the import's octave: " + j.log(), j.kind() == TempoMap.Kind.STEADY && Math.abs(j.first() - 90.5) < 0.05);

        // 140 for 16 bars, a ramp to 172 over 8 bars, 172 for 32 bars
        double[] rb = beats(b -> b < 64 ? 140 : b < 96 ? 140 + 32 * (b - 64) / 32 : 172, 64 + 32 + 128, 0);
        TempoMap.Result r = map(rb, 0, -1);
        check("map: 140 -> ramp -> 172: " + r.log(), r.kind() == TempoMap.Kind.CHANGES && r.sections().size() == 2
                && Math.abs(r.sections().get(0).bpm() - 140) < 0.05 && Math.abs(r.sections().get(1).bpm() - 172) < 0.05
                && r.joins().get(0).equals("ramp") && TempoMap.writable(r.markers()) && !r.single() && r.first() == r.sections().get(0).bpm());
        double[] e = errors(r, rb);
        check(String.format(java.util.Locale.ROOT, "map: ramp beats on the grid, p95 %.1f ms, max %.1f ms", e[0], e[1]), e[0] < 5 && e[1] < 20);

        // a straight switch (DnB intro at 170, then 140 halftime-free section)
        double[] jb = beats(b -> b < 96 ? 170 : 140, 96 + 128, 0);
        TempoMap.Result js = map(jb, 0, -1);
        check("map: 170 -> 140 switch: " + js.log(), js.kind() == TempoMap.Kind.CHANGES && js.sections().size() == 2
                && Math.abs(js.sections().get(1).bpm() - 140) < 0.05);
        e = errors(js, jb);
        check(String.format(java.util.Locale.ROOT, "map: switch beats on the grid, p95 %.1f ms, max %.1f ms", e[0], e[1]), e[0] < 5 && e[1] < 20);

        // live playing: 100 BPM wandering +-2 % over 40 s, no stable sections
        double[] lb = beats(b -> 100 * (1 + 0.02 * Math.sin(2 * Math.PI * b / 67)), 260, 0);
        TempoMap.Result lv = map(lb, 0.004, -1);
        check("map: live drift is variable: " + lv.log(), lv.kind() == TempoMap.Kind.VARIABLE && !lv.single()
                && lv.log().startsWith("variable tempo 9"));
    }

    /** The segmentation on its own, from window tempos. */
    static void segmentation() {
        double[] v = new double[40];
        Arrays.fill(v, 0, 18, 140);
        for (int i = 18; i < 24; i++) v[i] = 140 + 32 * (i - 17) / 7.0;
        Arrays.fill(v, 24, 40, 172);
        v[5] = Double.NaN; // a window without pulse doesn't split a section
        v[30] = 172.3; // within +-0.3 %
        List<int[]> s = TempoMap.sections(v);
        check("sections: two around a ramp", s.size() == 2 && s.get(0)[0] == 0 && s.get(0)[1] == 17 && s.get(1)[0] == 24 && s.get(1)[1] == 39);
        double[] w = new double[40];
        for (int i = 0; i < 40; i++) w[i] = 100 * (1 + 0.02 * Math.sin(i / 3.0));
        check("sections: none in a wander", TempoMap.sections(w).isEmpty());
        double[] f = new double[12];
        Arrays.fill(f, 140);
        check("sections: one when it doesn't move", TempoMap.sections(f).size() == 1);
        Arrays.fill(f, 0, 6, 141.2); // 0.86 % apart: wider than one band
        check("sections: 0.86 % is a different tempo", TempoMap.sections(f).size() == 2);
        double[] r = TempoMap.ramp(10, 20, 140, 172, 25);
        boolean shrinking = true;
        for (int i = 2; i < r.length; i++) shrinking &= r[i] - r[i - 1] < r[i - 1] - r[i - 2];
        check("ramp: fits the gap, beats get shorter", r[0] == 10 && Math.abs(r[25] - 20) < 1e-9 && shrinking);
    }

    /** Warp marker mapping and the untouched test. */
    static void markers() {
        double[][] mk = {{0, 0}, {4, 2}, {12, 5}};
        check("warp: beat at seconds", TempoMap.beatAt(mk, 1) == 2 && TempoMap.beatAt(mk, 3.5) == 8 && TempoMap.beatAt(mk, 6) == 12 + 8 / 3.0);
        double[] b = {0, 1, 16};
        check("untouched: import's tempo", TempoMap.untouched(b, new double[] {0, 0.5, 8}, 120));
        check("untouched: ours after a late apply", TempoMap.untouched(b, new double[] {0, 60 / 121.0, 16 * 60 / 121.0}, 120, 121));
        check("untouched: user changed it", !TempoMap.untouched(b, new double[] {0, 0.51, 8.2}, 120, 121));
        check("writable: the map's markers", TempoMap.writable(mk) && !TempoMap.writable(new double[][] {{0, 0}}));
        check("writable: not from beat 0, not rising", !TempoMap.writable(new double[][] {{1, 0}, {2, 1}})
                && !TempoMap.writable(new double[][] {{0, 0}, {4, 2}, {4, 3}}) && !TempoMap.writable(new double[][] {{0, 0}, {4, 2}, {5, 2}}));
        // late changes: an event not placed yet keeps its warp and must get the change
        check("target: placed event, own undo step", Tempo.target(true, true) == Tempo.Target.LIVE);
        check("target: not placed yet (multi-file insert, drag copy) is not gone", Tempo.target(false, true) == Tempo.Target.UNPLACED);
        check("target: no warp left is gone", Tempo.target(false, false) == Tempo.Target.GONE);
        check("untouched: content moved", !TempoMap.untouched(b, new double[] {0.1, 0.6, 8.1}, 120));
        // join beat count: 140 -> 172 over 22 beats; a tracker stuck at 140 has 19 and never reaches 172's period
        double[] real = TempoMap.ramp(10, 10 + 22 * 60 / 156.0, 140, 172, 22), stuck = new double[20];
        for (int i = 0; i < 19; i++) stuck[i] = 10 + i * 60 / 140.0;
        stuck[19] = real[22];
        check("join: tracked beats that arrive are kept", TempoMap.pick(real, 140, 172, 21.2) == real);
        check("join: a lagging tracker gives way to the window tempos' count", TempoMap.pick(stuck, 140, 172, 21.8).length == 23);
        check("join: a jump is one beat", TempoMap.pick(new double[] {30, 30.3, 30.55}, 170, 140, 1.4).length == 2);
    }

    interface Bpm {
        double at(double beat);
    }

    /** Beat times for n beats whose tempo is bpm.at(beat), starting phase beats before the first (so 0 s may be mid-beat). */
    static double[] beats(Bpm bpm, int n, double phase) {
        double[] t = new double[n];
        double x = 60 / bpm.at(0) * (1 - phase) % (60 / bpm.at(0));
        for (int i = 0; i < n; i++) { t[i] = x; x += 60 / bpm.at(i + 0.5); }
        return t;
    }

    /** Drums on the beats (sixteenths in between linear), detector, map. */
    static TempoMap.Result map(double[] bt, double jitter, double hint) {
        double dur = bt[bt.length - 1] + 60 / 140.0;
        float[] x = new float[(int) (dur * SR)];
        Random r = new Random(5);
        for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * 1e-5);
        for (int i = 0; i < bt.length - 1; i++) {
            for (int q = 0; q < 4; q++) {
                double t = Math.max(0, bt[i] + (bt[i + 1] - bt[i]) * q / 4 + (jitter > 0 ? (r.nextDouble() * 2 - 1) * jitter : 0));
                int six = (i % 4) * 4 + q;
                if (six == 0 || six == 8 || six == 10) hit(x, SR, t, 0, 0.9);
                if (six == 4 || six == 12) hit(x, SR, t, 1, 0.7);
                hit(x, SR, t, 2, q % 2 == 0 ? 0.3 : 0.075);
            }
        }
        return TempoMap.of(x, SR, hint, 70, 180);
    }

    /** p95 and max of the beat error (ms) of true beats bt on the map's warp: off first beat + i, in local time. */
    static double[] errors(TempoMap.Result r, double[] bt) {
        if (r.markers() == null) return new double[] {1e9, 1e9};
        double c = TempoMap.beatAt(r.markers(), bt[0]); // the first beat's phase on the event's grid is kept
        List<Double> err = new ArrayList<>();
        for (int i = 0; i < bt.length - 1; i++)
            err.add(Math.abs(TempoMap.beatAt(r.markers(), bt[i]) - (c + i)) * (bt[i + 1] - bt[i]) * 1000);
        double[] e = err.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        return new double[] {e[(int) Math.ceil(0.95 * (e.length - 1))], e[e.length - 1]};
    }
}
