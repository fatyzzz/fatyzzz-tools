import io.github.fatyzzz.audioquantize.core.PcmFile;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Grid;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Marker;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Onset;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Params;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Point;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Timebase;
import io.github.fatyzzz.audioquantize.core.GrooveCore;
import io.github.fatyzzz.audioquantize.core.Material;
import io.github.fatyzzz.audioquantize.core.SliceCore;
import io.github.fatyzzz.audioquantize.core.Stems;
import java.util.ArrayList;
import java.util.List;

/** Run: see README "Development". Prints AQ_OK. Checks don't depend on -ea. */
public final class AudioQuantSelfTest {
    static final double S16 = 0.25;
    static final double BPS = 2; // 120 BPM: 2 beats per second
    static final Timebase TB = (beat, ds) -> beat + ds * BPS;
    static final Grid G16 = AudioQuantCore.swungGrid(S16, 0);

    /** Material on synthetic audio, 44.1 kHz, 6 s unless said otherwise. */
    static void material() {
        int sr = 44100, n = 6 * sr;
        java.util.Random rnd = new java.util.Random(1);
        float[] drums = new float[n], chops = new float[n], legato = new float[n], pad = new float[n], shot = new float[sr / 2];
        for (int k = 0; k < 9; k++) { // 90 BPM half-time: a hit every 0.67 s (1.5 a second), kick and snare in turn
            int at = (int) (k * 0.667 * sr);
            for (int i = 0; i < 0.4 * sr && at + i < n; i++) {
                double t = i / (double) sr;
                drums[at + i] = (float) (k % 2 == 0 ? Math.sin(2 * Math.PI * 55 * t) * Math.exp(-t / 0.08)
                        : (rnd.nextDouble() * 2 - 1) * Math.exp(-t / 0.05) * 0.8);
            }
        }
        for (int k = 0; k < 24; k++) { // vocal-like chops: 140 ms bursts of a voiced tone, 110 ms silence after each
            int at = k * (int) (0.25 * sr), len = (int) (0.14 * sr);
            double f0 = 220 * Math.pow(2, (k * 5 % 12) / 12.0);
            for (int i = 0; i < len; i++) {
                double t = i / (double) sr, env = Math.min(1, Math.min(i, len - i) / (0.003 * sr));
                chops[at + i] = (float) (env * 0.5 * (Math.sin(2 * Math.PI * f0 * t) + 0.5 * Math.sin(4 * Math.PI * f0 * t) + 0.3 * Math.sin(6 * Math.PI * f0 * t)));
            }
        }
        double ph = 0;
        for (int i = 0; i < n; i++) { // sung legato: 5 notes glided into each other, 5.5 Hz vibrato, gentle syllable dips
            double t = i / (double) sr, note = Math.min(4, t / 1.2), f0 = 196 * Math.pow(2, Math.floor(note) * 2 / 12.0) * (1 + 0.01 * Math.sin(2 * Math.PI * 5.5 * t));
            ph += 2 * Math.PI * f0 / sr;
            double env = Math.min(1, t / 0.15) * Math.min(1, (6 - t) / 0.2) * (0.8 + 0.2 * Math.cos(2 * Math.PI * t / 1.2));
            legato[i] = (float) (env * 0.4 * (Math.sin(ph) + 0.5 * Math.sin(2 * ph) + 0.25 * Math.sin(3 * ph)));
            double a = Math.min(1, t / 1.5) * Math.min(1, (6 - t) / 1.5); // pad: slow swell of a detuned chord
            pad[i] = (float) (a * 0.2 * (Math.sin(2 * Math.PI * 220 * t) + Math.sin(2 * Math.PI * 221.3 * t) + Math.sin(2 * Math.PI * 277.2 * t) + Math.sin(2 * Math.PI * 329.6 * t)));
        }
        for (int i = 0; i < shot.length; i++) shot[i] = (float) ((rnd.nextDouble() * 2 - 1) * Math.exp(-i / (0.06 * sr)));
        check(Material.percussive(drums, sr), "slow half-time drum hits are percussive: " + Material.features(drums, sr));
        check(Material.percussive(chops, sr), "chopped tone bursts with gaps are percussive: " + Material.features(chops, sr));
        check(Material.percussive(shot, sr), "a one-shot is percussive: " + Material.features(shot, sr));
        check(!Material.percussive(legato, sr), "sustained legato tone with vibrato is sustained: " + Material.features(legato, sr));
        check(!Material.percussive(pad, sr), "pad is sustained: " + Material.features(pad, sr));
        check(Material.percussive(new float[n], sr), "silence counts as percussive (nothing to stretch)");
        float[] brk = new float[30 * sr]; // a 30 s dense break: noise hits every 88 ms over a noise bed, no room between
        for (int i = 0; i < brk.length; i++) {
            int k = (int) (0.088 * sr), j = i % k;
            brk[i] = (float) ((rnd.nextDouble() * 2 - 1) * (0.06 + 0.94 * Math.exp(-j / (0.03 * sr))));
        }
        Material.Features bf = Material.features(brk, sr);
        check(Material.score(bf) < 0 && Material.percussive(brk, sr), "a dense break scores sustained but the dense rule makes it percussive: " + bf);
        float[] both = java.util.Arrays.copyOf(pad, 2 * n); // a pad, then the drums: an event plays one half
        System.arraycopy(drums, 0, both, n, n);
        double half = n / (double) sr;
        check(Material.percussive(Material.part(both, sr, half, 2 * half), sr), "the drums half of pad + drums is percussive");
        check(!Material.percussive(Material.part(both, sr, 0, half), sr), "the pad half of pad + drums is sustained");
        check(Material.part(both, sr, -1, 3 * half) == both && Material.part(both, sr, Double.NaN, 1) == both, "part: whole file when the range covers it or is unusable");
    }

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    static void near(double got, double want, String what) {
        check(Math.abs(got - want) < 1e-9, what + ": got " + got + ", want " + want);
    }

