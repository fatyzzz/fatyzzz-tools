package io.github.fatyzzz.tools;

import bitwig.obf.TKQ;
import bitwig.obf.YLc;
import bml.pianoroll.Note;
import bml.pianoroll.internal.NoteEditors;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Makes the note editor selection exactly the given notes. The only Bitwig names in this mod (macOS 6.1.7,
 * translated by BML maps elsewhere): bml.pianoroll can add to a selection but not remove from it.
 * Not an Undo step, as Bitwig's own selection clicks aren't.
 */
final class SelectExactly {
    private SelectExactly() {}

    /** keep: notes read from PianoRoll.selection(bitwigSelection). */
    static void apply(Object bitwigSelection, Collection<Note> keep) {
        try {
            replace(bitwigSelection, keep);
        } catch (LinkageError | RuntimeException e) { // e.g. a Bitwig or framework version this wasn't translated for
            bml.api.Bml.mod(Options.MOD_ID).log("selecting failed", e);
            throw new bml.pianoroll.Refused("this Bitwig version can't change the selection");
        }
    }

    private static void replace(Object bitwigSelection, Collection<Note> keep) {
        Set<Object> events = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Note n : keep) events.add(n.bitwigNote());
        Map<YLc, List<Object>> byEditor = new IdentityHashMap<>();
        for (Object item : NoteEditors.items(bitwigSelection)) {
            if (!(item instanceof TKQ t) || t.ccv() == null) continue;
            List<Object> mine = byEditor.computeIfAbsent(t.ccv().XUO(), c -> new ArrayList<>());
            if (events.contains(t.BZt())) mine.add(item);
        }
        // The cast picks the replace-by-diff overload; beI(List) does something else.
        byEditor.forEach((commands, items) -> {
            commands.beI((Collection<?>) items);
            commands.iEE(true); // and show it, as bml.pianoroll does
        });
    }
}
