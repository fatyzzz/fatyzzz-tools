package io.github.fatyzzz.tempo;

import bitwig.obf.BRd;
import bitwig.obf.MZX; // an audio event's warp map: beI(Dr3) replace, beI(D) content beat -> seconds, Gef(D) seconds -> beat
import bitwig.obf.anN;
import bitwig.obf.aoP; // beI(D): Bitwig's rounding of a beat position (Tjg's tempo apply uses it)
import bitwig.obf.dhQ; // appendChanges(Runnable): adds changes to the undo step that made the file (the import's)
import bitwig.obf.djA;
import bitwig.obf.djz;
import bitwig.obf.drf;
import bitwig.obf.ffm;
import bitwig.obf.j2X;
import bitwig.obf.poA; // an audio event; waj() null once deleted, beI(name, dEy[])/xgz() open/close an undo step
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import bml.api.This;
import com.bitwig.base.io.Lpf;
import com.bitwig.flt.document.core.iface.bMt;
import com.bitwig.flt.document.core.master.Mlq;
import com.bitwig.flt.document.core.master.fRJ;
import com.bitwig.ramona.core.dEy;
import com.bitwig.ramona.core.ytz;
import com.bitwig.samplefile.Dr3;
import com.bitwig.samplefile.ijY;
import io.github.fatyzzz.tempo.core.Tempo;
import io.github.fatyzzz.transients.core.AudioDecoder;
import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Takeover of an audio file's tempo. Bitwig sets a tempo on two paths:
 * <ul>
 * <li>The audio event's warp (import with stretching, Detect Event Tempo): ffm's static metadata step
 * beI(Lpf,anN,ZZZ,DD,mtQ,Consumer) (.asd, REX/Apple Loop, ACID, AudioloopMetadata, then the file name via
 * beI(Lpf,anN,Z,DD)) and, when that finds nothing, the guess beI(Lpf,anN,D,Z,D,D,D) (beat analysis, then "Estimate
 * tempo and beats using onsets"). ffm calls both on import, Tjg on Detect Event Tempo (the guess only). We replace the
 * file name's result and the guess's result with ours when confident; tag metadata and Bitwig's result stay as the
 * fallback.</li>
 * <li>The file's tempo (automatic when unknown, Detect Tempo on the file): Mlq asks anN.beI(File, min, max).</li>
 * </ul>
 * Every decision is one log line: file, our bpm, Bitwig's bpm, source (tag/name/beats/length/stems), confidence.
 */
public final class Hooks {
    private Hooks() {}

    static final Bml.Mod MOD = Bml.mod(Options.MOD_ID);
    private static final Map<anN, Double> OURS = Collections.synchronizedMap(new WeakHashMap<>());
    /** One analysis per file (path, size, date, settings): the name step, the guess and Mlq may all ask during one import. */
    private record Job(CompletableFuture<Tempo.Result> result, boolean onImport) {}

    private static final Map<String, Job> RECENT = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Job> e) {
            return size() > 64;
        }
    });
    /**
     * How long an import waits for ours after Bitwig's own step is done: the analysis starts at the metadata step's
     * entry and runs beside Bitwig's, but a long song from a slow drive took seconds and held the new event back.
     * Later, the event keeps Bitwig's tempo and the file's tempo (Mlq) still gets ours. Per burst of imports (asks
     * less than BURST_GAP_MS apart), not per file: a drop of 40 songs waits 300 ms in all, not 40 times.
     */
    static final long IMPORT_WAIT_MS = 300, BURST_GAP_MS = 2000;
    /**
     * How long a group's mix (see mixGroup) waits for ours, on its own: its tempo goes to every file of the group and
     * can't be fixed later (the mix is deleted right after, the events keep it, stretch off/on reuses it).
     */
    static final long GROUP_WAIT_MS = 3000;
    /** Mix file (absolute path) -> the dropped files it mixes. */
    private static final Map<String, List<File>> MIXES = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<File>> e) {
            return size() > 32;
        }
    });
    private static long burstEnd, lastAsk;

    /** What is left of this burst's IMPORT_WAIT_MS. */
    static synchronized long waitLeft() {
        long now = System.nanoTime() / 1000000;
        if (now - lastAsk > BURST_GAP_MS) burstEnd = now + IMPORT_WAIT_MS;
        lastAsk = now;
        return Math.max(0, burstEnd - now);
    }
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "fatyzzz-tempo");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    // ---- the audio event's warp. Both methods run off the UI thread and block on Bitwig's analysis; the import waits for them.

    /**
     * A drop of several files groups them by length; a group of more than one is mixed (ffmpeg amix) into a temp
     * "&lt;uuid&gt;.wav", the mix goes through the metadata step and the guess like one file, and every file of the group gets
     * the mix's warp. Remember which files the mix holds: their tags, names and folders decide its tempo.
     */
    @Hook(id = "tempo-group-mix", target = BRd.class,
            method = "beI([Ljava/lang/Object;[Lcom/bitwig/flt/document/core/master/Awj;[I[Ljava/lang/Object;)V",
            at = At.REPLACE_CALL, callOwner = djA.class, call = "Gef(Ljava/util/List;Ljava/io/File;Ldjz;)V", occurrence = 1)
    public static void mixGroup(List<?> files, File mix, djz how) {
        try {
            if (mix != null && files != null && !files.isEmpty() && files.get(0) instanceof File) {
                @SuppressWarnings("unchecked") List<File> l = List.copyOf((List<File>) files);
                MIXES.put(mix.getAbsolutePath(), l);
            }
        } catch (Throwable t) {
            MOD.log("tempo group: can't read the group of " + mix, t);
        }
        djA.Gef(files, mix, how);
    }

    /** Import's metadata step starts: begin our analysis now, beside Bitwig's. */
    @Hook(id = "tempo-event-prefetch", target = ffm.class,
            method = "beI(Lcom/bitwig/base/io/Lpf;LanN;ZZZDDLmtQ;Ljava/util/function/Consumer;)Lcom/bitwig/samplefile/Dr3;",
            at = At.ENTRY)
    public static void prefetch(@Arg(0) Lpf path, @Arg(1) anN sample) {
        try {
            if (!Options.takeover() || path == null || sample == null || path.byf()) return;
            File file = path.beI();
            if (file == null) return;
            Job j = job(sample, file, Options.params(), true);
            if (!MIXES.containsKey(file.getAbsolutePath())) MapHooks.start(sample, file, j.result());
        } catch (Throwable t) {
            MOD.log("tempo prefetch: failed for " + path, t);
        }
    }

    /** Bitwig's guess (beat analysis or the onset estimate): ours when confident. */
    @Hook(id = "tempo-event-guess", target = ffm.class, method = "beI(Lcom/bitwig/base/io/Lpf;LanN;DZDDD)Lcom/bitwig/samplefile/Dr3;",
            at = At.WRAP_RETURN, allReturns = true)
    public static Dr3 eventGuess(@Return Dr3 stock, @Arg(0) Lpf path, @Arg(1) anN sample) {
        return eventTempo("guess", stock, path, sample);
    }

    /** Bitwig's tempo from the file name, when it found one: ours (which weighs the name too) decides. */
    @Hook(id = "tempo-event-name", target = ffm.class,
            method = "beI(Lcom/bitwig/base/io/Lpf;LanN;ZZZDDLmtQ;Ljava/util/function/Consumer;)Lcom/bitwig/samplefile/Dr3;",
            at = At.REPLACE_CALL, callOwner = ffm.class, call = "beI(Lcom/bitwig/base/io/Lpf;LanN;ZDD)Lcom/bitwig/samplefile/Dr3;",
            occurrence = 1)
    public static Dr3 eventName(Lpf path, anN sample, boolean numbers, double min, double max) {
        Dr3 stock = ffm.beI(path, sample, numbers, min, max);
        // null: no tempo in the name; Bitwig goes on to its guess if the caller wants one (hooked above)
        return stock == null ? null : eventTempo("name", stock, path, sample);
    }

    private static Dr3 eventTempo(String where, Dr3 stock, Lpf path, anN sample) {
        try {
            if (!Options.takeover() || path == null || sample == null || path.byf()) return stock;
            File file = path.beI();
            if (file == null || !file.isFile()) return stock;
            Job job = job(sample, file, Options.params(), false);
            Tempo.Result r;
            boolean group = MIXES.containsKey(file.getAbsolutePath());
            if (!job.onImport()) r = job.result().join(); // Detect Event Tempo: asked for ours, waits
            else try {
                r = job.result().get(group ? GROUP_WAIT_MS : waitLeft(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                MOD.log("tempo " + where + ": ours not ready for " + label(file) + " within the import's "
                        + (group ? GROUP_WAIT_MS : IMPORT_WAIT_MS) + " ms, the event keeps Bitwig's"
                        + (group ? "" : " for now (the file and the import's events get ours when done)"));
                if (!group) late(file, job, sample, bpm(stock));
                return stock;
            }
            Dr3 ours = r.bpm() > 0 ? sample.Gef(r.bpm()) : null;
            log(where, file, r, bpm(stock), ours != null);
            return ours != null ? ours : stock;
        } catch (Throwable t) {
            MOD.log("tempo " + where + ": failed for " + path + ", using Bitwig's", t);
            return stock;
        }
    }

    /** Average tempo of warp markers (ijY: Gef() beats, beI() seconds), -1 when none. */
    private static double bpm(Dr3 d) {
        if (d == null || d.Gef() < 2) return -1;
        ijY a = d.beI(0), b = d.beI(d.Gef() - 1);
        double s = b.beI() - a.beI();
        return s > 0 ? 60 * (b.Gef() - a.Gef()) / s : -1;
    }

    // ---- the file's tempo (Mlq)

    /**
     * Mlq's call to anN.beI(File, min, max). Ours and Bitwig's run in parallel; once both are done the result completes
     * on the UI thread (Mlq's consumer opens an undoable change, the transients mod's crash note).
     */
    @Hook(target = Mlq.class, method = "beI(LanN;ZZLdhQ;)Ljava/util/concurrent/CompletionStage;", at = At.REPLACE_CALL,
            callOwner = anN.class, call = "beI(Ljava/io/File;DD)Ljava/util/concurrent/CompletableFuture;", occurrence = 1,
            id = "tempo-analysis")
    public static CompletableFuture<?> tempoAnalysis(anN sample, File file, double min, double max) {
        CompletableFuture<?> stock = sample.beI(file, min, max);
        try {
            if (!Options.takeover() || file == null) return stock;
            Tempo.Params p = Options.params();
            CompletableFuture<Object> out = new CompletableFuture<>();
            CompletableFuture<Object> ours = job(sample, file, p, false).result().thenApply(r -> (Object) r).exceptionally(e -> e);
            // ours as soon as it's there: Bitwig's own analysis of a long song took a minute, and the import's events
            // get ours in this step (lateOnFile)
            ours.thenAccept(r -> {
                if (r instanceof Tempo.Result res && res.bpm() > 0) drf.EO().asyncExec(() -> {
                    if (out.isDone()) return;
                    OURS.put(sample, res.bpm());
                    out.complete(res.bpm());
                });
            });
            ours.thenCombine(stock.handle((t, e) -> e == null ? t : e), (r, t) -> new Object[] {r, t})
                    .thenAccept(both -> drf.EO().asyncExec(() -> {
                        Object r = both[0], t = both[1];
                        double bitwig = t instanceof Double d ? d : -1;
                        if (r instanceof Tempo.Result res) {
                            log("file", file, res, bitwig, res.bpm() > 0);
                            if (res.bpm() > 0) return; // completed above
                        } else {
                            MOD.log("tempo file: failed for " + file.getName() + ", using Bitwig's " + bitwig, (Throwable) r);
                        }
                        if (t instanceof Throwable e) out.completeExceptionally(e); else out.complete(t);
                    }));
            return out;
        } catch (Throwable t) {
            return stock;
        }
    }

    // ---- ours finished after the import's wait: onto the events that import made

    /** An event made while its file's analysis was still running: its warp then (Tempo.lateApply). */
    private record Pending(poA event, double[] warp, j2X stretch) {}

    /** A file whose event guess gave up waiting: its analysis, Bitwig's tempo, the events made from it since. */
    private record Late(Job job, anN sample, double bitwig, long until, List<Pending> events) {}

    /** File (absolute path) -> Late, for LATE_MS: events come right after the guesses of their import. */
    private static final Map<String, Late> LATE = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Late> e) {
            return size() > 64;
        }
    });
    static final long LATE_MS = 60000, FALLBACK_MS = 1500;
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "fatyzzz-tempo-late");
        t.setDaemon(true);
        return t;
    });

    private static void late(File file, Job job, anN sample, double bitwig) {
        String key = file.getAbsolutePath();
        LATE.put(key, new Late(job, sample, bitwig, System.currentTimeMillis() + LATE_MS, Collections.synchronizedList(new ArrayList<>())));
        // the file's tempo step (lateOnFile) normally takes the events first; this one is for a file whose tempo was known
        job.result().whenComplete((r, x) -> TIMER.schedule(() -> drf.EO().asyncExec(() -> lateAlone(key)), FALLBACK_MS, TimeUnit.MILLISECONDS));
    }

    /**
     * The import makes an event from a file (ffm holds the warp the guess gave). When the file's guess gave up waiting:
     * ours done by now goes straight onto the new event, still outside the document, so it's part of the import's undo
     * step; else the event waits for ours (lateOnFile, lateAlone).
     */
    @Hook(id = "tempo-event-late", target = poA.class, method = "beI(Lffm;Lj2X;DZ)LpoA;", at = At.WRAP_RETURN, allReturns = true)
    public static poA created(@Return poA a, @Arg(0) ffm src) {
        File f = null;
        try {
            Lpf p = a == null || src == null ? null : src.beI();
            f = p == null ? null : p.beI();
            Late l = f == null ? null : LATE.get(f.getAbsolutePath());
            if (l != null && System.currentTimeMillis() <= l.until()) {
                CompletableFuture<Tempo.Result> r = l.job().result();
                if (!r.isDone()) pend(l, new Pending(a, warp(a), a.jTs()));
                else if (!r.isCompletedExceptionally()) MOD.log("tempo late: " + f.getName() + ": " + apply(l, new Pending(a, warp(a), a.jTs()), r.join()) + " (in the import)");
            }
        } catch (Throwable t) {
            MOD.log("tempo late: failed on a new event, it keeps Bitwig's", t);
        }
        try {
            MapHooks.created(a, f); // after ours: the map's markers replace a single tempo
        } catch (Throwable t) {
            MOD.log("tempo map: failed on a new event, it keeps one tempo", t);
        }
        return a;
    }

    /** Events (and copies of them) waiting for a late tempo -> their Late. Entries go when the late step runs. */
    private static final Map<poA, Late> WAITING = Collections.synchronizedMap(new IdentityHashMap<>());

    private static void pend(Late l, Pending e) {
        l.events().add(e);
        WAITING.put(e.event(), l);
        ImportStep.watch(e.event());
    }

    /** The late step took l's events. */
    private static void done(Late l) {
        if (l != null) WAITING.values().removeIf(x -> x == l);
    }

    /**
     * Bitwig copies an event (tjc clone: copy.b_(source)); the drop of a drag inserts a copy of the preview the factory
     * made, and the preview is thrown away. A copy of an event waiting for a late tempo (or a
     * tempo map) waits with it, with the source's warp at import (the copy equals the source now). After the fields are
     * copied: an unplaced copy can get a ready map written into it (MapHooks.copied), within the insert's undo step.
     */
    @Hook(id = "tempo-event-copy", target = poA.class, method = "b_(Lcom/bitwig/ramona/core/ytz;)V", at = At.BEFORE_RETURN)
    public static void copied(@This poA copy, @Arg(0) ytz src) {
        try { // every copy in Bitwig goes through here: never throw, one map lookup when nothing waits
            if (!(src instanceof poA s) || copy == null) return;
            if (!WAITING.isEmpty()) {
                Late l = WAITING.get(s);
                if (l != null && !WAITING.containsKey(copy)) {
                    synchronized (l.events()) {
                        for (Pending e : List.copyOf(l.events())) if (e.event() == s) pend(l, new Pending(copy, e.warp(), e.stretch()));
                    }
                }
            }
            MapHooks.copied(copy, s);
        } catch (Throwable t) {
            MOD.log("tempo late: tracking a copy failed", t);
        }
    }

    /**
     * The file's tempo is set (automatic detection after the import, UI thread): Bitwig adds that change to the undo step
     * that made the file (dhQ), and the waiting events get ours in the same step, so there's no extra undo step.
     */
    @Hook(id = "tempo-event-late-file", target = Mlq.class, method = "beI(LanN;DZZLdhQ;)V", at = At.ENTRY)
    public static void lateOnFile(@This Mlq tx, @Arg(4) dhQ undo) {
        try {
            fRJ ref = tx.CtA();
            Lpf p = ref == null ? null : ref.beI();
            File f = p == null ? null : p.beI();
            Late l = f == null ? null : LATE.get(f.getAbsolutePath());
            if (l == null || undo == null || l.events().isEmpty() || !l.job().result().isDone()) return;
            if (MapHooks.running(f) != null) return; // the map decides the events' tempo first: lateAlone, once
            LATE.remove(f.getAbsolutePath());
            done(l);
            undo.appendChanges(() -> applyAll(f, l, "with the file's tempo, in the import's undo step"));
        } catch (Throwable t) {
            MOD.log("tempo late: failed with the file's tempo", t);
        }
    }

    /**
     * Ours is done and no file tempo step took the events (the file's tempo was known, or its tempo map was still running).
     * After the map, if any: when the map gives the events their tempo (first section, markers), ours is not written at
     * all (it was overwritten right after, as a second step). Into the import's undo step while that is the latest one
     * (ImportStep), else one small undo step of its own.
     */
    private static void lateAlone(String key) {
        Late l = LATE.get(key);
        File f = new File(key);
        CompletableFuture<?> map = l == null ? null : MapHooks.running(f);
        if (map != null) {
            map.whenComplete((m, x) -> drf.EO().asyncExec(() -> lateAlone(key)));
            return;
        }
        LATE.remove(key);
        done(l);
        try {
            if (l == null || l.events().isEmpty() || l.job().result().isCompletedExceptionally()) return;
            if (MapHooks.takes(f)) {
                MOD.log("tempo late: " + f.getName() + ": ours " + num(l.job().result().join().bpm()) + " not written, the tempo map sets the events' tempo");
                return;
            }
            poA any = null;
            for (Pending e : l.events()) if (e.event().waj() != null && Tempo.lateApply(e.warp(), warp(e.event()), l.job().result().join().bpm(), l.bitwig())) any = e.event();
            if (any == null) {
                applyAll(f, l, "after the import"); // nothing to change: logs why, no undo step
                return;
            }
            boolean one = true;
            for (Pending e : l.events()) if (e.event().waj() != null && !ImportStep.same(any, e.event())) one = false;
            if (one && ImportStep.append(any, () -> applyAll(f, l, "after the import, in its undo step"))) return;
            if (any.BBg(bMt.class) instanceof bMt doc) doc.FCy();
            if (!any.beI("Detect Event Tempo", new dEy[0])) return;
            try {
                applyAll(f, l, "after the import, own undo step");
            } finally {
                any.xgz();
            }
        } catch (Throwable t) {
            MOD.log("tempo late: failed for " + key + ", the events keep Bitwig's", t);
        }
    }

    private static void applyAll(File f, Late l, String how) {
        Tempo.Result r = l.job().result().join();
        synchronized (l.events()) {
            for (Pending e : l.events()) MOD.log("tempo late: " + f.getName() + ": " + apply(l, e, r) + " (" + how + ")");
        }
    }

    /**
     * Ours onto one event, as Detect Event Tempo does (Tjg): new warp, then content start and length in beats so the event
     * still plays the same seconds of the file (not past the next event). Only while Tempo.lateApply says so.
     */
    private static String apply(Late l, Pending e, Tempo.Result r) {
        poA a = e.event();
        String what = "ours " + num(r.bpm()) + ", Bitwig " + num(l.bitwig());
        Tempo.Target t = Tempo.target(a.waj() != null, a.Ml2() != null);
        if (t == Tempo.Target.GONE) return "event gone, " + what;
        if (a.jTs() != e.stretch() || !Tempo.lateApply(e.warp(), warp(a), r.bpm(), l.bitwig()))
            return "left as it is (" + (r.bpm() <= 0 ? "no tempo of ours" : e.warp()[0] != 1 ? "not stretched"
                    : Math.abs(r.bpm() - l.bitwig()) <= 0.0005 ? "same tempo" : "tempo or stretch changed since the import") + "), " + what;
        MZX w = a.Ml2();
        double s = a.odI(), end = a.oHY();
        Project.Place at = t == Tempo.Target.LIVE ? Project.place(a) : null; // its clip follows the new length
        double was = a.oiY() - a.ie();
        w.beI(l.sample().Gef(r.bpm()));
        double start = aoP.beI(w.Gef(s));
        a.CKj(start);
        double len = aoP.beI(w.Gef(end)) - start;
        poA next = a.iMb(false);
        if (next != null) len = Math.min(len, next.ie() - a.ie());
        a.Bqk(len);
        Project.fit(at, was, len);
        return "event tempo set, " + what + ", source " + r.source() + (t == Tempo.Target.UNPLACED ? ", before the event was placed" : "");
    }

    /** Tempo.lateApply's warp: 1 when stretched, then the warp map's seconds at content beats 0, 1, 16. */
    static double[] warp(poA a) {
        MZX w = a.Ml2();
        if (a.ZRB() || w == null) return new double[] {0};
        return new double[] {1, w.beI(0.0), w.beI(1.0), w.beI(16.0)};
    }

    /** Mlq then lets the file name override the detected tempo; ours already weighed the name, so it stays. */
    @Hook(target = Mlq.class, method = "beI(LanN;DZZLdhQ;)V", at = At.REPLACE_CALL,
            callOwner = anN.class, call = "beI(Ljava/lang/String;DDD)D", occurrence = 1, id = "tempo-name-pick")
    public static double namePick(anN sample, String name, double detected, double min, double max) {
        Double ours = OURS.remove(sample);
        if (ours != null && ours == detected) return detected;
        return sample.beI(name, detected, min, max);
    }

    // ---- detection

    private static void log(String where, File file, Tempo.Result r, double bitwig, boolean used) {
        MOD.log(String.format(Locale.ROOT, "tempo %s: %s for %s | ours %s, Bitwig %s, source %s, confidence %.2f, onset estimate %.3f",
                where, used ? "ours" : "Bitwig's", label(file), num(r.bpm()), num(bitwig), r.bpm() > 0 ? r.source() : "-",
                r.conf(), r.audio()));
    }

    /** The file's name, or for a group's mix the names of the files in it. */
    private static String label(File file) {
        List<File> g = MIXES.get(file.getAbsolutePath());
        if (g == null) return file.getName();
        StringBuilder b = new StringBuilder("group ").append(file.getName()).append(" of");
        for (File f : g) b.append(f == g.get(0) ? " " : " + ").append(f.getName());
        return b.toString();
    }

    private static String num(double bpm) {
        return bpm > 0 ? String.format(Locale.ROOT, "%.3f", bpm) : "none";
    }

    /** The file's analysis on POOL, started now unless already running or done; a failed one is retried next time. */
    private static Job job(anN sample, File file, Tempo.Params p, boolean onImport) {
        String key = file.getAbsolutePath() + "|" + file.length() + "|" + file.lastModified() + "|" + p.lo + "|" + p.hi + "|"
                + p.snap + "|" + p.useName;
        synchronized (RECENT) {
            Job j = RECENT.get(key);
            if (j == null || j.result().isCompletedExceptionally()) {
                RECENT.put(key, j = new Job(CompletableFuture.supplyAsync(() -> detect(sample, file, p), POOL), onImport));
            } else if (onImport && !j.onImport()) {
                RECENT.put(key, j = new Job(j.result(), true));
            }
            return j;
        }
    }

    private static Tempo.Result detect(anN sample, File file, Tempo.Params p) {
        try {
            List<File> group = MIXES.get(file.getAbsolutePath());
            // tags and names first, without decoding: a long file on a slow drive took longer than the import waits
            Tempo.Result m = group != null ? Tempo.groupMeta(group, 0, p) : null;
            if (m != null) return m;
            // a mix: its audio, its first file's name and folder (weak name number, same-length files next to it)
            return Tempo.analyze(file, group != null ? group.get(0) : file, p, bitwigDecoder(sample));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static volatile Method decoderOf;
    private static volatile boolean warned;

    /**
     * The transients mod's Source reading the sample with Bitwig's own decoder, or null (AudioDecoder then uses
     * its WAV/AIFF reader/ffmpeg). Reflection on purpose: transients' finished
     * helper.jar has its Bitwig names rewritten (bare anN), so tempo can't compile against its signatures.
     */
    /** Bitwig's decoder for an audio event's sample ref (fRJ, poA.GKF()), or null (WAV/AIFF reader/ffmpeg then). UI thread. */
    static AudioDecoder.Source refDecoder(Object ref) {
        if (ref == null) return null;
        try {
            for (Method m : Class.forName("io.github.fatyzzz.transients.BitwigDecoder").getDeclaredMethods()) {
                if (m.getName().equals("of") && m.getParameterCount() == 1 && m.getParameterTypes()[0].isInstance(ref)) {
                    m.setAccessible(true);
                    return (AudioDecoder.Source) m.invoke(null, ref);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            MOD.log("can't reach fatyzzz Transients' Bitwig decoder, decoding with WAV/AIFF reader/ffmpeg: " + e);
        }
        return null;
    }

    static AudioDecoder.Source bitwigDecoder(anN sample) {
        try {
            Method m = decoderOf;
            if (m == null) {
                m = Class.forName("io.github.fatyzzz.transients.BitwigDecoder").getDeclaredMethod("of", anN.class);
                m.setAccessible(true);
                decoderOf = m;
            }
            return (AudioDecoder.Source) m.invoke(null, sample);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (!warned) {
                warned = true;
                MOD.log("can't reach fatyzzz Transients' Bitwig decoder, decoding with WAV/AIFF reader/ffmpeg: " + e);
            }
            return null;
        }
    }
}
