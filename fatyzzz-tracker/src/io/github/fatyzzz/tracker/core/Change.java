package io.github.fatyzzz.tracker.core;

/** Edit result the glue applies to Bitwig in list order, as one undo step. */
public sealed interface Change {
  record Add(int channel, int key, double start, double duration, double velocity) implements Change {}
  record Remove(int noteId) implements Change {}
  record SetEnd(int noteId, double end) implements Change {}
  record SetKey(int noteId, int key) implements Change {}
  record SetVelocity(int noteId, double velocity) implements Change {}
  /** Keeps duration. */
  record Move(int noteId, double start) implements Change {}
  /** Add with non-default extra columns. */
  record AddX(int channel, int key, double start, double duration, double velocity, TNoteX x) implements Change {}
  record SetPan(int noteId, double pan) implements Change {}
  record SetTimbre(int noteId, double timbre) implements Change {}
  record SetPressure(int noteId, double pressure) implements Change {}
  record SetChance(int noteId, double chance) implements Change {}
  record SetMute(int noteId, boolean mute) implements Change {}
}
