package io.github.fatyzzz.trackpad;

import bml.api.Bml;
import bml.preferences.Page;
import bml.preferences.PreferenceProvider;
import bml.preferences.Preferences;
import bml.preferences.Section;

/** Settings > Mods > fatyzzz Trackpad. Read from any thread. */
public final class Options implements PreferenceProvider {
    static final String MOD_ID = "fatyzzz-trackpad";
    private static final bml.api.Settings STORE = Bml.mod(MOD_ID).settings();
    /** Require modifier choices and their Bitwig modifier bits (eqw: 4 = Cmd, 8 = Option, 2 = Ctrl). */
    static final String[] MODIFIERS = {"None", "Cmd", "Option", "Ctrl"};
    private static final int[] MODIFIER_BITS = {0, 4, 8, 2};
    /** Snap choices, in the order of Snap.OFF, VOLUME_PAN, ALL. */
    static final String[] SNAP = {"Off", "Volume & pan", "All parameters"};

    private static volatile boolean enabled = STORE.getBoolean("enabled", true);
    private static volatile boolean values = STORE.getBoolean("values", true);
    private static volatile int sensitivity = clamp(STORE.getInt("sensitivity_pct", 50), 5, 400);
    private static volatile int delayMs = clamp(STORE.getInt("takeover_ms", 300), 0, 2000);
    private static volatile int modifier = clamp(STORE.getInt("modifier", 0), 0, MODIFIERS.length - 1);
    private static volatile boolean invert = STORE.getBoolean("invert", false);
    private static volatile boolean ignoreMomentum = STORE.getBoolean("ignore_momentum", true);
    private static volatile boolean pinchZoom = STORE.getBoolean("option_pinch", true);
    private static volatile int snap = clamp(STORE.getInt("snap", 1), 0, SNAP.length - 1);
    private static volatile int snapPx = clamp(STORE.getInt("snap_strength_px", 8), 2, 30);
    private static volatile boolean haptics = STORE.getBoolean("snap_haptics", true);
    private static volatile boolean debug = STORE.getBoolean("debug_log", false);

    private static int clamp(double v, int lo, int hi) {
        return (int) Math.max(lo, Math.min(hi, Math.round(v)));
    }

    static boolean values() {
        return enabled && values;
    }

    static boolean pinchZoom() {
        return enabled && pinchZoom;
    }

    static double sensitivity() {
        return sensitivity / 100.0;
    }

    static long delayNs() {
        return delayMs * 1_000_000L;
    }

    /** Whether the modifier bits (eqw) hold the required modifier. */
    static boolean modifierOk(int bits) {
        int need = MODIFIER_BITS[modifier];
        return need == 0 || (bits & need) != 0;
    }

    static boolean invert() {
        return invert;
    }

    static boolean ignoreMomentum() {
        return ignoreMomentum;
    }

    static int snap() {
        return snap;
    }

    /** Hold length of a detent, in scroll pixels before sensitivity. */
    static double snapPx() {
        return snapPx;
    }

    static boolean haptics() {
        return haptics;
    }

    /** One log line per value edit about soft snap. shortcut: on by default while snap is being checked live, turn off later. */
    static boolean debug() {
        return debug;
    }

    @Override
    public void declare(Preferences p) {
        Page mods = p.page("mods", "Mods");
        Section s = p.section(mods, MOD_ID, "fatyzzz Trackpad");
        p.checkbox("enabled", "Enabled").in(s)
                .value(() -> enabled, v -> { enabled = v; STORE.putBoolean("enabled", v); if (!v) Hooks.settingOff(); });
        p.checkbox("values", "Scroll over a knob, fader or number to change it").in(s)
                .value(() -> values, v -> { values = v; STORE.putBoolean("values", v); if (!v) Hooks.settingOff(); });
        p.slider("sensitivity_pct", "Sensitivity (%)", 5, 400).in(s).wholeNumbers()
                .value(() -> (double) sensitivity, v -> { sensitivity = clamp(v, 5, 400); STORE.putInt("sensitivity_pct", sensitivity); });
        p.number("takeover_ms", "Takeover delay after scrolling (ms)", 0, 2000).in(s).wholeNumbers()
                .value(() -> (double) delayMs, v -> { delayMs = clamp(v, 0, 2000); STORE.putInt("takeover_ms", delayMs); });
        p.dropdown("modifier", "Require modifier", MODIFIERS).in(s)
                .value(() -> modifier, v -> { modifier = clamp(v, 0, MODIFIERS.length - 1); STORE.putInt("modifier", modifier); });
        p.checkbox("invert", "Invert direction").in(s)
                .value(() -> invert, v -> { invert = v; STORE.putBoolean("invert", v); });
        p.checkbox("ignore_momentum", "Ignore momentum (inertia) after a value change").in(s)
                .value(() -> ignoreMomentum, v -> { ignoreMomentum = v; STORE.putBoolean("ignore_momentum", v); });
        p.dropdown("snap", "Snap to round values", SNAP).in(s)
                .value(() -> snap, v -> { snap = clamp(v, 0, SNAP.length - 1); STORE.putInt("snap", snap); });
        p.slider("snap_strength_px", "Snap strength (scroll px)", 2, 30).in(s).wholeNumbers()
                .value(() -> (double) snapPx, v -> { snapPx = clamp(v, 2, 30); STORE.putInt("snap_strength_px", snapPx); });
        p.checkbox("snap_haptics", "Haptic tick on each snap").in(s)
                .value(() -> haptics, v -> { haptics = v; STORE.putBoolean("snap_haptics", v); });
        p.checkbox("option_pinch", "Option + pinch zooms vertically").in(s)
                .value(() -> pinchZoom, v -> { pinchZoom = v; STORE.putBoolean("option_pinch", v); });
        p.checkbox("debug_log", "Debug log").in(s)
                .value(() -> debug, v -> { debug = v; STORE.putBoolean("debug_log", v); });
    }
}
