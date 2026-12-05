package io.github.fatyzzz.tracker.core;

/** Row timing without Bitwig. */
public final class FreeClock {
  private final double rowNanos, beatNanos;

  public FreeClock(double bpm, int lpb) { rowNanos = 60e9 / (bpm * lpb); beatNanos = 60e9 / bpm; }

  /** Length of a beat span in nanoseconds (for Audition.RowPlan / Voice timing). */
  public long beatNanos(double beats) { return Math.round(beats * beatNanos); }

  public long rowNanos() { return Math.round(rowNanos); }

  /** Absolute deadline of a row; computed from the unrounded row length so rounding never accumulates. */
  public long deadline(long t0Nanos, long row) { return t0Nanos + Math.round(row * rowNanos); }
}
