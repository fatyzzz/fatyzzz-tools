package io.github.fatyzzz.tools.core;

import java.util.*;

public final class ChordRecognizer {
  private ChordRecognizer() {}

  static final String[] PC_NAMES = {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};

  // Lil Chordbox table, keys verbatim (1-based semitone index above root). Duplicate '1 6 8 11' ("11 omit9") dropped.
  private static final String[] TABLE = {
    "1 2:minor 2nd", "1 3:major 2nd", "1 4:minor 3rd", "1 5:major 3rd", "1 6:perfect 4th", "1 7:5-", "1 8:5",
    "1 9:minor 6th", "1 10:major 6th", "1 11:minor 7th", "1 12:major 7th",
    "1 5 8:maj", "1 8 12:maj7 omit3", "1 5 12:maj7 omit5", "1 5 8 12:maj7", "1 3 5 12:maj9 omit5", "1 3 5 8 12:maj9",
    "1 3 5 6 12:maj11 omit5", "1 5 6 8 12:maj11 omit9", "1 3 5 6 8 12:maj11", "1 3 5 6 10 12:maj13 omit5",
    "1 5 6 8 10 12:maj13 omit9", "1 3 5 6 8 10 12:maj13", "1 8 10:6 omit3", "1 5 8 10:6", "1 3 5 10:6/9 omit5",
    "1 3 5 8 10:6/9",
    "1 8 11:7 omit3", "1 5 11:7 omit5", "1 5 8 11:7", "1 3 8 11:9 omit3", "1 3 5 11:9 omit5", "1 3 5 8 11:9",
    "1 3 5 10 11:13 omit5", "1 5 8 10 11:13 omit9", "1 3 5 8 10 11:13", "1 5 7 11:7#11 omit5", "1 5 7 8 11:7#11",
    "1 3 5 7 11:9#11 omit5", "1 3 5 7 8 11:9#11",
    "1 2 5 11:7b9 omit5", "1 2 5 8 11:7b9", "1 2 5 7 8 11:7b9#11", "1 4 5 11:7#9 omit5", "1 4 5 8 11:7#9",
    "1 4 5 9 11:7#5#9", "1 4 5 7 8 11:7#9#11", "1 2 5 8 10 11:13b9", "1 3 5 7 8 10 11:13#11",
    "1 6 8:sus4", "1 3 8:sus2", "1 6 11:7sus4 omit5", "1 6 8 11:7sus4", "1 3 6 11:11 omit5", "1 3 6 8 11:11",
    "1 4 8:m", "1 4 11:m7 omit5", "1 4 8 11:m7", "1 4 12:m/maj7 omit5", "1 4 8 12:m/maj7", "1 3 4 12:m/maj9 omit5",
    "1 3 4 8 12:m/maj9", "1 3 4 11:m9 omit5", "1 3 4 8 11:m9", "1 3 4 6 11:m11 omit5", "1 4 6 8 11:m11 omit9",
    "1 3 4 6 8 11:m11", "1 3 4 6 10 11:m13 omit5", "1 4 6 8 10 11:m13 omit9", "1 3 4 6 8 10 11:m13",
    "1 4 8 10:m6", "1 3 4 10:m6/9 omit5", "1 3 4 8 10:m6/9",
    "1 4 7:dim", "1 4 7 10:dim7", "1 4 7 11:m7b5", "1 2 4 8 11:m7b9", "1 2 4 7 11:m7b5b9", "1 2 4 11:m7b9 omit5",
    "1 3 4 7 11:m9b5", "1 3 4 6 7 11:m11b5", "1 3 5 7 10 11:13b5",
    "1 5 9:aug", "1 5 9 11:aug7", "1 5 9 12:aug/maj7",
    "1 3 4:m add9 omit5", "1 3 4 8:m add9", "1 3 5:maj add9 omit5", "1 3 5 8:maj add9", "1 4 6 8:m add11",
    "1 5 6 8:maj add11", "1 5 10 11:7 add13",
  };

