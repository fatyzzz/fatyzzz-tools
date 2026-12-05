package io.github.fatyzzz.tracker.core;

/** One clip note, clip-local beats. id = opaque handle from glue (index into its snapshot). velocity 0..1. */
public record TNote(int id, int channel, int key, double start, double duration, double velocity) {
  public double end() { return start + duration; }
}
