package io.github.fatyzzz.quantize;

import bitwig.obf.Wsa; // the Quantize settings (Bitwig's quantize and its dialog read and set these)
import bitwig.obf.Vde; // a time-range item in a selection; bcT() = the events it covers
import bitwig.obf.ZSE; // a selection target that lists its selected objects: bJ_()
import bitwig.obf.bju; // a timeline editor widget (arranger, launcher, note editor): owns Q (quantize_again)
import bitwig.obf.Pb; // a clip's content event, what PianoRoll.clip reads; DrA = its note subclass, oFQ = audio
import bitwig.obf.eOj; // an arranger clip; qVz() = its content event (Pb)
import bml.notifications.Notifications;
import bml.pianoroll.Clip;
import bml.pianoroll.Edit;
import bml.pianoroll.Note;
import bml.pianoroll.NoteSelection;
import bml.pianoroll.PianoRoll;
import bml.pianoroll.Refused;
import io.github.fatyzzz.quantize.core.QuantizeCore;
import io.github.fatyzzz.quantize.core.QuantizeCore.In;
import io.github.fatyzzz.quantize.core.QuantizeCore.Out;
import io.github.fatyzzz.quantize.core.QuantizeCore.Params;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.UnaryOperator;

/** Plans and runs the quantize on notes: from Q, the actions and the Note Inspector block. */
final class Quantizer {
    private Quantizer() {}

    static final String TITLE = "fatyzzz Quantize";
    /** What Q does when the mod handles it but nothing changes. */
    private static final Runnable NOTHING = () -> {};

    /** These notes quantized, as one plan named label; null when nothing would change. */
    static Edit plan(List<Note> notes, Params p, String label) {
        List<In> in = new ArrayList<>(notes.size());
        for (Note n : notes) {
            in.add(new In(n.start(), n.end(), n.key(), n.channel(), n.clip() == null ? null : n.clip().bitwigClip()));
        }
        List<Out> out = QuantizeCore.quantize(in, p);
        Edit edit = PianoRoll.edit(label);
        boolean any = false;
        for (int i = 0; i < notes.size(); i++) {
            Note n = notes.get(i);
            Out o = out.get(i);
            QuantizeCore.Steps steps = QuantizeCore.steps(n.start(), n.end(), o.start(), o.end());
            if (!steps.move() && !steps.setEnd()) continue;
            any = true;
            if (steps.move()) edit.move(n, o.start()); // keeps the length, so a start-only change needs setEnd too
            if (steps.setEnd()) edit.setEnd(n, o.end());
        }
        return any ? edit : null;
    }

    /** The selected notes, each once (a note can be listed for each place it shows). */
    static List<Note> notes(Object selection) {
        List<Note> notes = new ArrayList<>(new LinkedHashSet<>(PianoRoll.selection(selection).notes()));
        if (notes.isEmpty()) throw new Refused("select some notes");
        return notes;
    }

    /** An action or the block: selection is a menu's selection, a Note Inspector panel, or null (shortcut, Commander). */
    static void run(Object selection, String label, UnaryOperator<Params> tweak) {
        try {
            Edit edit = plan(notes(selection), tweak.apply(Options.params(selection)), label);
            if (edit == null) throw new Refused("the notes are already on the grid");
            edit.apply();
        } catch (Refused r) {
            Notifications.toast(TITLE + ": " + r.getMessage());
        }
    }

    /**
     * Plans Q in a timeline editor without changing anything: what to run (a no-op when nothing would change), or null
     * to leave it to Bitwig: audio events, automation, mixed selections, clips without notes, or clips with the
     * setting off. The caller runs the result outside its fallback, so a failed apply never runs Bitwig's Q on top.
     */
    static Runnable onQ(bju editor) {
        NoteSelection selection;
        try {
            selection = PianoRoll.selection(editor);
        } catch (Refused notNotes) {
            selection = null;
        }
        if (selection != null && !selection.hasOtherItems()) {
            List<Note> notes = new ArrayList<>(new LinkedHashSet<>(selection.notes()));
            if (!notes.isEmpty()) {
                return applier(plan(notes, qParams(editor), "Quantize"));
            }
        }
        return Options.clipContents ? clipContents(editor) : null;
    }

