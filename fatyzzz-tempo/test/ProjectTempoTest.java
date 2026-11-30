package io.github.fatyzzz.tempo.core;

import static io.github.fatyzzz.tempo.core.TempoSelfTest.check;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** ProjectTempo: the project tempo points for a warp, and how well the project grid then meets the track's beats. */
public class ProjectTempoTest {
    public static void main(String[] a) {
        run();
    }

    static void run() {
        // steady: one segment, two flat points
        double[][] st = {{0, 0}, {64, 64 * 60 / 128.0}};
        double[][] p = ProjectTempo.points(st, 8, 0, 64);
        check("project tempo: steady 128 is two flat points", p.length == 2 && p[0][0] == 8 && p[1][0] == 72
                && Math.abs(p[0][1] - 128) < 1e-9 && p[1][1] == p[0][1]);
        // jump 170 -> 140 at beat 32: a step, two points on the same beat
        double[][] jm = {{0, 0}, {32, 32 * 60 / 170.0}, {64, 32 * 60 / 170.0 + 32 * 60 / 140.0}};
        p = ProjectTempo.points(jm, 0, 0, 64);
        check("project tempo: a jump is a step on its beat", p.length == 4 && p[1][0] == 32 && p[2][0] == 32
                && Math.abs(p[1][1] - 170) < 1e-9 && Math.abs(p[2][1] - 140) < 1e-9);
        // a ramp's markers are per beat: a step per beat
        double[] rt = TempoMap.ramp(0, 32 * 60 / 156.0, 172, 140, 32);
        double[][] rm = new double[33][];
        for (int i = 0; i <= 32; i++) rm[i] = new double[] {i, rt[i]};
        p = ProjectTempo.points(rm, 0, 0, 32);
        boolean falling = true;
        for (int i = 2; i < p.length; i += 2) falling &= p[i][1] < p[i - 1][1] && p[i][0] == p[i - 1][0];
        check("project tempo: a ramp is a falling step per beat (" + p.length + " points)", p.length == 64 && falling);
        // trimmed start: the straddled segment's tempo starts at the event
        p = ProjectTempo.points(jm, 100, 20, 30);
        check("project tempo: trimmed start, 170 from the event start, step 12 beats in", p.length == 4 && p[0][0] == 100
                && Math.abs(p[0][1] - 170) < 1e-9 && p[2][0] == 112 && Math.abs(p[3][1] - 140) < 1e-9 && p[3][0] == 130);

        // a 5-minute song: 172 for 256 beats, ramp to 140 over 32, 140 for 256, jump to 150 for 200; first beat 0.2 s in
        List<Double> beats = new ArrayList<>();
        double t = 0.2;
        for (int i = 0; i < 256; i++) { beats.add(t); t += 60 / 172.0; }
        double[] r = TempoMap.ramp(t, t + 32 * 60 / 156.0, 172, 140, 32);
        for (int i = 0; i < 32; i++) beats.add(r[i]);
        t = r[32];
        for (int i = 0; i < 256; i++) { beats.add(t); t += 60 / 140.0; }
        for (int i = 0; i <= 200; i++) { beats.add(t); t += 60 / 150.0; }
        // the map's markers: content beat 0 at second 0, then beat k at the k-th beat (counted from the first) on section
        // ends and every ramp beat, as TempoMap writes them
        double lead = beats.get(0) * 172 / 60;
        List<double[]> mk = new ArrayList<>();
        mk.add(new double[] {0, 0});
        for (int k = 0; k < beats.size(); k++) {
            boolean edge = k == 0 || k == 256 || (k > 256 && k <= 288) || k == 544 || k == beats.size() - 1;
            if (edge) mk.add(new double[] {lead + k, beats.get(k)});
        }
        double[][] m = mk.toArray(new double[0][]);
        check("project tempo: song markers writable (" + m.length + ")", TempoMap.writable(m));
        double len = m[m.length - 1][0];
        double worst = 0;
        for (double[] place : new double[][] {{0, 0}, {33, 0}, {16, 5.25}, {7.5, 0.6}}) { // event start, content offset
            double[][] pts = ProjectTempo.points(m, place[0], place[1], len - place[1]);
            double zero = ProjectTempo.secAt(m, place[1]);
            for (int k = 0; k < beats.size(); k++) {
                double b = lead + k;
                if (b < place[1]) continue;
                // the project's time at the beat it puts the track's k-th beat on, against the song's own time
                worst = Math.max(worst, Math.abs(ProjectTempo.seconds(pts, b - place[1] + place[0]) - (beats.get(k) - zero)));
            }
            worst = Math.max(worst, ProjectTempo.maxBeatError(m, place[0], place[1], len - place[1]));
        }
        check(String.format(Locale.ROOT, "project tempo: 5-min ramped song, every beat on the grid, max error %.6f ms (%.1f s)",
                worst * 1000, beats.get(beats.size() - 1)), worst < 0.001 && beats.get(beats.size() - 1) > 280);
        check("refusal: two songs", "this import brings 2 files with tempo changes".equals(ProjectTempo.refusal(2, false, true, 0)));
        check("refusal: automation", "the project tempo already has automation".equals(ProjectTempo.refusal(1, true, true, 0)));
        check("refusal: launcher", ProjectTempo.refusal(1, false, false, 0) != null);
        check("refusal: other audio", ProjectTempo.refusal(1, false, true, 1) != null);
        check("refusal: none", ProjectTempo.refusal(1, false, true, 0) == null);

        TempoMap.Result drums = song(172, 140), bass = song(172.6, 139.5), other = song(128, 174);
        check("songs: stems of one song count once", ProjectTempo.songs(List.of(drums, bass)) == 1);
        check("songs: two songs", ProjectTempo.songs(List.of(drums, bass, other)) == 2);
    }

    private static TempoMap.Result song(double a, double b) {
        return new TempoMap.Result(TempoMap.Kind.CHANGES, List.of(new TempoMap.Section(a, 0, 90, 0), new TempoMap.Section(b, 120, 300, 120)),
                List.of("ramp"), Math.min(a, b), Math.max(a, b), new double[][] {{0, 0}});
    }
}
