package io.github.fatyzzz.tracker.core;

/** Renoise keyboard layout: lower row from Z = octave base, upper row from Q = one octave up. */
public final class Keymap {
  private Keymap() {}

  private static final String LOWER = "zsxdcvgbhnjm,l.;/", UPPER = "q2w3er5t6y7ui9o0p[=]";
  private static final String[] NAMES = {"C-", "C#", "D-", "D#", "E-", "F-", "F#", "G-", "G#", "A-", "A#", "B-"};

  /** Semitone offset from the octave base, or -1 if not a note key. */
  public static int semitone(char lowerCaseKey) {
    int i = LOWER.indexOf(lowerCaseKey);
    if (i >= 0) return i;
    i = UPPER.indexOf(lowerCaseKey);
    return i >= 0 ? 12 + i : -1;
  }

  /** Octave numbers follow Bitwig: MIDI 60 = C3. */
  public static final int DEFAULT_OCTAVE = 3;

  /** 12*(octave+2)+semitone; -1 if not a note key or outside 0..127. Octave 3 + 'z' = 60 (C-3). */
  public static int key(char k, int octave) {
    int s = semitone(k), key = 12 * (octave + 2) + s;
    return s < 0 || key < 0 || key > 127 ? -1 : key;
  }

  /** 60 -> "C-3", 61 -> "C#3"; KEY_OFF -> "OFF"; anything else negative -> "---". Octaves -2 and -1 (keys 0..23) are
   *  written in lower case to stay 3 characters: 0 -> "c-2", 13 -> "c#1". */
  public static String name(int key) {
    if (key == Cell.KEY_OFF) return "OFF";
    if (key < 0) return "---";
    int oct = key / 12 - 2;
    return oct < 0 ? NAMES[key % 12].toLowerCase(java.util.Locale.ROOT) + -oct : NAMES[key % 12] + oct;
  }

  /** 127 -> "7F"; negative -> "..". */
  public static String hex2(int v) { return v < 0 ? ".." : String.format("%02X", v); }
}
