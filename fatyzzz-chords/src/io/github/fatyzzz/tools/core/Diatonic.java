package io.github.fatyzzz.tools.core;

import java.util.*;

public final class Diatonic {
  private Diatonic() {}

  /** Stacks scale steps (degrees e.g. {2,4}) above rootKey; off-scale root keeps rootKey but borrows the nearest
   *  degree's intervals; scalePcs == null -> fallbackIntervals. Returns added keys ascending, >127 dropped. */
  public static int[] stack(int rootKey, int[] scalePcs, int[] degrees, int[] fallbackIntervals) {
    return Arrays.stream(intervals(rootKey % 12, scalePcs, degrees, fallbackIntervals))
        .map(i -> rootKey + i).filter(k -> k <= 127).sorted().toArray();
  }

  /** Semitone intervals above the root for the given stack (same rules as {@link #stack}). */
  public static int[] intervals(int rootPc, int[] scalePcs, int[] degrees, int[] fallbackIntervals) {
    if (scalePcs == null) return fallbackIntervals.clone();
    int n = scalePcs.length, deg = 0, bestDist = 99;
    for (int i = 0; i < n; i++) { // exact match or nearest by circular distance, ties -> lowest index
      int d = Math.abs(scalePcs[i] - rootPc) % 12, dist = Math.min(d, 12 - d);
      if (dist < bestDist) { bestDist = dist; deg = i; }
    }
    int[] out = new int[degrees.length];
    for (int j = 0; j < degrees.length; j++) {
      int idx = deg + degrees[j];
      out[j] = scalePcs[idx % n] - scalePcs[deg] + 12 * (idx / n);
    }
    return out;
  }

  private static final Map<String, String> QUALITIES = Map.ofEntries(
      Map.entry("4 7", "maj"), Map.entry("3 7", "min"), Map.entry("3 6", "dim"), Map.entry("4 8", "aug"),
      Map.entry("4 7 11", "maj7"), Map.entry("3 7 10", "m7"), Map.entry("4 7 10", "7"), Map.entry("3 6 10", "m7b5"),
      Map.entry("3 6 9", "dim7"), Map.entry("3 7 11", "mMaj7"), Map.entry("4 8 11", "augMaj7"));

  /** Chord quality for undo labels, e.g. "maj", "m7", "maj7(9)"; intervals >= 12 become (b9)/(9)/(#9) style tensions. */
  public static String quality(int[] intervalsAboveRoot) {
    StringBuilder key = new StringBuilder(), ext = new StringBuilder();
    for (int i : Arrays.stream(intervalsAboveRoot).sorted().toArray()) {
      if (i < 12) key.append(key.isEmpty() ? "" : " ").append(i);
      else ext.append(switch (i) { case 13 -> "(b9)"; case 14 -> "(9)"; case 15 -> "(#9)"; default -> "(+" + i + ")"; });
    }
    return QUALITIES.getOrDefault(key.toString(), "chord") + ext;
  }
}
