package io.github.fatyzzz.tools;

import bml.notifications.Notifications;
import bml.pianoroll.Clip;
import bml.pianoroll.Edit;
import bml.pianoroll.KeySignature;
import bml.pianoroll.Note;
import bml.pianoroll.PianoRoll;
import bml.pianoroll.Refused;
import io.github.fatyzzz.tools.core.ChordGrouper;
import io.github.fatyzzz.tools.core.ChordRoles;
import io.github.fatyzzz.tools.core.Diatonic;
import io.github.fatyzzz.tools.core.NoteIn;
import io.github.fatyzzz.tools.core.Role;
import io.github.fatyzzz.tools.core.VoiceLeader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** The mod's operations on a note editor selection (a menu's selection, a Note Inspector panel, or null). */
final class Ops {
    private Ops() {}

    static final String TITLE = "fatyzzz Chords";

    enum Stack {
        TRIAD("Triad", new int[] {2, 4}, new int[] {3, 7}, new int[] {4, 7}),
        SEVENTH("Seventh Chord", new int[] {2, 4, 6}, new int[] {3, 7, 10}, new int[] {4, 7, 10}),
        NINTH("Ninth Chord", new int[] {2, 4, 6, 8}, new int[] {3, 7, 10, 14}, new int[] {4, 7, 10, 14});

        final String label;
        final int[] degrees, minor, major;

        Stack(String label, int[] degrees, int[] minor, int[] major) {
            this.label = label;
            this.degrees = degrees;
            this.minor = minor;
            this.major = major;
        }
    }

    /** Runs op, telling the user why when it can't. */
    static void run(String what, Runnable op) {
        try {
            op.run();
        } catch (Refused r) {
            Notifications.toast(TITLE + ": " + what + ": " + r.getMessage());
        }
    }

    // ---- Add chord: every selected note becomes a root -------------------------------------------------------

    static void addChord(Object sel, Stack stack) {
        List<Note> roots = notes(sel);
        Edit edit = PianoRoll.edit("Add " + stack.label);
        List<Note> planned = new ArrayList<>(); // roots whose copies this plan adds, to not add a key twice over one range
        List<Integer> plannedKeys = new ArrayList<>();
        for (Note root : roots) {
            int[] keys = Diatonic.stack(root.key(), scale(root), stack.degrees,
                    Options.minorWithoutKey() ? stack.minor : stack.major);
            for (int key : keys) {
                // A copy cuts any note it lands on: skip keys already sounding there, which also makes pressing twice harmless.
                if (occupied(root, key) || plannedOver(planned, plannedKeys, root, key)) continue;
                Note copy = edit.copy(root, key, root.start(), root.end()); // keeps velocity and expressions
                edit.selectLike(copy, root); // the whole chord stays selected for the next edit
                planned.add(root);
                plannedKeys.add(key);
            }
        }
        if (planned.isEmpty()) throw new Refused("the chord tones are already there");
        edit.apply();
    }

    /** Absolute pitch classes of the key at the note, or null without a key signature. */
    private static int[] scale(Note note) {
        if (note.clip() == null) return null;
        KeySignature key;
        try {
            key = note.clip().keySignatureAt(note.start());
        } catch (Refused noKey) {
            return null;
        }
        List<Integer> pcs = new ArrayList<>();
        for (int i = 0; i < 12; i++) if (key.inScale(i)) pcs.add((key.root() + i) % 12);
        if (pcs.size() < 3 || pcs.size() == 12) return null; // a chromatic "key" would stack seconds
        return pcs.stream().mapToInt(Integer::intValue).sorted().toArray();
    }

    private static boolean occupied(Note at, int key) {
        if (at.clip() == null) return false;
        for (Note n : at.clip().notesBetween(at.start(), at.end())) {
            if (n.key() == key && n.channel() == at.channel()) return true;
        }
        return false;
    }

    private static boolean plannedOver(List<Note> roots, List<Integer> keys, Note at, int key) {
        for (int i = 0; i < roots.size(); i++) {
            Note r = roots.get(i);
            if (keys.get(i) == key && sameLane(r, at) && r.start() < at.end() && at.start() < r.end()) return true;
        }
        return false;
    }

    private static boolean sameLane(Note a, Note b) {
        return a.channel() == b.channel() && Objects.equals(a.clip(), b.clip());
    }

    // ---- Select a chord tone in every selected chord ---------------------------------------------------------

