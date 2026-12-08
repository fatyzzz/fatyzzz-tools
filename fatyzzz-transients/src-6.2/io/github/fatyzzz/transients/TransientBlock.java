package io.github.fatyzzz.transients;

import bitwig.obf.GL1; // the events a Note Inspector shows; BBg() = audio events
import bitwig.obf.aqP; // the Note Inspector; 6.2: aMo.UIe() is aqP.xbZ(), returning zL (implements GL1)
import bitwig.obf.cOY; // a widget
import bml.inspector.BlockContext;
import bml.inspector.Blocks;
import bml.inspector.BuiltBlock;
import bml.inspector.Context;
import bml.inspector.InspectorProvider;
import bml.inspector.Rows;
import io.github.fatyzzz.transients.Options.P;

/**
 * The fatyzzz Transients block in the Inspector: the algorithm, the detector's parameters, a preview row and Detect.
 * Changing a parameter re-runs detection (from the decoded-audio cache) and shows the onset count in the preview row;
 * nothing is written to the project (no undo step) until Detect.
 * Inspector fields are whole numbers: Gain in whole dB, Sensitivity as tenths (64 = 6.4), Reduce as n of 500 (the share
 * of the strongest onsets kept, so "250 / 500" keeps the stronger half; the REAPER detector's own 1..500 scale).
 *
 * <p>Bitwig shows audio events in its Note Inspector panel (aMo): nested at the end of the arranger and launcher clip
 * Inspectors (aJf.Bqk -> aMZ.sCA -> aZy -> aMo for an EeN) and alone for events selected in the detail editor. So this
 * is a NOTE block, shown at the end of that panel only when it shows audio events; for notes it is hidden, with
 * Bitwig's frame around it (see {@link Hooks#blockBuilt}).
 */
public final class TransientBlock implements InspectorProvider {
    private static final String BLOCK_ID = "fatyzzz_transients";
    /** Our block's group, hidden for notes, until the hook hides Bitwig's frame around it. */
    static final ThreadLocal<cOY> HIDDEN = new ThreadLocal<>();

    @Override
    public void declare(Blocks blocks) {
        blocks.onBlockBuilt(TransientBlock::hideForNotes);
        blocks.block(BLOCK_ID, Transients.TITLE).in(Context.NOTE).bottom().content(TransientBlock::rows);
    }

    private static void hideForNotes(BuiltBlock b) {
        if (b.bitwigBlock() || !BLOCK_ID.equals(b.blockId())) return;
        if (!(b.panel() instanceof aqP panel) || !(b.widget() instanceof cOY group)) return;
        GL1 events = panel.xbZ();
        if (events != null && events.Ori()) return; // audio events
        group.w_(false);
        HIDDEN.set(group);
    }

    private static Object rows(BlockContext ctx) {
        Transients.clearStatus(); // the Inspector builds the block anew for a new selection
        Runnable preview = () -> Transients.preview(ctx.panel(), () -> Rows.refresh(ctx));
        Rows.onUserChange(ctx, preview); // parameter rows only: buttons don't fire it
        return Rows.column(
                Rows.choice(ctx, "Algorithm", Options.ALGORITHMS, Options::algorithm, Options::setAlgorithm).row(),
                Rows.choice(ctx, "Live", Options.LIVE, () -> Options.live() ? 1 : 0, Options::setLive).row(),
                field(ctx, P.LOW_CUT, 1, " Hz"), field(ctx, P.HIGH_CUT, 1, " Hz"), field(ctx, P.GAIN, 1, " dB"),
                field(ctx, P.THRESHOLD, 1, " dB"), field(ctx, P.SENSITIVITY, 10, ""), field(ctx, P.RETRIG, 1, " ms"),
                field(ctx, P.REDUCE, 1, " / 500"), field(ctx, P.OFFSET, 1, " ms"),
                Rows.text(ctx, "Preview", Transients::status),
                Rows.button(ctx, "Detect Transients", () -> Transients.detect(ctx.panel())),
                Rows.button(ctx, "Reset Parameters", () -> { Options.reset(); preview.run(); }));
    }

    private static Object field(BlockContext ctx, P p, int scale, String suffix) {
        int def = (int) Math.round(Options.defaultOf(p) * scale);
        return Rows.number(ctx, p.label.replaceAll(" \\(.*\\)", ""), (int) (p.min * scale), (int) (p.max * scale), def, suffix,
                false, () -> Math.round(Options.get(p) * scale), v -> Options.set(p, v / scale));
    }
}
