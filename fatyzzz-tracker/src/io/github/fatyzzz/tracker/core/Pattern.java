package io.github.fatyzzz.tracker.core;

import java.util.*;

/** Immutable grid view built from notes (ARCHITECTURE.md "Mapping rules"). */
public final class Pattern {
  /** In rows: half a delay step. Starts and ends closer than this to a row line count as on it, which absorbs MIDI tick
   *  rounding and float positions without moving a typed Dly FF. */
  static final double EPS = 0.5 / 256;

  private final int rows, cols;
  private final double rowBeats, clipBeats;
  private final Cell[][] cells;   // [row][col]
  private final TNote[][] starts; // note starting in the cell, or null
  private final Map<Integer, Integer> colOf = new HashMap<>();
  private final Map<Integer, TNote> byId = new HashMap<>();
  private final Map<Integer, TNoteX> extras = new HashMap<>();
  private final Map<Integer, List<TNote>> subs = new HashMap<>(); // row*cols+col -> later notes of the cell
  static final int MAX_HINT = 64; // a stray hint must not create a huge grid

  private Pattern(int rows, int cols, double rowBeats, double clipBeats) {
    this.rows = rows; this.cols = cols; this.rowBeats = rowBeats;
    this.clipBeats = clipBeats > 0 && clipBeats < rows * rowBeats ? clipBeats : rows * rowBeats;
    cells = new Cell[rows][cols];
    starts = new TNote[rows][cols];
    for (Cell[] r : cells) Arrays.fill(r, Cell.EMPTY);
  }

  static int rowOf(double start, double rowBeats) { return (int) Math.floor(start / rowBeats + EPS); }

  /** rows = ceil(clipLength/rowBeats). Notes starting outside [0, rows) are not shown. */
  public static Pattern build(List<TNote> notes, double rowBeats, int rows) { return build(notes, rowBeats, rows, null, null); }

  public static Pattern build(List<TNote> notes, double rowBeats, int rows, ColumnHints hints) { return build(notes, rowBeats, rows, hints, null); }

  public static Pattern build(List<TNote> notes, double rowBeats, int rows, ColumnHints hints, Map<Integer, TNoteX> extras) {
    return build(notes, rowBeats, rows, hints, extras, 0);
  }

  /** Hinted notes go to their hinted column when it is free at their start, everything else is placed greedily. A
   *  hinted note joins the cell of a note that started on the same row and has ended (sub-row note: Fx R/A copies).
   *  extras: per-note extra columns by note id. Both may be null. clipBeats: clip length, "until the end" lengths stop
   *  there; <= 0 = the grid length. */
  public static Pattern build(List<TNote> notes, double rowBeats, int rows, ColumnHints hints, Map<Integer, TNoteX> extras, double clipBeats) {
    rows = Math.max(rows, 0);
    List<TNote> sorted = new ArrayList<>();
    Map<TNote, Integer> hint = new IdentityHashMap<>();
    for (TNote n : notes) {
      int r = rowOf(n.start(), rowBeats);
      if (r < 0 || r >= rows) continue;
      sorted.add(n);
      int h = hints == null ? -1 : hints.get(n.key(), n.start(), n.channel());
      hint.put(n, h >= MAX_HINT ? -1 : h);
    }
    // on a row hinted notes come first, so an unhinted note never takes a column another note asked for
    // hinted notes of a row go by start, so the first note of a cell comes before its sub-row notes
    sorted.sort(Comparator.comparingInt((TNote n) -> rowOf(n.start(), rowBeats)).thenComparingInt(n -> hint.get(n) >= 0 ? 0 : 1)
        .thenComparingDouble(n -> hint.get(n) >= 0 ? n.start() : 0).thenComparingInt(TNote::key).thenComparingInt(TNote::id));
    // greedy: first column with no note on this row whose last note has ended by this start
    List<TNote> last = new ArrayList<>();
    int[] col = new int[sorted.size()];
    for (int i = 0; i < col.length; i++) {
      TNote n = sorted.get(i);
      int row = rowOf(n.start(), rowBeats), c = hint.get(n);
      TNote l = c >= 0 && c < last.size() ? last.get(c) : null;
      boolean sub = l != null && rowOf(l.start(), rowBeats) == row && l.end() <= n.start() + EPS * rowBeats;
      if (!sub && (c < 0 || !free(last, c, row, n, rowBeats))) for (c = 0; c < last.size(); c++) if (free(last, c, row, n, rowBeats)) break;
      while (last.size() <= c) last.add(null);
      last.set(c, n);
      col[i] = c;
    }
    Pattern p = new Pattern(rows, Math.max(1, last.size()) + 1, rowBeats, clipBeats);
    for (int i = 0; i < col.length; i++) {
      TNote n = sorted.get(i);
      int row = rowOf(n.start(), rowBeats);
      p.colOf.put(n.id(), col[i]);
      if (p.starts[row][col[i]] != null) p.subs.computeIfAbsent(row * p.cols + col[i], k -> new ArrayList<>()).add(n);
      else {
        int delay = (int) Math.round((n.start() - row * rowBeats) / rowBeats * 256);
        p.cells[row][col[i]] = new Cell(n.key(), clamp((int) Math.round(n.velocity() * 127), 0, 127), clamp(delay, 0, 255), n.id());
        p.starts[row][col[i]] = n;
      }
      p.byId.put(n.id(), n);
      if (extras != null && extras.get(n.id()) != null) p.extras.put(n.id(), extras.get(n.id()));
    }
    for (int i = 0; i < col.length; i++) { // OFF where a note ends on a row boundary and nothing starts
      TNote n = sorted.get(i);
      double e = n.end() / rowBeats;
      int r = (int) Math.round(e);
      boolean toEnd = n.end() > p.end() - EPS * rowBeats; // lasts until the clip end: nothing to show
      if (Math.abs(e - r) < EPS && r > rowOf(n.start(), rowBeats) && r < rows && !toEnd && p.cells[r][col[i]] == Cell.EMPTY)
        p.cells[r][col[i]] = new Cell(Cell.KEY_OFF, -1, -1, n.id());
    }
    return p;
  }

