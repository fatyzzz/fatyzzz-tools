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
        TempoMap.Result back = TempoMap.parse(r.toText());
        check("map: disk cache text round trip", back.toText().equals(r.toText()) && back.log().equals(r.log())
                && Arrays.deepEquals(back.markers(), r.markers()) && back.equals(back) && back.sections().equals(r.sections()));
        cache(r);
        // sections snap to whole BPM when their beats fit it as well (3 ms jitter); a real 124.6 stays
        TempoMap.Result s125 = map(beats(b -> b < 64 ? 125 : b < 96 ? 125 + 47 * (b - 64) / 32 : 172, 64 + 32 + 128, 0), 0.003, -1);
        check("map: 125 -> ramp -> 172 snaps to 125.00 / 172.00: " + s125.log(), s125.kind() == TempoMap.Kind.CHANGES && s125.sections().size() == 2
                && s125.sections().get(0).bpm() == 125 && s125.sections().get(1).bpm() == 172);
        TempoMap.Result s1246 = map(beats(b -> b < 96 ? 124.6 : b < 128 ? 124.6 + 47.4 * (b - 96) / 32 : 172, 96 + 32 + 128, 0), 0.003, -1);
        double b0 = s1246.sections().isEmpty() ? -1 : s1246.first();
        check("map: a real 124.6 section doesn't snap: " + s1246.log(), s1246.kind() == TempoMap.Kind.CHANGES && Math.abs(b0 - 124.6) < 0.05
                && b0 != 125 && b0 != 124.5 && s1246.sections().get(1).bpm() == 172);
        check("map: cache text of a steady map, no markers", TempoMap.parse(st.toText()).markers() == null && TempoMap.parse(st.toText()).log().equals(st.log()));
        boolean bad = false;
        try {
            TempoMap.parse("kind CHANGES\nsection 1 2\n");
        } catch (IllegalArgumentException x) {
            bad = true;
        }
        check("map: a broken cache file is refused", bad);
        double[] e = errors(r, rb);
        check(String.format(java.util.Locale.ROOT, "map: ramp beats on the grid, p95 %.1f ms, max %.1f ms", e[0], e[1]), e[0] < 5 && e[1] < 20);

        smoothRamp();

        // a straight switch (DnB intro at 170, then 140 halftime-free section)
        double[] jb = beats(b -> b < 96 ? 170 : 140, 96 + 128, 0);
        TempoMap.Result js = map(jb, 0, -1);
        check("map: 170 -> 140 switch: " + js.log(), js.kind() == TempoMap.Kind.CHANGES && js.sections().size() == 2
                && Math.abs(js.sections().get(1).bpm() - 140) < 0.05);
        e = errors(js, jb);
        check(String.format(java.util.Locale.ROOT, "map: switch beats on the grid, p95 %.1f ms, max %.1f ms", e[0], e[1]), e[0] < 5 && e[1] < 20);

        // Tempo changes Off: the events get the first section's tempo, not the whole-file estimate
        check("event tempo: 140 -> 172 gets 140 over the import's 160", r.eventTempo(160, false, true) == 140);
        check("event tempo: a name's 172 contradicts the first section, 140 wins", r.eventTempo(172, true, true) == 140);
        check("event tempo: a name's 140.5 near the first section stays", r.eventTempo(140.5, true, true) == 140.5);
        check("event tempo: 170 -> 140 switch gets 170", js.eventTempo(140, false, true) == 170);
        double[] down = beats(b -> b < 128 ? 172 : b < 160 ? 172 - 32 * (b - 128) / 32 : 140, 128 + 32 + 96, 0);
        TempoMap.Result dm = map(down, 0, 140);
        check("event tempo: 172 -> ramp -> 140 gets 172: " + dm.log(), dm.kind() == TempoMap.Kind.CHANGES && dm.eventTempo(140, false, true) == 172);
        double[] intro = beats(b -> b < 64 ? 140 : b < 96 ? 140 + 32 * (b - 64) / 32 : 172, 64 + 32 + 128, 0);
        for (int i = 0; i < intro.length; i++) intro[i] += 18; // 18 s without beats first
        TempoMap.Result im = map(intro, 0, 172);
        check("event tempo: beatless intro, then 140 -> 172 gets 140: " + im.log(), im.kind() == TempoMap.Kind.CHANGES
                && im.eventTempo(172, false, true) == 140 && im.sections().get(0).from() > 15);
        check("event tempo: steady keeps the import's", st.eventTempo(128, false, true) == 128);
        TempoMap.Section shortS = new TempoMap.Section(140, 0, 12, 0), longS = new TempoMap.Section(171.99, 14, 200, 14);
        TempoMap.Result sh = new TempoMap.Result(TempoMap.Kind.CHANGES, List.of(shortS, longS), List.of("ramp"), 140, 172, null);
        check("event tempo: a first section under 20 s gives way, 171.99 snaps", sh.eventTempo(150, false, true) == 172
                && sh.eventTempo(150, false, false) == 171.99);

        // live playing: 100 BPM wandering +-2 % over 40 s, no stable sections
        double[] lb = beats(b -> 100 * (1 + 0.02 * Math.sin(2 * Math.PI * b / 67)), 260, 0);
        TempoMap.Result lv = map(lb, 0.004, -1);
        check("map: live drift is variable: " + lv.log(), lv.kind() == TempoMap.Kind.VARIABLE && !lv.single()
                && lv.log().startsWith("variable tempo 9"));
    }

    /**
     * Ramps come from one smooth curve: a 5-minute song (172 for 256 beats, ramp to 140 over 32, 140 for 256, jump to
     * 150 for 200, 2 ms jitter) gets ramp segments that only fall, stay within the two sections' tempos and keep every
     * beat on the grid; outlier onsets don't bend the fit.
     */
    /** Disk cache (MapCache): found by the file alone (no import tempo needed, as after a relaunch); a changed file misses. */
    static void cache(TempoMap.Result r) {
        try {
            java.io.File dir = java.nio.file.Files.createTempDirectory("tempo-cache").toFile(), song = new java.io.File(dir, "song.mp3");
            java.nio.file.Files.write(song.toPath(), new byte[1000]);
            check("cache: miss before", MapCache.read(dir, song) == null);
            MapCache.write(dir, song, r);
            TempoMap.Result got = MapCache.read(dir, song);
            check("cache: hit by the file alone", got != null && got.toText().equals(r.toText()));
            check("cache: other file misses", MapCache.read(dir, new java.io.File(dir, "other.mp3")) == null);
            song.setLastModified(song.lastModified() - 60_000);
            check("cache: edited file (date) misses", MapCache.read(dir, song) == null);
            MapCache.write(dir, song, r);
            java.nio.file.Files.writeString(MapCache.file(dir, song).toPath(), "garbage");
            check("cache: unreadable entry misses and goes", MapCache.read(dir, song) == null && !MapCache.file(dir, song).exists());
        } catch (java.io.IOException e) {
            check("cache: " + e, false);
        }
    }

    static void smoothRamp() {
        double[] sb = beats(b -> b < 256 ? 172 : b < 288 ? 172 - 32 * (b - 256) / 32 : b < 544 ? 140 : 150, 744, 0.1);
        TempoMap.Result r = map(sb, 0.002, 172);
        boolean shape = r.kind() == TempoMap.Kind.CHANGES && r.sections().size() == 3 && r.joins().equals(List.of("ramp", "jump"));
        check("smooth ramp: 5-min song is 172 -> ramp -> 140 -> jump -> 150: " + r.log(), shape);
        if (!shape) return;
        double hi = r.sections().get(0).bpm(), lo = r.sections().get(1).bpm(), prev = hi, top = 0, bottom = 1e9;
        boolean falling = true;
        double[][] m = r.markers();
        for (int i = 1; i < m.length; i++) {
            if (m[i - 1][1] < r.sections().get(0).to() - 1e-9 || m[i - 1][1] >= r.sections().get(1).from() - 1e-9) continue;
            double bpm = 60 * (m[i][0] - m[i - 1][0]) / (m[i][1] - m[i - 1][1]);
            falling &= bpm <= prev + 1e-9;
            prev = bpm;
            top = Math.max(top, bpm);
            bottom = Math.min(bottom, bpm);
        }
        check(String.format(java.util.Locale.ROOT, "smooth ramp: segments fall monotonically within %.2f..%.2f (%.3f..%.3f)", lo, hi, bottom, top),
                falling && top <= hi + 1e-6 && bottom >= lo - 1e-6 && top > bottom);
        double[] e = errors(r, sb);
        check(String.format(java.util.Locale.ROOT, "smooth ramp: every beat on the grid, p95 %.1f ms, max %.1f ms (%.0f s)", e[0], e[1], sb[sb.length - 1]),
                e[0] < 5 && e[1] < 10 && sb[sb.length - 1] > 280);
        double[][] pts = ProjectTempo.points(m, 0, 0, TempoMap.beatAt(m, sb[sb.length - 1]));
        double ptop = 0;
        for (double[] x : pts) ptop = Math.max(ptop, x[1]);
        check(String.format(java.util.Locale.ROOT, "smooth ramp: project tempo never above the first section (%.3f), %d points", ptop, pts.length), ptop <= hi + 1e-6);

        // the fit alone: onsets on a 140 -> 172 ramp over 40 beats after 8 held beats, 6 strong outliers 30 ms off
        double[] tr = beats(b -> b < 8 ? 140 : b < 48 ? 140 + 32 * (b - 8) / 40 : 172, 49, 0);
        double[] t = tr.clone(), s = new double[tr.length];
        java.util.Arrays.fill(s, 1);
        for (int i : new int[] {5, 12, 20, 21, 33, 40}) { t[i] += 0.030; s[i] = 3; }
        TempoMap.Ramp f = TempoMap.fitRamp(t, s, tr[0], tr[48], 140, 172, 48);
        double worst = 0;
        boolean rising = true;
        for (int i = 1; i <= 48; i++) {
            worst = Math.max(worst, Math.abs(f.beats()[i] - tr[i]));
            if (i > 1) rising &= f.beats()[i] - f.beats()[i - 1] <= f.beats()[i - 1] - f.beats()[i - 2] + 1e-12;
        }
        check(String.format(java.util.Locale.ROOT, "smooth ramp: outliers ignored, fit within %.2f ms of the true beats, held %.2f, median residual %.2f ms", worst * 1000, f.s(), f.medMs()),
                worst < 0.001 && rising && Math.abs(f.s() - 8) <= 0.25 && f.medMs() < 0.5 && f.c() == 0 && f.held(3) && !f.held(20));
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
