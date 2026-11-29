package io.github.fatyzzz.trim;

import bitwig.obf.BRd; // an insert of files into the arranger/launcher: beI(Object[], Awj[], int[], Object[]) loops over them
import bitwig.obf.MZX; // an audio event's warp map: beI(D)D content beat -> seconds, Gef(D)D seconds -> content beat
import bitwig.obf.Nr3; // an audio event's content: bcT() warp map, Anf() reversed
import bitwig.obf.drf; // EO().asyncExec: Bitwig's UI thread
import bitwig.obf.ffm; // the sample file being inserted: beI() its path, Gef() the event's sample ref
import bitwig.obf.poA; // an audio event; waj() null while not in a project (not placed yet, or deleted), beI(name, dEy[])/xgz() open/close an undo step
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import bml.api.This;
import com.bitwig.base.io.Lpf; // a path: beI() the file, MgQ() the entry inside it ("" for a plain file)
import com.bitwig.flt.document.core.iface.bMt;
import com.bitwig.flt.document.core.master.Awj; // a dropped item: beI() its path
import com.bitwig.flt.document.core.master.fRJ; // an event's sample ref; tWW() its file
import com.bitwig.ramona.core.dEy;
import com.bitwig.ramona.core.ytz;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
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
 *
 * <p>A drag from the browser or Finder makes the event while dragging, as a preview (zlu.beI(File) calls the factory,
 * once per preview, so the hook fires for it), and the drop inserts a COPY of it (ofZ -> ljb -> spA.beI(ofZ, ...) ->
 * zlu.beI(spA, ...) -> uDD -> ZT/tjc clone, copy.b_(preview)); the preview is then thrown away. A check done before
 * the drop is copied with the event. One still running at the copy is waited for (COPY_WAIT_MS) and written into the
 * new copy; only past that is the copy tracked (copied, poA.b_) and given the result late, in its own undo step.
 * A single-file insert works the same way: Bitwig places a copy of the factory's event, the original is never placed.
 *
 * <p>waj() is the document the object is in (jyE.waj -> ClS.beI(this)), so null means "not in a project": deleted,
 * but also NOT PLACED YET. A multi-file insert creates all events first and places them only after Bitwig's own
 * group analysis (live log: the late checks ran 0.2-0.5 s before "About to insert"), and a drag preview is never
 * placed. Such an event gets the change directly, like the in-time path does at creation: it lands in the insert's
 * (or, through the copy, the drop's) undo step.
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
        CompletableFuture<Batch.Start> job = Batch.start(f, settings());
        try {
            return move(a, f, job.get(Batch.waitLeft(), TimeUnit.MILLISECONDS), a);
        } catch (TimeoutException e) {
            Pending p = new Pending(f, job);
            p.targets.add(a);
            PENDING.put(a, p);
            ImportStep.watch(a);
            job.whenComplete((g, x) -> drf.EO().asyncExec(() -> late(p, g, x)));
            return null;
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception x ? x : e;
        }
    }

    /** An event whose check is still running and its copies (UI thread); done: the check's result was applied. */
    private static final class Pending {
        final File file;
        final CompletableFuture<Batch.Start> job;
        final List<poA> targets = new ArrayList<>();
        boolean done;

        Pending(File file, CompletableFuture<Batch.Start> job) {
            this.file = file;
            this.job = job;
        }
    }

    /**
     * Events whose start check is still running -> their Pending (shared by an event and its copies). Entries go when
     * the result is applied (copied or late), so this is empty between imports.
     */
    private static final Map<poA, Pending> PENDING = Collections.synchronizedMap(new IdentityHashMap<>());

    /**
     * How long the copy of a waiting event (an insert placing it, a drop) waits for its check: the change then goes
     * into the source before Bitwig copies it, so the import stays one undo step. Long MP3s need ~0.5-1 s.
     */
    static final long COPY_WAIT_MS = 1500;

    /**
     * Bitwig copies an event (tjc clone: copy.b_(source)). A single-file insert places a copy of the event made by the
     * factory, a drop copies the drag preview. An unplaced copy of an event still waiting for its check gets the result
     * now (waiting up to COPY_WAIT_MS), once its fields are copied (a write to the source at ENTRY did not reach the
     * placed copy live); the source too, for any later copy of it. Past that the copy is tracked and gets it late.
     * Copy/paste of other events: one map lookup, nothing else.
     */
    @Hook(id = "gap-on-copy", target = poA.class, method = "b_(Lcom/bitwig/ramona/core/ytz;)V", at = At.BEFORE_RETURN)
    public static void copied(@This poA copy, @Arg(0) ytz src) {
        try { // every copy in Bitwig goes through here: never throw
            if (PENDING.isEmpty() || !(src instanceof poA s)) return;
            Pending p = PENDING.get(s);
            if (p == null || p.done || p.targets.contains(copy)) return;
            if (copy.waj() == null && copy.p1J() != null) { // unplaced: a direct write lands in the insert's (or drop's) undo step
                try {
                    Batch.Start st = p.job.get(COPY_WAIT_MS, TimeUnit.MILLISECONDS);
                    done(p);
                    if (s.waj() == null) move(s, p.file, st, p.targets.get(0)); // never placed itself: no log line of its own
                    MOD.log("import: " + move(copy, p.file, st, p.targets.get(0)) + ", after the check, before the event was placed");
                    return;
                } catch (TimeoutException e) {
                    // still running: track the copy below
                } catch (ExecutionException e) {
                    return; // late logs it
                }
            }
            p.targets.add(copy);
            PENDING.put(copy, p); // a copy of the copy too
            ImportStep.watch(copy);
        } catch (Throwable t) {
            MOD.log("import: tracking a copy failed", t);
        }
    }

    private static void done(Pending p) {
        p.done = true;
        for (poA a : p.targets) PENDING.remove(a);
    }

    /**
     * UI thread, after a check finished past the import. Exactly one application per final event: the placed events
     * (a copy placed while the check ran) get it, each in a "Remove Codec Gap" step only when it changes; the unplaced
     * sources of those copies (never placed themselves) are left. None placed: not placed yet (multi-file insert, a
     * drag in the air) or deleted, so they get it directly, as at creation.
     */
    private static void late(Pending p, Batch.Start st, Throwable x) {
        if (p.done) return; // applied when the event was copied
        done(p);
        if (x != null) {
            MOD.log("import: check failed for " + p.file + ", event left as it is", x);
            return;
        }
        for (poA a : TrimPlan.lateTargets(p.targets, e -> e.waj() != null)) {
            if (a.waj() != null) late(a, p.file, st, p.targets.get(0));
            else unplaced(a, p.file, st, p.targets.get(0));
        }
    }

    /**
     * Not in a project: not placed yet (multi-file insert, a drag still in the air), a dead drag preview, or deleted.
     * Changed directly, as at creation; a dead preview or deleted event is never seen again (an undone delete brings
     * it back with the change, which is what the import wanted).
     */
    private static void unplaced(poA a, File f, Batch.Start st, poA origin) {
        try {
            MOD.log("import: " + move(a, f, st, origin) + ", after the check, before the event was placed");
        } catch (Throwable t) {
            MOD.log("import: late start change failed for " + f + ", event left as it is", t);
        }
    }

    /**
     * One live event, only when the plan changes it (content still at the file start, so never twice): in the import's
     * undo step while that is the latest one (ImportStep), else in a step of its own.
     */
    private static void late(poA a, File f, Batch.Start st, poA origin) {
        try {
            Plan p = plan(a, f, st);
            if (!p.changes()) { // nothing to move: no undo step
                remember(origin, a, f, st, p);
                MOD.log("import: " + p.log() + ", after the import");
                return;
            }
            if (ImportStep.append(a, () -> {
                p.apply(a);
                remember(origin, a, f, st, p);
                MOD.log("import: " + p.log() + ", after the import, in its undo step");
            })) return;
            if (a.BBg(bMt.class) instanceof bMt doc) doc.FCy();
            if (!a.beI("Remove Codec Gap", new dEy[0])) return;
            try {
                p.apply(a);
                remember(origin, a, f, st, p);
                MOD.log("import: " + p.log() + ", after the import");
            } finally {
                a.xgz();
            }
        } catch (Throwable t) {
            MOD.log("import: late start change failed for " + f + ", event left as it is", t);
        }
    }

    /** plan + apply in one go (creation, unplaced events); origin: the event the import made (a, or a's source). */
    private static String move(poA a, File f, Batch.Start st, poA origin) {
        Plan p = plan(a, f, st);
        p.apply(a);
        remember(origin, a, f, st, p);
        return p.log();
    }

    /** An event the import's grid step ran on: where it was before that step (base, s) and where it is now (left, s). */
    private record Aligned(File file, Batch.Start st, double base, double left) {}

    private static final TrimPlan.Rerun<poA, Aligned> ALIGNED = new TrimPlan.Rerun<>();

    private static void remember(poA origin, poA a, File f, Batch.Start st, Plan p) {
        Nr3 c = a.p1J();
        if (!Double.isNaN(p.base()) && c != null) ALIGNED.remember(origin, new Aligned(f, st, p.base(), c.bcT().beI(a.qJX())));
    }

    /**
     * fatyzzz-tempo gave an event a new tempo after the import made it (Tempo changes: the first section's tempo when its
     * map is ready; called by reflection from its MapHooks.write, after the new warp, content start and length, on the
     * UI thread inside its undo step or the import's). The grid step again at that tempo, from where it started at the
     * import, in the same undo step; once per event, and only for events whose import ran the grid step here.
     */
    public static void retempo(Object event, Object origin) {
        try { // called from another mod: never throw
            if (!(event instanceof poA a)) return;
            Aligned r = ALIGNED.claim(a, origin instanceof poA o ? o : a);
            if (r != null) MOD.log("import: " + r.file().getPath() + ": tempo changed after the import, grid align again: " + realign(a, r));
        } catch (Throwable t) {
            MOD.log("import: grid align after a tempo change failed, event left as it is", t);
        }
    }

    private static String realign(poA a, Aligned r) {
        Nr3 c = a.p1J();
        if (c == null || c.Anf() || a.ZRB()) return "skipped, no content, reversed or raw";
        MZX w = c.bcT();
        double now = w.beI(a.qJX());
        GridAlign.Result g = GridAlign.analyse(r.st().kicks(), w::Gef, w::beI, r.base());
        double to = TrimPlan.retempo(now, r.left(), r.base(), g.shift());
        if (Double.isNaN(to)) return Math.abs(now - r.left()) > TrimPlan.MOVED_S
                ? "left as it is, its content start moved since the import" : "nothing to change; " + g.log();
        a.CKj(w.Gef(to));
        return String.format(java.util.Locale.ROOT, "content start %.2f ms after the import's gap/silence start, was %.2f ms; %s",
                (to - r.base()) * 1000, (now - r.base()) * 1000, g.log());
    }

    /**
     * What a check does to an event: its new content offset (raw: seconds, stretched: beats; NaN: stays) and the log.
     * Planned before anything changes, so the late path knows whether it needs an undo step at all.
     */
    record Plan(boolean raw, double from, double to, String log, double base) {
        /** base: content start (s) before the grid step, NaN when there was none (or stems): a tempo re-run needs it. */
        Plan(boolean raw, double from, double to, String log) {
            this(raw, from, to, log, Double.NaN);
        }

        boolean changes() {
            return TrimPlan.changes(from, to);
        }

        void apply(poA a) {
            if (!changes()) return;
            if (raw) a.VNw(to);
            else a.CKj(to);
        }
    }

    /**
     * Shifts the content start by the gap: the event keeps its start and length and the music starts at its start,
     * as with gapless decoding. Stretched: content offset in beats through the warp map (CKj); RAW: seconds (VNw).
     * Not when the content no longer starts at the file start (moved by hand, or already done). Then, with "Align to
     * kick grid" on, the grid step (GridAlign) moves it on to put the kicks on the event's beat grid.
     */
    static Plan plan(poA a, File f, Batch.Start st) {
        String name = f.getPath();
        Trim.Gap s = st.gap();
        Nr3 c = a.p1J();
        if (c == null || c.Anf()) return new Plan(false, 0, Double.NaN, name + ": skipped, no content or reversed");
        double sec, shift, from, to;
        String mode;
        boolean raw = a.ZRB();
        MZX w = c.bcT();
        if (raw) {
            mode = "raw";
            from = sec = a.SQL();
            shift = Trim.gapToApply(sec, s);
            to = sec + shift;
        } else {
            mode = "stretched";
            from = a.qJX();
            sec = w.beI(from);
            shift = Trim.gapToApply(sec, s);
            to = shift > 0 ? w.Gef(sec + shift) : from;
        }
        String found = s.kind() + " @" + s.sampleRate() + " Hz, " + mode + ", content start " + sec + " s";
        String r = shift > 0 ? name + ": start moved by " + s.samples() + " samples (" + found + ")"
                : name + ": left as it is, " + (s.samples() <= 0 ? "nothing to remove" : "content start not at the file start") + " (" + found + ")";
        if (st.kicks() == null) return new Plan(raw, from, to, r);
        if (Math.abs(sec) >= 0.001) return new Plan(raw, from, to, r + "; grid align: skipped, content start not at the file start");
        if (raw) return new Plan(raw, from, to, r + "; grid align: skipped, raw event: no tempo of its own"); // RAW plays in project time
        double[] b = {to};
        String g = grid(w, st, b);
        // shortcut: stems keep the import's shared shift on a later tempo change, re-run them as a group if it matters
        return new Plan(raw, from, b[0], r + "; grid align: " + g, st.group() == null ? w.beI(to) : Double.NaN);
    }

    /**
     * The grid step: the event's own warp map is the grid (the tempo Bitwig or fatyzzz-tempo gave it, bars and beats in
     * the arranger), from content beat b[0] (after the gap) on; b[0] becomes the aligned one. Stems: the first one
     * analysed decides for all of them, and each moves by the same seconds; never by almost a beat when the kicks are
     * early (a kit starts on bar 1, its silence is the arrangement).
     */
    private static String grid(MZX w, Batch.Start st, double[] b) {
        double b0 = b[0], origin = w.beI(b0);
        if (st.group() == null) {
            GridAlign.Result r = GridAlign.analyse(st.kicks(), w::Gef, w::beI, origin);
            if (!Double.isNaN(r.shift()) && r.beats() != 0) b[0] = b0 + r.beats();
            return r.log();
        }
        GridAlign.Result mine = GridAlign.analyse(st.kicks(), w::Gef, w::beI, origin);
        GridAlign.Result r = st.group().compareAndExchange(null, mine);
        boolean first = r == null;
        if (first) r = mine;
        String tag = first ? "stems (one shift for all): " : "stems, as the first of the group: ";
        if (Double.isNaN(r.shift()) || r.shift() == 0) return tag + r.log();
        if (r.x() < 0 && r.shift() > 0) return tag + "left alone, kicks early and stems are not cut by almost a beat; " + r.log();
        b[0] = w.Gef(origin + r.shift());
        return tag + r.log();
    }
}
