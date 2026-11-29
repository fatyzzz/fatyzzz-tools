package io.github.fatyzzz.quantize;

import bml.api.Bml;
import bml.pianoroll.PianoRoll;
import bml.pianoroll.Refused;
import bml.preferences.Page;
import bml.preferences.PreferenceProvider;
import bml.preferences.Preferences;
import bml.preferences.Section;
import io.github.fatyzzz.quantize.core.QuantizeCore;
import io.github.fatyzzz.quantize.core.QuantizeCore.Feel;
import io.github.fatyzzz.quantize.core.QuantizeCore.Mode;
import io.github.fatyzzz.quantize.core.QuantizeCore.Params;

/**
 * Settings > Mods > fatyzzz Quantize, and the values Q, the actions and the Note Inspector block share. Stored in the
 * mod's own settings, so they last across sessions. Add new options at the END of a list: positions are stored.
 */
public final class Options implements PreferenceProvider {
    static final String MOD_ID = "fatyzzz-quantize";
    static final Bml.Mod MOD = Bml.mod(MOD_ID);
    private static final bml.api.Settings STORE = MOD.settings();

    static final String[] GRIDS = {"Editor", "1/1", "1/2", "1/4", "1/8", "1/16", "1/32", "1/64"};
    private static final int[] DENOMINATORS = {0, 1, 2, 4, 8, 16, 32, 64};
    static final String[] FEELS = {"Straight", "Triplet", "Dotted", "Quintole", "Septole"};
    static final String[] MODES = {"Starts, Keep Length", "Starts Only", "Starts and Ends", "Ends Only"};
    static final String[] MIN_LENGTHS = {"1/128", "1/64", "1/32", "1/16"};
    private static final double[] MIN_LENGTH_BEATS = {4 / 128.0, 4 / 64.0, 4 / 32.0, 4 / 16.0};

    static volatile int grid = pick("grid", 5, GRIDS.length);
    static volatile int feel = pick("feel", 0, FEELS.length);
    static volatile int strength = percent("strength", 100);
    static volatile int swing = percent("swing", 0);
    static volatile int window = percent("catch", 100);
    static volatile int mode = pick("mode", 0, MODES.length);
    static volatile int minLength = pick("min_length", 1, MIN_LENGTHS.length);
    static volatile boolean fixOverlaps = STORE.getBoolean("fix_overlaps", true);
    static volatile boolean replaceQ = STORE.getBoolean("replace_q", true);
    static volatile boolean clipContents = STORE.getBoolean("clip_contents", true);
    static volatile boolean replaceDialog = STORE.getBoolean("replace_dialog", true);
    /** Quantize... dialog: its grid as dotted (Bitwig's grid type has no dotted). */
    static volatile boolean dialogDotted = STORE.getBoolean("dialog_dotted", false);

    private static int pick(String key, int def, int n) {
        return Math.floorMod(STORE.getInt(key, def), n);
    }

    private static int percent(String key, int def) {
        return Math.max(0, Math.min(100, STORE.getInt(key, def)));
    }

    static void setGrid(int v) { grid = Math.floorMod(v, GRIDS.length); STORE.putInt("grid", grid); }
    static void setFeel(int v) { feel = Math.floorMod(v, FEELS.length); STORE.putInt("feel", feel); }
    static void setMode(int v) { mode = Math.floorMod(v, MODES.length); STORE.putInt("mode", mode); }
    static void setMinLength(int v) { minLength = Math.floorMod(v, MIN_LENGTHS.length); STORE.putInt("min_length", minLength); }
    static void setStrength(double v) { strength = clampPercent(v); STORE.putInt("strength", strength); }
    static void setSwing(double v) { swing = clampPercent(v); STORE.putInt("swing", swing); }
    static void setWindow(double v) { window = clampPercent(v); STORE.putInt("catch", window); }
    static void setFixOverlaps(boolean v) { fixOverlaps = v; STORE.putBoolean("fix_overlaps", v); }
    static void setDialogDotted(boolean v) { dialogDotted = v; STORE.putBoolean("dialog_dotted", v); }

    static double minLengthBeats() {
        return MIN_LENGTH_BEATS[minLength];
    }

    private static int clampPercent(double v) {
        return (int) Math.max(0, Math.min(100, Math.round(v)));
    }

    static Mode mode() {
        return Mode.values()[mode];
    }

    /**
     * The current values for notes of this selection (a menu's selection, a Note Inspector panel, a note editor, or
     * null). "Editor" reads the editor's beat grid, times the grid type.
     */
    static Params params(Object selection) {
        return params(selection, 0);
    }

    /** As params(selection); with "Editor", editorStep &gt; 0 is used instead of reading the editor's grid. */
    static Params params(Object selection, double editorStep) {
        int den = DENOMINATORS[grid];
        double step;
        if (den == 0) {
            step = editorStep > 0 ? editorStep : PianoRoll.gridStep(selection);
            if (!(step > 0)) throw new Refused("the editor shows no grid; pick a grid in the fatyzzz Quantize block");
            step *= Feel.values()[feel].factor;
        } else {
            step = QuantizeCore.step(den, Feel.values()[feel]);
        }
        return new Params(step, strength / 100.0, swing / 100.0, window / 100.0, mode(), MIN_LENGTH_BEATS[minLength],
                fixOverlaps);
    }

    @Override
    public void declare(Preferences p) {
        Page mods = p.page("mods", "Mods");
        Section s = p.section(mods, MOD_ID, "fatyzzz Quantize");
        p.checkbox("replace_q", "Replace Q on notes").in(s)
                .value(() -> replaceQ, v -> { replaceQ = v; STORE.putBoolean("replace_q", v); });
        p.checkbox("replace_dialog", "Replace the Quantize... dialog on notes").in(s)
                .value(() -> replaceDialog, v -> { replaceDialog = v; STORE.putBoolean("replace_dialog", v); });
        p.checkbox("clip_contents", "Quantize clip contents on arranger clips").in(s)
                .value(() -> clipContents, v -> { clipContents = v; STORE.putBoolean("clip_contents", v); });
        p.dropdown("grid", "Grid", GRIDS).in(s).value(() -> grid, Options::setGrid);
        p.dropdown("feel", "Grid type", FEELS).in(s).value(() -> feel, Options::setFeel);
        p.number("strength", "Strength %", 0, 100).wholeNumbers().in(s).value(() -> strength, Options::setStrength);
        p.number("swing", "Swing %", 0, 100).wholeNumbers().in(s).value(() -> swing, Options::setSwing);
        p.number("catch", "Catch window %", 0, 100).wholeNumbers().in(s)
                .value(() -> window, Options::setWindow);
        p.dropdown("mode", "Quantize", MODES).in(s).value(() -> mode, Options::setMode);
        p.dropdown("min_length", "Shortest note", MIN_LENGTHS).in(s).value(() -> minLength, Options::setMinLength);
        p.checkbox("fix_overlaps", "Trim overlapping notes of the same pitch").in(s)
                .value(() -> fixOverlaps, Options::setFixOverlaps);
    }
}
