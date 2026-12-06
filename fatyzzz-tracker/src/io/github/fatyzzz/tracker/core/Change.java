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
  /** Bitwig's note repeat: count + 1 equal slices of the note (0 = off), velocity ramping by velEnd (-1..1) to the last. */
  record SetRepeat(int noteId, int count, double velEnd) implements Change {}
  /** Replaces a per-note expression lane: kind LANE_*, points at `times` (beats from the note start); empty = clear. */
  record SetLane(int noteId, int kind, java.util.List<Double> times, java.util.List<Double> values) implements Change {}
  int LANE_TRANSPOSE = 0, LANE_GAIN = 1, LANE_PAN = 2;
}
