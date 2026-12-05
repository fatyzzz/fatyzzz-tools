package io.github.fatyzzz.tracker.core;

import java.util.List;

/** Edit result that also says where new notes belong: addColumns has one entry per Add/AddX in changes order
 *  (-1 = no preference). */
public record Placed(List<Change> changes, List<Integer> addColumns) {
  /** Column of the first added note, -1 if nothing was placed. */
  public int column() { return addColumns.isEmpty() ? -1 : addColumns.get(0); }
}
