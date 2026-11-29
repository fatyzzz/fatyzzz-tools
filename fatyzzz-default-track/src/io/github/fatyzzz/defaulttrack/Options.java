package io.github.fatyzzz.defaulttrack;

import bml.api.Bml;
import bml.preferences.Page;
import bml.preferences.PreferenceProvider;
import bml.preferences.Preferences;
import bml.preferences.Section;
import java.util.List;

/** Settings > Mods > fatyzzz Default Track. Presets are stored by relative path, so the list may change between runs. */
public final class Options implements PreferenceProvider {
    static final String MOD_ID = "fatyzzz-default-track";
    private static final bml.api.Settings STORE = Bml.mod(MOD_ID).settings();

    static volatile boolean enabled = STORE.getBoolean("enabled", true);
    static volatile String audioPreset = STORE.get("audio_preset", "");
    static volatile String instrumentPreset = STORE.get("instrument_preset", "");
    /** 0: color of the group or track above (default), 1: the preset's color. */
    static volatile int trackColor = Math.floorMod(STORE.getInt("track_color", 0), 2);

    @Override
    public void declare(Preferences p) {
        // the list is read once, when Settings is first built: presets added later show after a restart
        List<String> presets = Presets.list(Presets.folder());
        String[] labels = Presets.labels(presets);
        Page mods = p.page("mods", "Mods");
        Section s = p.section(mods, MOD_ID, "fatyzzz Default Track");
        p.checkbox("enabled", "Enabled").in(s)
                .value(() -> enabled, v -> { enabled = v; STORE.putBoolean("enabled", v); });
        p.dropdown("audio_preset", "Audio track preset", labels).in(s)
                .value(() -> Presets.indexOf(presets, audioPreset),
                        i -> { audioPreset = Presets.at(presets, i); STORE.put("audio_preset", audioPreset); });
        p.dropdown("instrument_preset", "Instrument track preset", labels).in(s)
                .value(() -> Presets.indexOf(presets, instrumentPreset),
                        i -> { instrumentPreset = Presets.at(presets, i); STORE.put("instrument_preset", instrumentPreset); });
        p.dropdown("track_color", "Track color", "Group or track above", "From preset").in(s)
                .value(() -> trackColor, v -> { trackColor = v; STORE.putInt("track_color", v); });
    }
}
