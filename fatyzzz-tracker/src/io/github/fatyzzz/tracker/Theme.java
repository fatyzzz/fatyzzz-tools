package io.github.fatyzzz.tracker;

import bitwig.obf.SZB; // a colour
import bitwig.obf.dwF; // a widget
import java.util.HashMap;
import java.util.Map;

/**
 * Colour roles of the pattern editor as 0xRRGGBB, one palette per theme (Settings > Mods > fatyzzz Tracker > Theme).
 * "Bitwig" reads Bitwig's own theme colours where a key exists and falls back to the design values.
 */
final class Theme {
  static final String[] NAMES = {"Bitwig", "Renoise", "Buzz"};

  // grid
  int bg, beat, bar, outside, rowNum, rowNumBeat, rowNumBar, empty, emptyBeat;
  // cell text per sub-column
  int note, vel, dly, pan, tmb, prs, chc, fx, off;
  // accents: accent = active/editable, record = writes into the clip, free = the tracker's own clock
  int accent, onText, record, free, playMark, band;
  // chrome
  int toolbar, line, header, headerSel, text, textDim, label, toggle, toggleText, seam, field, hint, hintKey, hintText,
      unfocused, mute, solo;
  int mutedText; // notes and values of a muted column or note: quiet but readable
  int ch; // the note's MIDI channel column: a dimmed note colour, it rarely matters
  int cursorRow; // washed over the cursor's row, cursorRowMix strong
  double cursorRowMix = 0.08;

  private Theme(int... c) {
    int i = 0;
    bg = c[i++]; beat = c[i++]; bar = c[i++]; outside = c[i++]; rowNum = c[i++]; rowNumBeat = c[i++]; rowNumBar = c[i++];
    empty = c[i++]; emptyBeat = c[i++];
    note = c[i++]; vel = c[i++]; dly = c[i++]; pan = c[i++]; tmb = c[i++]; prs = c[i++]; chc = c[i++]; fx = c[i++]; off = c[i++];
    accent = c[i++]; onText = c[i++]; record = c[i++]; free = c[i++]; playMark = c[i++]; band = c[i++];
    toolbar = c[i++]; line = c[i++]; header = c[i++]; headerSel = c[i++]; text = c[i++]; textDim = c[i++]; label = c[i++];
    toggle = c[i++]; toggleText = c[i++]; seam = c[i++]; field = c[i++]; hint = c[i++]; hintKey = c[i++]; hintText = c[i++];
    unfocused = c[i++]; mute = c[i++]; solo = c[i];
    mutedText = mix(bg, text, 0.4);
    ch = mix(bg, note, 0.7);
    cursorRow = band;
  }

  private static int[] bitwigDefaults() {
    return new int[] {
        0x232323, 0x2b2b2b, 0x313131, 0x1b1b1b, 0x7c7c7c, 0x9a9a9a, 0xe9e9e9, 0x3d3d3d, 0x484848,
        0xe6e6e6, 0xd9b25a, 0x6fb3d9, 0x8cc276, 0x9aa3b0, 0xc9a08c, 0x7fbfb0, 0xb892d9, 0xe07a62,
        0xfc8714, 0x1b1b1b, 0xe0453a, 0x3bb0ef, 0xe9e9e9, 0xffffff,
        0x323232, 0x262626, 0x323232, 0x3a3a3a, 0xe9e9e9, 0x8a8a8a, 0xa0a0a0, 0x4a4a4a, 0xc8c8c8, 0x2a2a2a, 0x1b1b1b,
        0x2b2b2b, 0xd0d0d0, 0x808080, 0x7a7a7a, 0xfc8714, 0xe5c700};
  }

  /** Renoise's classic Default.xrnc: near-black, a lighter band on every beat, an orange cursor block on an orange-washed row. */
  static final Theme RENOISE = renoise();

