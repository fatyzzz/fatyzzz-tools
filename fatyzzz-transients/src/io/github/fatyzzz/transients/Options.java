package io.github.fatyzzz.transients;

import bml.api.Bml;
import bml.preferences.Page;
import bml.preferences.PreferenceProvider;
import bml.preferences.Preferences;
import bml.preferences.Section;
import io.github.fatyzzz.transients.core.Detector;

/**
 * Settings > Mods > fatyzzz Transients: the takeover switch and the detector's parameters. The Inspector block edits
 * the same values, so they persist from either place.
 */
public final class Options implements PreferenceProvider {
    static final String MOD_ID = "fatyzzz-transients";
    private static final bml.api.Settings STORE = Bml.mod(MOD_ID).settings();

    /** key, label, min, max; defaults come from Detector.Params. The Algorithm choice is kept apart (an index). */
    enum P {
        LOW_CUT("low_cut", "Low Cut Hz", 20, 2000),
        HIGH_CUT("high_cut", "High Cut Hz", 1000, 20000),
        GAIN("gain", "Gain dB", 0, 20),
        THRESHOLD("threshold", "Threshold dB", -60, 0),
        SENSITIVITY("sensitivity", "Sensitivity", 1, 10),
        RETRIG("retrig", "Retrig ms", 1, 200),
        // new key: the old "reduce" was a time in ms and can't be mapped, so it resets to 500 (keep all) once
        REDUCE("reduce_top", "Reduce", 1, 500),
        OFFSET("offset", "Offset ms", -20, 20);

        final String key, label;
        final double min, max;

        P(String key, String label, double min, double max) {
            this.key = key;
            this.label = label;
            this.min = min;
            this.max = max;
        }
    }

    static final String[] ALGORITHMS = {"Spectral", "Classic"};
    private static volatile boolean takeover = STORE.getBoolean("takeover", true);
    private static volatile int algorithm = Math.max(0, Math.min(ALGORITHMS.length - 1, STORE.getInt("algorithm", Detector.CLASSIC)));
    // each algorithm keeps its own values: Spectral under the plain keys (as before), Classic under "classic_" keys
    private static final double[][] values = new double[ALGORITHMS.length][P.values().length];

    static {
        STORE.remove("reduce"); // the old Reduce in ms, see P.REDUCE
        for (int a = 0; a < ALGORITHMS.length; a++) {
            double[] def = defaults(a);
            for (P p : P.values()) {
                double v;
                try {
                    v = Double.parseDouble(STORE.get(key(a, p), Double.toString(def[p.ordinal()])));
                } catch (NumberFormatException e) {
                    v = def[p.ordinal()];
                }
                values[a][p.ordinal()] = Math.max(p.min, Math.min(p.max, v));
            }
        }
    }

    private static String key(int algorithm, P p) {
        return algorithm == Detector.CLASSIC ? "classic_" + p.key : p.key;
    }

    /** Spectral: Detector.Params defaults. Classic: tuned for drums and percussion. */
    private static double[] defaults(int algorithm) {
        if (algorithm == Detector.CLASSIC) return new double[] {448, 20000, 6.7, -45, 5.5, 60, 500, 0};
        return toArray(new Detector.Params());
    }

    static boolean takeover() {
        return takeover;
    }

    static final String[] LIVE = {"Off", "On"};
    private static volatile boolean live = STORE.getBoolean("live", true);

    /** Live: a parameter change writes the onsets itself (one undo step per change), no Detect needed. */
    static boolean live() {
        return live;
    }

    static void setLive(int v) {
        live = v == 1;
        STORE.putBoolean("live", live);
    }

    static int algorithm() {
        return algorithm;
    }

    static void setAlgorithm(int v) {
        algorithm = Math.max(0, Math.min(ALGORITHMS.length - 1, v));
        STORE.putInt("algorithm", algorithm);
    }

    /** The current algorithm's value. */
    static synchronized double get(P p) {
        return values[algorithm][p.ordinal()];
    }

    static synchronized void set(P p, double v) {
        v = Math.max(p.min, Math.min(p.max, v));
        values[algorithm][p.ordinal()] = v;
        STORE.put(key(algorithm, p), Double.toString(v));
    }

    static double defaultOf(P p) {
        return defaults(algorithm)[p.ordinal()];
    }

    /** Restores the current algorithm's defaults; the other algorithm's values are kept. */
    static synchronized void reset() {
        double[] def = defaults(algorithm);
        for (P p : P.values()) set(p, def[p.ordinal()]);
    }

    static synchronized Detector.Params params() {
        double[] v = values[algorithm];
        Detector.Params d = new Detector.Params();
        d.lowCut = v[0]; d.highCut = v[1]; d.gainDb = v[2]; d.thresholdDb = v[3];
        d.sensitivity = v[4]; d.retrigMs = v[5]; d.reduce = v[6]; d.offsetMs = v[7];
        d.algorithm = algorithm;
        return d;
    }

    private static double[] toArray(Detector.Params d) {
        return new double[] {d.lowCut, d.highCut, d.gainDb, d.thresholdDb, d.sensitivity, d.retrigMs, d.reduce, d.offsetMs};
    }

    @Override
    public void declare(Preferences p) {
        Page mods = p.page("mods", "Mods");
        Section s = p.section(mods, MOD_ID, "fatyzzz Transients");
        p.checkbox("takeover", "Use fatyzzz detector for all new onset detection").in(s)
                .value(() -> takeover, v -> { takeover = v; STORE.putBoolean("takeover", v); });
        p.dropdown("algorithm", "Algorithm", ALGORITHMS).in(s).value(Options::algorithm, Options::setAlgorithm);
        for (P o : P.values()) {
            var f = p.number(o.key, o.label, o.min, o.max).in(s).value(() -> get(o), v -> set(o, v));
            if (o != P.GAIN && o != P.SENSITIVITY) f.wholeNumbers();
        }
    }
}
