package io.github.fatyzzz.trim;

import bitwig.obf.BRd; // an insert of files into the arranger/launcher: beI(Object[], Awj[], int[], Object[]) loops over them
import bitwig.obf.MZX; // an audio event's warp map: beI(D)D content beat -> seconds, Gef(D)D seconds -> content beat
import bitwig.obf.Nr3; // an audio event's content: bcT() warp map, Anf() reversed
import bitwig.obf.drf; // EO().asyncExec: Bitwig's UI thread
import bitwig.obf.ffm; // the sample file being inserted: beI() its path, Gef() the event's sample ref
import bitwig.obf.poA; // an audio event; waj() null once deleted, beI(name, dEy[])/xgz() open/close an undo step
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import com.bitwig.base.io.Lpf; // a path: beI() the file, MgQ() the entry inside it ("" for a plain file)
import com.bitwig.flt.document.core.iface.bMt;
import com.bitwig.flt.document.core.master.Awj; // a dropped item: beI() its path
import com.bitwig.flt.document.core.master.fRJ; // an event's sample ref; tWW() its file
import com.bitwig.ramona.core.dEy;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Removes the codec gap from audio events made from a file. poA.beI(ffm, j2X, double, boolean) is the one place
 * Bitwig makes an audio event from a sample file: importing or dragging a file in (BRd, through DyF.beI). Recording,
 * copy/paste, duplicating and loading a project don't call it, so events already in a project are never touched.
 * The event is new and not yet in the document there, so changing it lands in the import's own undo step. Bitwig
 * sets the event's fields through the same setters on the same thread right before.
 *
 * <p>The file comes from the ffm argument, not from the event: the event's sample ref points at a file item
 * (file_item_references#0) that only resolves once BRd has added the event to the document, so a.GKF().tWW() is
 * still null here (live log, 6.1.7). ffm holds the path BRd was given (the same File the browser drop passed).
 *
 * <p>Nothing heavy runs on the import (UI) thread: the checks run on Batch's two threads, the import waits at most
 * Batch.BUDGET_MS per burst, and a check finished later is applied on the UI thread in its own undo step ("Remove
 * Codec Gap"). Stems dropped together (Batch.groups) all move by one shared codec gap, without silence trim.
 */
public final class GapHooks {
    private GapHooks() {}

    private static final Bml.Mod MOD = Bml.mod(Options.MOD_ID);

    /**
     * An insert of several files (BRd's loop over the dropped items) starts: the start checks of all of them begin now
     * on Batch's pool, before Bitwig reaches the first event, and stems of one song get one shared start.
     */
    @Hook(id = "gap-on-insert", target = BRd.class, method = "beI([Ljava/lang/Object;[Lcom/bitwig/flt/document/core/master/Awj;[I[Ljava/lang/Object;)V",
            at = At.ENTRY)
    public static void inserting(@Arg(1) Awj[] items) {
        try {
            if (items == null || items.length < 2 || !(Options.gapAuto || Options.leadTrim || Options.gridAlign)) return;
            List<File> files = new ArrayList<>();
            for (Awj it : items) {
                Lpf p = it == null ? null : it.beI();
                String inner = p == null ? null : p.MgQ();
                if (p != null && p.beI() != null && (inner == null || inner.isEmpty())) files.add(p.beI());
            }
            Batch.prepare(files, settings());
        } catch (Throwable t) {
            MOD.log("import: preparing the start checks failed, each file is checked on its own", t);
        }
    }

    private static Batch.Settings settings() {
        return new Batch.Settings(Options.gapAuto, Options.leadTrim, Options.gridAlign, Options.gapMaxMs);
    }

    // allReturns: the single areturn, but it makes @Arg legal on WRAP_RETURN (writing.md)
    @Hook(id = "gap-on-import", target = poA.class, method = "beI(Lffm;Lj2X;DZ)LpoA;", at = At.WRAP_RETURN, allReturns = true)
    public static poA created(@Return poA a, @Arg(0) ffm src) {
        if (a == null) return null;
        try {
            String r = apply(a, file(src, a));
            if (r != null) MOD.log("import: " + r); // always, one line per file: the only way to see why an import was left alone
        } catch (Throwable t) {
            MOD.log("import: check failed, event left as it is", t);
        }
        return a;
    }

    /** The inserted file: ffm's path when it's a plain file, else whatever the event's ref resolves to (null so far). */
    static File file(ffm src, poA a) {
        Lpf p = src == null ? null : src.beI();
        String inner = p == null ? null : p.MgQ();
        if (p != null && p.beI() != null && (inner == null || inner.isEmpty())) return p.beI();
        fRJ ref = a.GKF();
        return ref == null ? null : ref.tWW();
    }

    /**
     * Moves the new event's start when its check is done within what is left of the burst's budget (part of the
     * import's undo step); else later, on the UI thread, in its own small undo step (late). Null: logged by late.
     */
    private static String apply(poA a, File f) throws Exception {
        Nr3 c = a.p1J();
        if (f == null || !f.isFile()) return "skipped, no file (" + (f != null ? f : "sample ref " + a.GKF()) + ")";
        String name = f.getPath();
        if (!Options.gapAuto && !Options.leadTrim && !Options.gridAlign) return name + ": skipped, gap, silence trim and grid align are off";
        if (c == null) return name + ": skipped, no content";
        if (c.Anf()) return name + ": skipped, reversed"; // the gap is at the other end
        CompletableFuture<Trim.Gap> job = Batch.start(f, settings());
        try {
            return move(a, f, job.get(Batch.waitLeft(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
            job.whenComplete((g, x) -> drf.EO().asyncExec(() -> late(a, f, g, x)));
            return null;
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception x ? x : e;
        }
    }

    /** UI thread, after a check finished past the import: only if the event still exists and still starts at the file start. */
    private static void late(poA a, File f, Trim.Gap g, Throwable x) {
        try {
            if (x != null) {
                MOD.log("import: check failed for " + f + ", event left as it is", x);
                return;
            }
            if (a.waj() == null) { // deleted or undone meanwhile
                MOD.log("import: " + f + ": skipped, event gone before its check finished (" + g.kind() + ")");
                return;
            }
            if (g.samples() <= 0) { // nothing to move: no undo step
                MOD.log("import: " + move(a, f, g) + ", after the import");
                return;
            }
            if (a.BBg(bMt.class) instanceof bMt doc) doc.FCy();
            if (!a.beI("Remove Codec Gap", new dEy[0])) return;
            try {
                MOD.log("import: " + move(a, f, g) + ", after the import");
            } finally {
                a.xgz();
            }
        } catch (Throwable t) {
            MOD.log("import: late start change failed for " + f + ", event left as it is", t);
        }
    }

    /**
     * Shifts the content start by the gap: the event keeps its start and length and the music starts at its start,
     * as with gapless decoding. Stretched: content offset in beats through the warp map (CKj); RAW: seconds (VNw).
     * Not when the content no longer starts at the file start (moved by hand, or already done).
     */
    private static String move(poA a, File f, Trim.Gap s) {
        String name = f.getPath();
        Nr3 c = a.p1J();
        if (c == null || c.Anf()) return name + ": skipped, no content or reversed";
        double sec, shift;
        String mode;
        if (a.ZRB()) {
            mode = "raw";
            sec = a.SQL();
            shift = Trim.gapToApply(sec, s);
            if (shift > 0) a.VNw(sec + shift);
        } else {
            mode = "stretched";
            MZX w = c.bcT();
            sec = w.beI(a.qJX());
            shift = Trim.gapToApply(sec, s);
            if (shift > 0) a.CKj(w.Gef(sec + shift));
        }
        String found = s.kind() + " @" + s.sampleRate() + " Hz, " + mode + ", content start " + sec + " s";
        if (shift > 0) return name + ": start moved by " + s.samples() + " samples (" + found + ")";
        return name + ": left as it is, " + (s.samples() <= 0 ? "nothing to remove" : "content start not at the file start") + " (" + found + ")";
    }
}