    /**
     * Plans OK in Bitwig's Quantize... dialog with its values (s) and our rows: notes only, else null (Bitwig's own).
     * Values in 6.1.7 (Wsa, read the same way as Bitwig's fd.beI(IwY) and its quantize):
     * BBg() true = Grid Mode "Editor" (the editor's grid), false = Custom: Anf() rate (fC.beI() = 2..256) and Bqk()
     * type (fD.beI() = 1, 3, 5, 7 notes per group); scr() Start Amount and PJ3() End Amount (0..1); tWW() Humanize
     * (0..1, Bitwig moves by up to amount/48 beat); wLf() Shuffle (0..1, Bitwig puts every second step 2/3 * shuffle of
     * a step late, so our swing is shuffle * 4/3).
     */
    static Runnable onDialog(bju editor, Wsa s) {
        NoteSelection selection;
        try {
            selection = PianoRoll.selection(editor);
        } catch (Refused notNotes) {
            return null;
        }
        if (selection.hasOtherItems()) return null;
        List<Note> notes = new ArrayList<>(new LinkedHashSet<>(selection.notes()));
        if (notes.isEmpty()) return null;
        double step;
        if (s.BBg()) {
            step = PianoRoll.gridStep(editor);
            if (!(step > 0)) step = 0.25;
        } else {
            step = QuantizeCore.bitwigStep(s.Anf().beI(), s.Bqk().beI());
            if (Options.dialogDotted) step *= QuantizeCore.Feel.DOTTED.factor; // Custom only: the editor grid is as shown
        }
        Params p = new Params(step, s.scr().getDoubleValue(), s.wLf() * QuantizeCore.MAX_SWING,
                Options.window / 100.0, Options.mode(), Options.minLengthBeats(), Options.fixOverlaps,
                s.PJ3().getDoubleValue(), QuantizeCore.bitwigHumanize(s.tWW().getDoubleValue()), HUMANIZE_SEED);
        return applier(plan(notes, p, "Quantize"));
    }

    /** Fixed: the same notes get the same humanize; moved notes hash differently, so OK again varies them. */
    private static final long HUMANIZE_SEED = 0x5EEDL;

    private static Runnable applier(Edit edit) {
        return edit == null ? NOTHING : edit::apply;
    }

    /** The Q values; with the "Editor" grid and no editor grid to read, 1/16. */
    private static Params qParams(bju editor) {
        try {
            return Options.params(editor);
        } catch (Refused noGrid) {
            return Options.params(editor, 0.25);
        }
    }

    /**
     * Arranger clips selected: their notes, on a grid from each clip's content start (beat 0 of the clip's notes).
     * shortcut: the piano-roll framework exposes no clip position, content offset or visible region, so the grid is
     * not the project grid when a clip starts off-grid or has a content offset, and notes outside the visible region
     * are quantized too; upgrade once the framework (or a new obf name) gives clip start/offset/region.
     */
    private static Runnable skip(String why) {
        QuantizeHooks.LOG.log("Q on clips: " + why + ", left to Bitwig");
        return null;
    }

    private static Runnable clipContents(bju editor) {
        Object target = editor.unz().ogS(); // the editor's selection model -> its selection target
        if (!(target instanceof ZSE list)) return skip("selection target " + (target == null ? null : target.getClass().getName()));
        List<?> items = list.bJ_();
        if (items == null || items.isEmpty()) return skip("no selected items");
        // Like Bitwig's (Duo.yBC -> ZTC.Heb): a time-range item (Vde) stands for the clips it covers (bcT()), and each
        // clip gives all its notes. 6.1.7 lists a selected arranger clip as its event itself (DrA, a Pb).
        List<Object> events = new ArrayList<>();
        for (Object item : items) {
            if (item instanceof Vde range) range.bcT().forEach(events::add);
            else events.add(item instanceof eOj clip ? clip.qVz() : item);
        }
        List<Note> notes = new ArrayList<>();
        for (Object event : events) {
            if (!(event instanceof Pb)) return skip("items " + items.stream().map(i -> i.getClass().getName()).toList() + " target " + target.getClass().getName()); // anything but clips: Bitwig's own Q
            Clip c = PianoRoll.clip(event); // null for audio clips
            if (c != null) notes.addAll(c.notesBetween(-1e9, 1e9));
        }
        if (notes.isEmpty()) return null; // only audio or empty clips: Bitwig moves the clips
        return applier(plan(new ArrayList<>(new LinkedHashSet<>(notes)), qParams(editor), "Quantize Clip Contents"));
    }
}
