package io.github.fatyzzz.tracker.core;

/** Harmony helper. root = pitch class 0..11. A "step" counts scale notes: step 0 is the root at octave -2 (key = root). */
public record Scale(int root, Mode mode) {
  public enum Mode {
    MAJOR(0, 2, 4, 5, 7, 9, 11), MINOR(0, 2, 3, 5, 7, 8, 10), DORIAN(0, 2, 3, 5, 7, 9, 10), PHRYGIAN(0, 1, 3, 5, 7, 8, 10),
    LYDIAN(0, 2, 4, 6, 7, 9, 11), MIXOLYDIAN(0, 2, 4, 5, 7, 9, 10), LOCRIAN(0, 1, 3, 5, 6, 8, 10), HARMONIC_MINOR(0, 2, 3, 5, 7, 8, 11),
    MAJOR_PENTATONIC(0, 2, 4, 7, 9), MINOR_PENTATONIC(0, 3, 5, 7, 10);

    private final int[] iv;
    Mode(int... iv) { this.iv = iv; }
    public int[] intervals() { return iv.clone(); }
  }

  public Scale { root = Math.floorMod(root, 12); }

  public int size() { return mode.iv.length; }
  public boolean contains(int key) { return degree(key) >= 0; }

  /** 0-based degree of the key, -1 if it is not in the scale. */
  public int degree(int key) {
    int pc = Math.floorMod(key - root, 12);
    for (int i = 0; i < size(); i++) if (mode.iv[i] == pc) return i;
    return -1;
  }

  /** May be outside 0..127. */
  public int keyOfStep(int step) { return root + 12 * Math.floorDiv(step, size()) + mode.iv[Math.floorMod(step, size())]; }

  /** Step of the nearest scale note at or below key. */
  public int stepOf(int key) {
    int pc = Math.floorMod(key - root, 12), i = size() - 1;
    while (mode.iv[i] > pc) i--;
    return Math.floorDiv(key - root, 12) * size() + i;
  }

  /** Moves by scale steps. An off-scale note snaps to the scale in the direction of travel, which counts as one
   *  step. A result outside 0..127 leaves the key unchanged. */
  public int transpose(int key, int steps) {
    if (steps == 0) return key;
    int k = keyOfStep(stepOf(key) + steps + (steps < 0 && !contains(key) ? 1 : 0));
    return k < 0 || k > 127 ? key : k;
  }

  /** Stacked thirds (every other scale note) on a 0-based degree: triad or 7th. Octave as in Keymap (3 = middle C
   *  octave): C major, degree 0, octave 3 = {60, 64, 67}. Keys outside 0..127 are dropped. */
  public int[] chord(int degree, int octave, boolean seventh) {
    int base = size() * (octave + 2) + degree;
    return java.util.stream.IntStream.range(0, seventh ? 4 : 3).map(i -> keyOfStep(base + 2 * i)).filter(k -> k >= 0 && k <= 127).toArray();
  }
}
