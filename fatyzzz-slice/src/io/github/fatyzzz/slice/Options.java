package io.github.fatyzzz.slice;

import bml.api.Bml;
import bml.preferences.Page;
import bml.preferences.PreferenceProvider;
import bml.preferences.Preferences;
import bml.preferences.Section;
import io.github.fatyzzz.slice.core.Declick.Opts;
import io.github.fatyzzz.slice.core.Stretch;
import io.github.fatyzzz.slice.core.Tail;

/** Settings > Mods > fatyzzz Stretch (stretch for new audio: Behavior > Defaults). Global, stored in the mod's own settings. */
public final class Options implements PreferenceProvider {
    static final String MOD_ID = "fatyzzz-slice";

    static {
        System.setProperty("fatyzzz.stretch", "1"); // fatyzzz-engine: fatyzzz Stretch is loaded (set at startup, with the settings)
    }
    static final String TITLE = "fatyzzz Stretch";
    static final String[] MODES = {"Off", "Auto", "Fixed"};
    private static final bml.api.Settings STORE = Bml.mod(MOD_ID).settings();

    static volatile int mode = clamp(STORE.getInt("declick_mode", 1), 0, 2);
    static volatile int fixedMs = clamp(STORE.getInt("declick_ms", 2), 1, 10);
    static volatile int maxFadeMs = clamp(STORE.getInt("max_fade_ms", 20), 2, 30);
    static volatile int envelope = clamp(STORE.getInt("envelope", 100), 0, 100);
    static volatile boolean debugLog = STORE.getBoolean("debug_log", false);
    // Saved codes (kept from older versions): 0 Bitwig default, 1 None, 2 Grain, 3 Ping-pong, 4 Auto. 5 was Beats+ (removed): read as Ping-pong.
    static final int TAIL_AUTO = 4;
    static final String[] TAILS = {"Auto", "Bitwig default", "None", "Grain", "Ping-pong"};
    private static final int[] TAIL_CODES = {TAIL_AUTO, 0, 1, 2, 3}; // menu index -> saved code
    static volatile int newTail = tailCode(STORE.getInt("new_tail", TAIL_AUTO)); // Bitwig's own default is Ping-pong for everything

    static final String[] STRETCH = {"Off", "Auto"};
    static volatile boolean stretch = STORE.getInt("new_stretch", 1) == 1; // Auto by default: the user asked for it on
    /** Mode per Stretch type (Stretch.MODES index, saved by name so a reordered list can't swap modes). */
    static final int[] stretchModes = new int[Stretch.TYPES.length];
    static {
        for (int t = 0; t < stretchModes.length; t++) stretchModes[t] = modeIndex(STORE.get(stretchKey(t), Stretch.MODES[Stretch.DEFAULTS[t]]), Stretch.DEFAULTS[t]);
    }

    private static String stretchKey(int type) {
        return "new_stretch_" + Stretch.TYPES[type].toLowerCase().replaceAll("[^a-z]+", "_");
    }

    private static int modeIndex(String name, int fallback) {
        for (int i = 0; i < Stretch.MODES.length; i++) if (Stretch.MODES[i].equals(name)) return i;
        return fallback;
    }

    static int tailCode(int saved) {
        return saved == 5 ? 3 : clamp(saved, 0, TAIL_AUTO);
    }

    /** The fixed tail (Tail.NONE..PINGPONG) of a non-Auto, non-default setting. */
    static int fixedTail(int code) {
        return code - 1;
    }

    private static int tailIndex() {
        for (int i = 0; i < TAIL_CODES.length; i++) if (TAIL_CODES[i] == newTail) return i;
        return 0;
    }

    static boolean on() {
        return mode != 0;
    }

    /** The planner settings; the action uses Auto when the playback declick is off. */
    static Opts opts(boolean tailNone) {
        Opts a = Opts.auto(maxFadeMs / 1000.0, envelope / 100.0, tailNone);
        return mode == 2 ? new Opts(fixedMs / 1000.0, a.minFade(), a.maxFade(), a.envelope(), tailNone) : a;
    }

    static void setMode(int v) { mode = clamp(v, 0, 2); STORE.putInt("declick_mode", mode); }
    static void setFixedMs(double v) { fixedMs = clamp(v, 1, 10); STORE.putInt("declick_ms", fixedMs); }
    static void setMaxFadeMs(double v) { maxFadeMs = clamp(v, 2, 30); STORE.putInt("max_fade_ms", maxFadeMs); }
    static void setEnvelope(double v) { envelope = clamp(v, 0, 100); STORE.putInt("envelope", envelope); }

    private static int clamp(double v, int lo, int hi) {
        return (int) Math.max(lo, Math.min(hi, Math.round(v)));
    }

    @Override
    public void declare(Preferences p) {
        Page mods = p.page("mods", "Mods");
        Section s = p.section(mods, MOD_ID, TITLE);
        p.choice("declick_mode", "Slice declick", MODES).in(s).value(() -> mode, Options::setMode);
        p.number("declick_ms", "Fixed fade ms", 1, 10).wholeNumbers().in(s).value(() -> fixedMs, Options::setFixedMs);
        p.number("max_fade_ms", "Max fade ms", 2, 30).wholeNumbers().in(s).value(() -> maxFadeMs, Options::setMaxFadeMs);
        p.number("envelope", "Transient envelope", 0, 100).wholeNumbers().in(s).value(() -> envelope, Options::setEnvelope);
        p.choice("new_tail", "Tail for new audio", TAILS).in(s)
                .value(Options::tailIndex, v -> { newTail = TAIL_CODES[clamp(v, 0, TAIL_CODES.length - 1)]; STORE.putInt("new_tail", newTail); });
        // Behavior > Defaults, under Bitwig's own "Import / processing stretch mode"
        Section defaults = Section.of("behaviour/defaults");
        p.choice("new_stretch", "fatyzzz stretch for new audio", STRETCH).in(defaults)
                .value(() -> stretch ? 1 : 0, v -> { stretch = v == 1; STORE.putInt("new_stretch", stretch ? 1 : 0); });
        for (int t = 0; t < Stretch.TYPES.length; t++) {
            int type = t;
            p.dropdown(stretchKey(t), "  " + Stretch.TYPES[t], Stretch.MODES).in(defaults).value(() -> stretchModes[type],
                    v -> { stretchModes[type] = clamp(v, 0, Stretch.MODES.length - 1); STORE.put(stretchKey(type), Stretch.MODES[stretchModes[type]]); });
        }
        p.checkbox("debug_log", "Debug log").in(s)
                .value(() -> debugLog, v -> { debugLog = v; STORE.putBoolean("debug_log", v); });
    }
}