    /** Nearest matching, no cut, no dead zone, no max move, no flams, no humanize. */
    static Params p(double strength, double catchW, double minRel, boolean anchors, double maxStretch) {
        return new Params(strength, 0, catchW, 0, minRel, anchors ? 0.005 : 0, anchors ? 0.030 : 0, maxStretch,
                0, 0, 0, false);
    }

    static Params plain() {
        return p(1, 1, 0, false, 100);
    }

    static Params with(Params b, double dead, double maxMove, double flam, boolean smart, double humanize) {
        return new Params(b.strength(), humanize, b.catchWindow(), b.cut(), b.minRel(), b.preSec(), b.postSec(),
                b.maxStretch(), dead, maxMove, flam, smart);
    }

    static List<Point> map(List<Onset> on, Params p) {
        return AudioQuantCore.buildMap(on, p, G16, TB, 0, 16);
    }

    static double target(List<Point> m, double src) {
        for (Point pt : m) if (Math.abs(pt.src() - src) < 1e-9) return pt.dst();
        throw new AssertionError("no point at " + src + " in " + m);
    }

    static boolean hasPoint(List<Point> m, double src) {
        for (Point pt : m) if (Math.abs(pt.src() - src) < 1e-9) return true;
        return false;
    }

    /** Where audio second s plays (timeline beat), linear between markers. */
    static double beatOf(List<Marker> ms, double s) {
        for (int i = 0; i + 1 < ms.size(); i++) {
            Marker a = ms.get(i), b = ms.get(i + 1);
            if (s <= b.seconds()) return a.beat() + (s - a.seconds()) * (b.beat() - a.beat()) / (b.seconds() - a.seconds());
        }
        return Double.NaN;
    }

    static void monotonic(List<Point> m, double maxStretch) {
        for (int i = 0; i + 1 < m.size(); i++) {
            double ds = m.get(i + 1).src() - m.get(i).src(), dt = m.get(i + 1).dst() - m.get(i).dst();
            check(ds > 0 && dt > 0, "monotonic at " + i + ": " + m);
            check(dt / ds <= maxStretch + 1e-9 && dt / ds >= 1 / maxStretch - 1e-9, "stretch " + dt / ds + " at " + i);
        }
    }

