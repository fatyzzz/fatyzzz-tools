package io.github.fatyzzz.quantize;

import bitwig.obf.EeN; // the events a Note Inspector shows; BBg() = audio events
import bitwig.obf.aMo; // the Note Inspector
import bitwig.obf.dwF; // a widget
import bml.inspector.BuiltBlock;
import bml.inspector.BlockContext;
import bml.inspector.Blocks;
import bml.inspector.Context;
import bml.inspector.InspectorProvider;
import bml.inspector.Rows;
import bml.notifications.Notifications;
import bml.pianoroll.Edit;
import bml.pianoroll.Listening;
import bml.pianoroll.Note;
import bml.pianoroll.PianoRoll;
import bml.pianoroll.Preview;
import bml.pianoroll.Refused;
import bml.pianoroll.Stripes;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * The fatyzzz Quantize block in the Note Inspector: the settings Q uses, a live preview while they change (as Velocity
 * Ramp does), and Apply. Selecting other notes, any edit, Undo and Redo end the preview.
 */
public final class QuantizeBlock implements InspectorProvider {
    private static final String LABEL = "Quantize";
    private static final String[] OFF_ON = {"Off", "On"};

    private static final List<WeakReference<BlockContext>> built = new ArrayList<>();
    private static final Stripes STRIPES = new Stripes();
    private static Set<Object> shownOn = Set.of();
    private static Preview preview;
    private static Edit previewed;
    private static Listening selectionWatch;
    private static Listening changeWatch;
    private static boolean previewPosted;
    private static String saidWhileShowing;

    private static Edit plan(Object panel) {
        Edit edit = Quantizer.plan(Quantizer.notes(panel), Options.params(panel), LABEL);
        if (edit == null) throw new Refused("the notes are already on the grid");
        return edit;
    }

    private static final String BLOCK_ID = "fatyzzz_quantize";

    @Override
    public void declare(Blocks blocks) {
        blocks.onBlockBuilt(QuantizeBlock::hideForAudio);
        blocks.block(BLOCK_ID, "fatyzzz Quantize").in(Context.NOTE).content(ctx -> {
            built.removeIf(b -> b.get() == null);
            built.add(new WeakReference<>(ctx));
            Object rows = Rows.column(
                    Rows.choice(ctx, "Grid", Options.GRIDS, () -> Options.grid, Options::setGrid).row(),
                    Rows.choice(ctx, "Type", Options.FEELS, () -> Options.feel, Options::setFeel).row(),
                    Rows.number(ctx, "Strength", 0, 100, 100, " %", false, () -> Options.strength, Options::setStrength),
                    Rows.number(ctx, "Swing", 0, 100, 0, " %", false, () -> Options.swing, Options::setSwing),
                    Rows.number(ctx, "Catch", 0, 100, 100, " %", false, () -> Options.window, Options::setWindow),
                    Rows.choice(ctx, "Mode", Options.MODES, () -> Options.mode, Options::setMode).row(),
                    Rows.choice(ctx, "Fix Overlaps", OFF_ON, () -> Options.fixOverlaps ? 1 : 0,
                            v -> Options.setFixOverlaps(v == 1)).row(),
                    Rows.button(ctx, "Apply", () -> apply(ctx), () -> !selected(ctx.panel()).isEmpty()));
            Rows.onUserChange(ctx, () -> userChanged(ctx));
            return rows;
        });
    }

    // The preview, as ramp-velocity's RampVelocityUi does it.

    private static void userChanged(BlockContext ctx) {
        refreshOthers(ctx); // the same values show in every built block
        if (selectionWatch == null) {
            shownOn = selected(ctx.panel());
            selectionWatch = PianoRoll.onSelectionChange(s -> {
                if (!identities(s.notes()).equals(shownOn)) endAll();
            });
            changeWatch = PianoRoll.onChange(QuantizeBlock::endAll);
        }
        if (!previewPosted) { // dragging a value: the latest wins
            previewPosted = true;
            PianoRoll.later(() -> {
                previewPosted = false;
                showPreview(ctx);
            });
        }
    }

    private static void showPreview(BlockContext ctx) {
        endPreview();
        try {
            Edit edit = plan(ctx.panel());
            Preview shown = edit.preview(true, true, false);
            preview = shown;
            previewed = edit;
            shown.onEnded(() -> endedElsewhere(shown));
            STRIPES.show(shown.drawn());
            saidWhileShowing = null;
        } catch (Refused e) {
            if (!e.getMessage().equals(saidWhileShowing)) {
                saidWhileShowing = e.getMessage();
                Notifications.toast(Quantizer.TITLE + ": " + e.getMessage());
            }
        } catch (RuntimeException e) {
            Options.MOD.log("Quantize preview failed", e);
        }
    }

    private static void apply(BlockContext ctx) {
        Edit shown = preview != null && preview.isShown() && !previewPosted ? previewed : null;
        endAll();
        // Edits wait until Bitwig has finished handling the click.
        PianoRoll.later(() -> {
            try {
                if (shown != null) shown.apply();
                else Quantizer.run(ctx.panel(), LABEL, p -> p);
            } catch (RuntimeException e) {
                Options.MOD.log("Quantize failed", e);
            }
            refreshOthers(null);
        });
    }

    private static void endedElsewhere(Preview shown) {
        if (preview != shown) return;
        STRIPES.clear();
        preview = null;
        PianoRoll.later(QuantizeBlock::endAll);
    }

    private static void endAll() {
        endPreview();
        if (selectionWatch != null) {
            selectionWatch.stop();
            changeWatch.stop();
            selectionWatch = null;
            changeWatch = null;
        }
        shownOn = Set.of();
        saidWhileShowing = null;
    }

    private static void endPreview() {
        STRIPES.clear();
        previewed = null;
        if (preview != null) {
            Preview ending = preview;
            preview = null;
            ending.end();
        }
    }

    private static void refreshOthers(BlockContext except) {
        built.removeIf(b -> b.get() == null);
        for (WeakReference<BlockContext> b : built) {
            BlockContext c = b.get();
            if (c != null && c != except) Rows.refresh(c);
        }
    }

    private static Set<Object> selected(Object panel) {
        try {
            return identities(PianoRoll.selection(panel).notes());
        } catch (Refused e) {
            return Set.of();
        }
    }

    private static Set<Object> identities(List<Note> notes) {
        Set<Object> set = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Note n : notes) set.add(n.bitwigNote());
        return set;
    }

    // Bitwig's Note Inspector (aMo) also shows audio events, nested in the clip Inspectors; the block is notes only.
    // The listener hides the block's group (header and body) as it is built; QuantizeHooks.blockBuilt then hides
    // Bitwig's frame around it (aMZ.beI wraps the group in a doV after filling it), so no gap is left either.
    static final ThreadLocal<dwF> HIDDEN = new ThreadLocal<>();

    private static void hideForAudio(BuiltBlock b) {
        if (b.bitwigBlock() || !BLOCK_ID.equals(b.blockId())) return;
        if (!(b.panel() instanceof aMo panel) || !(b.widget() instanceof dwF group)) return;
        EeN events = panel.UIe();
        if (events == null || !events.BBg()) return; // notes
        group.t_(false);
        HIDDEN.set(group);
    }
}
