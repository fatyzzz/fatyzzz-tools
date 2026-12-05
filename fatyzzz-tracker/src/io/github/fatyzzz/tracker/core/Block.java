package io.github.fatyzzz.tracker.core;

import java.util.Collections;
import java.util.List;

/** Clipboard of whole cells for block ops; unlike Clipboard it keeps channel and extras. All lists are row-major and
 *  parallel to cells (duration 0, channel 0, TNoteX.DEFAULT, no subs for non-note cells). subs: the later notes of a
 *  cell with sub-row (retrigger) notes. */
public record Block(int rows, int cols, List<Cell> cells, List<Double> durationsInRows, List<Integer> channels, List<TNoteX> extras, List<List<Sub>> subs) {
  /** A later note of a cell: start and duration in rows, start from the cell's row start. velocity 0..1. */
  public record Sub(int channel, int key, double startInRows, double durationInRows, double velocity, TNoteX x) {}

  /** No sub-row notes. */
  public Block(int rows, int cols, List<Cell> cells, List<Double> durationsInRows, List<Integer> channels, List<TNoteX> extras) {
    this(rows, cols, cells, durationsInRows, channels, extras, Collections.nCopies(cells.size(), List.of()));
  }
}
