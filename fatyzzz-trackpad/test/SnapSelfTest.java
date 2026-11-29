package io.github.fatyzzz.trackpad.core;

import static io.github.fatyzzz.trackpad.core.TrackpadSelfTest.check;

import java.util.Arrays;
import java.util.function.DoubleUnaryOperator;

/** Soft snap: detent lists, catch exactly on a detent, hold, release without a jump, flick and Shift pass-through. */
final class SnapSelfTest {
    static final long MS = 1_000_000L;
    static final double FLICK = 3000e-9; // ValueEdit.FLICK_PX_PER_NS at 100% sensitivity

    static boolean near(double a, double b) {
        return Math.abs(a - b) < 1e-9;
    }

    /** Drives a snap like ValueEdit does: lands on a catch, else adds the returned px. Returns the end position. */
    static double drive(Snap s, double p, double k, double[] moves, long t0, long stepNs, boolean fine) {
        long t = t0;
        for (double px : moves) {
            t += stepNs;
            double out = s.move(p, px, k, t, fine);
            p = s.caught() ? s.heldAt() : Math.max(0, Math.min(1, p + out * k));
        }
        return p;
    }

    static double[] repeat(double px, int n) {
        double[] m = new double[n];
        Arrays.fill(m, px);
        return m;
    }

