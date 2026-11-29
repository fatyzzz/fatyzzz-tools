package io.github.fatyzzz.trackpad.core;

import java.util.function.Supplier;

/** Pure logic of fatyzzz Trackpad: delta mapping, takeover guard, gesture filter, begin/end pairing, soft snap. Prints TRACKPAD_OK. */
public class TrackpadSelfTest {
    static final long MS = 1_000_000L, DELAY = 300 * MS;
    static int fails, begins, ends, open;
    static double moved;
    static final Object KNOB = "knob", FADER = "fader";

    static void check(boolean ok, String what) {
        if (!ok) {
            fails++;
            System.out.println("FAIL " + what);
        }
    }

    static final Supplier<Pad.Edit> BEGIN = () -> {
        begins++;
        open++;
        check(open == 1, "never two open edits");
        return new Pad.Edit() {
            boolean done;

            public void move(double px) {
                check(!done, "no move after end");
                moved += px;
            }

            public void end() {
                check(!done, "end exactly once");
                done = true;
                ends++;
                open--;
            }
        };
    };

    static void reset() {
        begins = ends = open = 0;
        moved = 0;
    }

    /** A vertical scroll event over a control at time t: the raw hook then the control's handler, as Bitwig orders them. */
    static boolean scroll(Pad p, Object w, double dy, long t) {
        p.onRawWheel(0, dy, true, t, DELAY);
        return p.mayTakeOver(w, DELAY, true) && p.onWheel(w, dy, t, BEGIN);
    }

