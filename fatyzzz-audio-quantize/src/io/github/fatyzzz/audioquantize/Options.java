package io.github.fatyzzz.audioquantize;

import bml.api.Bml;
import bml.preferences.Page;
import bml.preferences.PreferenceProvider;
import bml.preferences.Preferences;
import bml.preferences.Section;

/** Settings > Mods > fatyzzz Audio Quantize. Stored in the mod's own settings. */
public final class Options implements PreferenceProvider {
    static final String MOD_ID = "fatyzzz-audio-quantize";
    private static final bml.api.Settings STORE = Bml.mod(MOD_ID).settings();

    static volatile boolean enabled = STORE.getBoolean("enabled", true);
    static volatile int strength = percent("strength", 100);
    static volatile int window = percent("catch", io.github.fatyzzz.audioquantize.core.AudioQuantCore.DEFAULT_CATCH);
    static volatile int minStrength = percent("min_strength", 25);
    static volatile boolean anchors = STORE.getBoolean("anchors", true);
    static volatile int maxStretch = clamp(STORE.getInt("max_stretch", 150), 110, 400); // percent
    static volatile boolean phaseLock = STORE.getBoolean("phase_lock", true);
    static volatile int deadZoneMs = clamp(STORE.getInt("dead_zone_ms", 0), 0, 20);
    static volatile int maxMoveMs = clamp(STORE.getInt("max_move_ms", 0), 0, 500); // 0 = no limit
    static volatile boolean flams = STORE.getBoolean("flams", true);
    static volatile int matching = clamp(STORE.getInt("matching", 1), 0, 1); // 0 = nearest, 1 = smart (DP)
    static volatile int method = clamp(STORE.getInt("method", 0), 0, 1); // 0 = warp, 1 = slice
    static volatile int fadeMs = clamp(STORE.getInt("fade_ms", 2), 0, 20);
    // Stored codes stay as they were saved; Auto came later and is shown first (RAW_CODES maps menu index to code).
    static final int RAW_BITWIG = 0, RAW_SLICE = 1, RAW_STRETCH = 2, RAW_REPITCH = 3, RAW_AUTO = 4, RAW_ELASTIQUE = 5, RAW_FBEATS = 6;
    static final int[] RAW_CODES = {RAW_AUTO, RAW_BITWIG, RAW_SLICE, RAW_FBEATS, RAW_ELASTIQUE, RAW_STRETCH, RAW_REPITCH};
    static volatile int rawMode = clamp(STORE.getInt("raw_mode", RAW_AUTO), 0, RAW_FBEATS);

    private static int rawIndex() {
        for (int i = 0; i < RAW_CODES.length; i++) if (RAW_CODES[i] == rawMode) return i;
        return 0;
    }

    // The Quantize Audio... dialog rows (AudioDialogRows) write these on OK.
    static void setMethod(int v) { method = clamp(v, 0, 1); STORE.putInt("method", method); }
    static void setFadeMs(double v) { fadeMs = clamp(v, 0, 20); STORE.putInt("fade_ms", fadeMs); }
    static void setMatching(int v) { matching = clamp(v, 0, 1); STORE.putInt("matching", matching); }
    static void setWindow(double v) { window = clamp(v, 0, 100); STORE.putInt("catch", window); }

    private static int percent(String key, int def) {
        return clamp(STORE.getInt(key, def), 0, 100);
    }

    private static int clamp(double v, int lo, int hi) {
        return (int) Math.max(lo, Math.min(hi, Math.round(v)));
    }

    @Override
    public void declare(Preferences p) {
        Page mods = p.page("mods", "Mods");
        Section s = p.section(mods, MOD_ID, "fatyzzz Audio Quantize");
        p.checkbox("enabled", "Use fatyzzz audio quantize").in(s)
                .value(() -> enabled, v -> { enabled = v; STORE.putBoolean("enabled", v); });
        p.choice("method", "Method", "Warp", "Slice").in(s)
                .value(() -> method, v -> { method = clamp(v, 0, 1); STORE.putInt("method", method); });
        p.choice("raw_mode", "Warp mode for RAW events", "Auto", "Bitwig default", "Slice", "F-Beats", "Elastique Pro", "Stretch", "Repitch").in(s)
                .value(Options::rawIndex, v -> { rawMode = RAW_CODES[clamp(v, 0, RAW_CODES.length - 1)]; STORE.putInt("raw_mode", rawMode); });
        p.number("fade_ms", "Slice fades ms", 0, 20).wholeNumbers().in(s)
                .value(() -> fadeMs, v -> { fadeMs = clamp(v, 0, 20); STORE.putInt("fade_ms", fadeMs); });
        p.number("strength", "Strength %", 0, 100).wholeNumbers().in(s)
                .value(() -> strength, v -> { strength = clamp(v, 0, 100); STORE.putInt("strength", strength); });
        p.number("catch", "Catch window %", 0, 100).wholeNumbers().in(s)
                .value(() -> window, v -> { window = clamp(v, 0, 100); STORE.putInt("catch", window); });
        p.number("min_strength", "Min onset strength %", 0, 100).wholeNumbers().in(s)
                .value(() -> minStrength, v -> { minStrength = clamp(v, 0, 100); STORE.putInt("min_strength", minStrength); });
        p.choice("matching", "Matching", "Nearest", "Smart").in(s)
                .value(() -> matching, v -> { matching = clamp(v, 0, 1); STORE.putInt("matching", matching); });
        p.number("dead_zone_ms", "Dead zone ms", 0, 20).wholeNumbers().in(s)
                .value(() -> deadZoneMs, v -> { deadZoneMs = clamp(v, 0, 20); STORE.putInt("dead_zone_ms", deadZoneMs); });
        p.number("max_move_ms", "Max move ms, 0 = off", 0, 500).wholeNumbers().in(s)
                .value(() -> maxMoveMs, v -> { maxMoveMs = clamp(v, 0, 500); STORE.putInt("max_move_ms", maxMoveMs); });
        p.checkbox("flams", "Keep flams together").in(s)
                .value(() -> flams, v -> { flams = v; STORE.putBoolean("flams", v); });
        p.checkbox("anchors", "Protect attacks").in(s)
                .value(() -> anchors, v -> { anchors = v; STORE.putBoolean("anchors", v); });
        p.number("max_stretch", "Max stretch %", 110, 400).wholeNumbers().in(s)
                .value(() -> maxStretch, v -> { maxStretch = clamp(v, 110, 400); STORE.putInt("max_stretch", maxStretch); });
        p.checkbox("phase_lock", "Phase-lock multitrack selection").in(s)
                .value(() -> phaseLock, v -> { phaseLock = v; STORE.putBoolean("phase_lock", v); });
    }
}
