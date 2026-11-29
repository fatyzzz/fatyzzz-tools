package io.github.fatyzzz.tools.core;

import java.util.*;

public final class ChordGrouper {
  private ChordGrouper() {}

  /** Groups by lane, then by start: a note joins the current group if start - groupFirstStart <= tolBeats (+1e-9).
   *  Each group's notes sorted by key asc (ties by index); groups ordered by (first start, lane encounter order).
   *  Includes 1-note groups. */
  public static List<List<NoteIn>> group(List<NoteIn> notes, double tolBeats) {
    Map<Object, List<NoteIn>> lanes = new LinkedHashMap<>();
    for (NoteIn n : notes) lanes.computeIfAbsent(n.lane(), k -> new ArrayList<>()).add(n);
    record G(double start, int lane, List<NoteIn> notes) {}
    List<G> groups = new ArrayList<>();
    int laneNo = 0;
    for (List<NoteIn> lane : lanes.values()) {
      lane.sort(Comparator.comparingDouble(NoteIn::start).thenComparingInt(NoteIn::index));
      List<NoteIn> cur = null;
      double first = 0;
      for (NoteIn n : lane) {
        if (cur == null || n.start() - first > tolBeats + 1e-9) {
          cur = new ArrayList<>();
          first = n.start();
          groups.add(new G(first, laneNo, cur));
        }
        cur.add(n);
      }
      laneNo++;
    }
    groups.sort(Comparator.comparingDouble(G::start).thenComparingInt(G::lane));
    List<List<NoteIn>> out = new ArrayList<>();
    for (G g : groups) {
      g.notes().sort(Comparator.comparingInt(NoteIn::key).thenComparingInt(NoteIn::index));
      out.add(g.notes());
    }
    return out;
  }
}
