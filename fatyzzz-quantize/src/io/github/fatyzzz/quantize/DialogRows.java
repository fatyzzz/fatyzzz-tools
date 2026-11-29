package io.github.fatyzzz.quantize;

import bitwig.obf.ATz; // a fixed text (JW)
import bitwig.obf.MNh; // a value-changed event (value, old, new)
import bitwig.obf.NKg; // the layout hint Bitwig's quantize panel puts on its columns and cells
import bitwig.obf.NVD; // a listener
import bitwig.obf.SBo; // a numeric value a slider edits
import bitwig.obf.Xyf; // standard widths; sCA = the Grid Mode buttons' width
import bitwig.obf.apU; // the "amount" number format of the dialog's Start/End Amount fields
import bitwig.obf.cjx; // a fixed width
import bitwig.obf.dDc; // a row of option buttons (Grid Mode: Editor | Custom)
import bitwig.obf.dPn; // a value field you drag (Start Amount, Humanize, ...)
import bitwig.obf.dXL; // a box: unz(gap) a column, sSO() a row, BBg(gap) the panel's outer column
import bitwig.obf.dsR; // a label maker for option buttons
import bitwig.obf.dvR; // a text label
import bitwig.obf.dwF; // a widget
import bitwig.obf.ekS; // a text style
import bitwig.obf.ekg; // the UI theme
import bitwig.obf.gd;
import bitwig.obf.ge;
import bitwig.obf.uB1; // a value a widget shows and sets
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Our rows in Bitwig's Quantize... dialog, built with the same widgets and settings as the dialog's own cells
 * (com.bitwig.flt.widget.core.timeline.idL in 6.1.7: beI(Clo, String) for a labelled value field, fBD() for the
 * Grid Mode option buttons). The values are the shared Options, so Q, the actions and the Inspector block see them;
 * the rows read them when built and write them back on OK.
 */
final class DialogRows {
    private DialogRows() {}

    /** Rows built per dialog, committed on its OK (weak: a cancelled dialog's rows just go away). */
    private static final Map<Object, List<Value>> PENDING = Collections.synchronizedMap(new WeakHashMap<>());

    /** On OK: the dialog's row values into Options (and saved), so the quantize that follows reads them. */
    static void commit(Object dialog) {
        List<Value> values = PENDING.remove(dialog);
        if (values != null) for (Value v : values) v.commit();
    }

    /**
     * The dialog's content with our rows under it; the content itself, unparented, when anything fails. The rows
     * show the current Options and only change them on OK (commit), not on every drag step.
     */
    static dwF around(dwF content, Object dialog) {
        dXL all = null;
        boolean adding = false;
        try {
            ekg theme = content.jl_();
            Amount window = new Amount(Options.window / 100.0, v -> Options.setWindow(v * 100));
            Value overlaps = new Value(Options.fixOverlaps, v -> Options.setFixOverlaps((Boolean) v));
            Value mode = new Value(Options.mode, v -> Options.setMode((Integer) v));
            Value dotted = new Value(Options.dialogDotted, v -> Options.setDialogDotted((Boolean) v));
            dXL left = column();
            left.IvP(cell(theme, "Catch Window", slider(theme, window,
                    "How far from a grid line a note is still caught (100 % = all)")));
            left.IvP(cell(theme, "Fix Overlaps", options(overlaps, new Object[]{Boolean.FALSE, Boolean.TRUE},
                    new String[]{"Off", "On"}, "Trim overlapping notes of the same pitch", true)));
            dXL right = column();
            right.IvP(cell(theme, "Mode", options(mode, new Object[]{0, 1, 2, 3},
                    new String[]{"Keep Length", "Starts", "Starts+Ends", "Ends"},
                    "What moves: starts keeping the length, starts only, starts and ends, or ends only."
                            + " End Amount only applies in Starts+Ends and Ends", false)));
            right.IvP(cell(theme, "Dotted", options(dotted, new Object[]{Boolean.FALSE, Boolean.TRUE},
                    new String[]{"Off", "On"}, "Custom grid only: use it as dotted (1.5 times longer)", true)));
            dXL rows = dXL.sSO();
            rows.IvP(left);
            rows.IvP(right);
            all = dXL.BBg(15);
            all.IvP(rows);
            adding = true;
            all.BBg(content, 0); // content last, above the rows: until here a failure leaves it unparented
            // JrT may run more than once per dialog: keep every set of rows
            PENDING.computeIfAbsent(dialog, k -> new ArrayList<>()).addAll(List.of(window, overlaps, mode, dotted));
            return all;
        } catch (Throwable t) {
            if (adding) {
                try {
                    all.neH(content); // half added: Bitwig must get it back without a parent
                } catch (Throwable ignored) {
                    // it was not added
                }
            }
            Options.MOD.log("Quantize dialog: couldn't add the fatyzzz Quantize rows", t);
            return content;
        }
    }

