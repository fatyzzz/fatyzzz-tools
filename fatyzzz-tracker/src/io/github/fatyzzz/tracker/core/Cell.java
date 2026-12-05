package io.github.fatyzzz.tracker.core;

/** What one grid cell shows. key: 0..127 note, KEY_OFF, or KEY_EMPTY. velocity 0..127 or -1, delay 0..255 or -1.
 *  noteId: the note starting here; for OFF the note that ends here; -1 none. */
public record Cell(int key, int velocity, int delay, int noteId) {
  public static final int KEY_EMPTY = -1, KEY_OFF = -2;
  public static final Cell EMPTY = new Cell(KEY_EMPTY, -1, -1, -1);
}
