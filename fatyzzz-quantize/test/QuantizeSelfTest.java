import io.github.fatyzzz.quantize.core.QuantizeCore;
import io.github.fatyzzz.quantize.core.QuantizeCore.Feel;
import io.github.fatyzzz.quantize.core.QuantizeCore.In;
import io.github.fatyzzz.quantize.core.QuantizeCore.Mode;
import io.github.fatyzzz.quantize.core.QuantizeCore.Out;
import io.github.fatyzzz.quantize.core.QuantizeCore.Params;
import java.util.List;

/** Run: see README "Development". Prints QUANT_OK. Checks don't depend on -ea. */
public final class QuantizeSelfTest {
    static final double S16 = 0.25; // 1/16 in beats

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    static void near(double got, double want, String what) {
        check(Math.abs(got - want) < 1e-9, what + ": got " + got + ", want " + want);
    }

    static Params p(Mode mode) {
        return new Params(S16, 1, 0, 1, mode, 1 / 16.0, true);
    }

    static In n(double s, double e) {
        return new In(s, e, 60, 0, "clip");
    }

    static Out one(In in, Params p) {
        return QuantizeCore.quantize(List.of(in), p).get(0);
    }

    public static void main(String[] args) {
        // Grid sizes
        near(QuantizeCore.step(16, Feel.STRAIGHT), 0.25, "1/16");
        near(QuantizeCore.step(8, Feel.TRIPLET), 1 / 3.0, "1/8 triplet");
        near(QuantizeCore.step(8, Feel.DOTTED), 0.75, "1/8 dotted");
        near(QuantizeCore.step(4, Feel.QUINTOLE), 0.8, "1/4 quintole");
        near(QuantizeCore.step(4, Feel.SEPTOLE), 4 / 7.0, "1/4 septole");

        // Default mode: start to the nearest line, length kept
        Out o = one(n(1.1, 1.6), p(Mode.STARTS_KEEP_LENGTH));
        near(o.start(), 1.0, "keep length start");
        near(o.end(), 1.5, "keep length end");
        near(one(n(1.2, 1.6), p(Mode.STARTS_KEEP_LENGTH)).start(), 1.25, "rounds up");

        // Strength 50 %: halfway
        o = one(n(1.1, 1.6), p(Mode.STARTS_KEEP_LENGTH).withStrength(0.5));
        near(o.start(), 1.05, "strength start");
        near(o.end(), 1.55, "strength keeps length");
        near(one(n(1.1, 1.6), p(Mode.STARTS_KEEP_LENGTH).withStrength(0)).start(), 1.1, "strength 0");

        // Swing 50 %: odd 1/16 lines move a quarter step later, counted from the clip start
        Params sw = new Params(S16, 1, 0.5, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, true);
        near(one(n(0.3, 0.4), sw).start(), 0.3125, "swung offbeat");
        near(one(n(0.52, 0.6), sw).start(), 0.5, "on-beat unswung");
        near(one(n(1.8, 1.9), sw).start(), 1.8125, "swung offbeat in beat 2");
        near(one(n(0.07, 0.1), sw).start(), 0.0, "before swung line, nearer the beat");

        // Catch window 40 %: only within 0.05 beats of a line
        Params win = new Params(S16, 1, 0, 0.4, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, true);
        near(one(n(1.04, 1.5), win).start(), 1.0, "inside window");
        near(one(n(1.1, 1.5), win).start(), 1.1, "outside window untouched");
        near(one(n(1.1, 1.5), win).end(), 1.5, "outside window end untouched");

        // Modes
        o = one(n(1.1, 1.6), p(Mode.STARTS_ONLY));
        near(o.start(), 1.0, "starts only start");
        near(o.end(), 1.6, "starts only end fixed");
        o = one(n(1.1, 1.6), p(Mode.STARTS_AND_ENDS));
        near(o.start(), 1.0, "starts+ends start");
        near(o.end(), 1.5, "starts+ends end");
        o = one(n(1.1, 1.6), p(Mode.ENDS_ONLY));
        near(o.start(), 1.1, "ends only start fixed");
        near(o.end(), 1.5, "ends only end");
        // An end nearest its own start goes to the next line instead
        o = one(n(1.0, 1.1), p(Mode.STARTS_AND_ENDS));
        near(o.end(), 1.25, "end not onto start");
        // A start moved past its end (starts only) leaves the minimum length, or the old one if shorter
        o = one(n(1.2, 1.3), p(Mode.STARTS_ONLY));
        near(o.end(), 1.3125, "min length");
        o = one(n(1.2, 1.22), p(Mode.STARTS_ONLY));
        near(o.end(), 1.27, "min length capped by old length");
        // A short note that was never shortened isn't lengthened
        o = one(n(1.0, 1.02), p(Mode.STARTS_ONLY));
        near(o.end(), 1.02, "short note untouched");

        // Triplet and dotted grids
        Params trip = new Params(QuantizeCore.step(8, Feel.TRIPLET), 1, 0, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, true);
        near(one(n(0.3, 0.4), trip).start(), 1 / 3.0, "triplet");
        near(one(n(0.7, 0.8), trip).start(), 2 / 3.0, "triplet 2");
        Params dot = new Params(QuantizeCore.step(8, Feel.DOTTED), 1, 0, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, true);
        near(one(n(0.8, 0.9), dot).start(), 0.75, "dotted");
        near(one(n(1.4, 1.5), dot).start(), 1.5, "dotted 2");

        // Overlap repair: two same-pitch notes; the earlier is trimmed, nothing removed
        List<Out> r = QuantizeCore.quantize(List.of(n(0.9, 1.6), n(1.45, 1.7)), p(Mode.STARTS_KEEP_LENGTH));
        near(r.get(0).start(), 1.0, "ov a start");
        near(r.get(0).end(), 1.5, "ov a trimmed");
        near(r.get(1).start(), 1.5, "ov b start");
        // Both snap onto one line: both kept, each with a positive length
        r = QuantizeCore.quantize(List.of(n(0.98, 1.4), n(1.03, 1.2)), p(Mode.STARTS_KEEP_LENGTH));
        check(r.size() == 2, "never deletes");
        for (Out x : r) check(x.end() - x.start() >= 1 / 16.0 - 1e-9, "positive length " + x);
        check(r.get(0).end() <= r.get(1).start() + 1e-9 || r.get(1).end() <= r.get(0).start() + 1e-9, "no overlap " + r);
        // Different pitch or lane: no repair
        r = QuantizeCore.quantize(List.of(n(0.9, 1.6), new In(1.45, 1.7, 61, 0, "clip")), p(Mode.STARTS_KEEP_LENGTH));
        near(r.get(0).end(), 1.7, "other pitch untouched");
        r = QuantizeCore.quantize(List.of(n(0.9, 1.6), new In(1.45, 1.7, 60, 0, "other")), p(Mode.STARTS_KEEP_LENGTH));
        near(r.get(0).end(), 1.7, "other lane untouched");
        // Repair off: overlap stays
        Params noFix = new Params(S16, 1, 0, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, false);
        r = QuantizeCore.quantize(List.of(n(0.9, 1.6), n(1.45, 1.7)), noFix);
        near(r.get(0).end(), 1.7, "repair off");

        // Repair never lengthens the earlier note; a pushed note keeps its length (keep-length mode)
        Params k = new Params(0.25, 1, 0, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, true);
        r = QuantizeCore.quantize(List.of(n(1.0, 1.05), n(1.02, 1.08)), k);
        near(r.get(0).end() - r.get(0).start(), 0.05, "repair must not lengthen a");
        near(r.get(1).end() - r.get(1).start(), 1 / 16.0, "pushed b: repaired notes get at least the minimum");
        Params sw1 = new Params(0.25, 1, 1, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, true);
        r = QuantizeCore.quantize(List.of(n(0.45, 0.5), n(0.6, 0.7)), sw1);
        near(r.get(1).end() - r.get(1).start(), 0.1, "displaced note keeps length");
        near(r.get(0).end() - r.get(0).start(), 0.05, "a not lengthened");
        // Starts only: a pushed note's end stays put unless that leaves it too short
        r = QuantizeCore.quantize(List.of(n(1.0, 1.05), n(1.02, 1.6)), k.withMode(Mode.STARTS_ONLY));
        near(r.get(1).start(), 1.25, "starts only pushed start");
        near(r.get(1).end(), 1.6, "starts only pushed end stays");
        // Catch window also limits an end pushed past its start
        o = one(n(1.0, 1.01), new Params(0.25, 1, 0, 0.2, Mode.STARTS_AND_ENDS, 1 / 16.0, true));
        check(Math.abs(o.end() - 1.01) <= 0.025 + 1e-9, "end outside catch window moved " + o);
        o = one(n(1.0, 1.01), new Params(0.25, 1, 0, 0.2, Mode.ENDS_ONLY, 1 / 16.0, true));
        near(o.end(), 1.01, "ends only: pushed end outside window untouched");
        // Broken input (zero or negative length) comes out with the minimum length
        o = one(n(1.1, 1.0), k);
        check(o.end() > o.start(), "negative length stays negative " + o);
        near(o.end() - o.start(), 1 / 16.0, "negative length gets minimum");
        o = one(n(1.1, 1.1), k.withMode(Mode.STARTS_ONLY));
        check(o.end() > o.start(), "zero length " + o);

        // Host edit steps (move keeps the length, setEnd sets the end)
        QuantizeCore.Steps st = QuantizeCore.steps(1.1, 1.6, 1.0, 1.6); // starts only
        check(st.move() && st.setEnd(), "start-only change must reset the end after move " + st);
        st = QuantizeCore.steps(1.1, 1.6, 1.0, 1.5); // keep length
        check(st.move() && !st.setEnd(), "keep length: move only " + st);
        st = QuantizeCore.steps(1.0, 1.6, 1.0, 1.5); // end only
        check(!st.move() && st.setEnd(), "end only " + st);
        st = QuantizeCore.steps(1.0, 1.5, 1.0, 1.5);
        check(!st.move() && !st.setEnd(), "no change " + st);

        // Idempotence at 100 %: quantizing the result again changes nothing
        List<In> mess = List.of(n(0.07, 0.5), n(0.3, 0.45), n(1.13, 2.01), new In(1.0, 1.3, 64, 1, "clip"),
                n(0.98, 1.05), new In(2.62, 3.3, 67, 0, "clip"));
        for (Mode m : Mode.values()) {
            for (Params base : new Params[] {p(m), sw.withMode(m), trip.withMode(m), dot.withMode(m)}) {
                List<Out> first = QuantizeCore.quantize(mess, base);
                List<In> again = new java.util.ArrayList<>();
                for (int i = 0; i < mess.size(); i++) {
                    In in = mess.get(i);
                    again.add(new In(first.get(i).start(), first.get(i).end(), in.pitch(), in.channel(), in.lane()));
                }
                List<Out> second = QuantizeCore.quantize(again, base);
                for (int i = 0; i < first.size(); i++) {
                    near(second.get(i).start(), first.get(i).start(), "idempotent start " + m + " #" + i);
                    near(second.get(i).end(), first.get(i).end(), "idempotent end " + m + " #" + i);
                    check(first.get(i).end() > first.get(i).start(), "positive " + m + " #" + i);
                }
            }
        }
        // Bitwig dialog grid and humanize scales map onto ours
        near(QuantizeCore.bitwigStep(16, 1), QuantizeCore.step(16, Feel.STRAIGHT), "dialog 1/16");
        near(QuantizeCore.bitwigStep(8, 3), QuantizeCore.step(8, Feel.TRIPLET), "dialog 1/8 triplet");
        near(QuantizeCore.bitwigStep(16, 5), QuantizeCore.step(16, Feel.QUINTOLE), "dialog 1/16 quintole");
        near(QuantizeCore.bitwigStep(4, 7), QuantizeCore.step(4, Feel.SEPTOLE), "dialog 1/4 septole");
        near(QuantizeCore.bitwigHumanize(1), 1 / 48.0, "dialog humanize 100 %");

        // End strength separate from start strength
        Params ends = new Params(S16, 1, 0, 1, Mode.STARTS_AND_ENDS, 1 / 16.0, false, 0.5, 0, 0);
        Out half = one(n(0.05, 0.4), ends);
        near(half.start(), 0, "start at full strength");
        near(half.end(), 0.45, "end halfway to 0.5");
        Out noEnd = one(n(0.05, 0.4), new Params(S16, 1, 0, 1, Mode.ENDS_ONLY, 1 / 16.0, false, 0, 0, 0));
        near(noEnd.end(), 0.4, "end strength 0 leaves the end");
        near(noEnd.start(), 0.05, "ends only leaves the start");

        // Swing above 1 (Bitwig Shuffle 100 % = 4/3): off-beat 2/3 of a step late
        Params shuffle = new Params(S16, 1, QuantizeCore.MAX_SWING, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, false);
        near(one(n(0.4, 0.5), shuffle).start(), 0.25 + 0.25 * 2 / 3, "full shuffle off-beat");

        // Humanize: deterministic per seed, bounded, order independent, off when 0
        double h = 0.02;
        Params hum = new Params(S16, 1, 0, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, false, 1, h, 42);
        List<In> group = List.of(n(0.03, 0.2), new In(0.52, 0.7, 62, 0, "clip"), new In(1.01, 1.2, 64, 0, "clip"));
        List<Out> h1 = QuantizeCore.quantize(group, hum);
        List<Out> h2 = QuantizeCore.quantize(group, hum);
        List<Out> rev = QuantizeCore.quantize(List.of(group.get(2), group.get(1), group.get(0)), hum);
        boolean moved = false;
        double[] lines = {0, 0.5, 1};
        for (int i = 0; i < group.size(); i++) {
            near(h1.get(i).start(), h2.get(i).start(), "humanize repeatable #" + i);
            near(h1.get(i).start(), rev.get(2 - i).start(), "humanize order independent #" + i);
            double off = h1.get(i).start() - lines[i];
            check(Math.abs(off) <= h + 1e-12, "humanize bounded #" + i + ": " + off);
            near(h1.get(i).end() - h1.get(i).start(), group.get(i).end() - group.get(i).start(), "humanize keeps length #" + i);
            moved |= Math.abs(off) > 1e-9;
        }
        check(moved, "humanize moves something");
        Params otherSeed = new Params(S16, 1, 0, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, false, 1, h, 43);
        check(QuantizeCore.quantize(group, otherSeed).get(0).start() != h1.get(0).start(), "seed changes humanize");
        Params hum0 = new Params(S16, 1, 0, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, false, 1, 0, 42);
        near(one(n(0.03, 0.2), hum0).start(), 0, "humanize 0 is exact");
        // Humanize never moves a note at or after 0 before the clip start
        for (long seed = 0; seed < 64; seed++) {
            Out z = one(new In(0.01, 0.2, 60, 0, "c"),
                    new Params(0.25, 1, 0, 1, Mode.STARTS_KEEP_LENGTH, 1 / 16.0, false, 1, 1 / 48.0, seed));
            check(z.start() >= 0, "humanize below 0, seed " + seed + ": " + z);
        }
        // Start and End Amount both 0: nothing moves, humanize included (as Bitwig)
        Out still = one(n(0.3, 0.5), new Params(S16, 0, 0, 1, Mode.STARTS_AND_ENDS, 1 / 16.0, false, 0, 1 / 48.0, 42));
        near(still.start(), 0.3, "amounts 0 keep the start");
        near(still.end(), 0.5, "amounts 0 keep the end");

        System.out.println("QUANT_OK");
    }
}
