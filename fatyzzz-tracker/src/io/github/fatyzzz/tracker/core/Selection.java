package io.github.fatyzzz.tracker.core;

/** Normalized block: rows r0..r1, and in reading order from (c0,sub0) to (c1,sub1). Column c covers sub-columns
 *  (c==c0 ? sub0 : 0) .. (c==c1 ? sub1 : 7). Any two corners may be passed to the constructor. */
public record Selection(int r0, int c0, int sub0, int r1, int c1, int sub1) {
  public static final int SUB_NOTE = 0, SUB_VEL = 1, SUB_DELAY = 2, SUB_PAN = 3, SUB_TIMBRE = 4, SUB_PRESSURE = 5, SUB_CHANCE = 6, SUB_MUTE = 7, SUBS = 8;

  public Selection {
    r0 = Math.max(r0, 0); r1 = Math.max(r1, 0); c0 = Math.max(c0, 0); c1 = Math.max(c1, 0);
    sub0 = Pattern.clamp(sub0, 0, SUBS - 1); sub1 = Pattern.clamp(sub1, 0, SUBS - 1);
    if (r0 > r1) { int t = r0; r0 = r1; r1 = t; }
    if (c0 > c1 || c0 == c1 && sub0 > sub1) { int t = c0; c0 = c1; c1 = t; t = sub0; sub0 = sub1; sub1 = t; }
  }

  public static Selection cell(int row, int col) { return cells(row, col, row, col); }
  public static Selection cells(int r0, int c0, int r1, int c1) {
    return new Selection(r0, Math.min(c0, c1), 0, r1, Math.max(c0, c1), SUBS - 1);
  }
  /** Shift+arrows: the glue keeps the anchor, moves the cursor and calls span. */
  public static Selection span(Cursor anchor, Cursor cursor) {
    return new Selection(anchor.row(), anchor.col(), anchor.sub(), cursor.row(), cursor.col(), cursor.sub());
  }
  public static Selection column(Pattern p, int col) { return cells(0, col, p.rows() - 1, col); }
  public static Selection all(Pattern p) { return cells(0, 0, p.rows() - 1, p.columns() - 1); }

  /** Clamped to the grid; a column cut off on the right ends with its last sub-column. */
  public Selection clip(Pattern p) {
    int lastRow = Math.max(p.rows() - 1, 0), lastCol = p.columns() - 1;
    return new Selection(Math.min(r0, lastRow), Math.min(c0, lastCol), c0 > lastCol ? 0 : sub0,
        Math.min(r1, lastRow), Math.min(c1, lastCol), c1 > lastCol ? SUBS - 1 : sub1);
  }

  public int rows() { return r1 - r0 + 1; }
  public int cols() { return c1 - c0 + 1; }

  public boolean has(int col, int sub) {
    return col >= c0 && col <= c1 && sub >= (col == c0 ? sub0 : 0) && sub <= (col == c1 ? sub1 : SUBS - 1);
  }
  public boolean contains(int row, int col, int sub) { return row >= r0 && row <= r1 && has(col, sub); }
}
