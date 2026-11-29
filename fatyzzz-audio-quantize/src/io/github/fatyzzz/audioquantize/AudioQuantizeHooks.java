package io.github.fatyzzz.audioquantize;

import bitwig.obf.Pws; // the editor selection Bitwig's split needs
import bitwig.obf.Tjg; // audio events in a clip; byf(Collection,Pws) = Quantize Audio (dialog OK and "again")
import bitwig.obf.bYA;
import bitwig.obf.dvw; // dialog buttons; dvw.beI = OK
import bitwig.obf.dwF; // a widget
import bitwig.obf.klW;
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import bml.api.This;
import com.bitwig.flt.widget.core.timeline.BDG; // the Quantize Audio... dialog (an RG2); JrT() builds its content (Nkr)
import com.bitwig.flt.widget.core.timeline.RG2; // the quantize dialogs' base; beI(int) = a button
import com.bitwig.flt.document.core.master.IKp;
import com.bitwig.flt.document.core.master.zFE; // beI(Collection,IKp,D,bYA,klW) = Bitwig's onset warp quantize
import java.util.Collection;

/**
 * Tjg.byf opens the "Quantize Audio" undo step, calls zFE.beI(...) and commits. Arranger clips reach the same method
 * (ZTC -> mGe, a Tjg subclass that doesn't override it). We replace only that call, so our warp markers land in
 * Bitwig's undo step. Planning fails or is off: Bitwig's call, exactly once. Writing fails: report only, since the
 * markers may be half written and Bitwig's quantize on top would double them.
 *
 * <p>The Quantize Audio... dialog (action quantize_audio: bju.Heb(dwF) -> BDG.beI(BD,GRp,dwF)) gets our rows under its
 * content (BDG.JrT, see AudioDialogRows). Its OK is RG2.beI(int) -> BDG.beI(GRp) -> GRp.doC() -> Duo.H() ->
 * uzY.byf(Collection,Pws) = Tjg.byf, so the quantize above reads the committed Options, with the dialog's Amount (the
 * zFE call's amount), Humanize, onset sensitivity and keep-markers (bYA) and grid (klW) as before.
 */
public final class AudioQuantizeHooks {
    private AudioQuantizeHooks() {}

    /** Own logger, not Options: the fallback must work even when Options fails to load. */
    private static final Bml.Mod LOG = Bml.mod("fatyzzz-audio-quantize");

    /** Slice mode splits events, which needs the Pws that Tjg.byf got; the REPLACE_CALL below only sees zFE's args. */
    static final ThreadLocal<Pws> SELECTION = new ThreadLocal<>();

    @Hook(id = "audio-quantize-selection", target = Tjg.class, method = "byf(Ljava/util/Collection;LPws;)V", at = At.ENTRY)
    public static void noteSelection(@Arg(1) Pws selection) {
        SELECTION.set(selection);
    }

    /** Tjg.byf may end without reaching zFE (no dialog OK, nothing to do): forget the selection at its (single) return. */
    @Hook(id = "audio-quantize-selection-end", target = Tjg.class, method = "byf(Ljava/util/Collection;LPws;)V",
            at = At.BEFORE_RETURN)
    public static void forgetSelection() {
        SELECTION.remove();
    }

    @Hook(id = "audio-quantize-run", target = Tjg.class, method = "byf(Ljava/util/Collection;LPws;)V",
            at = At.REPLACE_CALL, callOwner = zFE.class,
            call = "beI(Ljava/util/Collection;Lcom/bitwig/flt/document/core/master/IKp;DLbYA;LklW;)V", occurrence = 1)
    public static void quantize(Collection<?> sel, IKp items, double amount, bYA settings, klW grid) {
        Runnable apply = null;
        Pws selection = SELECTION.get();
        SELECTION.remove(); // only the Tjg.byf call that set it
        try {
            if (Options.enabled) apply = AudioQuantizer.plan(sel, items, amount, settings, grid, selection);
        } catch (Throwable t) {
            apply = null;
            try {
                LOG.log("Audio quantize planning failed; Bitwig's own runs instead", t);
                AudioQuantizer.toast("couldn't plan, Bitwig's quantize ran instead, see the log");
            } catch (Throwable ignored) {
                // logging must not skip the fallback
            }
        }
        if (apply == null) {
            try { LOG.log("Quantize Audio: Bitwig's own ran (" + sel.size() + " item(s), mod enabled " + Options.enabled + ")"); } catch (Throwable ignored) { /* fallback first */ }
            zFE.beI(sel, items, amount, settings, grid); // the original call, exactly once
            return;
        }
        try {
            apply.run();
        } catch (Throwable t) {
            try {
                LOG.log("Audio quantize failed while writing; Bitwig's not run (markers may be partly written)", t);
                AudioQuantizer.toast("failed, check the warp markers. Undo reverts it");
            } catch (Throwable ignored) {
                // nothing more to do
            }
        }
    }

    // ---- the Quantize Audio... dialog

    @Hook(id = "audio-quantize-dialog-rows", target = BDG.class, method = "JrT()LdwF;", at = At.WRAP_RETURN,
            allReturns = true)
    public static dwF rows(@Return dwF panel, @This BDG dialog) {
        try {
            if (!Options.enabled) return panel;
        } catch (Throwable t) {
            return panel;
        }
        return AudioDialogRows.around(panel, dialog);
    }

    /** BDG doesn't override RG2.beI(int); OK commits our rows before BDG.beI(GRp) reaches Tjg.byf. */
    @Hook(id = "audio-quantize-dialog-ok", target = RG2.class, method = "beI(I)V", at = At.ENTRY)
    public static void button(@This RG2 dialog, @Arg(0) int button) {
        try {
            if (button == dvw.beI.ordinal()) AudioDialogRows.commit(dialog); // our rows' values count (and are saved) on OK only
        } catch (Throwable t) {
            try {
                LOG.log("Quantize Audio dialog: couldn't save the rows", t);
            } catch (Throwable ignored) {
                // the quantize runs with the previous values
            }
        }
    }
}
