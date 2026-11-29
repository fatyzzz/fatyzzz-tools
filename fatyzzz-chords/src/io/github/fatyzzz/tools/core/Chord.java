package io.github.fatyzzz.tools.core;

/** Recognised chord: offsets are semitones above the root, -1 when absent. */
public record Chord(int rootPc, String name, int third, int fifth, int seventh) {}
