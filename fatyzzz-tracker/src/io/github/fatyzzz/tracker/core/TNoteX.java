package io.github.fatyzzz.tracker.core;

/** Extra per-note columns, parallel to TNote (keyed by note id). pan/timbre -1..1, pressure/chance 0..1. */
public record TNoteX(double pan, double timbre, double pressure, double chance, boolean mute) {
  public static final TNoteX DEFAULT = new TNoteX(0, 0, 0, 1, false);

  /** pan, timbre: 00 = -1, 80 = 0, FF = +1. 128 steps below the centre and 127 above, so every hex value reads back. */
  public static double bipolarFromHex(int h) { h = Pattern.clamp(h, 0, 255) - 0x80; return h < 0 ? h / 128.0 : h / 127.0; }
  public static int hexFromBipolar(double v) { return Pattern.clamp((int) Math.round(v * (v < 0 ? 128 : 127)) + 0x80, 0, 255); }
  /** pressure, chance: 00 = 0, FF = 1. */
  public static double unitFromHex(int h) { return Pattern.clamp(h, 0, 255) / 255.0; }
  public static int hexFromUnit(double v) { return Pattern.clamp((int) Math.round(v * 255), 0, 255); }

}