  private static Theme renoise() {
    Theme t = new Theme(
        0x141414, 0x222222, 0x2c2c2c, 0x0c0c0c, 0x808080, 0xd8d8d8, 0xffffff, 0x3a3a3a, 0x4c4c4c,
        0xdcdcdc, 0x9ac27a, 0xb8b04a, 0x6fa8d0, 0xa0b4c8, 0xd9a05a, 0xb090d8, 0xc8c8c8, 0xff7a50,
        0xf0692c, 0x141414, 0xe04040, 0x64b4ff, 0xf0692c, 0xffffff,
        0x2a2a2a, 0x080808, 0x1a1a1a, 0x242424, 0xe6e6e6, 0x8a8a8a, 0xd0d0d0, 0x3c3c3c, 0xd0d0d0, 0x101010, 0x0c0c0c,
        0x1a1a1a, 0xd0d0d0, 0x808080, 0x6a6a6a, 0xf0692c, 0xe0c040);
    t.cursorRow = t.accent;
    t.cursorRowMix = 0.3;
    return t;
  }
  static final Theme BUZZ = new Theme(
      0xdad6c9, 0xcfcbbd, 0xc2bdac, 0xb4b0a2, 0x6a6964, 0x504c40, 0x101010, 0xa8a492, 0x9a9684,
      0x101010, 0x2a6a2a, 0x2a4a8a, 0x8a2a3a, 0x505a6a, 0x8a5a10, 0x6a3a9a, 0x7a4a00, 0x8a1a1a,
      0x3a5a98, 0xffffff, 0xc03030, 0x2a6aa8, 0x202020, 0x000000,
      0xbab5a3, 0x8a8676, 0xc2bdac, 0xd6d2c4, 0x202020, 0x5a5648, 0x4a463c, 0xa8a492, 0x202020, 0x8a8676, 0xe8e4d8,
      0xbab5a3, 0x202020, 0x5a5648, 0x8a8676, 0xc03030, 0xb09020);

  private static Theme bitwig;
  private static long bitwigAt;
  private static boolean readFailed;
  /** Goes up when the Bitwig palette really changed, so open panels know to repaint. */
  static int version;

  /** The palette picked in the settings; the Bitwig one is re-read from Bitwig's theme every few seconds. */
  static Theme current(dwF w) {
    if (Options.palette == 1) return RENOISE;
    if (Options.palette == 2) return BUZZ;
    long now = System.nanoTime();
    if (bitwig == null || now - bitwigAt > 5_000_000_000L) {
      Theme next;
      try {
        next = fromBitwig(w);
      } catch (Throwable e) {
        next = new Theme(bitwigDefaults());
        if (!readFailed) { readFailed = true; Glue.log("theme: " + e + " (design colours used)"); }
      }
      if (bitwig == null || !next.same(bitwig)) { bitwig = next; version++; }
      bitwigAt = now;
    }
    return bitwig;
  }

