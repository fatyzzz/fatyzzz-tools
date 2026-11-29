package io.github.fatyzzz.trackpad;

import bitwig.obf.NSu;
import bitwig.obf.VPu;
import bitwig.obf.cX;
import bitwig.obf.dLf;
import bitwig.obf.dLk;
import bitwig.obf.dLl;
import bitwig.obf.dPw;
import bitwig.obf.dPz;
import bitwig.obf.eqB;
import bitwig.obf.eqx;
import bitwig.obf.ge;
import bitwig.obf.epx;
import bitwig.obf.gf;
import bitwig.obf.mJn;
import bitwig.obf.s3p;
import bitwig.obf.uB1;
import com.bitwig.ramona.core.JDx;
import com.bitwig.ramona.core.qAF;
import io.github.fatyzzz.trackpad.core.Pad;
import io.github.fatyzzz.trackpad.core.Snap;
import java.util.function.DoubleUnaryOperator;

/**
 * One scroll gesture on a control = one run of Bitwig's own value drag dPz: its begin opens the undo step and the
 * automation touch, each move goes through the control's snapping, steps and range, its end commits. dPz is driven
 * directly, not through dtt.Anf, so the cursor is never hidden or warped. Soft snap ({@link Snap}) only reshapes the
 * pixels each move hands to dPz (and lands it exactly on a detent), so undo and automation stay dPz's.
 */
final class ValueEdit implements Pad.Edit {
    private final Drag drag;
    private final dPw control;
    private final dLl first; // window, position and flags for the move events; dPz reads only their deltas
    private final NSu param; // the parameter behind the control, null when none was found
    private final String startText;
    private final Snap snap;
    private String why; // why soft snap is not active for this edit (null: active)

    private ValueEdit(Drag drag, dPw control, dLl first) {
        this.drag = drag;
        this.control = control;
        this.first = first;
        NSu p = null;
        try {
            p = param(control);
        } catch (RuntimeException | Error t) {
            Hooks.logOnce("parameter lookup", t);
        }
        param = p;
        startText = Options.debug() ? text() : null;
        snap = snapFor();
    }

    static ValueEdit begin(dPw control, dLl e) {
        Drag d = new Drag(control);
        d.beI(control, eqx.beI, e.wLf(), e.dvk(), e.ymo()); // left button, as a press on the control would
        try {
            d.beI(new dLf(control, e.Anf(), e.byf(), e.ymo(), e.scr(), eqB.Gef(eqx.beI), e.wLf(), e.dvk(), e.BCC(), e.LYs(),
                    e.GwM(), e.SQL(), 0, 0, eqx.beI, 1, e.JTf(), e.nhI(), e.XUO()));
            return new ValueEdit(d, control, e);
        } catch (RuntimeException | Error t) {
            try {
                d.end(); // close whatever part of the undo step the begin opened
            } catch (RuntimeException | Error ignored) {
            }
            throw t;
        }
    }

    /**
     * The parameter behind a control, found the way Bitwig's drag finds what it writes (dPz.beI(dLf)): FyV()/un() are
     * the widget's own value and normalized_value attributes (owned by the widget, so s3p knows nothing of them); their
     * binding (doI.BBg(EO)), unwrapped from epx/mJn, is the model attribute, whose owner (the parameter's value atom, a
     * BnS) gives the parameter through s3p.
     */
    private static NSu param(dPw c) {
        for (qAF a : new qAF[] {c.FyV(), c.un()}) {
            uB1 t = a == null ? null : c.BBg(a);
            for (int i = 0; i < 8 && t != null && !(t instanceof JDx); i++)
                t = t instanceof epx w ? w.Gef() : t instanceof mJn m ? m.beI() : null;
            NSu p = t instanceof JDx j ? s3p.beI(j) : null;
            if (p != null) return p;
        }
        return null;
    }

    /** Detents for this control, or null with {@link #why} set (snap off, no continuous parameter, nothing to snap to). */
    private Snap snapFor() {
        int mode = Options.snap();
        if (mode == Snap.OFF) return off("snap off");
        try {
            double k = drag.scale();
            if (!(k > 0)) return off("no drag scale");
            VPu v = param instanceof VPu p ? p : null; // other kinds (enums, integers, on/off) are discrete already
            if (v == null && param != null) return off("discrete parameter");
            DoubleUnaryOperator display = v == null ? null : n -> display(v, n);
            double[][] det = Snap.detents(display, v != null && v.kwH() == ge.MgQ, v == null ? Double.NaN : cX.Gef(v), mode);
            if (det[0].length == 0) return off(param == null ? "no parameter" : "not volume or pan");
            double[] pos = det[0].clone();
            for (int i = 0; i < pos.length; i++) pos[i] = drag.normalized() ? pos[i] : control.Hqm(pos[i]); // drag units
            double sens = Options.sensitivity();
            return new Snap(pos, det[1], k, Options.snapPx() * sens, FLICK_PX_PER_NS * sens);
        } catch (RuntimeException | Error t) {
            Hooks.logOnce("snap setup", t);
            return off("setup failed");
        }
    }

