package io.github.fatyzzz.tools;

import bml.actions.ActionContext;
import bml.actions.ActionProvider;
import bml.actions.Actions;
import bml.actions.Menu;
import bml.actions.Submenu;
import io.github.fatyzzz.tools.core.Role;
import io.github.fatyzzz.tools.core.VoiceLeader.Pin;
import java.util.function.Consumer;

/**
 * Right-click on notes > Chords > Add / Select / Voice Leading. Every action also has a shortcut slot and
 * shows in the Commander, where it works on the note editor that has notes selected.
 */
public final class ChordActions implements ActionProvider {
    private static final Menu[] NOTE_MENUS = {
        Menu.selection("arranger_clip_instrument_note"), Menu.selection("launcher_clip_instrument_note"),
        Menu.selection("arranger_instrument_note"), Menu.selection("launcher_instrument_note"),
    };
    private static final String P = "fatyzzz_chords_";

    @Override
    public void declare(Actions a) {
        a.category(P + "add", "fatyzzz Chords: Add");
        a.category(P + "select", "fatyzzz Chords: Select");
        a.category(P + "voicing", "fatyzzz Chords: Voice Leading");

        Submenu root = a.submenu("fatyzzz_chords", "Chords").in(NOTE_MENUS);

        Submenu add = root.submenu("add", "Add Chord on Each Note");
        for (Ops.Stack s : Ops.Stack.values()) {
            add.action(P + "add_" + s.name().toLowerCase(), "Add Diatonic " + s.label)
                    .menuLabel(s.label).category(P + "add")
                    .onRun(on("Add " + s.label, sel -> Ops.addChord(sel, s)));
        }

        Submenu select = root.submenu("select", "Select in Each Chord");
        for (Role r : Role.values()) {
            StringBuilder b = new StringBuilder();
            for (String w : Ops.roleName(r).split(" ")) b.append(b.isEmpty() ? "" : " ").append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
            String cap = b.toString();
            select.action(P + "select_" + r.name().toLowerCase(), "Select Chord " + cap + "s")
                    .menuLabel(cap).category(P + "select")
                    .onRun(on("Select " + cap + "s", sel -> Ops.select(sel, r)));
        }

        Submenu voice = root.submenu("voicing", "Voice Leading");
        voice.action(P + "voice_lead", "Smooth Voice Leading").menuLabel("Smooth").category(P + "voicing")
                .onRun(on("Voice Leading", sel -> Ops.voiceLead(sel, Pin.NONE)));
        voice.action(P + "voice_lead_keep_top", "Smooth Voice Leading, Keep Top Note").menuLabel("Smooth, Keep Top Note")
                .category(P + "voicing").onRun(on("Voice Leading", sel -> Ops.voiceLead(sel, Pin.TOP)));
        voice.action(P + "voice_lead_keep_bass", "Smooth Voice Leading, Keep Bass").menuLabel("Smooth, Keep Bass")
                .category(P + "voicing").onRun(on("Voice Leading", sel -> Ops.voiceLead(sel, Pin.BASS)));
    }

    /** From a menu: its selection. From a shortcut or the Commander: null, the editor that has notes selected. */
    private static Consumer<ActionContext> on(String what, Consumer<Object> op) {
        return ctx -> Ops.run(what, () -> op.accept(ctx.selection()));
    }
}
