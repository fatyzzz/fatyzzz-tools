package io.github.fatyzzz.slice;

import bitwig.obf.Fyy; // grain size: sCA large (with Ping-pong: the Beats+ marker of fatyzzz-engine)
import bitwig.obf.Nr3; // an audio event's content: xDy() slice tail, Gef(kOT) set it (what the Inspector's Tail menu calls), Gef(Fyy) grain size
import bitwig.obf.drf; // EO().asyncExec: Bitwig's UI thread
import bitwig.obf.ffm; // the sample file being inserted: beI() its path, sCA() its loaded sample
import bitwig.obf.kOT; // slice tail: beI none, Gef grain, sCA pingpong (Bitwig's default for new content)
import bitwig.obf.poA; // an audio event
import com.bitwig.base.io.Lpf; // a path: beI() the file, MgQ() the entry inside it ("" for a plain file)
import com.bitwig.flt.document.core.iface.bMt;
import com.bitwig.ramona.core.dEy;
import io.github.fatyzzz.slice.core.Tail;
import java.io.File;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Tail for new audio (hooked in SliceHooks.created). poA.beI(ffm, j2X, double, boolean) is the one place Bitwig makes an audio event from a file
 * (import, browser/Finder drag; fatyzzz-trim hooks it too, BML applies both). Recording, copy/paste, duplicating and
 * loading a project don't call it, so existing events are never touched. The tail lives on the event's content
 * (kVX field, saved with the project) whatever the stretch mode, and the engine reads it only in Slice mode, so it is
 * set right here and applies once the user switches to Slice. The event isn't in the document yet, so the write is
 * part of the import's undo step.
 *
 * <p>Auto waits up to WAIT_MS for the decode and the classification, both on SliceAudio's background thread (the UI
 * thread only reads the result). If it takes longer, the pick is written when it's done, on the
 * UI thread, in its own small undo step, and only if the event still exists and its tail is still what it was at
 * import (the user didn't choose one meanwhile).
 *
 * <p>The file is taken from the factory's ffm argument: the event's sample ref (file_item_references#0) only
 * resolves after BRd adds the event to the document, so ev.GKF().tWW() is null here (live log, 6.1.7).
 */
final class NewTail {
    private NewTail() {}

    static final long WAIT_MS = 200;
    private static final kOT[] KOT = {kOT.beI, kOT.Gef, kOT.sCA, kOT.sCA}; // indexed by Tail.NONE / GRAIN / PINGPONG / BEATS_PLUS

    /** Writes a tail; Beats+ also sets grain size Large (the engine mod's marker, written directly: separate mods). */
    private static void set(Nr3 c, int t) {
        if (t == Tail.BEATS_PLUS) c.Gef(Fyy.sCA);
        c.Gef(KOT[t]);
    }

    /** Import thread (UI), right after Bitwig made the event (SliceHooks.created). */
    static void apply(poA a, ffm src) throws Exception {
        Nr3 c = a.p1J();
        if (c == null) return;
        Lpf p = src == null ? null : src.beI();
        String inner = p == null ? null : p.MgQ();
        File f = p != null && (inner == null || inner.isEmpty()) ? p.beI() : null;
        if (Options.newTail != Options.TAIL_AUTO) {
            int t = Options.fixedTail(Options.newTail);
            set(c, t);
            if (Options.debugLog) SliceHooks.LOG.log("Slice tail for new audio: " + Tail.NAMES[t] + " (setting) for " + c);
            return;
        }
        CompletableFuture<Integer> job = f != null ? SliceAudio.tail(f, src.sCA()) : SliceAudio.tail(a);
        if (job == null) {
            if (Options.debugLog) SliceHooks.LOG.log("Slice tail for new audio (Auto): no file, Bitwig's default kept (" + p + ")");
            return;
        }
        kOT stock = c.xDy();
        int k;
        try {
            k = job.get(WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            job.whenComplete((v, x) -> drf.EO().asyncExec(() -> late(c, stock, v == null ? Tail.UNKNOWN : v, f)));
            return;
        }
        log(k, c, f);
        if (k >= 0) set(c, k);
    }

    /** UI thread, after the decode and classification finished late. */
    private static void late(Nr3 c, kOT stock, int k, File f) {
        try {
            log(k, c, f);
            if (k < 0 || (k != Tail.BEATS_PLUS && KOT[k] == stock) || c.waj() == null || c.xDy() != stock) return; // deleted, undone or chosen by hand
            if (c.BBg(bMt.class) instanceof bMt doc) doc.FCy();
            if (!c.beI("Slice Tail for New Audio", new dEy[0])) return;
            try {
                set(c, k);
            } finally {
                c.xgz();
            }
        } catch (Throwable t) {
            SliceHooks.LOG.log("Slice tail for new audio failed, Bitwig's default kept", t);
        }
    }

    private static void log(int p, Nr3 c, File f) {
        if (Options.debugLog) SliceHooks.LOG.log("Slice tail for new audio (Auto): " + (p < 0 ? "no pick" : Tail.NAMES[p]) + " for " + f + " (" + c + ")");
    }
}