    public static void main(String[] args) {
        Onset late = new Onset(1.05, 1);

        // Grid: Bitwig's fG formula (1/16, swing 50%: odd lines at 2s*k + s + s/3)
        Grid sw = AudioQuantCore.swungGrid(S16, 0.5);
        near(sw.nearest(1.5), 1.5, "C3 straight line kept under swing");
        near(sw.nearest(1.3), 1.25 + 0.25 / 3, "swung line");
        near(sw.next(1.5), 1.75 + 0.25 / 3, "next strictly after");
        near(sw.prev(1.5), 1.25 + 0.25 / 3, "prev strictly before");
        near(G16.next(1.0), 1.25, "plain next");
        near(G16.prev(1.0), 0.75, "plain prev");
        near(target(AudioQuantCore.buildMap(List.of(new Onset(1.52, 1)), plain(), sw, TB, 0, 16), 1.52), 1.5, "C3 straight hit under swing");
        near(target(AudioQuantCore.buildMap(List.of(new Onset(1.36, 1)), plain(), sw, TB, 0, 16), 1.36), 1.25 + 0.25 / 3, "C3 swung hit");

        // Strength: full, half, zero (zero still pins)
        near(target(map(List.of(late), plain()), 1.05), 1.0, "strength 100%");
        near(target(map(List.of(late), p(0.5, 1, 0, false, 100)), 1.05), 1.025, "strength 50%");
        List<Point> zero = map(List.of(late), p(0, 1, 0, false, 100));
        check(AudioQuantCore.moved(zero).isEmpty() && hasPoint(zero, 1.05), "strength 0 pins, moves nothing");

        // Catch window: 0.05 off is 40% of half a step; 30% catch pins it in place, 50% takes it
        near(target(map(List.of(late), p(1, 0.3, 0, false, 100)), 1.05), 1.05, "outside catch window: pinned");
        near(target(map(List.of(late), p(1, 0.5, 0, false, 100)), 1.05), 1.0, "inside catch window");
        // The demo loop's +30 ms push at 140 BPM lands 0.072 beat late (Bitwig's onset): the default catch takes it
        Onset pushed = new Onset(2.072, 1);
        near(target(map(List.of(pushed), p(1, AudioQuantCore.DEFAULT_CATCH / 100.0, 0, false, 100)), 2.072), 2.0,
                "default catch takes a 30 ms push at 140 BPM");
        near(target(map(List.of(pushed), p(1, 0.5, 0, false, 100)), 2.072), 2.072, "the old 50% catch missed it");
        // Auto warp mode, onset counts measured live in Bitwig: drum loops / a one-shot hit Beats+, vocals / pads Stretch
        check(AudioQuantCore.percussive(53, 6.86), "demo drum loop is percussive");
        check(AudioQuantCore.percussive(29, 6.86), "70 BPM hat loop is percussive");
        check(AudioQuantCore.percussive(1, 0.2), "a one-shot hit is percussive");
        check(!AudioQuantCore.percussive(49, 15.43), "vocal hook loop is sustained");
        check(!AudioQuantCore.percussive(22, 7.62), "vocal phrase is sustained");
        check(!AudioQuantCore.percussive(3, 19.12), "pad is sustained");
        check(!AudioQuantCore.percussive(0, 4), "no onsets is sustained");
        material();
        // Reported exactly midway: Bitwig's onset lag makes it the earlier line, with both matchers
        near(target(map(List.of(new Onset(1.875, 1)), p(1, 1, 0, false, 100)), 1.875), 1.75, "midway onset, nearest");
        near(target(map(List.of(new Onset(1.875, 1)), with(p(1, 1, 0, false, 100), 0, 0, 0, true, 0)), 1.875), 1.75,
                "midway onset, smart");
        // Smart skips a weak hit right between two lines (drift penalty) but its nearest line is free: it snaps there
        List<Point> fill = map(List.of(new Onset(13.46, 1.7), new Onset(13.874, 0.6), new Onset(14.28, 1.7)),
                with(p(1, 1, 0, false, 100), 0, 0, 0, true, 0));
        near(target(fill, 13.874), 13.75, "skipped hit takes its free nearest line");
        // ...but never a line a neighbour took (order kept)
        List<Point> taken = map(List.of(new Onset(11.974, 1.4), new Onset(12.065, 1.5), new Onset(12.5, 1.8)),
                with(p(1, 1, 0, false, 100), 0, 0, 0, true, 0));
        check(AudioQuantCore.map(taken, 11.974) < AudioQuantCore.map(taken, 12.065), "order kept");
        // A ghost 0.13 beat before a snare, moving the other way: the ghost rides along, the snare lands exactly
        List<Point> gh = map(List.of(new Onset(2.36, 0.5), new Onset(2.489, 1)), p(1, 1, 0, false, 1.5));
        near(target(gh, 2.489), 2.5, "snare on its line despite the ghost");
        check(!hasPoint(gh, 2.36), "the ghost is not a point");
        for (int i = 0; i + 1 < gh.size(); i++) {
            double r = (gh.get(i + 1).dst() - gh.get(i).dst()) / (gh.get(i + 1).src() - gh.get(i).src());
            check(r <= 1.5 + 1e-9 && r >= 1 / 1.5 - 1e-9, "ghost map within 150%: " + r);
        }
        // Two hits moving apart with only 0.117 beat between one's post anchor and the next one's pre anchor: that gap
        // breaks 150 %, so the anchors go and both hits still reach the grid (halving left them 7 ms off in the demo)
        List<Point> apart = map(List.of(new Onset(4.28, 1), new Onset(4.467, 1)), p(1, 1, 0, true, 1.5));
        near(target(apart, 4.28), 4.25, "anchors dropped before halving: first hit");
        near(target(apart, 4.467), 4.5, "anchors dropped before halving: second hit");
        check(hasPoint(apart, 4.28 - 0.01) && !hasPoint(apart, 4.28 + 0.06) && !hasPoint(apart, 4.467 - 0.01)
                && hasPoint(apart, 4.467 + 0.06), "only the anchors facing the short gap are dropped");

        // Ghost notes: under Bitwig's cut, or weak relative to the strongest
        Params cut = new Params(1, 0, 1, 0.5, 0, 0, 0, 100, 0, 0, 0, false);
        check(!hasPoint(AudioQuantCore.buildMap(List.of(new Onset(2.1, 0.4)), cut, G16, TB, 0, 16), 2.1), "under sensitivity");
        List<Onset> withGhost = List.of(new Onset(1.03, 0.9), new Onset(1.62, 0.15), new Onset(2.04, 0.8));
        List<Point> g = map(withGhost, p(1, 1, 0.5, false, 100));
        check(!hasPoint(g, 1.62) && hasPoint(g, 1.03) && hasPoint(g, 2.04), "ghost rejected: " + g);

        // Grid winner: score strength*(1-dist/half)^2; the loser rides along (no point)
        List<Point> f = map(List.of(new Onset(0.99, 0.3), new Onset(1.04, 1)), plain());
        check(hasPoint(f, 1.04) && !hasPoint(f, 0.99), "stronger wins though farther: " + f);
        near(target(f, 1.04), 1.0, "winner on the line");
        List<Point> f2 = map(List.of(new Onset(0.99, 0.8), new Onset(1.04, 1)), plain());
        check(hasPoint(f2, 0.99) && !hasPoint(f2, 1.04), "closer wins when close in strength: " + f2);

        // Monotonic, no crossing, with anchors, on a busy pattern, both matchers
        List<Onset> busy = new ArrayList<>();
        for (int i = 1; i < 60; i++) busy.add(new Onset(i * 0.25 + Math.sin(i * 1.7) * 0.1, 0.2 + (i % 4) * 0.2));
        monotonic(map(busy, p(1, 1, 0, true, 100)), 100);
        monotonic(map(busy, with(p(1, 1, 0, true, 100), 0.001, 0, 1 / 64.0, true, 0)), 100);

        // Stretch clamp
        List<Onset> squeeze = List.of(new Onset(1.12, 1), new Onset(1.396, 1));
        List<Point> unclamped = map(squeeze, plain());
        near(target(unclamped, 1.12), 1.0, "unclamped first");
        near(target(unclamped, 1.396), 1.5, "unclamped second");
        List<Point> clamped = map(squeeze, p(1, 1, 0, false, 1.5));
        monotonic(clamped, 1.5);
        check(target(clamped, 1.396) - target(clamped, 1.12) < 0.5 - 1e-6, "clamp shrank the move: " + clamped);
        monotonic(map(busy, p(1, 1, 0, true, 1.25)), 1.25);
        monotonic(map(busy, with(p(1, 1, 0, true, 1.25), 0.001, 0.02, 1 / 64.0, true, 1)), 1.25);

        // Anchors: pre 5 ms and post 30 ms at 120 BPM, moved rigidly with the hit
        List<Point> a = map(List.of(late), p(1, 1, 0, true, 100));
        check(a.size() == 5, "pre, on, post + 2 ends: " + a);
        near(target(a, 1.05 - 0.01), 1.0 - 0.01, "pre anchor");
        near(target(a, 1.05 + 0.06), 1.0 + 0.06, "post anchor");
        // anchors only where the segment has room for pre + post + 5 ms (40 ms = 0.08 beat): hits 30 ms apart get none
        // (1.33 is pinned by a 30% catch window, 1.27 moves: no post anchor for 1.27, pre kept)
        List<Point> close = map(List.of(new Onset(1.03, 1), new Onset(1.27, 1), new Onset(1.33, 1)), p(1, 0.3, 0, true, 100));
        monotonic(close, 100);
        check(close.size() == 8 && hasPoint(close, 1.27 - 0.01) && target(close, 1.33) == 1.33,
                "no post anchor in a short segment: " + close);
        check(hasPoint(close, 1.03 - 0.01) && hasPoint(close, 1.03 + 0.06), "anchors where there is room: " + close);

        // Dead zone: 0.5 ms off with a 1 ms dead zone stays, but is pinned
        List<Point> dz = map(List.of(new Onset(1.001, 1), new Onset(1.30, 1)), with(plain(), 0.001, 0, 0, false, 0));
        near(target(dz, 1.001), 1.001, "dead zone leaves it");
        near(target(dz, 1.30), 1.25, "outside the dead zone moves");

        // Max move: 20 ms = 0.04 beat
        near(target(map(List.of(new Onset(1.1, 1)), with(plain(), 0, 0.02, 0, false, 0)), 1.1), 1.06, "max move clamp");

        // Flam grouping: hits within 1/64 beat move together, led by the strongest
        List<Point> fl = map(List.of(new Onset(1.04, 1), new Onset(1.05, 0.5)), with(plain(), 0, 0, 1 / 64.0, false, 0));
        near(target(fl, 1.04), 1.0, "flam lead on the line");
        near(target(fl, 1.05), 1.01, "flam partner moves rigidly");
        List<Point> fl2 = map(List.of(new Onset(1.04, 0.5), new Onset(1.05, 1)), with(plain(), 0, 0, 1 / 64.0, false, 0));
        near(target(fl2, 1.05), 1.0, "strongest leads even when second");
        near(target(fl2, 1.04), 0.99, "weaker partner follows");

        // Smart (DP): a hit whose nearest line is taken goes to the next free line; nearest lets it ride
        List<Onset> crowd = List.of(new Onset(0.98, 1), new Onset(1.11, 1));
        List<Point> nr = map(crowd, plain());
        check(!hasPoint(nr, 1.11), "nearest: loser rides " + nr);
        List<Point> dp = map(crowd, with(plain(), 0, 0, 0, true, 0));
        near(target(dp, 0.98), 1.0, "smart keeps the winner");
        near(target(dp, 1.11), 1.25, "smart sends the second hit to the next line");
        // a weak hit is not dragged past half a step
        List<Point> dpw = map(List.of(new Onset(0.98, 1), new Onset(1.11, 0.3)), with(plain(), 0, 0, 0, true, 0));
        check(!hasPoint(dpw, 1.11), "smart: weak far hit rides " + dpw);
        // order preserved: matched lines strictly increase
        List<Point> dpb = map(busy, with(plain(), 0, 0, 0, true, 0));
        for (int i = 1; i + 2 < dpb.size(); i++) check(dpb.get(i + 1).dst() > dpb.get(i).dst(), "smart order " + dpb);

        // Humanize: deterministic, within +-1/48 beat
        Params hum = with(plain(), 0, 0, 0, false, 1);
        double h1 = target(map(List.of(late), hum), 1.05), h2 = target(map(List.of(late), hum), 1.05);
        near(h1, h2, "humanize deterministic");
        check(Math.abs(h1 - 1.0) <= 1 / 48.0 + 1e-12 && Math.abs(h1 - 1.0) > 0, "humanize range " + h1);

        // C1: hits on the grid stay on the grid (unmoved points are markers too)
        List<Point> m1 = map(List.of(new Onset(1.0, 1), new Onset(1.30, 1)), plain());
        List<Marker> o1 = AudioQuantCore.apply(m1, List.of(new Marker(0, 0), new Marker(16, 8)), 0, c -> c / BPS, false);
        near(beatOf(o1, 0.5), 1.0, "C1 on-grid hit stays");

        // C2: shared map ends become markers, so no drift inside or outside the shared range
        List<Point> sh = AudioQuantCore.buildMap(List.of(new Onset(5.1, 1)), plain(), G16, TB, 4, 16);
        List<Marker> pa = AudioQuantCore.apply(sh, List.of(new Marker(0, 0), new Marker(16, 8)), 0, c -> c / BPS, false);
        List<Marker> pb = AudioQuantCore.apply(sh, List.of(new Marker(0, 0), new Marker(12, 6)), 4, c -> c / BPS, false);
        check(Math.abs(beatOf(pa, 2.25) - (beatOf(pb, 0.25) + 4)) < 1e-9, "C2 locked at tl 4.5");
        near(beatOf(pa, 1.0), 2.0, "C2 identity outside overlap");

        // Phase lock: one map from the reference, applied to two mics with different starts/offsets
        List<Point> ref = AudioQuantCore.buildMap(List.of(new Onset(4.04, 0.9), new Onset(5.02, 0.7), new Onset(6.06, 0.8)),
                p(1, 1, 0, true, 2), G16, TB, 3, 11); // the shared range of both events
        double originA = 3.0, originB = 2.5; // timeline beat of content beat 0
        List<Marker> mA = List.of(new Marker(0, 0), new Marker(4, 2.0), new Marker(8, 4.0));
        List<Marker> mB = List.of(new Marker(0, 0), new Marker(10, 5.0));
        List<Marker> outA = AudioQuantCore.apply(ref, mA, originA, c -> c / BPS, true);
        List<Marker> outB = AudioQuantCore.apply(ref, mB, originB, c -> c / BPS, true);
        for (double tl = 3.0; tl <= 11.0; tl += 0.01) {
            check(Math.abs(beatOf(outA, (tl - originA) / BPS) + originA - beatOf(outB, (tl - originB) / BPS) - originB) < 1e-9,
                    "phase-locked at " + tl);
        }
        check(outA.get(0).equals(mA.get(0)) && outA.get(outA.size() - 1).equals(mA.get(2)), "ends kept");
        // the user's own interior marker moves with the map, or is dropped when not kept
        near(outA.stream().filter(m -> Math.abs(m.seconds() - 2.0) < 1e-9).findFirst().orElseThrow().beat() + originA,
                AudioQuantCore.map(ref, 7.0), "existing marker follows the map");
        check(AudioQuantCore.apply(ref, mA, originA, c -> c / BPS, false).stream().noneMatch(m -> m.seconds() == 2.0),
                "existing marker dropped when not kept");

        // Reversed audio (seconds fall as beats rise) is refused, so the caller skips that event
        boolean threw = false;
        try {
            AudioQuantCore.apply(m1, List.of(new Marker(0, 8), new Marker(16, 0)), 0, c -> 8 - c / BPS, false);
        } catch (IllegalStateException e) {
            threw = true;
        }
        check(threw, "reversed refused");

        edges();
        slices();
        groove();
        stems();
        check(pcmVsJavax() == null, "PcmFile vs javax.sound: " + pcmVsJavax());
        pcmCopies();
        System.out.println("AQ_OK");
    }

