package io.github.fatyzzz.slice;

import bitwig.obf.Fyy; // grain size: sCA large (with Ping-pong: the Beats+ marker of fatyzzz-engine)
import bitwig.obf.Nr3; // an audio event's content: xDy() slice tail, Gef(kOT) set it (what the Inspector's Tail menu calls), Gef(Fyy) grain size
import bitwig.obf.drf; // EO().asyncExec: Bitwig's UI thread
import bitwig.obf.ffm; // the sample file being inserted: beI() its path, sCA() its loaded sample
import bitwig.obf.j2X; // stretch mode: beI = RAW, unz = Slice, ymo = Elastique Pro
import bitwig.obf.kOT; // slice tail: beI none, Gef grain, sCA pingpong (Bitwig's default for new content)
import bitwig.obf.poA; // an audio event
import com.bitwig.base.io.Lpf; // a path: beI() the file, MgQ() the entry inside it ("" for a plain file)
import com.bitwig.flt.document.core.iface.bMt;
import com.bitwig.ramona.core.dEy;
import com.bitwig.ramona.core.ytz;
import io.github.fatyzzz.slice.core.Stems;
import io.github.fatyzzz.slice.core.Tail;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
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
 * UI thread, in the import's undo step while that is still the latest one (ImportStep), else in its own small step, and only if the event still exists and its tail is still what it was at
 * import (the user didn't choose one meanwhile).
 *
 * <p>The file is taken from the factory's ffm argument: the event's sample ref (file_item_references#0) only
 * resolves after BRd adds the event to the document, so ev.GKF().tWW() is null here (live log, 6.1.7).
 *
 * <p>A drag from the browser or Finder makes the event while dragging (a preview, through this factory) and the drop
 * inserts a copy of it (tjc clone, copy.b_(preview)), then drops the preview. A pick written before the drop is copied
 * with the content; a late one goes to the copies too (copied), else it would land on the dead preview.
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
        String stem = Stems.reason(f);
        if (stem != null) { // no Beats+/Grain on a stem: Bitwig's tail stays, a warped stem plays in Elastique Pro
            j2X was = a.jTs();
            if (was != j2X.beI && was != j2X.ymo) a.beI(j2X.ymo);
            SliceHooks.LOG.log("Auto: stem (" + stem + ") -> Elastique Pro" + (was == j2X.beI ? " when warped, RAW kept" : ", was " + (was == j2X.unz ? "Slice" : String.valueOf(was)))
                    + ", tail left as Bitwig's, for " + f);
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
            List<poA> targets = new ArrayList<>(List.of(a));
            PENDING.put(a, targets);
            ImportStep.watch(a);
            job.whenComplete((v, x) -> drf.EO().asyncExec(() -> late(targets, stock, v == null ? Tail.UNKNOWN : v, f)));
            return;
        }
        log(k, c, f);
        if (k >= 0) set(c, k);
    }

    /** Events whose pick is still running -> that event and its copies (one shared list); emptied by late. */
    private static final Map<poA, List<poA>> PENDING = Collections.synchronizedMap(new IdentityHashMap<>());

    /** SliceHooks.copied: Bitwig copies an event (the drop of a drag copies the preview); one waiting for its pick gets it too. */
    static void copied(poA copy, ytz src) {
        if (PENDING.isEmpty() || !(src instanceof poA s)) return;
        List<poA> targets = PENDING.get(s);
        if (targets == null || targets.contains(copy)) return;
        targets.add(copy);
        PENDING.put(copy, targets);
        ImportStep.watch(copy);
    }

    /** UI thread, after the decode and classification finished late: the event and its copies that still exist. */
    private static void late(List<poA> targets, kOT stock, int k, File f) {
        for (poA a : targets) PENDING.remove(a);
        for (poA a : targets) {
            Nr3 c = a.p1J();
            if (c != null) late(a, c, stock, k, f);
        }
    }

    private static void late(poA a, Nr3 c, kOT stock, int k, File f) {
        try {
            log(k, c, f);
            if (k < 0 || (k != Tail.BEATS_PLUS && KOT[k] == stock) || c.xDy() != stock) return; // chosen by hand
            if (c.waj() == null) { // not in a project (waj = its document): not placed yet (multi-file insert, drag preview) or deleted
                set(c, k); // as at creation: part of the insert's (or, through the copy, the drop's) undo step
                return;
            }
            if (ImportStep.append(a, () -> set(c, k))) return; // the import's undo step, while it is the latest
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