  private record Shape(String name, int third, int fifth, int seventh) {}
  private static final Map<Integer, Shape> SHAPES = new HashMap<>();
  static {
    for (String e : TABLE) {
      String[] kv = e.split(":");
      int mask = 0;
      for (String s : kv[0].split(" ")) mask |= 1 << (Integer.parseInt(s) - 1);
      SHAPES.putIfAbsent(mask, shape(mask, kv[1]));
    }
  }

  // Offsets derived from the interval set; name hints fix the Lua tables' bugs ('9 omit3', power-chord fifth).
  private static Shape shape(int m, String name) {
    int third = name.contains("omit3") ? -1 : has(m, 4) ? 4 : has(m, 3) ? 3 : has(m, 5) ? 5 : has(m, 2) ? 2 : -1;
    boolean flat5 = name.contains("dim") || name.contains("b5") || name.contains("5-");
    boolean sharp5 = name.contains("aug") || name.contains("#5");
    int fifth = has(m, 7) ? 7 : flat5 && has(m, 6) ? 6 : sharp5 && has(m, 8) ? 8 : -1;
    int seventh = has(m, 11) ? 11 : has(m, 10) ? 10 : name.equals("dim7") ? 9 : -1;
    return new Shape(name, third, fifth, seventh);
  }

  private static boolean has(int mask, int semis) { return (mask >> semis & 1) != 0; }

  private static int rotate(int mask, int by) { return ((mask >> by) | (mask << (12 - by))) & 0xFFF; }

  /** keys: MIDI keys of one chord (any order, duplicates allowed); null when fewer than 2 pitch classes or unrecognised. */
  public static Chord identify(int[] keys) {
    if (keys.length == 0) return null;
    int bass = Arrays.stream(keys).min().getAsInt() % 12, abs = 0;
    for (int k : keys) abs |= 1 << (k % 12);
    if (Integer.bitCount(abs) < 2) return null;
    int rel = rotate(abs, bass);
    for (int i = 0; i < 12; i++) { // i=0: root position; then Lil Chordbox inversion order (ascending above bass)
      if (!has(rel, i)) continue;
      Shape s = SHAPES.get(rotate(rel, i));
      if (s != null) return chord((bass + i) % 12, s);
    }
    int root = estimateRoot(abs, bass);
    if (root < 0) return null;
    int m = rotate(abs, root);
    return new Chord(root, PC_NAMES[root] + " (?)", has(m, 4) ? 4 : has(m, 3) ? 3 : -1,
        has(m, 7) ? 7 : has(m, 6) ? 6 : has(m, 8) ? 8 : -1, has(m, 11) ? 11 : has(m, 10) ? 10 : -1);
  }

  private static Chord chord(int root, Shape s) {
    return new Chord(root, PC_NAMES[root] + " " + s.name(), s.third(), s.fifth(), s.seventh());
  }

  private static final int[] ROOT_WEIGHT = {5, 0, 2, 4, 4, 1, 1, 4, 1, 2, 3, 3};

  /** Chords Voicing v2.0 estimate_root: pcMask = absolute pitch-class bitmask; returns root pc or -1 (cluster/weak). */
  public static int estimateRoot(int pcMask, int bassPc) {
    int n = Integer.bitCount(pcMask);
    if (n == 0) return -1;
    if (n == 1) return Integer.numberOfTrailingZeros(pcMask);
    for (int s = 0; s < 12; s++) if ((rotate(pcMask, s) & 7) == 7) return -1; // 3 adjacent semitones = cluster
    int best = -1;
    double bestScore = -1;
    for (int r = 0; r < 12; r++) {
      if (!has(pcMask, r)) continue;
      double score = r == bassPc ? 0.5 : 0;
      for (int pc = 0; pc < 12; pc++) if (has(pcMask, pc)) score += ROOT_WEIGHT[(pc - r + 12) % 12];
      if (score > bestScore) { bestScore = score; best = r; }
    }
    return bestScore < 0.45 * (5 + 4 * (n - 1)) ? -1 : best;
  }
}
