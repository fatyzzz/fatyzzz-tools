package io.github.fatyzzz.tracker.core;

import java.util.*;

/** Preferred column per note so a typed note stays where it was typed. The glue keeps one per clip, in memory.
 *  Identity of a note = (key, start rounded to 1e-6 beats, channel); two notes with the same identity share a hint
 *  (the second one falls back to greedy placement). MIDI channel is never the column. */
// shortcut: hints are lost on project reload (layout falls back to greedy), store the column in note data when that matters
public final class ColumnHints {
  private record Id(int key, long start, int channel) {}
  private static Id id(int key, double start, int channel) { return new Id(key, Math.round(start * 1e6), channel); }

  private final Map<Id, Integer> cols = new HashMap<>();

  public void put(int key, double start, int channel, int col) {
    if (col < 0) cols.remove(id(key, start, channel)); else cols.put(id(key, start, channel), col);
  }

  public int get(int key, double start, int channel) { return cols.getOrDefault(id(key, start, channel), -1); }
  public void remove(int key, double start, int channel) { cols.remove(id(key, start, channel)); }
  public void clear() { cols.clear(); }
  public int size() { return cols.size(); }

  /** Remembers the current column of every note shown in p. */
  public void learn(Pattern p) {
    for (TNote n : p.notesInRows(0, p.rows())) put(n.key(), n.start(), n.channel(), p.column(n.id()));
  }

  /** Drops hints whose note no longer exists. Call only on a settled snapshot, not between two halves of an edit. */
  public void prune(List<TNote> notes) {
    Set<Id> live = new HashSet<>();
    for (TNote n : notes) live.add(id(n.key(), n.start(), n.channel()));
    cols.keySet().retainAll(live);
  }

  /** Follows an edit: Remove drops the hint, Move/SetKey re-key it (column taken from `before`), every Add/AddX gets
   *  addColumn (if >= 0). Does not depend on the order of changes. */
  public void track(Pattern before, List<Change> changes, int addColumn) {
    List<Integer> add = new ArrayList<>();
    for (Change c : changes) if (c instanceof Change.Add || c instanceof Change.AddX) add.add(addColumn);
    track(before, changes, add);
  }

  public void track(Pattern before, Placed placed) { track(before, placed.changes(), placed.addColumns()); }

  private void track(Pattern before, List<Change> changes, List<Integer> addColumns) {
    Map<Integer, TNote> now = new LinkedHashMap<>(); // touched notes after the edit; null = removed
    for (Change c : changes) {
      int nid = switch (c) {
        case Change.Remove r -> r.noteId();
        case Change.Move m -> m.noteId();
        case Change.SetKey s -> s.noteId();
        default -> -1;
      };
      TNote old = before.byId(nid);
      if (old == null) continue;
      TNote n = now.containsKey(nid) ? now.get(nid) : old;
      if (n != null && c instanceof Change.Move m) n = new TNote(n.id(), n.channel(), n.key(), m.start(), n.duration(), n.velocity());
      if (n != null && c instanceof Change.SetKey s) n = new TNote(n.id(), n.channel(), s.key(), n.start(), n.duration(), n.velocity());
      now.put(nid, c instanceof Change.Remove ? null : n);
    }
    for (int nid : now.keySet()) { TNote o = before.byId(nid); remove(o.key(), o.start(), o.channel()); }
    for (TNote n : now.values()) if (n != null) put(n.key(), n.start(), n.channel(), before.column(n.id()));
    int i = 0;
    for (Change c : changes) {
      if (c instanceof Change.Add a) { if (i < addColumns.size()) put(a.key(), a.start(), a.channel(), addColumns.get(i)); i++; }
      if (c instanceof Change.AddX a) { if (i < addColumns.size()) put(a.key(), a.start(), a.channel(), addColumns.get(i)); i++; }
    }
  }
}
