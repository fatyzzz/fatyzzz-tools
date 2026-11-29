package io.github.fatyzzz.tools;

import bitwig.obf.EeN; // the events a Note Inspector shows; BBg() = audio events
import bitwig.obf.aMZ; // an Inspector panel, with Bitwig's block builder
import bitwig.obf.aMo; // the Note Inspector
import bitwig.obf.dwF; // a widget
import bml.api.At;
import bml.api.Hook;
import bml.api.Return;
import bml.inspector.BuiltBlock;
import bml.inspector.Blocks;
import bml.inspector.Context;
import bml.inspector.InspectorProvider;
import bml.inspector.Rows;
import bml.pianoroll.PianoRoll;
import io.github.fatyzzz.tools.core.Role;
import io.github.fatyzzz.tools.core.VoiceLeader.Pin;

/** The fatyzzz Chords block in the Note Inspector: pick, then press. Choices last until Bitwig closes. */
public final class ChordBlock implements InspectorProvider {
    private static final String[] STACKS = {"Triad", "7th", "9th"};
    private static final String[] ROLES = {"Root", "3rd", "5th", "7th", "Bass", "Top"};
    private static final String[] PINS = {"Free", "Keep Top", "Keep Bass"};

    private static int stack, role, pin;

    private static final String BLOCK_ID = "fatyzzz_chords";

    @Override
    public void declare(Blocks blocks) {
        blocks.onBlockBuilt(ChordBlock::hideForAudio);
        blocks.block(BLOCK_ID, "fatyzzz Chords").in(Context.NOTE).content(ctx -> Rows.column(
                Rows.choice(ctx, "Chord", STACKS, () -> stack, v -> stack = v).row(),
                Rows.button(ctx, "Add on Each Note", () -> later("Add " + Ops.Stack.values()[stack].label,
                        () -> Ops.addChord(ctx.panel(), Ops.Stack.values()[stack]))),
                Rows.choice(ctx, "Tone", ROLES, () -> role, v -> role = v).row(),
                Rows.button(ctx, "Select in Each Chord", () -> later("Select",
                        () -> Ops.select(ctx.panel(), Role.values()[role]))),
                Rows.choice(ctx, "Voices", PINS, () -> pin, v -> pin = v).row(),
                Rows.button(ctx, "Smooth Voice Leading", () -> later("Voice Leading",
                        () -> Ops.voiceLead(ctx.panel(), Pin.values()[pin])))));
    }

    /** Edits wait until Bitwig has finished handling the click. */
    private static void later(String what, Runnable op) {
        PianoRoll.later(() -> Ops.run(what, op));
    }

    // Bitwig's Note Inspector (aMo) also shows audio events, nested in the clip Inspectors; the block is notes only.
    // The listener hides the block's group (header and body) as it is built; the hook then hides Bitwig's frame
    // around it (aMZ.beI wraps the group in a doV after filling it), so no gap is left either.
    private static final ThreadLocal<dwF> HIDDEN = new ThreadLocal<>();

    private static void hideForAudio(BuiltBlock b) {
        if (b.bitwigBlock() || !BLOCK_ID.equals(b.blockId())) return;
        if (!(b.panel() instanceof aMo panel) || !(b.widget() instanceof dwF group)) return;
        EeN events = panel.UIe();
        if (events == null || !events.BBg()) return; // notes
        group.t_(false);
        HIDDEN.set(group);
    }

    @Hook(id = "hide-block-for-audio", target = aMZ.class, method = "beI(LJW;Ljava/util/function/Consumer;LdwF;)LdwF;",
            at = At.WRAP_RETURN)
    public static dwF blockBuilt(@Return dwF block) {
        try {
            dwF hidden = HIDDEN.get();
            if (hidden != null && block != null && block.jm_().contains(hidden)) {
                HIDDEN.remove();
                block.t_(false);
            }
        } catch (Throwable t) {
            HIDDEN.remove(); // the block stays, its group hidden
        }
        return block;
    }
}
