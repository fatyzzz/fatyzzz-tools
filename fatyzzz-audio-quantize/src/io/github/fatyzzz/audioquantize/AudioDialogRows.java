package io.github.fatyzzz.audioquantize;

import bitwig.obf.ATz; // a fixed text (JW)
import bitwig.obf.MNh; // a value-changed event (value, old, new)
import bitwig.obf.NKg; // the layout hint Bitwig's quantize panel puts on its columns and cells
import bitwig.obf.NVD; // a listener
import bitwig.obf.SBo; // a numeric value a slider edits
import bitwig.obf.apU; // the "amount" number format of the dialog's Amount fields
import bitwig.obf.cjx; // a fixed width
import bitwig.obf.dDc; // a row of option buttons (Grid Mode: Editor | Custom)
import bitwig.obf.dPX; // a number format for a value field
import bitwig.obf.dPn; // a value field you drag (Start Amount, Humanize, ...)
import bitwig.obf.dXL; // a box: unz(gap) and sSO() columns, BBg(gap) a row (the dialog's row of sections)
import bitwig.obf.dYZ; // dNa(): the vertical line between the dialog's sections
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
 * Our section in Bitwig's Quantize Audio... dialog (BDG), built like the dialog's own (idL.IKw: a BBg(15) row of
 * sections split by dYZ.dNa() lines; a section is a titled unz(5) column, as Beat Grid Mode in idL.fBD; cells as
 * idL.beI(Clo,String)). Ours sits to the right: a title and a 2 x 2 grid of fixed-width cells, Method | Matching and
 * Catch Window | Slice Fades, Slice Fades enabled only with Method Slice (as Bitwig enables Custom Beat Grid only in
 * Custom mode, through the box's Jej() is_enabled). They show the current Options and write them on OK only.
 */
final class AudioDialogRows {
    private AudioDialogRows() {}

    private static final bml.api.Bml.Mod LOG = bml.api.Bml.mod("fatyzzz-audio-quantize");

    /** Rows built per dialog, committed on its OK (weak: a cancelled dialog's rows just go away). */
    private static final Map<Object, List<Value>> PENDING = Collections.synchronizedMap(new WeakHashMap<>());

    /** On OK: the dialog's row values into Options (and saved), so the quantize that follows reads them. */
    static void commit(Object dialog) {
        List<Value> values = PENDING.remove(dialog);
        if (values != null) for (Value v : values) v.commit();
    }

    /** The dialog's content with our rows under it; the content itself, unparented, when anything fails. */
    static dwF around(dwF content, Object dialog) {
        dXL all = null;
        boolean adding = false;
        try {
            ekg theme = content.jl_();
            Value method = new Value(Options.method, v -> Options.setMethod((Integer) v));
            Amount fades = new Amount(Options.fadeMs / 20.0, v -> Options.setFadeMs(v * 20));
            Value matching = new Value(Options.matching, v -> Options.setMatching((Integer) v));
            Amount window = new Amount(Options.window / 100.0, v -> Options.setWindow(v * 100));
            dXL fadesCell = cell(theme, "Slice Fades", RIGHT, slider(theme, fades, new Ms(), RIGHT,
                    "Fade on every slice cut (Slice method only)"));
            dXL top = dXL.BBg(GAP);
            top.IvP(cell(theme, "Method", LEFT, options(method, new String[]{"Warp", "Slice"}, LEFT,
                    "Warp: warp markers stretch the audio onto the grid. Slice: cut at the hits and move the slices")));
            top.IvP(cell(theme, "Matching", RIGHT, options(matching, new String[]{"Nearest", "Smart"}, RIGHT,
                    "Nearest: each hit to its nearest grid line. Smart: keeps the hits in order")));
            dXL bottom = dXL.BBg(GAP);
            bottom.IvP(cell(theme, "Catch Window", LEFT, slider(theme, window, new apU(gd.beI, ge.Gef, "amount"), LEFT,
                    "How far from a grid line a hit is still caught (100 % = half a grid step)")));
            bottom.IvP(fadesCell);
            dXL section = dXL.unz(5);
            section.Gef(NKg.beI());
            section.a_(NKg.beI());
            dvR title = dvR.unz("Audio Quantize");
            title.sCA((ekS) theme.Q1().fBD());
            section.IvP(title);
            section.IvP(top);
            section.sCA(10L);
            section.IvP(bottom);
            fadesCell.Jej().setBoolValue(Options.method == 1);
            method.addListener(e -> fadesCell.Jej().setBoolValue(Integer.valueOf(1).equals(method.getValue())));
            all = dXL.BBg(15);
            all.IvP(dYZ.dNa());
            all.IvP(section);
            adding = true;
            all.BBg(content, 0); // content first, our section right of it: until here a failure leaves it unparented
            PENDING.computeIfAbsent(dialog, k -> new ArrayList<>()).addAll(List.of(method, fades, matching, window));
            return all;
        } catch (Throwable t) {
            if (adding) {
                try {
                    all.neH(content); // half added: Bitwig must get it back without a parent
                } catch (Throwable ignored) {
                    // it was not added
                }
            }
            LOG.log("Quantize Audio dialog: couldn't add the fatyzzz Audio Quantize rows", t);
            return content;
        }
    }

    /** The grid's column widths (the wider options row on the right) and the gap between the columns. */
    private static final long LEFT = 80, RIGHT = 96;
    private static final int GAP = 10;

    /** A label over a control, as the dialog's own cells, width fixed so the grid's columns line up. */
    private static dXL cell(ekg theme, String label, long width, dwF control) {
        dXL c = dXL.unz(5);
        c.gNZ(true);
        c.a_(new cjx(width));
        dvR text = dvR.unz(label);
        text.Bqk(1f);
        text.sCA((ekS) theme.Q1().fBD());
        c.byf(3);
        c.IvP(text);
        c.IvP(control);
        return c;
    }

    private static dPn slider(ekg theme, Amount value, dPX format, long width, String tooltip) {
        dPn v = dPn.beI(value);
        v.zzi(tooltip);
        v.a_(new cjx(width));
        v.Bqk(1f);
        v.VNw(false);
        v.af(false);
        v.beI(theme.ppC().BBg());
        v.beI(format);
        return v;
    }

    /** Option buttons for the values 0..labels.length-1. */
    private static dDc options(Value value, String[] labels, long width, String tooltip) {
        Object[] values = new Object[labels.length];
        for (int i = 0; i < values.length; i++) values[i] = i;
        dDc b = dDc.beI(value, values);
        b.zzi(tooltip);
        b.a_(new cjx(width));
        b.byf(true);
        b.beI((dsR) o -> o instanceof Integer i && i >= 0 && i < labels.length ? new ATz(labels[i]) : new ATz(String.valueOf(o)));
        return b;
    }

    /** Fades: a 0..1 field shown and typed as 0..20 ms. */
    static final class Ms implements dPX {
        @Override public String beI(double v) { return Math.round(v * 20) + " ms"; }
        @Override public String beI(double v, boolean a, boolean b) { return beI(v); }

        @Override
        public double beI(String text, double old) {
            try {
                return Math.max(0, Math.min(20, Double.parseDouble(text.replace("ms", "").trim()))) / 20.0;
            } catch (RuntimeException e) {
                return old;
            }
        }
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
