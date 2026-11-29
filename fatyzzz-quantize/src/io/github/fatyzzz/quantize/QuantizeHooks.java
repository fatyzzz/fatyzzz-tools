package io.github.fatyzzz.quantize;

import bitwig.obf.GRp; // a timeline editor's selection model; wRK() = Bitwig's quantize with the last settings
import bitwig.obf.Muq; // the selection model behind GRp; wRK() = assert, then yBC() = Bitwig's quantize
import bitwig.obf.aMZ; // an Inspector panel, with Bitwig's block builder
import bitwig.obf.bju; // a timeline editor widget; yy() = Q (quantize_again), wGt(dwF) opens Quantize... (Alt+Q)
import bitwig.obf.dvw; // dialog buttons; dvw.beI = OK
import bitwig.obf.dwF; // a widget
import bitwig.obf.TKQ; // an event item in a selection; BZt() = its event
import bitwig.obf.poA; // an audio event
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import bml.api.This;
import bml.notifications.Notifications;
import com.bitwig.flt.widget.core.timeline.RG2; // the Quantize... dialog
import com.bitwig.flt.widget.core.timeline.oIf; // its panel for notes (Start + End Amount)
import java.lang.ref.WeakReference;

/**
 * Takes over Bitwig's Quantize (Q, and the "Quantize" menu entry, which run the same handler). bju.yy() is just
 * {@code this.unz().wRK()}: the ENTRY hook notes the editor, the REPLACE_CALL hook runs our quantize instead of
 * wRK() when the selection is notes (or arranger clips, see Options), and Bitwig's own wRK() otherwise or when
 * planning fails. A failure while applying is only reported: the edit may be partly done, so Bitwig's Q on top would
 * quantize twice.
 *
 * The Quantize... dialog (Alt+Q, action quantize) gets our rows and our quantize (6.1.7). RG2.JrT() builds the dialog's panel: oIf when the
 * selection's kind says it has note ends (GRp.VsA().gNZ(): true for notes, m2w.PJ3()), WCT (one Amount) otherwise; we
 * add our rows under oIf only. OK is RG2.beI(int) with dvw.beI's ordinal: it calls this.beI(GRp) = GRp.wRK() (which
 * global-groove replaces on its own tabs, so we never hook RG2.beI(GRp) or RG2.BBg(dwF)), and wRK() is Muq's final
 * method that calls yBC(). We flag OK on entry, clear it on return, and in Muq.wRK() run ours instead of yBC() while
 * the flag is up and the selection is notes; Bitwig's yBC() exactly once otherwise or when planning fails. A failure
 * while applying is only reported (the edit may be partly done). Q's own fallback also reaches Muq.wRK(), but without
 * the flag, so it stays Bitwig's. Ours only runs when the selection being quantized is both the dialog's (RG2.ie())
 * and the opening editor's (bju.unz(); wGt(dwF) passes it to RG2.beI(IwY, GRp, dwF)), else Bitwig's yBC().
 */
public final class QuantizeHooks {
    private QuantizeHooks() {}

    private static final ThreadLocal<bju> EDITOR = new ThreadLocal<>();
    /** Own logger, not Options.MOD: the fallback must work even when Options fails to load. */
    static final Bml.Mod LOG = Bml.mod("fatyzzz-quantize");

    @Hook(id = "quantize-again-editor", target = bju.class, method = "yy()V", at = At.ENTRY)
    public static void editor(@This bju editor) {
        EDITOR.set(editor);
        OK.remove(); // a flag left by an OK that threw must not turn Q's fallback into a dialog quantize
    }

    @Hook(id = "quantize-again-run", target = bju.class, method = "yy()V", at = At.REPLACE_CALL,
            callOwner = GRp.class, call = "wRK", occurrence = 1)
    public static void quantize(GRp selection) {
        bju editor = EDITOR.get();
        EDITOR.remove();
        Runnable apply = null;
        try {
            if (editor != null && Options.replaceQ) apply = Quantizer.onQ(editor);
        } catch (Throwable t) {
            apply = null;
            try {
                LOG.log("Quantize failed; Bitwig's own Quantize runs instead", t);
            } catch (Throwable ignored) {
                // logging must not skip the fallback
            }
        }
        if (apply == null) {
            LOG.log("Q: Bitwig's own Quantize ran (editor " + (editor != null) + ", replace Q " + Options.replaceQ + ")");
            selection.wRK(); // the original call, exactly once
            return;
        }
        try {
            apply.run();
            LOG.log("Q: fatyzzz Quantize ran");
        } catch (Throwable t) {
            try {
                LOG.log("Quantize failed while applying; Bitwig's Quantize not run (the edit may be partly done)", t);
                Notifications.toast(Quantizer.TITLE + ": quantize failed, check the notes. Undo reverts it");
            } catch (Throwable ignored) {
                // nothing more to do
            }
        }
    }

    // ---- the Quantize... dialog

    /** The editor that opened the dialog last (the dialog has no getter for it). */
    private static volatile WeakReference<bju> dialogEditor = new WeakReference<>(null);
    /** Set from OK until RG2.beI(int) returns: the open dialog. */
    private static final ThreadLocal<RG2> OK = new ThreadLocal<>();
    /**
     * Set from OK in Quantize Audio... (BDG) until RG2.beI(int) returns. global-groove replaces RG2.beI(int)'s call to
     * beI(GRp) with GRp.wRK() on its Quantize tab, so BDG's OK runs the plain quantize instead of the audio one
     * (BDG.beI(GRp) is just selection.doC()). Seeing that plain call while this is set, we run doC() as BDG would.
     */
    private static final ThreadLocal<RG2> AUDIO_OK = new ThreadLocal<>();