    private Snap off(String reason) {
        why = reason;
        return null;
    }

    /**
     * Scroll speed (before sensitivity) above which a move passes through detents: 3000 px/s, averaged over
     * Snap.SPEED_NS. Trackpad precise deltas run about 100-400 px/s for a careful scroll, 1000-2000 for a normal one,
     * 4000 and more for a flick; inertia passes through regardless (Pad.coasting).
     */
    static final double FLICK_PX_PER_NS = 3000e-9;

    /**
     * The number Bitwig shows for normalized position n of v, the same steps its formatter takes (cX.beI(double, NSu)
     * -> gf.beI(VPu, double, EnumSet)): range, the parameter's curve (gd), its display unit (ge, ge.sCA = % of range).
     */
    private static double display(VPu v, double n) {
        double plain = cX.sCA(n, v.scr(), v.ZRB());
        ge unit = v.kwH();
        return gf.Gef(unit, gf.beI(v.BCC(), unit == ge.sCA ? v.beI(plain) : plain));
    }

    @Override
    public void move(double px) {
        move(px, false);
    }

    @Override
    public void move(double px, boolean fine) {
        Snap s = why == null ? snap : null;
        if (s == null) {
            send(px);
            return;
        }
        double before = drag.pos(), k = drag.scale();
        double out = s.move(before, px, k, System.nanoTime(), fine, Hooks.PAD.coasting());
        if (s.caught()) {
            drag.land(s.heldAt()); // exactly on the detent: dPz adds 0 and writes it
            send(0);
            if (Options.haptics()) Haptic.tick();
            return;
        }
        if (out == 0) return; // held
        send(out);
        // shortcut: a control that routes the drag to a listener (dPw.qJX, package-private) never moves dPz's value;
        // it is noticed here after its first plain move that isn't stopped by a range end, and snap turns off for the
        // gesture. A catch before that is a short pause without effect.
        double n = d01(before);
        if (drag.pos() == before && !(n <= 0 && out < 0) && !(n >= 1 && out > 0)) why = "redirected";
    }

    private double d01(double p) {
        return drag.normalized() ? p : control.y3f(p);
    }

    /** The parameter's value text for the drag's value now (what Bitwig shows), else the normalized value. */
    private String text() {
        try {
            double n = d01(drag.pos());
            return param != null ? cX.beI(n, param) : String.format("%.3f", n);
        } catch (RuntimeException | Error t) {
            return "?";
        }
    }

    /** px up = value up: a vertical drag moves by -dy, a horizontal one by +dx (dPz picks the control's axis). */
    private void send(double px) {
        dLl e = first;
        drag.beI(new dLk(control, e.Anf(), System.nanoTime(), e.ymo(), e.scr(), e.wGt(), e.wLf(), e.dvk(), e.BCC(), e.LYs(),
                e.GwM(), e.SQL(), px, -px, e.JTf(), e.nhI(), e.XUO()));
    }

    @Override
    public void end() {
        try {
            drag.end();
        } finally {
            if (Options.debug()) log();
        }
    }

    /** Debug log, one line per edit (gesture): what soft snap found and did, and why it didn't when it didn't. */
    private void log() {
        try {
            Snap s = snap;
            String result = why != null ? "not applied: " + why
                    : s.snaps() > 0 ? (s.missed() == null ? "applied" : "applied, a crossing passed: " + s.missed())
                    : s.crossings() == 0 ? "not applied: no detent crossed" : "not applied: " + s.missed();
            Hooks.MOD.log("trackpad: snap " + control.getClass().getName()
                    + " param=" + (param == null ? "null" : param.getClass().getName()
                            + (param instanceof VPu v ? " unit=" + v.kwH().name() : ""))
                    + " '" + startText + "' -> '" + text() + "'"
                    + " detents=" + (s == null ? 0 : s.positions().length)
                    + " crossings=" + (s == null ? 0 : s.crossings()) + " snaps=" + (s == null ? 0 : s.snaps())
                    + " (" + result + ")");
        } catch (RuntimeException | Error t) {
            Hooks.logOnce("snap debug log", t);
        }
    }

    static final class Drag extends dPz {
        Drag(dPw control) {
            super(control);
        }

        /** dPz's end opens the control's click menu after a "click" (under 6 px of mouse travel); a scroll never is one. */
        @Override
        public double IvP() {
            return Double.MAX_VALUE;
        }

        void end() {
            unz();
        }

        /** The value dPz accumulates (normalized or plain, see {@link #normalized()}). */
        double pos() {
            return Gef;
        }

        void land(double p) {
            Gef = p;
        }

        boolean normalized() {
            return sCA;
        }

        /** Drag units per pixel. */
        double scale() {
            return wLf();
        }
    }
}
