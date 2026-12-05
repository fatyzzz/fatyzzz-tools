package io.github.fatyzzz.tracker.core;

import java.util.List;

/** Clipboard of whole cells for block ops; unlike Clipboard it keeps channel and extras. All lists are row-major and
 *  parallel to cells (duration 0, channel 0, TNoteX.DEFAULT for non-note cells). */
public record Block(int rows, int cols, List<Cell> cells, List<Double> durationsInRows, List<Integer> channels, List<TNoteX> extras) {}
