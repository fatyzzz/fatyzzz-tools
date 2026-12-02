package io.github.fatyzzz.slice.core;

import java.util.regex.Pattern;

/**
 * Stretch mode for new audio: which type of sound a file is, read off the same features and rules Tail Auto uses
 * (Tail.pick), so the two never disagree. Only types the classifier tells apart on the corpus get their own setting
 * (corpus check): vocals and pads sound like synth lines to it, top loops like full drum loops, and its bass
 * share (Tail's Ping-pong rule) finds bass loops with 48% precision, so bass stays with the melodic loops. No Bitwig types.
 *
 * <ul>
 *   <li>STEMS: what Stems.reason calls a stem (stem separation output, a stems or construction-kit folder, a stem name
 *       or same-length siblings, the grouping fatyzzz-trim and fatyzzz-tempo use); told before any decode;
 *   <li>SONGS: any other file Stems.LOOP_MAX_S (60 s) or longer that isn't named a loop: a full mix, an acapella. Not
 *       from 30 s: the corpus has breaks and basslines of 30 to 45 s not named loops; those go by their audio;
 *   <li>DRUM_LOOPS: Tail's DRUM_LOOP (clear hits or a noisy groove) unless the hits are played notes
 *       (Features.pitched: a plucked bass or stab loop keeps the drum loop tail but is stretched like a line);
 *   <li>MELODIC_LOOPS: any other loop: bass and 808 lines, synths, pads, chords, guitars, vocals;
 *   <li>MELODIC_LOOPS also: a short loop (Features.shortLoop: a 1 or 2 bar vocal phrase Tail doesn't call a loop);
 *   <li>ONESHOTS: anything Tail doesn't call a loop: single hits, FX, chops, an 808 note.
 * </ul>
 */
public final class Stretch {
    private Stretch() {}

    public static final int UNKNOWN = -1, SONGS = 0, STEMS = 1, DRUM_LOOPS = 2, MELODIC_LOOPS = 3, ONESHOTS = 4;
    public static final String[] TYPES = {"Songs", "Stems", "Drum loops", "Melodic loops & vocals", "One-shots"};

    /** The settings' choices: Bitwig's own (leave the event alone), then Bitwig's modes as j2X orders them, then
     * F-Beats (fatyzzz-engine; Slice is used instead while that mod isn't playing it, see FBeats). */
    public static final String[] MODES = {"Bitwig default", "RAW", "Repitch", "Slice", "Stretch", "Stretch HD", "Elastique", "Elastique Pro", "Elastique Eco", "F-Beats"};
    public static final int BITWIG = 0, RAW = 1, REPITCH = 2, SLICE = 3, STRETCH = 4, STRETCH_HD = 5, ELASTIQUE = 6, ELASTIQUE_PRO = 7, ELASTIQUE_ECO = 8, FBEATS = 9;
    /** Default mode per type, in TYPES order. */
    public static final int[] DEFAULTS = {ELASTIQUE_PRO, ELASTIQUE_PRO, FBEATS, ELASTIQUE_PRO, RAW};

    private static final Pattern LOOP = Pattern.compile("(?i)(?<![a-z])loops?(?![a-z])");

    /** STEMS or SONGS when the name, folder or length tells (no decode needed), else UNKNOWN: its audio decides. */
    public static int byName(String path, double seconds, String stem) {
        if (stem != null) return STEMS;
        if (seconds < Stems.LOOP_MAX_S || path == null) return UNKNOWN;
        String name = path.replace('\\', '/');
        return LOOP.matcher(name.substring(name.lastIndexOf('/') + 1)).find() ? UNKNOWN : SONGS;
    }

    /** The type from the audio's Tail features; UNKNOWN for a silent or too short file (null). */
    public static int type(Tail.Features f) {
        if (f == null) return UNKNOWN;
        if (f.shortLoop()) return MELODIC_LOOPS;
        if (!f.loop()) return ONESHOTS;
        return f.drumLoop() && !f.pitched() ? DRUM_LOOPS : MELODIC_LOOPS;
    }
}
