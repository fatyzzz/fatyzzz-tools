package io.github.fatyzzz.tools.core;

/** Immutable input note; {@code lane} identifies clip+channel (compared with equals). */
public record NoteIn(int index, int key, double start, double end, Object lane) {}