    private static dXL column() {
        dXL c = dXL.unz(5);
        c.Bqk(1f);
        c.a_(NKg.beI());
        return c;
    }

    /** As idL.beI(Clo, String): a label over a control. */
    private static dXL cell(ekg theme, String label, dwF control) {
        dXL c = dXL.unz(5);
        c.gNZ(true);
        c.Bqk(1f);
        c.a_(NKg.beI());
        dvR text = dvR.unz(label);
        text.Bqk(1f);
        text.sCA((ekS) theme.Q1().fBD()); // the label style; egG is also a ytz, so name the overload
        c.byf(3);
        c.IvP(text);
        c.IvP(control);
        return c;
    }

    private static dPn slider(ekg theme, Amount value, String tooltip) {
        dPn v = dPn.beI(value);
        v.zzi(tooltip);
        v.a_(new cjx(80L));
        v.Bqk(1f);
        v.VNw(false);
        v.af(false);
        v.beI(theme.ppC().BBg());
        v.beI(new apU(gd.beI, ge.Gef, "amount"));
        return v;
    }

    private static dDc options(Value value, Object[] values, String[] labels, String tooltip, boolean narrow) {
        dDc b = dDc.beI(value, values);
        b.zzi(tooltip);
        b.byf(true);
        if (narrow) b.Gef(Xyf.sCA);
        b.beI((dsR) o -> {
            for (int i = 0; i < values.length; i++) if (values[i].equals(o)) return new ATz(labels[i]);
            return new ATz(String.valueOf(o));
        });
        return b;
    }

    /** A value Bitwig's widgets can show and set; commit() hands a changed value to store. */
    static class Value implements uB1 {
        private volatile Object value;
        private final Consumer<Object> store;
        private final List<NVD> listeners = new CopyOnWriteArrayList<>();
        private volatile boolean changed;

        Value(Object value, Consumer<Object> store) {
            this.value = value;
            this.store = store;
        }

        @Override public Object getValue() { return value; }
        @Override public boolean isSettable() { return true; }
        @Override public boolean isObservable() { return true; }
        @Override public void addListener(NVD l) { listeners.add(l); }
        @Override public void removeListener(NVD l) { listeners.remove(l); }

        @Override
        public void setValue(Object v) {
            Object old = value;
            if (v == null || v.equals(old)) return;
            value = v;
            changed = true;
            MNh event = new MNh(this, old, v);
            for (NVD l : listeners) l.eventOccurred(event);
        }

        void commit() {
            if (changed) store.accept(value);
            changed = false;
        }
    }

    /** A 0..1 amount for a value field. */
    static final class Amount extends Value implements SBo {
        Amount(double value, Consumer<Double> store) {
            super(value, v -> store.accept(((Number) v).doubleValue()));
        }

        @Override public Number getMinValue() { return 0.0; }
        @Override public Number getMaxValue() { return 1.0; }
        @Override public double getDoubleValue() { return ((Number) getValue()).doubleValue(); }
        @Override public int getIntegerValue() { return (int) Math.round(getDoubleValue()); }
        @Override public long getLongValue() { return Math.round(getDoubleValue()); }
        @Override public void setDoubleValue(double v) { setValue(Double.isNaN(v) ? 0.0 : Math.max(0, Math.min(1, v))); }
        @Override public void setIntegerValue(int v) { setDoubleValue(v); }
        @Override public void setLongValue(long v) { setDoubleValue(v); }
        @Override public void setFloatValue(float v) { setDoubleValue(v); }

        @Override
        public void setValue(Object v) {
            if (v instanceof Number n) super.setValue(Math.max(0, Math.min(1, n.doubleValue())));
        }
    }
}
