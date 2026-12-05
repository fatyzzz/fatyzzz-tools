package io.github.fatyzzz.tracker;

import bml.api.Bml;
import bml.preferences.Page;
import bml.preferences.PreferenceProvider;
import bml.preferences.Preferences;
import bml.preferences.Section;

/**
 * Settings > Mods > fatyzzz Tracker. Values live in BML's settings.properties for this mod (in BML's data folder for
 * the mod), so they can also be edited there. Key remaps are file-only: a line `remap.f5=f7` makes F5 do what F7 does
 * (Bitwig key names, lower case).
 */
public final class Options implements PreferenceProvider {
  static final String MOD_ID = "fatyzzz-tracker";
  static final bml.api.Settings STORE = Bml.mod(MOD_ID).settings();

  static volatile boolean debug = STORE.getBoolean("debug_log", false) || Boolean.getBoolean("fatyzzz.tracker.debug");
  static volatile int palette = clamp(STORE.getInt("palette", 0), 0, 2); // 0 Bitwig, 1 Renoise, 2 Buzz
  static volatile boolean center = STORE.getBoolean("center_cursor", true);
  static volatile boolean editOnStart = STORE.getBoolean("edit_mode_on_start", true);
  static volatile boolean choke = STORE.getBoolean("choke", true);
  static volatile int lpb = clamp(STORE.getInt("lpb", 4), 1, 32);
  static volatile int step = clamp(STORE.getInt("step", 1), 0, 9);
  // "octave" was stored in the old naming, one higher (MIDI 60 was C-4); read once, written back as note_octave
  static volatile int octave = clamp(STORE.getInt("note_octave", STORE.getInt("octave", io.github.fatyzzz.tracker.core.Keymap.DEFAULT_OCTAVE + 1) - 1), 0, 9);

  static final double ZOOM_MIN = 0.5, ZOOM_MAX = 3, ZOOM_STEP = 0.25, ZOOM_DEFAULT = 1;
  static final String[] ZOOMS = new String[(int) ((ZOOM_MAX - ZOOM_MIN) / ZOOM_STEP) + 1];
  static { for (int i = 0; i < ZOOMS.length; i++) ZOOMS[i] = fmt(ZOOM_MIN + i * ZOOM_STEP); }
  static volatile double zoom = clampZoom(parse(STORE.get("zoom", ""), ZOOM_DEFAULT));

  private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

  private static double parse(String s, double def) { try { return Double.parseDouble(s.trim()); } catch (RuntimeException e) { return def; } }

