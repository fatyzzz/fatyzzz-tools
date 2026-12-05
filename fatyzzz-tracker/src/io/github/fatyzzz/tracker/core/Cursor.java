package io.github.fatyzzz.tracker.core;

/** Edit cursor: row, note column, sub-column (Selection.SUB_*). */
public record Cursor(int row, int col, int sub) {
  /** dSub walks sub-columns across note columns; everything is clamped to the grid. */
  public Cursor move(Pattern p, int dRow, int dSub) {
    int lin = Pattern.clamp(col * Selection.SUBS + sub + dSub, 0, p.columns() * Selection.SUBS - 1);
    return new Cursor(Pattern.clamp(row + dRow, 0, Math.max(p.rows() - 1, 0)), lin / Selection.SUBS, lin % Selection.SUBS);
  }

  public Cursor moveColumn(Pattern p, int dCol) { return new Cursor(row, Pattern.clamp(col + dCol, 0, p.columns() - 1), sub); }
}
