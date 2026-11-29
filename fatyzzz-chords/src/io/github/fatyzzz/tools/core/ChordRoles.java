package io.github.fatyzzz.tools.core;

import java.util.*;

public final class ChordRoles {
  private ChordRoles() {}

  /** Returns indices (into keys) of notes having the role. allDoublings=false -> only the lowest such note.
   *  ROOT falls back to bass when unrecognised; other roles return empty when unrecognised or absent. */
  public static int[] pick(int[] keys, Role role, boolean allDoublings) {
    if (keys.length == 0) return new int[0];
    int lo = Arrays.stream(keys).min().getAsInt(), hi = Arrays.stream(keys).max().getAsInt();
    if (role == Role.BASS) return byKey(keys, lo, allDoublings);
    if (role == Role.TOP) return byKey(keys, hi, allDoublings);
    Chord c = ChordRecognizer.identify(keys);
    if (c == null) return role == Role.ROOT ? byKey(keys, lo, allDoublings) : new int[0];
    int off = switch (role) { case THIRD -> c.third(); case FIFTH -> c.fifth(); case SEVENTH -> c.seventh(); default -> 0; };
    if (off < 0) return new int[0];
    int pc = (c.rootPc() + off) % 12;
    List<Integer> hits = new ArrayList<>();
    for (int i = 0; i < keys.length; i++) if (keys[i] % 12 == pc) hits.add(i);
    hits.sort(Comparator.comparingInt((Integer i) -> keys[i]).thenComparingInt(i -> i));
    if (!allDoublings && hits.size() > 1) hits = hits.subList(0, 1);
    return hits.stream().mapToInt(Integer::intValue).toArray();
  }

  private static int[] byKey(int[] keys, int key, boolean all) {
    int[] idx = java.util.stream.IntStream.range(0, keys.length).filter(i -> keys[i] == key).toArray();
    return all ? idx : new int[] {idx[0]};
  }
}