    @Hook(id = "quantize-dialog-editor", target = bju.class, method = "wGt(LdwF;)V", at = At.ENTRY)
    public static void opening(@This bju e) {
        dialogEditor = new WeakReference<>(e);
        OK.remove(); // see editor()
        AUDIO_OK.remove();
    }

    @Hook(id = "quantize-dialog-rows", target = RG2.class, method = "JrT()LdwF;", at = At.WRAP_RETURN, allReturns = true)
    public static dwF rows(@Return dwF panel, @This RG2 dialog) {
        try {
            if (dialog.getClass() != RG2.class || !(panel instanceof oIf) || !Options.replaceDialog) return panel; // WCT: not notes
            if (hasAudio(dialog.ie())) return panel; // oIf also for audio events (Tjg.PJ3()); audio keeps the stock dialog
        } catch (Throwable t) {
            return panel;
        }
        return DialogRows.around(panel, dialog);
    }

    /** Some selected item is an audio event (TKQ.BZt() a poA); those keep the stock dialog (moving whole events). */
    static boolean hasAudio(GRp selection) {
        if (!(selection instanceof Muq m)) return false;
        for (Object item : m.MgQ()) if (item instanceof TKQ t && t.BZt() instanceof poA) return true;
        return false;
    }

    @Hook(id = "quantize-dialog-ok", target = RG2.class, method = "beI(I)V", at = At.ENTRY)
    public static void button(@This RG2 dialog, @Arg(0) int button) {
        try {
            // subclasses (adZ/BDG = Quantize Audio...) are not ours
            if (button == dvw.beI.ordinal() && dialog instanceof com.bitwig.flt.widget.core.timeline.BDG) AUDIO_OK.set(dialog);
            if (button == dvw.beI.ordinal() && dialog.getClass() == RG2.class) {
                OK.set(dialog);
                DialogRows.commit(dialog); // our rows' values count (and are saved) on OK only
            }
        } catch (Throwable t) {
            try {
                LOG.log("Quantize dialog: OK hook failed", t);
            } catch (Throwable ignored) {
                // without the flag Bitwig's quantize runs
            }
        }
    }

    @Hook(id = "quantize-dialog-ok-end", target = RG2.class, method = "beI(I)V", at = At.BEFORE_RETURN)
    public static void buttonDone() {
        OK.remove();
        AUDIO_OK.remove();
    }

    @Hook(id = "quantize-dialog-run", target = Muq.class, method = "wRK()V", at = At.REPLACE_CALL,
            callOwner = Muq.class, call = "yBC", occurrence = 1)
    public static void dialogQuantize(Muq selection) {
        RG2 audio = AUDIO_OK.get();
        AUDIO_OK.remove();
        if (audio != null && audio.ie() == selection) {
            LOG.log("Quantize Audio dialog: OK reached the plain quantize (global-groove's OK hook); running the audio quantize instead");
            selection.doC(); // what BDG.beI(GRp) does
            return;
        }
        RG2 dialog = OK.get();
        OK.remove(); // once per OK
        if (dialog == null) {
            selection.yBC();
            return;
        }
        Runnable apply = null;
        try {
            bju e = dialogEditor.get();
            if (e != null && Options.replaceDialog) {
                if (e.unz() == selection && dialog.ie() == selection) {
                    apply = Quantizer.onDialog(e, dialog.vlg());
                } else {
                    LOG.log("Quantize dialog: the selection is not the opening editor's; Bitwig's own Quantize runs");
                }
            }
        } catch (Throwable t) {
            apply = null;
            try {
                LOG.log("Quantize dialog failed; Bitwig's own Quantize runs instead", t);
            } catch (Throwable ignored) {
                // logging must not skip the fallback
            }
        }
        if (apply == null) {
            LOG.log("Quantize dialog: Bitwig's own Quantize ran (replace dialog " + Options.replaceDialog + ")");
            selection.yBC(); // the original call, exactly once
            return;
        }
        try {
            apply.run();
            LOG.log("Quantize dialog: fatyzzz Quantize ran");
        } catch (Throwable t) {
            try {
                LOG.log("Quantize dialog failed while applying; Bitwig's Quantize not run (the edit may be partly done)", t);
                Notifications.toast(Quantizer.TITLE + ": quantize failed, check the notes. Undo reverts it");
            } catch (Throwable ignored) {
                // nothing more to do
            }
        }
    }

    /** Hides the frame of a fatyzzz Quantize block QuantizeBlock hid for audio events (see QuantizeBlock.HIDDEN). */
    @Hook(id = "hide-block-for-audio", target = aMZ.class, method = "beI(LJW;Ljava/util/function/Consumer;LdwF;)LdwF;",
            at = At.WRAP_RETURN)
    public static dwF blockBuilt(@Return dwF block) {
        try {
            dwF hidden = QuantizeBlock.HIDDEN.get();
            if (hidden != null && block != null && block.jm_().contains(hidden)) {
                QuantizeBlock.HIDDEN.remove();
                block.t_(false);
            }
        } catch (Throwable t) {
            QuantizeBlock.HIDDEN.remove(); // the block stays, its group hidden
        }
        return block;
    }
}
