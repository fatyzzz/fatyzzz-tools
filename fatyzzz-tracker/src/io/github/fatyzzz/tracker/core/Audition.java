package io.github.fatyzzz.tracker.core;

import java.util.*;

/** Step-audition planning. */
public final class Audition {
  private Audition() {}

  /** Notes to sound for a step press on `row` (count = rows auditioned, normally 1). colOrAll = -1 all columns. */
  public static List<TNote> plan(Pattern p, int row, int count, int colOrAll) { return p.notesInRows(row, count, colOrAll); }

  /** Cursor after a step press: row+step wrapped into [0,rows) when wrap, else clamped to [0, rows-1]. */
  public static int advance(Pattern p, int row, int step, boolean wrap) {
    if (p.rows() <= 0) return 0;
    return wrap ? Math.floorMod(row + step, p.rows()) : Pattern.clamp(row + step, 0, p.rows() - 1);
  }

  // --- v2 ---

  /** NOTE = as written in the clip; UNTIL_NEXT = tracker style, until the next note/OFF in the column or the clip end. */
  public enum Length { NOTE, ONE_ROW, FIXED_ROWS, UNTIL_NEXT }
  /** What happens to sounding voices on stop / next step: CHOKE cuts them, RING lets them play out. */
  public enum Release { CHOKE, RING }
  /** delayBeats = note start - row start. */
  public record Voice(TNote note, int col, double delayBeats, double lengthBeats) {}
  /** offsetBeats = start of this row relative to the first planned row. */
  public record RowPlan(int row, double offsetBeats, List<Voice> voices) {}

  /** true = silent. A non-empty solo set wins: only solo columns sound. Sets may be null. */
  public static boolean[] muteMask(int columns, Set<Integer> muted, Set<Integer> solo) {
    boolean[] m = new boolean[Math.max(columns, 0)];
    for (int c = 0; c < m.length; c++) m[c] = solo != null && !solo.isEmpty() ? !solo.contains(c) : muted != null && muted.contains(c);
    return m;
  }

  /** plan() minus muted columns (null mask = none, columns past the array are audible) and notes with the mute flag. */
  public static List<TNote> plan(Pattern p, int row, int count, int colOrAll, boolean[] mutedColumns) {
    List<TNote> out = new ArrayList<>();
    for (TNote n : p.notesInRows(row, count, colOrAll)) {
      int c = p.column(n.id());
      if (!(mutedColumns != null && c < mutedColumns.length && mutedColumns[c]) && !p.extra(n.id()).mute()) out.add(n);
    }
    return out;
  }

  /** Audition length of a note in beats, at least 1/256 row. */
  public static double length(Pattern p, TNote n, Length mode, int fixedRows) {
    double len = switch (mode) {
      case NOTE -> n.duration();
      case ONE_ROW -> p.rowBeats();
      case FIXED_ROWS -> Math.max(1, fixedRows) * p.rowBeats();
      case UNTIL_NEXT -> {
        int col = p.column(n.id()), next = col < 0 ? -1 : p.nextNoteRow(Pattern.rowOf(n.start(), p.rowBeats()), col);
        if (col < 0) yield n.duration();
        List<TNote> cell = p.notesAt(Pattern.rowOf(n.start(), p.rowBeats()), col);
        if (cell.get(cell.size() - 1) != n) yield n.duration(); // a retrigger copy stops where the next copy starts
        yield (next < 0 ? p.nextNoteStart(Pattern.rowOf(n.start(), p.rowBeats()), col) : p.note(next, col) != null ? p.note(next, col).start() : p.rowStart(next)) - n.start();
      }
    };
    return Math.max(len, p.rowBeats() / 256);
  }

  /** One entry per row from fromRow to the last row (voices may be empty), for playing to the end of the pattern. */
  public static List<RowPlan> planToEnd(Pattern p, int fromRow, boolean[] mutedColumns, Length mode, int fixedRows) {
    List<RowPlan> out = new ArrayList<>();
    fromRow = Math.max(fromRow, 0);
    for (int r = fromRow; r < p.rows(); r++) {
      List<Voice> voices = new ArrayList<>();
      for (TNote n : plan(p, r, 1, -1, mutedColumns))
        voices.add(new Voice(n, p.column(n.id()), n.start() - p.rowStart(r), length(p, n, mode, fixedRows)));
      out.add(new RowPlan(r, p.rowStart(r) - p.rowStart(fromRow), voices));
    }
    return out;
  }

  /** When a voice started at onBeats gets its note-off if the audition stops / steps on at stopBeats. */
  public static double noteOffBeats(double onBeats, double lengthBeats, double stopBeats, Release policy) {
    return policy == Release.CHOKE ? Math.min(onBeats + lengthBeats, stopBeats) : onBeats + lengthBeats;
  }

  public static int advanceToNextNote(Pattern p, int row, int col) { return advanceToNextNote(p, row, col, 1, true); }

  /** Row of the next note/OFF below in the column; without one, the normal step. */
  public static int advanceToNextNote(Pattern p, int row, int col, int step, boolean wrap) {
    int next = p.nextNoteRow(row, col);
    return next >= 0 ? next : advance(p, row, step, wrap);
  }
}