  private boolean same(Theme o) {
    try {
      for (var f : Theme.class.getDeclaredFields())
        if (f.getType() == int.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers()) && f.getInt(this) != f.getInt(o)) return false;
      return true;
    } catch (ReflectiveOperationException e) {
      return false;
    }
  }

  /**
   * The design values, re-based on the active Bitwig theme. Only run-time keys are read ("Grey 0-6", "Accent (default)",
   * ...): names of Bitwig's default.theme file such as "Hole" do not exist for a mod. A .bte theme (Framework: Themes)
   * replaces these same keys at startup, so the panel follows it. Whatever is missing keeps the design value. Theme
   * colours may be translucent, so each is laid over the surface it sits on.
   */
  private static Theme fromBitwig(dwF w) {
    Theme t = new Theme(bitwigDefaults());
    int win = over(0x2e2e2e, key(w, "Window background"));
    t.bg = over(mix(win, 0, 0.25), key(w, "Grey 3"));
    SZB bar = key(w, "Grey 5");
    t.toolbar = t.header = over(mix(win, 0xffffff, 0.02), bar);
    t.text = over(t.text, key(w, "Light Text"));
    if (lum(t.text) < lum(t.bg) + 80) return BUZZ; // a light theme: the light palette, not a dark panel inside a light Bitwig
    t.beat = mix(t.bg, t.band, 0.035);
    t.bar = mix(t.bg, t.band, 0.065);
    t.outside = mix(t.bg, 0, 0.25);
    t.rowNum = mix(t.bg, t.text, 0.45);
    t.rowNumBeat = mix(t.bg, t.text, 0.55);
    t.rowNumBar = t.playMark = t.text;
    t.empty = mix(t.bg, t.text, 0.18);
    t.emptyBeat = mix(t.bg, t.text, 0.24);
    t.unfocused = mix(t.bg, t.text, 0.5);
    t.mutedText = mix(t.bg, t.text, 0.4);
    t.ch = mix(t.bg, t.note, 0.7);
    t.line = mix(t.toolbar, 0, 0.25);
    t.seam = mix(t.toolbar, 0, 0.4);
    t.headerSel = mix(t.header, t.band, 0.05);
    t.hint = mix(t.bg, t.toolbar, 0.5);
    t.accent = t.mute = over(t.accent, key(w, "Accent (default)"));
    t.record = over(t.record, key(w, "Record button color"));
    t.free = over(t.free, key(w, "Display Loop Markers"));
    t.solo = over(t.solo, key(w, "Monitoring buttons color"));
    t.toggle = over(t.toolbar, key(w, "Button background"));
    if (Math.abs(lum(t.toggle) - lum(t.toolbar)) < 10) t.toggle = mix(t.toolbar, t.band, 0.12); // a flat-button theme: keep a visible face
    t.toggleText = over(t.toolbar, key(w, "Menu text"));
    t.textDim = t.hintText = over(t.toolbar, key(w, "Subtle Light Text"));
    t.hintKey = mix(t.toolbar, t.text, 0.8);
    t.label = mix(t.header, t.text, 0.6);
    t.field = over(mix(t.bg, 0, 0.25), key(w, "Grey 2")); // one step below the panel, like Bitwig's dark value fields
    return t;
  }

  /** A colour of Bitwig's active theme by its style name, or null when the theme has no such name. */
  private static SZB key(dwF w, String name) {
    try {
      return w.jl_().Bqk().beI(name).beI(w);
    } catch (Throwable e) {
      return null;
    }
  }

  /** `c` laid over `base` with its own alpha; `base` when `c` is null. */
  private static int over(int base, SZB c) { return c == null ? base : mix(base, rgb(c), c.Anf()); }

  static int lum(int c) { return (((c >> 16) & 255) * 3 + ((c >> 8) & 255) * 6 + (c & 255)) / 10; }

  /** Text colour for a coloured face: near-black or white, whichever has the higher contrast on it. */
  static int ink(int fill) {
    double l = 0.2126 * lin(fill >> 16) + 0.7152 * lin(fill >> 8) + 0.0722 * lin(fill);
    return (l + 0.05) / (lin(0x1b) + 0.05) > 1.05 / (l + 0.05) ? 0x1b1b1b : 0xffffff;
  }

  private static double lin(int channel) {
    double c = (channel & 255) / 255.0;
    return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
  }

  static int rgb(SZB c) {
    return (Math.round(c.MgQ() * 255) << 16) | (Math.round(c.BBg() * 255) << 8) | Math.round(c.unz() * 255);
  }

  /** `a` with `t` (0..1) of `b` laid over it: the panel draws opaque colours only. */
  static int mix(int a, int b, double t) {
    int r = (int) Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
    int g = (int) Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
    int bl = (int) Math.round((a & 255) * (1 - t) + (b & 255) * t);
    return (r << 16) | (g << 8) | bl;
  }

  private static final Map<Integer, SZB> COLOURS = new HashMap<>();

  static SZB c(int rgb) {
    return COLOURS.computeIfAbsent(rgb & 0xffffff, k -> SZB.beI((k >> 16) & 255, (k >> 8) & 255, k & 255));
  }
}