    static void run() {
        // detent lists
        double[] fader = Snap.volumeDb(Double.NEGATIVE_INFINITY, 6);
        check(fader[fader.length - 1] == 5 && Arrays.stream(fader).noneMatch(d -> d == 6), "top end (+6) is the range stop, no detent");
        check(Arrays.stream(fader).anyMatch(d -> d == 0) && Arrays.stream(fader).anyMatch(d -> d == -6), "0 and -6 dB");
        check(Arrays.stream(fader).anyMatch(d -> d == -11) && Arrays.stream(fader).noneMatch(d -> d == -13), "1 dB steps stop at -12");
        check(Arrays.stream(fader).anyMatch(d -> d == -15) && Arrays.stream(fader).anyMatch(d -> d == -30)
                && Arrays.stream(fader).noneMatch(d -> d == -33), "3 dB steps from -30 to -12");
        check(fader[0] == -60 && Arrays.stream(fader).anyMatch(d -> d == -36), "6 dB steps down to -60");
        double[] gain = Snap.volumeDb(-24, 24);
        check(gain[0] == -21 && gain[gain.length - 1] == 21 && Arrays.stream(gain).anyMatch(d -> d == 9)
                && Arrays.stream(gain).noneMatch(d -> d == 7), "device gain -24..+24: 3 dB steps above +6, ends excluded");

        // a fader with a non-linear curve: display = 20 log10(2 n^3) (made up; the real one comes from Bitwig)
        DoubleUnaryOperator volume = n -> 20 * Math.log10(2 * n * n * n);
        double[][] v = Snap.detents(volume, true, Double.NaN, Snap.VOLUME_PAN);
        int zero = -1;
        for (int i = 0; i < v[0].length; i++) if (v[1][i] == Snap.STRONG) zero = i;
        check(zero >= 0 && near(volume.applyAsDouble(v[0][zero]), 0), "0 dB detent found through the display curve");
        check(Arrays.stream(v[0]).anyMatch(n -> near(volume.applyAsDouble(n), -6)), "-6 dB lands exactly on -6.0");

        DoubleUnaryOperator pan = n -> 200 * n - 100;
        double[][] c = Snap.detents(pan, false, 0.5, Snap.VOLUME_PAN);
        check(c[0].length == 1 && near(c[0][0], 0.5) && c[1][0] == Snap.STRONG, "pan: center only");
        DoubleUnaryOperator hz = n -> 20 * Math.pow(1000, n);
        check(Snap.detents(hz, false, 0.3, Snap.VOLUME_PAN)[0].length == 0, "other params: no detents in Volume & pan");
        double[][] all = Snap.detents(hz, false, 0.3, Snap.ALL);
        check(all[0].length == 4 && Arrays.stream(all[0]).anyMatch(n -> near(n, 0.3)), "All: quarters plus the default");
        double[][] dflt = Snap.detents(hz, false, 0.5, Snap.ALL);
        check(dflt[0].length == 3 && Arrays.stream(dflt[1]).filter(w -> w == Snap.STRONG).count() == 1, "default on a quarter: one strong");
        check(Snap.detents(null, false, Double.NaN, Snap.ALL)[0].length == 3, "unknown parameter in All: quarters");
        check(Snap.detents(volume, true, Double.NaN, Snap.OFF)[0].length == 0, "off");

        // stick / release: k = 0.001 per px, one detent at 0.5 (weight 1), zone 8 px
        double k = 0.001;
        Snap s = new Snap(new double[] {0.5}, new double[] {1}, k, 8, FLICK);
        double p = drive(s, 0.48, k, repeat(3, 7), 0, 16 * MS, false); // 21 px up: crosses 0.5 at px 20
        check(near(p, 0.5) && near(s.heldAt(), 0.5), "crossing catches exactly on the detent");
        p = drive(s, p, k, repeat(1, 6), 200 * MS, 16 * MS, false); // 1 px left over + 6 = 7 <= 8
        check(near(p, 0.5), "held while the scroll stays inside the zone");
        double out = s.move(p, 2, k, 400 * MS, false); // 9 px piled up: release with 1 px
        check(near(out, 1) && Double.isNaN(s.heldAt()), "release moves on by the excess only (no jump)");
        p += out * k;
        check(s.move(p, 2, k, 416 * MS, false) == 2, "free after release");

        // reverse inside the hold: back out the other side after the same zone
        s = new Snap(new double[] {0.5}, new double[] {1}, k, 8, FLICK);
        p = drive(s, 0.49, k, new double[] {12}, 0, 16 * MS, false); // caught with 2 px over
        check(near(p, 0.5), "caught");
        check(s.move(p, -8, k, 32 * MS, false) == 0, "reverse still held (-6 net)");
        check(near(s.move(p, -9, k, 48 * MS, false), -7), "reverse out after a full zone the other way");

        // strong detent holds longer
        s = new Snap(new double[] {0.5}, new double[] {Snap.STRONG}, k, 8, FLICK);
        drive(s, 0.495, k, new double[] {6}, 0, 16 * MS, false); // 1 px over
        check(s.move(0.5, 11, k, 32 * MS, false) == 0, "strong: 12 px still held (zone 12)");

        // speed: a flick (40 px every 8 ms = 5000 px/s) passes through, a normal scroll (10 px / 8 ms) and a careful
        // one (2 px / 16 ms) catch, events bunched into one frame don't look fast, inertia always passes, Shift never snaps
        s = new Snap(new double[] {0.5}, new double[] {1}, k, 8, FLICK);
        p = drive(s, 0.2, k, repeat(40, 12), 0, 8 * MS, false);
        check(p > 0.6 && s.snaps() == 0 && s.crossings() == 1 && "too fast".equals(s.missed()), "flick passes through");
        s = new Snap(new double[] {0.5}, new double[] {1}, k, 8, FLICK);
        check(near(drive(s, 0.405, k, repeat(10, 10), 0, 8 * MS, false), 0.5) && s.snaps() == 1, "normal speed catches");
        s = new Snap(new double[] {0.5}, new double[] {1}, k, 8, FLICK);
        check(near(drive(s, 0.47, k, repeat(2, 16), 0, 16 * MS, false), 0.5), "careful scroll catches");
        s = new Snap(new double[] {0.5}, new double[] {1}, k, 8, FLICK);
        check(near(drive(s, 0.475, k, repeat(10, 3), 100 * MS, 0, false), 0.5), "three 10 px events in the same instant catch");
        s = new Snap(new double[] {0.5}, new double[] {1}, k, 8, FLICK);
        check(s.move(0.499, 2, k, 16 * MS, false, true) == 2 && !s.caught() && "momentum".equals(s.missed()), "inertia passes");
        s = new Snap(new double[] {0.5}, new double[] {1}, k, 8, FLICK);
        check(s.move(0.499, 2, k, 16 * MS, true) == 2 && !s.caught() && "shift".equals(s.missed()), "Shift: no snap");
        s = new Snap(new double[] {0.5}, new double[] {1}, k, 8, FLICK);
        drive(s, 0.495, k, new double[] {6}, 0, 16 * MS, false);
        p = drive(s, 0.5, k, repeat(50, 4), 16 * MS, 8 * MS, false);
        check(p > 0.6 && Double.isNaN(s.heldAt()), "a flick while held lets go");

        // one coarse event (20 px) crossing early still catches; its leftover counts at most half the hold
        s = new Snap(new double[] {0.5}, new double[] {1}, k, 8, FLICK);
        check(near(s.move(0.498, 20, k, 100 * MS, false), 2) && s.caught(), "coarse event catches");
        check(s.move(0.5, 4, k, 116 * MS, false) == 0 && near(s.move(0.5, 1, k, 132 * MS, false), 1), "leftover capped at 4 px");

        // moving down catches too; first detent in the direction of motion
        s = new Snap(new double[] {0.3, 0.5}, new double[] {1, 1}, k, 8, FLICK);
        p = drive(s, 0.523, k, repeat(-5, 6), 0, 16 * MS, false);
        check(near(p, 0.5), "down: caught at 0.5, not 0.3");

        // thinning: detents closer than 2 zones (in px) keep the strongest
        s = new Snap(new double[] {0.50, 0.505, 0.52}, new double[] {1, Snap.STRONG, 1}, k, 8, FLICK);
        double[] kept = s.positions();
        check(kept.length == 1 && near(kept[0], 0.505), "close detents thinned to the strong one");
    }
}
