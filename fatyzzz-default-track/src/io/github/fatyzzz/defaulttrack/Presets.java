package io.github.fatyzzz.defaulttrack;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Bitwig-free logic: the preset list and which new tracks get a preset. */
final class Presets {
    private Presets() {}

    static final String NONE = "None";

    // shortcut: the default My Library location only, add Bitwig's library lookup if someone moved it
    static File folder() {
        return new File(System.getProperty("user.home"), "Documents/Bitwig Studio/Library/Track Presets");
    }

    /** Track presets under root (subfolders too) as paths relative to it with '/', sorted; hidden folders such as .previous skipped. */
    static List<String> list(File root) {
        List<String> out = new ArrayList<>();
        walk(root, "", out);
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private static void walk(File dir, String prefix, List<String> out) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) walk(f, prefix + name + "/", out);
            else if (name.toLowerCase().endsWith(".bwproject")) out.add(prefix + name);
        }
    }

    /** Dropdown entries: "None", then each preset without its extension. */
    static String[] labels(List<String> presets) {
        String[] out = new String[presets.size() + 1];
        out[0] = NONE;
        for (int i = 0; i < presets.size(); i++) out[i + 1] = presets.get(i).replaceAll("(?i)\\.bwproject$", "");
        return out;
    }

    /** Dropdown position of the saved preset; 0 (None) when it isn't saved or no longer listed. */
    static int indexOf(List<String> presets, String saved) {
        return saved == null || saved.isEmpty() ? 0 : presets.indexOf(saved) + 1;
    }

    /** Preset saved for dropdown position i ("" for None). */
    static String at(List<String> presets, int i) {
        return i <= 0 || i > presets.size() ? "" : presets.get(i - 1);
    }

    /** The preset (relative path) a newly created empty track of this type gets, or null to keep Bitwig's track. */
    static String presetFor(boolean enabled, boolean audio, boolean instrument, String audioPreset, String instrumentPreset) {
        if (!enabled) return null;
        String p = audio ? audioPreset : instrument ? instrumentPreset : null;
        return p == null || p.isEmpty() ? null : p;
    }

    /**
     * The preset for a track Bitwig made with its "new track of type" factory and is about to insert, or null to insert
     * it as it is: only a still-empty audio or instrument track qualifies (a track that already has devices is someone
     * else's, e.g. a device dragged into empty space).
     */
    static String presetForNewTrack(boolean enabled, boolean audio, boolean instrument, int devices,
            String audioPreset, String instrumentPreset) {
        return devices == 0 ? presetFor(enabled, audio, instrument, audioPreset, instrumentPreset) : null;
    }

    /**
     * The color a new preset track gets, or null to keep the preset's own. Group or track above (fromPreset false): the
     * group it lands in; outside groups the track directly above it (null when there is none, at the top).
     */
    static <C> C trackColor(boolean fromPreset, boolean inGroup, C groupColor, C aboveColor) {
        if (fromPreset) return null;
        return inGroup ? groupColor : aboveColor;
    }

    /** Option (Alt) held while adding a track from the UI: Bitwig's plain empty track. Controller scripts can't hold keys. */
    static boolean bypass(boolean altHeld, boolean fromController) {
        return altHeld && !fromController;
    }

    /** A clip insert makes tracks for dropped files only if every inserted clip was made from a file just now. */
    static boolean allFromFiles(List<?> clips, Set<?> fromFiles) {
        if (clips == null || clips.isEmpty()) return false;
        for (Object c : clips) if (!fromFiles.contains(c)) return false;
        return true;
    }

    /** The entries of after that weren't in before (by identity), in order: the tracks an insert added. */
    static <T> List<T> added(List<T> before, List<T> after) {
        Set<T> old = Collections.newSetFromMap(new IdentityHashMap<>());
        old.addAll(before);
        List<T> out = new ArrayList<>();
        for (T t : after) if (!old.contains(t)) out.add(t);
        return out;
    }
}
