package io.github.fatyzzz.tracker.core;

import java.util.*;

/** Pattern chain: ordered clip refs, each played `repeat` times. Immutable. */
public record Song(List<Entry> entries) {
  public record Entry(String clipId, int rows, int repeat) {
    public Entry { rows = Math.max(rows, 0); repeat = Math.max(repeat, 1); }
  }
  /** repeat = 0-based pass through the entry. */
  public record Pos(int entry, int repeat, int row) {}

  public Song { entries = List.copyOf(entries); }

  private boolean valid(int i) { return i >= 0 && i < entries.size(); }

  public long totalRows() {
    long n = 0;
    for (Entry e : entries) n += (long) e.rows() * e.repeat();
    return n;
  }

  /** null if globalRow is outside [0, totalRows). */
  public Pos locate(long globalRow) {
    if (globalRow < 0) return null;
    for (int i = 0; i < entries.size(); i++) {
      Entry e = entries.get(i);
      long span = (long) e.rows() * e.repeat();
      if (globalRow < span) return new Pos(i, (int) (globalRow / e.rows()), (int) (globalRow % e.rows()));
      globalRow -= span;
    }
    return null;
  }

  /** -1 if the position does not exist. */
  public long globalRow(int entry, int repeat, int row) {
    if (!valid(entry) || repeat < 0 || repeat >= entries.get(entry).repeat() || row < 0 || row >= entries.get(entry).rows()) return -1;
    long n = 0;
    for (Entry e : entries.subList(0, entry)) n += (long) e.rows() * e.repeat();
    return n + (long) repeat * entries.get(entry).rows() + row;
  }

  /** -1 past the end when !loop, or when the song is empty. */
  public int next(int entry, boolean loop) {
    if (entries.isEmpty()) return -1;
    return entry + 1 >= entries.size() ? (loop ? 0 : -1) : Math.max(entry + 1, 0);
  }

  public int prev(int entry, boolean loop) {
    if (entries.isEmpty()) return -1;
    return entry - 1 < 0 ? (loop ? entries.size() - 1 : -1) : Math.min(entry - 1, entries.size() - 1);
  }

  /** Row 0 of the next repeat of this entry, or of the next entry with rows (0-row entries are skipped); null at the
   *  end when !loop, and null when no entry has rows. */
  public Pos nextPass(Pos pos, boolean loop) {
    if (!valid(pos.entry())) return null;
    Entry cur = entries.get(pos.entry());
    if (cur.rows() > 0 && pos.repeat() + 1 < cur.repeat()) return new Pos(pos.entry(), pos.repeat() + 1, 0);
    int n = pos.entry();
    for (int i = 0; i < entries.size(); i++) { // at most one lap
      n = next(n, loop);
      if (n < 0) return null;
      if (entries.get(n).rows() > 0) return new Pos(n, 0, 0);
    }
    return null;
  }

  public Song insert(int index, Entry e) {
    List<Entry> l = new ArrayList<>(entries);
    l.add(Pattern.clamp(index, 0, l.size()), e);
    return new Song(l);
  }

  public Song remove(int index) {
    if (!valid(index)) return this;
    List<Entry> l = new ArrayList<>(entries);
    l.remove(index);
    return new Song(l);
  }

  public Song withRepeat(int index, int repeat) {
    if (!valid(index)) return this;
    List<Entry> l = new ArrayList<>(entries);
    l.set(index, new Entry(l.get(index).clipId(), l.get(index).rows(), repeat));
    return new Song(l);
  }
}
