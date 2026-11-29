package io.github.fatyzzz.tools;

import bml.api.Bml;
import bml.preferences.Page;
import bml.preferences.PreferenceProvider;
import bml.preferences.Preferences;
import bml.preferences.Section;

/** Settings > Mods > fatyzzz Chords. Values persist in the mod's own store. */
public final class Options implements PreferenceProvider {
    static final String MOD_ID = "fatyzzz-chords";
    private static final bml.api.Settings STORE = Bml.mod(MOD_ID).settings();

    static final String[] TOLERANCES = {"Exact", "1/64", "1/32", "1/16"};
    private static final double[] TOLERANCE_BEATS = {0, 1 / 16.0, 1 / 8.0, 1 / 4.0};

    private static volatile int tolerance = Math.floorMod(STORE.getInt("chord_tolerance", 2), TOLERANCES.length);
    private static volatile int noKey = Math.floorMod(STORE.getInt("no_key_quality", 0), 2); // 0 minor, 1 major
    private static volatile boolean doublings = STORE.getBoolean("select_doublings", true);

    /** Notes starting within this many beats of a chord's first note belong to that chord. */
    static double toleranceBeats() {
        return TOLERANCE_BEATS[tolerance];
    }

    static boolean minorWithoutKey() {
        return noKey == 0;
    }

    static boolean selectDoublings() {
        return doublings;
    }

    @Override
    public void declare(Preferences p) {
        Page mods = p.page("mods", "Mods");
        Section s = p.section(mods, MOD_ID, "fatyzzz Chords");
        p.dropdown("chord_tolerance", "Notes are one chord when they start within", TOLERANCES).in(s)
                .value(() -> tolerance, v -> { tolerance = v; STORE.putInt("chord_tolerance", v); });
        p.dropdown("no_key_quality", "Chords without a key signature", "Minor", "Major").in(s)
                .value(() -> noKey, v -> { noKey = v; STORE.putInt("no_key_quality", v); });
        p.checkbox("select_doublings", "Select doubled chord tones too").in(s)
                .value(() -> doublings, v -> { doublings = v; STORE.putBoolean("select_doublings", v); });
    }
}