    static void select(Object sel, Role role) {
        List<List<Note>> chords = chords(notes(sel));
        List<Note> keep = new ArrayList<>();
        for (List<Note> chord : chords) {
            if (chord.size() < 2) continue; // a lone note isn't a chord
            int[] keys = chord.stream().mapToInt(Note::key).toArray();
            for (int i : ChordRoles.pick(keys, role, Options.selectDoublings())) keep.add(chord.get(i));
        }
        if (keep.isEmpty()) throw new Refused("no chord in the selection has a " + roleName(role));
        SelectExactly.apply(sel, keep);
    }

    static String roleName(Role role) {
        return switch (role) {
            case ROOT -> "root";
            case THIRD -> "third";
            case FIFTH -> "fifth";
            case SEVENTH -> "seventh";
            case BASS -> "bass note";
            case TOP -> "top note";
        };
    }

    // ---- Voice leading -----------------------------------------------------------------------------------------

    static void voiceLead(Object sel, VoiceLeader.Pin pin) {
        // Each clip and channel is its own progression.
        Map<List<Object>, List<List<Note>>> lanes = new LinkedHashMap<>();
        for (List<Note> chord : chords(notes(sel))) lanes.computeIfAbsent(lane(chord.get(0)), k -> new ArrayList<>()).add(chord);
        if (lanes.values().stream().noneMatch(p -> p.stream().filter(c -> c.size() > 1).count() >= 2)) {
            throw new Refused("select at least 2 chords");
        }

        List<Note> moved = new ArrayList<>();
        List<Integer> to = new ArrayList<>();
        for (List<List<Note>> chords : lanes.values()) {
            int[][] in = new int[chords.size()][];
            for (int i = 0; i < in.length; i++) in[i] = chords.get(i).stream().mapToInt(Note::key).toArray();
            int[][] out = VoiceLeader.solve(in, pin);
            for (int i = 0; i < in.length; i++) {
                List<Note> chord = chords.get(i);
                // Up from the top, then down from the bottom: within a chord no note lands on one that hasn't moved yet.
                for (int v = chord.size() - 1; v >= 0; v--) if (out[i][v] > in[i][v]) { moved.add(chord.get(v)); to.add(out[i][v]); }
                for (int v = 0; v < chord.size(); v++) if (out[i][v] < in[i][v]) { moved.add(chord.get(v)); to.add(out[i][v]); }
            }
        }
        if (moved.isEmpty()) throw new Refused("the voicing is already smooth");

        // Each move cuts what it lands on; refuse rather than cut a selected note of an overlapping chord.
        Map<Note, Integer> now = new HashMap<>();
        for (Note n : moved) now.put(n, n.key());
        for (int i = 0; i < moved.size(); i++) {
            Note n = moved.get(i);
            for (Map.Entry<Note, Integer> other : now.entrySet()) {
                Note o = other.getKey();
                if (o != n && other.getValue() == (int) to.get(i) && sameLane(o, n) && o.start() < n.end() && n.start() < o.end()) {
                    throw new Refused("chords overlap in time; make them shorter than the next chord's start");
                }
            }
            now.put(n, to.get(i));
        }

        Edit edit = PianoRoll.edit(pin == VoiceLeader.Pin.TOP ? "Voice Leading, Keep Top Note"
                : pin == VoiceLeader.Pin.BASS ? "Voice Leading, Keep Bass" : "Voice Leading");
        for (int i = 0; i < moved.size(); i++) edit.setKey(moved.get(i), to.get(i));
        edit.apply();
    }

    // ---- Shared -----------------------------------------------------------------------------------------------

    static List<Note> notes(Object sel) {
        List<Note> notes = new ArrayList<>(new LinkedHashSet<>(PianoRoll.selection(sel).notes())); // a note can be listed twice
        if (notes.isEmpty()) throw new Refused("select some notes");
        return notes;
    }

    /** Selected notes as chords: per clip and channel, by start within the tolerance; each sorted low to high. */
    static List<List<Note>> chords(List<Note> notes) {
        List<NoteIn> in = new ArrayList<>();
        for (int i = 0; i < notes.size(); i++) {
            Note n = notes.get(i);
            in.add(new NoteIn(i, n.key(), n.start(), n.end(), lane(n)));
        }
        List<List<Note>> out = new ArrayList<>();
        for (List<NoteIn> group : ChordGrouper.group(in, Options.toleranceBeats())) {
            out.add(group.stream().map(g -> notes.get(g.index())).filter(Objects::nonNull).toList());
        }
        return out;
    }

    private static List<Object> lane(Note n) {
        return Arrays.asList(n.clip(), n.channel()); // clip may be null
    }
}