    public static void main(String[] a) {
        // delta -> drag pixels
        check(Pad.px(10, 1, false, false) == 10, "plain");
        check(Pad.px(10, 0.5, false, false) == 5, "sensitivity");
        check(Pad.px(10, 1, true, false) == -10, "invert");
        check(Math.abs(Pad.px(10, 1, false, true) - 1) < 1e-12, "Shift = Bitwig's fine factor 0.1");

        // takeover guard: a panel scroll that reaches a knob mid-way is not taken
        Pad p = new Pad();
        reset();
        long t = 10_000 * MS;
        p.onRawWheel(0, 5, true, t, DELAY); // panel scrolling
        t += 16 * MS;
        check(!scroll(p, KNOB, 5, t), "ongoing panel scroll not hijacked");
        t += 200 * MS;
        check(!scroll(p, KNOB, 5, t), "200 ms pause is still the same scroll");
        t += 350 * MS;
        check(scroll(p, KNOB, 5, t), "scroll after the takeover delay takes the knob");
        t += 16 * MS;
        check(scroll(p, KNOB, 5, t), "the knob keeps it while scrolling");
        check(begins == 1 && moved == 10, "one edit, both moves");
        check(!p.mayTakeOver(FADER, DELAY, true), "another control can't grab a running scroll");
        check(p.tick(t + 100 * MS) > 0, "no idle end yet");
        check(p.tick(t + 251 * MS) == -1 && ends == 1, "250 ms idle ends the edit (timeout mode)");
        t += 280 * MS;
        check(scroll(p, KNOB, 5, t) && begins == 2, "quick re-scroll on the same knob keeps adjusting");
        p.endEdit();
        t += 100 * MS;
        p.onRawWheel(0, 5, true, t, DELAY); // a panel took this one
        t += 16 * MS;
        p.onRawWheel(0, 5, true, t, DELAY);
        check(!p.mayTakeOver(KNOB, DELAY, true), "after a panel scroll the knob waits for the pause again");
        check(!p.mayTakeOver(FADER, DELAY, true), "another control never gets the quick re-scroll");

        // require modifier
        t += 1000 * MS;
        p.onRawWheel(0, 5, true, t, DELAY);
        check(!p.mayTakeOver(KNOB, DELAY, false), "required modifier missing");

        // sideways pan over a knob is left alone until the next pause
        p = new Pad();
        reset();
        t += 1000 * MS;
        p.onRawWheel(8, 1, true, t, DELAY);
        check(p.mayTakeOver(KNOB, DELAY, true) && !p.onWheel(KNOB, 1, t, BEGIN), "horizontal-dominant start refused");
        t += 16 * MS;
        p.onRawWheel(0, 5, true, t, DELAY);
        check(!p.onWheel(KNOB, 5, t, BEGIN), "refusal holds for the rest of the scroll");
        check(begins == 0, "nothing began");
        check(!p.onWheel(KNOB, 0, t, BEGIN) && begins == 0, "zero delta never begins");

        // native monitor: finger lift ends the edit, its inertia is swallowed and never begins a new one
        p = new Pad();
        p.setMonitored(true);
        reset();
        t += 1000 * MS;
        check(p.onNative(true, Pad.MAY_BEGIN, 0, true) == Pad.PASS, "touch");
        check(p.onNative(true, Pad.BEGAN, 0, true) == Pad.PASS, "began");
        check(scroll(p, KNOB, 5, t), "edit begins");
        check(p.tick(t + 1000 * MS) > 0, "finger resting: no 250 ms end");
        check(p.onNative(true, Pad.ENDED, 0, true) == Pad.SETTLE, "lift asks to settle");
        p.settle();
        check(ends == 1, "lift ended the edit");
        check(p.onNative(true, 0, Pad.BEGAN, true) == Pad.DROP, "inertia dropped");
        t += 400 * MS;
        p.onRawWheel(0, 3, true, t, DELAY); // if one got through anyway
        check(!p.onWheel(KNOB, 3, t, BEGIN) && begins == 1, "inertia never begins an edit");
        check(p.onNative(true, 0, Pad.ENDED, true) == Pad.DROP, "inertia end dropped");
        check(p.onNative(false, 0, 0, true) == Pad.PASS, "mouse wheel untouched");

        // new touch while an edit is open (lost "ended") ends it
        reset();
        t += 1000 * MS;
        p.onNative(true, Pad.MAY_BEGIN, 0, true);
        p.onNative(true, Pad.BEGAN, 0, true);
        check(scroll(p, KNOB, 5, t), "edit 2 begins");
        check(p.onNative(true, Pad.MAY_BEGIN, 0, true) == Pad.SETTLE, "new touch asks to settle");
        p.settle();
        check(ends == 1, "new touch ended the old edit");
        check(p.tick(t + 5000 * MS) == -1, "finger-down cap ends a lost gesture");

        // Ignore momentum off: the edit rides the inertia and ends with it
        p = new Pad();
        p.setMonitored(true);
        reset();
        t += 1000 * MS;
        p.onNative(true, Pad.BEGAN, 0, false);
        check(scroll(p, KNOB, 5, t), "edit 3 begins");
        check(p.onNative(true, Pad.ENDED, 0, false) == Pad.PASS, "lift keeps the edit for inertia");
        check(p.onNative(true, 0, Pad.BEGAN, false) == Pad.PASS, "inertia passes");
        t += 16 * MS;
        p.onRawWheel(0, 2, true, t, DELAY);
        check(p.onWheel(KNOB, 2, t, BEGIN) && begins == 1, "inertia moves the same edit");
        check(p.onNative(true, 0, Pad.ENDED, false) == Pad.SETTLE, "inertia end asks to settle");
        p.settle();
        check(ends == 1, "inertia end ended the edit");

        // other end paths: mouse down / window change / setting off, control switch, failing move
        p = new Pad();
        reset();
        t += 1000 * MS;
        check(scroll(p, KNOB, 5, t), "edit 4 begins");
        p.endEdit();
        p.endEdit();
        check(ends == 1, "explicit end once, second is a no-op");
        t += 1000 * MS;
        check(scroll(p, KNOB, 5, t), "edit 5 begins");
        p.onRawWheel(0, 5, true, t + MS, DELAY);
        p.onWheel(FADER, 5, t + MS, BEGIN); // dispatcher switched controls without a pause
        check(ends == 2 && begins == 3 && open == 1, "switch ends the old edit before the new one");
        p.endEdit();
        t += 1000 * MS;
        p.onRawWheel(0, 5, true, t, DELAY);
        try {
            p.onWheel(KNOB, 5, t, () -> new Pad.Edit() {
                public void move(double px) { throw new IllegalStateException("boom"); }
                public void end() { ends++; }
            });
            check(false, "move failure propagates");
        } catch (IllegalStateException expected) {
            check(!p.editing() && ends == 4, "failing move still ends the edit");
        }
        check(open == 0, "all edits closed");

        SnapSelfTest.run();

        if (fails > 0) {
            System.out.println("TRACKPAD_FAIL " + fails);
            System.exit(1);
        }
        System.out.println("TRACKPAD_OK");
    }
}
