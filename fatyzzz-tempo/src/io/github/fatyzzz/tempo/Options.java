package io.github.fatyzzz.tempo;

import bml.api.Bml;
import bml.preferences.Page;
import bml.preferences.PreferenceProvider;
import bml.preferences.Preferences;
import bml.preferences.Section;
import io.github.fatyzzz.tempo.core.Tempo;

/** Settings > Mods > fatyzzz Tempo; Tempo changes in Settings > Behavior > Audio import. */
public final class Options implements PreferenceProvider {
    static final String MOD_ID = "fatyzzz-tempo";
    private static final bml.api.Settings STORE = Bml.mod(MOD_ID).settings();
    private static final Tempo.Params DEF = new Tempo.Params();

    private static volatile boolean takeover = STORE.getBoolean("takeover", true);
    private static volatile boolean snap = STORE.getBoolean("snap", DEF.snap);
    private static volatile boolean useName = STORE.getBoolean("use_name", DEF.useName);
    private static volatile int min = clamp(STORE.getInt("min", (int) DEF.lo), 40, 150);
    private static volatile int max = clamp(STORE.getInt("max", (int) DEF.hi), 80, 300);
    static final String[] TEMPO_CHANGES = {"Off", "Warp markers", "Project tempo"};
    /**
     * Off: one tempo, the first section's, for files with tempo changes; Warp markers: the whole map; Project tempo: the
     * whole map and the project's tempo follows it, so the audio isn't stretched (MapHooks, Project).
     */
    private static volatile int tempoChanges = clamp(STORE.getInt("tempo_changes", 0), 0, 2);

    private static int clamp(double v, int lo, int hi) {
        return (int) Math.max(lo, Math.min(hi, Math.round(v)));
    }

    static boolean takeover() {
        return takeover;
    }

    /** 0 Off, 1 Warp markers, 2 Project tempo. */
    static int tempoChanges() {
        return tempoChanges;
    }

    static Tempo.Params params() {
        Tempo.Params p = new Tempo.Params();
        p.lo = min;
        p.hi = Math.max(max, min + 10);
        p.snap = snap;
        p.useName = useName;
        return p;
    }

    @Override
    public void declare(Preferences p) {
        Page mods = p.page("mods", "Mods");
        Section s = p.section(mods, MOD_ID, "fatyzzz Tempo");
        p.checkbox("takeover", "Use fatyzzz tempo detection for audio files").in(s)
                .value(() -> takeover, v -> { takeover = v; STORE.putBoolean("takeover", v); });
        p.number("min", "Min BPM", 40, 150).in(s).wholeNumbers()
                .value(() -> (double) min, v -> { min = clamp(v, 40, 150); STORE.putInt("min", min); });
        p.number("max", "Max BPM", 80, 300).in(s).wholeNumbers()
                .value(() -> (double) max, v -> { max = clamp(v, 80, 300); STORE.putInt("max", max); });
        p.checkbox("snap", "Snap to whole BPM").in(s).value(() -> snap, v -> { snap = v; STORE.putBoolean("snap", v); });
        p.checkbox("use_name", "Use tempo in file name").in(s).value(() -> useName, v -> { useName = v; STORE.putBoolean("use_name", v); });
        // next to Bitwig's own import settings (below its rows); same key, so the value stays where it was
        p.choice("tempo_changes", "fatyzzz Tempo changes", TEMPO_CHANGES).in(Section.of("behaviour/audio-import"))
                .value(() -> tempoChanges, v -> { tempoChanges = clamp(v, 0, 2); STORE.putInt("tempo_changes", tempoChanges); });
    }
}