  /** Snapped to the 0.25 grid and clamped to ZOOM_MIN..ZOOM_MAX. */
  static double clampZoom(double z) { return Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, Math.round(z / ZOOM_STEP) * ZOOM_STEP)); }

  static String fmt(double z) { return z == Math.rint(z) ? String.valueOf((int) z) : String.valueOf(z); }

  /** Sets and stores the UI zoom (Cmd+= / Cmd+- / Cmd+0, the header item and the preferences page). */
  static void setZoom(double z) { zoom = clampZoom(z); STORE.put("zoom", fmt(zoom)); changed(); }

  static void setPalette(int v) { palette = clamp(v, 0, Theme.NAMES.length - 1); STORE.putInt("palette", palette); changed(); }

  static void setCenter(boolean v) { center = v; STORE.putBoolean("center_cursor", v); changed(); }

  private static volatile java.util.Map<String, String> remaps; // read on first use, not while the class loads

  /** Every valid `remap.<pressed>=<acts as>` line, as the keys use them; the `?` list shows the same map. */
  static java.util.Map<String, String> remaps() {
    if (remaps == null) remaps = load();
    return remaps;
  }

  /** Reads the remap lines again (when the key list opens), so a file edited while Bitwig runs takes effect. */
  static void reloadRemaps() { remaps = load(); }

  /** The key a pressed key acts as, or the key itself. */
  static String remap(String key) { return remaps().getOrDefault(key, key); }

  private static final java.util.Set<String> warned = java.util.concurrent.ConcurrentHashMap.newKeySet();

  // the store cannot list its keys, so the lines come from its file; each one is put into the store too, or the
  // store's next write would drop a line added while Bitwig runs
  private static java.util.Map<String, String> load() {
    java.util.Map<String, String> out = new java.util.TreeMap<>();
    java.nio.file.Path f = settingsFile();
    if (f == null) return out;
    java.util.Properties p = new java.util.Properties();
    try (var in = java.nio.file.Files.newBufferedReader(f)) { p.load(in); } catch (java.io.IOException | RuntimeException e) { return out; }
    for (String k : p.stringPropertyNames()) {
      String v = p.getProperty(k).trim();
      if (!k.startsWith("remap.") || v.isEmpty()) continue;
      if (!v.equals(STORE.get(k, ""))) STORE.put(k, v);
      String from = Keys.normal(k.substring(6)), to = Keys.normal(v);
      String bad = from.contains("+") || to.contains("+") ? "modifiers cannot be remapped, only plain keys"
          : !Keys.known(to) ? "no tracker key is called '" + to + "'" : null;
      if (bad == null) out.put(from, to);
      else if (warned.add(k + "=" + v)) Glue.log("settings: " + k + "=" + v + " ignored: " + bad);
    }
    return out;
  }

  /** settings.properties in BML's data folder for this mod (the path BML's store writes), or null outside BML. */
  private static java.nio.file.Path settingsFile() {
    try {
      String cfg = System.getenv("BML_MOD_CONFIG");
      if (cfg == null || cfg.isBlank()) return null;
      java.util.Properties b = new java.util.Properties();
      try (var in = java.nio.file.Files.newInputStream(java.nio.file.Path.of(cfg))) { b.load(in); }
      String dir = b.getProperty("mod." + MOD_ID + ".data.path");
      return dir == null || dir.isBlank() ? null : java.nio.file.Path.of(dir.trim()).resolve("settings.properties");
    } catch (java.io.IOException | RuntimeException e) { Glue.log("settings: remaps unreadable: " + e); return null; }
  }

  /** After a settings change: every open tracker panel shows it at once. */
  private static void changed() { TrackerGrid.repaintAll(); }

  @Override
  public void declare(Preferences p) {
    Page mods = p.page("mods", "Mods");
    Section s = p.section(mods, MOD_ID, "fatyzzz Tracker");
    p.dropdown("palette", "Theme", Theme.NAMES).in(s).value(() -> palette, Options::setPalette);
    p.dropdown("zoom", "Size (zoom)", ZOOMS).in(s).value(() -> (int) Math.round((zoom - ZOOM_MIN) / ZOOM_STEP), v -> setZoom(ZOOM_MIN + clamp(v, 0, ZOOMS.length - 1) * ZOOM_STEP));
    p.checkbox("center_cursor", "Keep the cursor row in the middle of the panel").in(s).value(() -> center, Options::setCenter);
    p.checkbox("edit_mode_on_start", "EDIT (write notes) on when the panel opens").in(s).value(() -> editOnStart, v -> { editOnStart = v; STORE.putBoolean("edit_mode_on_start", v); changed(); });
    p.checkbox("choke", "A new row cuts the notes still sounding (off: they ring)").in(s).value(() -> choke, v -> { choke = v; STORE.putBoolean("choke", v); changed(); });
    p.number("lpb", "Rows per beat for a clip seen the first time", 1, 32).wholeNumbers().in(s).value(() -> lpb, v -> { lpb = clamp((int) Math.round(v), 1, 32); STORE.putInt("lpb", lpb); changed(); });
    p.number("step", "Step: rows the cursor moves after typing", 0, 9).wholeNumbers().in(s).value(() -> step, v -> { step = clamp((int) Math.round(v), 0, 9); STORE.putInt("step", step); changed(); });
    p.number("octave", "Octave of the Z key when the panel opens (3: Z = C-3, middle C)", 0, 9).wholeNumbers().in(s).value(() -> octave, v -> { octave = clamp((int) Math.round(v), 0, 9); STORE.putInt("note_octave", octave); changed(); });
    p.checkbox("debug_log", "Debug log (for bug reports)").in(s).value(() -> debug, v -> { debug = v; STORE.putBoolean("debug_log", v); });
  }
}