    /** Auto warp mode: stems go to Elastique Pro, loops keep the Material pick (the full set is in SliceSelfTest). */
    static void stems() {
        check(Stems.reason("/U/Library/Application Support/BML/mods/audio-analysis-runtime/runtime/cache/stems/k/htdemucs/S/drums.wav", -1, 0) != null, "separated drums");
        check(Stems.reason("/U/Music/Song/Song - Bass.wav", 234, 3) != null, "exported bass stem");
        check(Stems.reason("/V/Drum Loops/Drum Loop 09 - 100BPM.wav", 38.4, 12) == null, "16-bar drum loop");
        check(Stems.reason("/V/breaks/break_1.wav", 38.4, 20) == null, "16-bar break with siblings");
        // one predicate in two jars: the slice copy must match this one but for the package
        for (String root : new String[] {"", "../"}) {
            java.nio.file.Path a = java.nio.file.Path.of(root + "fatyzzz-audio-quantize/src/io/github/fatyzzz/audioquantize/core/Stems.java");
            java.nio.file.Path b = java.nio.file.Path.of(root + "fatyzzz-slice/src/io/github/fatyzzz/slice/core/Stems.java");
            if (!java.nio.file.Files.isRegularFile(a) || !java.nio.file.Files.isRegularFile(b)) continue;
            try {
                String sa = java.nio.file.Files.readString(a), sb = java.nio.file.Files.readString(b);
                check(sa.substring(sa.indexOf(';')).equals(sb.substring(sb.indexOf(';'))), "Stems.java differs from slice's copy");
                System.out.println("Stems.java same as slice's copy");
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
            return;
        }
        System.out.println("Stems.java copy check skipped (run from the repo root)");
    }

    /** M3: an event with fewer than two markers gets markers at its content start and end, as Bitwig's own code. */
    static void edges() {
        AudioQuantCore.Warp w = c -> c / BPS;
        List<Marker> none = AudioQuantCore.withEdges(List.of(), 1, 9, w);
        check(none.equals(List.of(new Marker(1, 0.5), new Marker(9, 4.5))), "edges on an empty map: " + none);
        List<Marker> one = AudioQuantCore.withEdges(List.of(new Marker(4, 2.1)), 1, 9, w);
        check(one.equals(List.of(new Marker(1, 0.5), new Marker(4, 2.1), new Marker(9, 4.5))), "edges around one: " + one);
        List<Marker> atStart = AudioQuantCore.withEdges(List.of(new Marker(1, 0.7)), 1, 9, w);
        check(atStart.equals(List.of(new Marker(1, 0.7), new Marker(9, 4.5))), "existing start kept: " + atStart);
        // and the result quantizes like any event
        List<Point> m = map(List.of(new Onset(1.05, 1)), plain());
        List<Marker> out = AudioQuantCore.apply(m, none, -1, w, true);
        near(beatOf(out, (1.05 + 1) / BPS) - 1, 1.0, "fresh event quantized");
    }

    static void slices() {
        double min = 0.02, fade = 0.004; // 10 ms and 2 ms at 120 BPM
        // a slice never plays past its own audio: a later next slice leaves a gap, not a repeat of the next hit
        SliceCore.Slice capped = SliceCore.plan(0, 4, List.of(new Point(1, 1), new Point(2, 2.1)), min, fade).get(1);
        check(capped.end() - capped.dst() <= 1 + 1e-9, "slice capped at its own audio: " + capped);
        // split only: cuts stay, slices butt up, fades on cuts only
        // (gapless also covers: no overlaps, nothing past its own audio)
        List<SliceCore.Slice> s = SliceCore.plan(0, 4, List.of(new Point(1, 1), new Point(2, 2), new Point(3, 3)), min, fade);
        check(s.size() == 4, "4 slices: " + s);
        sane(s, 0, 4, min);
        near(s.get(0).fadeIn(), 0, "no fade at the event start");
        near(s.get(3).fadeOut(), 0, "no fade at the event end");
        near(s.get(1).fadeIn(), fade, "fade in on a cut");
        near(s.get(1).fadeOut(), fade, "fade out on a cut");
        for (int i = 0; i + 1 < s.size(); i++) near(s.get(i).end(), s.get(i + 1).dst(), "split only: no gap");
        // fades and min length are times: their beats are taken at each cut
        List<SliceCore.Slice> tf = SliceCore.plan(0, 4, List.of(new Point(1, 1), new Point(3, 3)), x -> min, x -> x < 2 ? fade : 2 * fade);
        near(tf.get(1).fadeIn(), fade, "fade at the first cut");
        near(tf.get(2).fadeIn(), 2 * fade, "fade at a slower cut");
        // moved: each slice starts at its target, the one before ends there or where its own audio ends
        List<SliceCore.Slice> mv = SliceCore.plan(0, 4, List.of(new Point(1.05, 1), new Point(1.9, 2), new Point(3.1, 3)), min, fade);
        sane(mv, 0, 4, min);
        near(mv.get(1).src(), 1.05, "slice source");
        near(mv.get(1).dst(), 1, "slice target");
        near(mv.get(1).end(), 1.85, "ends with its own audio, gap before the next");
        near(mv.get(2).end(), 3, "trimmed to the next start");
        // min length: cuts closer than 10 ms to each other or the ends merge
        List<SliceCore.Slice> mg = SliceCore.plan(0, 4, List.of(new Point(0.01, 0.01), new Point(1, 1), new Point(1.01, 1.01),
                new Point(3.995, 3.995)), min, fade);
        check(mg.size() == 2, "close cuts merged: " + mg);
        sane(mg, 0, 4, min);
        // targets that would leave a slice too short merge it too
        List<SliceCore.Slice> sq = SliceCore.plan(0, 4, List.of(new Point(1, 1), new Point(1.1, 1.005)), min, fade);
        check(sq.size() == 2, "squeezed slice merged: " + sq);
        sane(sq, 0, 4, min);
        // a hit right at the event start moves the whole first slice
        List<SliceCore.Slice> hd = SliceCore.plan(1.03, 4, List.of(new Point(1.03, 1), new Point(2, 2)), min, fade);
        near(hd.get(0).dst(), 1, "head hit moves the event start");
        sane(hd, 1.03, 4, min);
        // fades never longer than half a slice
        List<SliceCore.Slice> sh = SliceCore.plan(0, 4, List.of(new Point(1, 1), new Point(1.03, 1.03)), min, 0.1);
        for (SliceCore.Slice x : sh) check(x.fadeIn() + x.fadeOut() <= x.end() - x.dst() + 1e-12, "fade fits " + x);
        // busy random pattern: still no gaps or overlaps
        List<Point> rnd = new ArrayList<>();
        for (int i = 1; i < 60; i++) {
            double src = i * 0.25 + Math.sin(i * 1.7) * 0.1;
            rnd.add(new Point(src, Math.round(src * 4) / 4.0));
        }
        sane(SliceCore.plan(0, 16, rnd, min, fade), 0, 16, min);
    }

    /** No overlaps, nothing past a slice's own audio, every slice long enough, the cuts in source order. */
    static void sane(List<SliceCore.Slice> s, double start, double end, double min) {
        for (int i = 0; i < s.size(); i++) {
            SliceCore.Slice x = s.get(i);
            double nextSrc = i + 1 < s.size() ? s.get(i + 1).src() : end;
            check(x.end() - x.dst() >= min - 1e-9, "slice too short: " + x);
            check(x.end() - x.dst() <= nextSrc - x.src() + 1e-9, "past its own audio at " + i + ": " + s);
            if (i + 1 < s.size()) check(x.end() <= s.get(i + 1).dst() + 1e-12, "overlap at " + i + ": " + s);
            if (i > 0) check(x.src() > s.get(i - 1).src() + min - 1e-9, "sources ascending: " + s);
        }
        SliceCore.Slice last = s.get(s.size() - 1);
        near(last.end() - last.dst(), end - last.src(), "last slice keeps its own length");
        check(Math.abs(s.get(0).src() - start) < 1e-12, "first slice starts at the event: " + s);
    }

    static void groove() {
        // base: the editor grid step, nearest of 1/4, 1/8, 1/8T, 1/16, 1/16T, 1/32
        check(GrooveCore.base(0.25) == 3 && GrooveCore.base(1 / 6.0) == 4 && GrooveCore.base(1 / 3.0) == 2, "base pick");
        check(GrooveCore.base(0.5) == 1 && GrooveCore.base(1) == 0 && GrooveCore.base(0.125) == 3 + 2, "base pick 2");
        check(GrooveCore.base(0.0625) == 5 && GrooveCore.base(4) == 0 && GrooveCore.base(0.27) == 3, "base pick clamps to nearest");
        List<Onset> hits = List.of(new Onset(8.02, 0.9), new Onset(8.51, 0.3), new Onset(9.27, 1.8), new Onset(13.9, 0.6),
                new Onset(7.5, 1));
        GrooveCore.Groove g = GrooveCore.build("Kick & <Snare>", hits, 8, 3);
        near(g.length(), 8, "length: ceil to whole bars");
        check(g.times().length == 4, "hits before the start dropped");
        for (double t : g.times()) check(t >= 0 && t < g.length(), "time inside the loop " + t);
        for (int v : g.velocities()) check(v >= 1 && v <= 127, "velocity range " + v);
        check(g.velocities()[2] == 127, "strongest is 127");
        near(g.times()[0], 0.02, "time from the bar start");
        GrooveCore.Groove big = GrooveCore.build("x", List.of(new Onset(0.5, 1), new Onset(70, 1)), 0, 3);
        near(big.length(), 64, "length capped at 64 beats");
        check(big.times().length == 1, "hits past the loop dropped");
        // file name: sanitized, no time stamp
        String fn = GrooveCore.fileName("Kick/Snare: take 1?");
        check(fn.equals("Kick Snare take 1.agr"), "file name " + fn);
        check(GrooveCore.fileName("  ").equals("Audio.agr"), "empty name");
        // base from the hits (no editor grid): median gap, straight vs triplet by grid fit
        check(GrooveCore.baseFromHits(new double[] {0, 0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75}) == 3, "base from hits: 1/16");
        check(GrooveCore.baseFromHits(new double[] {0, 0.29, 0.5, 0.79, 1, 1.29}) == 3, "base from hits: swung 1/16");
        check(GrooveCore.baseFromHits(new double[] {0, 0.5, 1, 1.5, 2, 3}) == 1, "base from hits: 1/8");
        check(GrooveCore.baseFromHits(new double[] {0, 1 / 3.0, 2 / 3.0, 1, 4 / 3.0, 5 / 3.0}) == 2, "base from hits: 1/8T");
        check(GrooveCore.baseFromHits(new double[] {0, 1 / 6.0, 1 / 3.0, 0.5, 2 / 3.0, 1}) == 4, "base from hits: 1/16T");
        check(GrooveCore.baseFromHits(new double[] {0, 0.125, 0.25, 0.375, 0.5, 0.625, 1}) == 5, "base from hits: 1/32");
        check(GrooveCore.baseFromHits(new double[] {0, 1, 2, 3}) == 1, "base from hits: quarters give 1/8");
        check(GrooveCore.baseFromHits(new double[] {0, 0.01}) == 3 && GrooveCore.baseFromHits(new double[] {1}) == 3,
                "base from hits: too few gaps give 1/16");
        // round trip through global-groove's reader rules
        try {
            java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("aqgroove").resolve("Grooves");
            java.nio.file.Path f = GrooveCore.write(dir, "Kick 1.agr", g, "/a/kick.wav");
            GGRead r = GGRead.read(f);
            check(r.base == 3 && Math.abs(r.length - 8) < 1e-9 && Math.abs(r.timing - 1) < 1e-9, "read header");
            check(r.times.length == g.times().length, "read notes " + r.times.length);
            for (int i = 0; i < r.times.length; i++) {
                check(Math.abs(r.times[i] - g.times()[i]) < 1e-4, "read time " + i);
                check(r.velocities[i] == g.velocities()[i], "read velocity " + i);
            }
            check(java.nio.file.Files.readString(f).contains("Kick &amp; &lt;Snare&gt;"), "name escaped");
            java.nio.file.Path again = GrooveCore.write(dir, "Kick 1.agr", big, "/a/kick.wav");
            check(again.equals(f), "same source overwrites: " + again);
            check(GGRead.read(f).times.length == big.times().length, "overwritten content");
            f = GrooveCore.write(dir, "Kick 1.agr", g, "/a/kick.wav");
            java.nio.file.Path f2 = GrooveCore.write(dir, "Kick 1.agr", g, "/b/kick.wav"),
                    f3 = GrooveCore.write(dir, "Kick 1.agr", g, "/c/kick \"&<.wav");
            check(f2.getFileName().toString().equals("Kick 1 2.agr") && f3.getFileName().toString().equals("Kick 1 3.agr"),
                    "other source with the same name gets a number: " + f2 + ", " + f3);
            check(GrooveCore.write(dir, "Kick 1.agr", g, "/c/kick \"&<.wav").equals(f3), "escaped source matches");
            java.nio.file.Files.writeString(dir.resolve("Foreign.agr"), "<Ableton><Groove><Annotation Value=\"\" /></Groove></Ableton>");
            check(GrooveCore.write(dir, "Foreign.agr", g, "/a/kick.wav").getFileName().toString().equals("Foreign 2.agr"),
                    "a file not ours is never overwritten");
            check(GGRead.read(f).times.length == r.times.length, "first file untouched");
        } catch (java.io.IOException e) {
            throw new AssertionError("groove round trip: " + e);
        }
    }

    /** A copy of global-groove's Groove.read rules for plain XML (Groove.java read/check/xml/setNotes, 0.10.1). */
    static final class GGRead {
        double length, timing;
        int base;
        double[] times, velocities;

        static GGRead read(java.nio.file.Path file) throws java.io.IOException {
            String s = java.nio.file.Files.readString(file);
            if (!s.substring(0, Math.min(s.length(), 200)).contains("<Ableton")) throw new java.io.IOException("not xml");
            GGRead g = new GGRead();
            String loop = section(s, "Loop");
            double ls = num(attr(tag(loop, "LoopStart"), "Value"), 0), le = num(attr(tag(loop, "LoopEnd"), "Value"), Double.NaN);
            g.length = le - ls;
            String tail = s.substring(Math.max(0, s.lastIndexOf("</Clip>")));
            g.base = (int) num(attr(tag(tail, "Grid"), "Value"), 3);
            g.timing = num(attr(tag(tail, "TimingAmount"), "Value"), 100) / 100;
            List<double[]> notes = new ArrayList<>();
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("<MidiNoteEvent\\b([^>]*)>").matcher(s);
            while (m.find()) {
                String a = m.group(1);
                if ("false".equals(attr(a, "IsEnabled"))) continue;
                notes.add(new double[]{num(attr(a, "Time"), Double.NaN), num(attr(a, "Duration"), 1), num(attr(a, "Velocity"), 100)});
            }
            notes.removeIf(n -> !Double.isFinite(n[0]));
            notes.sort((x, y) -> Double.compare(x[0], y[0]));
            List<double[]> keep = new ArrayList<>();
            for (double[] n : notes) {
                double t = n[0] - ls;
                if (t < -0.01 || t >= g.length - 1e-6) continue;
                if (!keep.isEmpty() && Math.abs(t - keep.get(keep.size() - 1)[0]) < 0.004) continue;
                keep.add(new double[]{t, n[1], n[2]});
            }
            g.times = keep.stream().mapToDouble(n -> n[0]).toArray();
            g.velocities = keep.stream().mapToDouble(n -> n[2]).toArray();
            if (g.times.length == 0) throw new java.io.IOException("the groove has no notes");
            if (!(g.length > 0) || g.length > 1024) throw new java.io.IOException("unusable groove length " + g.length);
            if (g.base < 0 || g.base >= 6) throw new java.io.IOException("unknown Base value " + g.base);
            for (double t : g.times) if (!Double.isFinite(t)) throw new java.io.IOException("bad note time");
            return g;
        }

        static String section(String s, String tag) {
            int a = s.indexOf("<" + tag + ">");
            int e = a < 0 ? -1 : s.indexOf("</" + tag + ">", a);
            return a < 0 || e < 0 ? "" : s.substring(a, e);
        }

        static String tag(String s, String tag) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("<" + tag + "\\b([^>]*)/?>").matcher(s);
            return m.find() ? m.group(1) : "";
        }

        static String attr(String attrs, String name) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b" + name + "=\"([^\"]*)\"").matcher(attrs);
            return m.find() ? m.group(1) : null;
        }

        static double num(String s, double dflt) {
            if (s == null) return dflt;
            try { return Double.parseDouble(s); } catch (NumberFormatException e) { return dflt; }
        }
    }

    /** PcmFile against javax.sound's own decoding of files javax.sound wrote: WAV 16/24/float32 and AIFF 16, stereo. Null when all match. */
    static String pcmVsJavax() {
        java.util.Random r = new java.util.Random(7);
        var le = java.nio.ByteOrder.LITTLE_ENDIAN;
        try {
            for (String c : new String[] {"WAVE 16", "WAVE 24", "WAVE 32f", "AIFF 16"}) {
                int bits = Integer.parseInt(c.replaceAll("\\D", "")), ch = 2, n = 3000, bps = bits / 8;
                boolean fl = c.endsWith("f"), aiff = c.startsWith("AIFF");
                byte[] b = new byte[n * ch * bps];
                r.nextBytes(b);
                if (fl) for (int i = 0; i < n * ch; i++) java.nio.ByteBuffer.wrap(b).order(le).putFloat(4 * i, (float) r.nextGaussian());
                var fmt = new javax.sound.sampled.AudioFormat(fl ? javax.sound.sampled.AudioFormat.Encoding.PCM_FLOAT
                        : javax.sound.sampled.AudioFormat.Encoding.PCM_SIGNED, 44100, bits, ch, bps * ch, 44100, aiff);
                java.io.File f = java.io.File.createTempFile("pcmfile", aiff ? ".aif" : ".wav");
                f.deleteOnExit();
                javax.sound.sampled.AudioSystem.write(new javax.sound.sampled.AudioInputStream(new java.io.ByteArrayInputStream(b), fmt, n),
                        aiff ? javax.sound.sampled.AudioFileFormat.Type.AIFF : javax.sound.sampled.AudioFileFormat.Type.WAVE, f);
                float[] want = new float[n * ch], got = new float[n * ch];
                var asFloat = new javax.sound.sampled.AudioFormat(javax.sound.sampled.AudioFormat.Encoding.PCM_FLOAT, 44100, 32, ch, 4 * ch, 44100, false);
                try (var s = javax.sound.sampled.AudioSystem.getAudioInputStream(asFloat, javax.sound.sampled.AudioSystem.getAudioInputStream(f))) {
                    java.nio.ByteBuffer.wrap(s.readAllBytes()).order(le).asFloatBuffer().get(want);
                }
                try (PcmFile p = PcmFile.open(f)) {
                    int k = p.read(got, n + 1);
                    if (p.channels() != ch || p.sampleRate() != 44100 || p.frames() != n || k != n || p.read(got, 1) != 0) return c + ": header/length";
                    for (int i = 0; i < n * ch; i++) if (Math.abs(got[i] - want[i]) > 1e-6) return c + ": sample " + i + " " + got[i] + " vs " + want[i];
                }
            }
            return null;
        } catch (Exception e) {
            return e.toString();
        }
    }

    /** One reader in five jars: every copy must match this one but for the package. */
    static void pcmCopies() {
        String[] dirs = {"audio-quantize/src/io/github/fatyzzz/audioquantize/core", "slice/src/io/github/fatyzzz/slice/core",
            "tempo/src/io/github/fatyzzz/tempo/core", "transients/src/io/github/fatyzzz/transients/core", "trim/src/io/github/fatyzzz/trim"};
        for (String root : new String[] {"", "../"}) {
            if (!java.nio.file.Files.isDirectory(java.nio.file.Path.of(root + "fatyzzz-slice"))) continue;
            try {
                String first = null;
                for (String d : dirs) {
                    String s = java.nio.file.Files.readString(java.nio.file.Path.of(root + "fatyzzz-" + d + "/PcmFile.java"));
                    s = s.substring(s.indexOf(';'));
                    if (first == null) first = s;
                    check(s.equals(first), "PcmFile.java in " + d + " differs");
                }
                System.out.println("PcmFile.java same in all five mods");
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
            return;
        }
        System.out.println("PcmFile.java copy check skipped (run from the repo root)");
    }
}