  private static boolean free(List<TNote> last, int c, int row, TNote n, double rowBeats) {
    TNote l = c < last.size() ? last.get(c) : null;
    return l == null || rowOf(l.start(), rowBeats) != row && l.end() <= n.start() + EPS * rowBeats;
  }

  static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

  public int rows() { return rows; }
  public int columns() { return cols; }
  public double rowBeats() { return rowBeats; }
  /** Clip length in beats the grid was built with (the grid length when none was given). */
  public double clipBeats() { return clipBeats; }
  public double rowStart(int row) { return row * rowBeats; }

  /** Out-of-range cells are EMPTY. */
  public Cell cell(int row, int col) { return inGrid(row, col) ? cells[row][col] : Cell.EMPTY; }

  /** Notes whose start row is in [from, from+count), ordered by row then column. */
  public List<TNote> notesInRows(int fromRow, int count) { return notesInRows(fromRow, count, -1); }

  public List<TNote> notesInRows(int fromRow, int count, int col) {
    List<TNote> out = new ArrayList<>();
    for (int r = Math.max(fromRow, 0); r < Math.min((long) fromRow + count, rows); r++)
      for (int c = 0; c < cols; c++)
        if (col < 0 || c == col) out.addAll(notesAt(r, c));
    return out;
  }

  /** Every note of the cell in start order: the one it shows, then its sub-row notes. Empty for no note. */
  public List<TNote> notesAt(int row, int col) {
    TNote n = note(row, col);
    if (n == null) return List.of();
    List<TNote> more = subs.get(row * cols + col);
    if (more == null) return List.of(n);
    List<TNote> out = new ArrayList<>(List.of(n));
    out.addAll(more);
    return out;
  }

  public int column(int noteId) { return colOf.getOrDefault(noteId, -1); }

  public int nextNoteRow(int row, int col) {
    for (int r = Math.max(row + 1, 0); r < rows; r++) if (cell(r, col) != Cell.EMPTY) return r;
    return -1;
  }

  /** Extra columns of the note starting in the cell: hex 00..FF, -1 for "no note" or a default value. */
  public CellX cellX(int row, int col) {
    TNote n = note(row, col);
    if (n == null) return CellX.EMPTY;
    TNoteX x = extra(n.id());
    return new CellX(x.pan() == 0 ? -1 : TNoteX.hexFromBipolar(x.pan()), x.timbre() == 0 ? -1 : TNoteX.hexFromBipolar(x.timbre()),
        x.pressure() == 0 ? -1 : TNoteX.hexFromUnit(x.pressure()), x.chance() == 1 ? -1 : TNoteX.hexFromUnit(x.chance()), x.mute() ? 1 : -1);
  }

  public TNoteX extra(int noteId) { return extras.getOrDefault(noteId, TNoteX.DEFAULT); }

  /** Note starting in the cell, or null. */
  public TNote noteAt(int row, int col) { return note(row, col); }

  // --- package-private helpers for Edits ---

  TNote byId(int noteId) { return byId.get(noteId); }

  boolean inGrid(int row, int col) { return row >= 0 && row < rows && col >= 0 && col < cols; }
  double length() { return rows * rowBeats; }
  /** Where "until the end" stops: the clip end. */
  double end() { return clipBeats; }
  TNote note(int row, int col) { return inGrid(row, col) ? starts[row][col] : null; }

  /** Last note in col that started on an earlier row. */
  TNote before(int row, int col) {
    if (col < 0 || col >= cols) return null;
    for (int r = Math.min(row, rows) - 1; r >= 0; r--)
      if (starts[r][col] != null) { List<TNote> cell = notesAt(r, col); return cell.get(cell.size() - 1); }
    return null;
  }

  /** Note in col that started on an earlier row and still sounds at this row's start. */
  TNote sounding(int row, int col) {
    TNote n = before(row, col);
    return n != null && n.end() > (row + EPS) * rowBeats ? n : null;
  }

  /** Start of the next note in col below row, or the clip end. */
  double nextNoteStart(int row, int col) {
    for (int r = Math.max(row + 1, 0); r < rows; r++) if (note(r, col) != null) return note(r, col).start();
    return end() > rowStart(row) + EPS * rowBeats ? end() : Math.min(length(), rowStart(row + 1)); // past the clip end: one row
  }

  /** The cell at the note's end row, in its column, is its OFF. */
  boolean hasOff(TNote n) {
    Cell c = cell((int) Math.round(n.end() / rowBeats), column(n.id()));
    return c.key() == Cell.KEY_OFF && c.noteId() == n.id();
  }
}
