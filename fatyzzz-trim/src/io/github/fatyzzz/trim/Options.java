package io.github.fatyzzz.trim;

import bml.api.Bml;
import bml.preferences.Page;
import bml.preferences.PreferenceProvider;
import bml.preferences.Preferences;
import bml.preferences.Section;

/** Settings > Mods > fatyzzz Trim. Stored in the mod's own settings. */
public final class Options implements PreferenceProvider {
    static final String MOD_ID = "fatyzzz-trim";
    private static final bml.api.Settings STORE = Bml.mod(MOD_ID).settings();

    static volatile int thresholdDb = clamp(STORE.getInt("threshold_db", -60), -96, -20);
    static volatile int preRollMs = clamp(STORE.getInt("pre_roll_ms", 2), 0, 50);
    static volatile int minSilenceMs = clamp(STORE.getInt("min_silence_ms", 10), 0, 1000);
    static volatile boolean separate = STORE.getBoolean("separate", false);
    static volatile boolean gapAuto = STORE.getBoolean("gap_auto", true);
    static volatile boolean leadTrim = STORE.getBoolean("lead_trim", true);
    static volatile boolean gridAlign = STORE.getBoolean("grid_align", false);
    static volatile int gapMaxMs = clamp(STORE.getInt("gap_max_ms", (int) Trim.GAP_MAX_MS), 5, 200);
    static volatile boolean showTrim = STORE.getBoolean("show_trim", false);

    static Trim.Params params() {
        Trim.Params p = new Trim.Params();
        p.thresholdDb = thresholdDb;
        p.preRollMs = preRollMs;
        return p;
    }

    private static int clamp(double v, int lo, int hi) {
        return (int) Math.max(lo, Math.min(hi, Math.round(v)));
    }

    @Override
    public void declare(Preferences p) {
        Page mods = p.page("mods", "Mods");
        Section s = p.section(mods, MOD_ID, "fatyzzz Trim");
        p.checkbox("gap_auto", "Remove MP3 gap on import").in(s)
                .value(() -> gapAuto, v -> { gapAuto = v; STORE.putBoolean("gap_auto", v); });
        p.checkbox("lead_trim", "Trim leading silence on import").in(s)
                .value(() -> leadTrim, v -> { leadTrim = v; STORE.putBoolean("lead_trim", v); });
        p.checkbox("grid_align", "Align to kick grid (songs, new audio only)").in(s)
                .value(() -> gridAlign, v -> { gridAlign = v; STORE.putBoolean("grid_align", v); });
        p.number("gap_max_ms", "Max WAV/AIFF gap ms", 5, 200).wholeNumbers().in(s)
                .value(() -> gapMaxMs, v -> { gapMaxMs = clamp(v, 5, 200); STORE.putInt("gap_max_ms", gapMaxMs); });
        p.checkbox("show_trim", "Show silence trim actions").in(s)
                .value(() -> showTrim, v -> { showTrim = v; STORE.putBoolean("show_trim", v); });
        p.number("threshold_db", "Threshold dB below peak", -96, -20).wholeNumbers().in(s)
                .value(() -> thresholdDb, v -> { thresholdDb = clamp(v, -96, -20); STORE.putInt("threshold_db", thresholdDb); });
        p.number("pre_roll_ms", "Margin ms", 0, 50).wholeNumbers().in(s)
                .value(() -> preRollMs, v -> { preRollMs = clamp(v, 0, 50); STORE.putInt("pre_roll_ms", preRollMs); });
        p.number("min_silence_ms", "Min silence ms", 0, 1000).wholeNumbers().in(s)
                .value(() -> minSilenceMs, v -> { minSilenceMs = clamp(v, 0, 1000); STORE.putInt("min_silence_ms", minSilenceMs); });
        p.checkbox("separate", "Trim each event separately").in(s)
                .value(() -> separate, v -> { separate = v; STORE.putBoolean("separate", v); });
    }
}
