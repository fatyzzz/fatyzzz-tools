package io.github.fatyzzz.tracker.core;

/** Extra columns of a cell as hex 00..FF; -1 (draw "..") when there is no note or the value is the default.
 *  mute: 1 muted, -1 not. */
public record CellX(int pan, int timbre, int pressure, int chance, int mute) {
  public static final CellX EMPTY = new CellX(-1, -1, -1, -1, -1);
}
