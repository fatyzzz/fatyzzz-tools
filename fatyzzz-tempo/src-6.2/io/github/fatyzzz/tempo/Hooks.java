package io.github.fatyzzz.tempo;

import bitwig.obf.Zx;
import bitwig.obf.PZf; // an audio event's warp map: beI(Dr3) replace, beI(D) content beat -> seconds, Gef(D) seconds -> beat
import bitwig.obf.Wq;
import bitwig.obf.Wn;
import bitwig.obf.XL; // beI(D): Bitwig's rounding of a beat position (Tjg's tempo apply uses it)
import bitwig.obf.cDm;
import bitwig.obf.cDl;
import bitwig.obf.cKm;
import bitwig.obf.DGz;
import bitwig.obf.kOK;
import bitwig.obf.jIm; // an audio event; waj() null once deleted, beI(name, dEy[])/xgz() open/close an undo step
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import bml.api.This;
import com.bitwig.base.io.sLI;
import com.bitwig.flt.document.core.iface.tvR;
import com.bitwig.flt.document.core.master.Phs;
import com.bitwig.flt.document.core.master.dLi;
import com.bitwig.ramona.core.Crr;
import com.bitwig.ramona.core.YQP;
import com.bitwig.samplefile.irM;
import com.bitwig.samplefile.Q22;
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
    private static final Map<Wq, Double> OURS = Collections.synchronizedMap(new WeakHashMap<>());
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
    @Hook(id = "tempo-group-mix", target = Zx.class,
            method = "dHm([Ljava/lang/Object;[Lcom/bitwig/flt/document/core/master/Mvh;[I[Ljava/lang/Object;)V",
            at = At.REPLACE_CALL, callOwner = cDm.class, call = "emA(Ljava/util/List;Ljava/io/File;LcDl;)V", occurrence = 1)
    public static void mixGroup(List<?> files, File mix, cDl how) {
        try {
            if (mix != null && files != null && !files.isEmpty() && files.get(0) instanceof File) {
                @SuppressWarnings("unchecked") List<File> l = List.copyOf((List<File>) files);
                MIXES.put(mix.getAbsolutePath(), l);
            }
        } catch (Throwable t) {
            MOD.log("tempo group: can't read the group of " + mix, t);
        }
        cDm.emA(files, mix, how);
    }

    /** Import's metadata step starts: begin our analysis now, beside Bitwig's. */
    @Hook(id = "tempo-event-prefetch", target = DGz.class,
            method = "dHm(Lcom/bitwig/base/io/sLI;LWq;ZZZDDLYpp;Ljava/util/function/Consumer;)Lcom/bitwig/samplefile/irM;",
            at = At.ENTRY)
    public static void prefetch(@Arg(0) sLI path, @Arg(1) Wq sample) {
        try {
            if (!Options.takeover() || path == null || sample == null || path.zT()) return;
            File file = path.dHm();
            if (file == null) return;
            Job j = job(sample, file, Options.params(), true);
            if (!MIXES.containsKey(file.getAbsolutePath())) MapHooks.start(sample, file, j.result());
        } catch (Throwable t) {
            MOD.log("tempo prefetch: failed for " + path, t);
        }
    }

    /** Bitwig's guess (beat analysis or the onset estimate): ours when confident. */
    @Hook(id = "tempo-event-guess", target = DGz.class, method = "dHm(Lcom/bitwig/base/io/sLI;LWq;DZDDD)Lcom/bitwig/samplefile/irM;",
            at = At.WRAP_RETURN, allReturns = true)
    public static irM eventGuess(@Return irM stock, @Arg(0) sLI path, @Arg(1) Wq sample) {
        return eventTempo("guess", stock, path, sample);
    }

    /** Bitwig's tempo from the file name, when it found one: ours (which weighs the name too) decides. */
    @Hook(id = "tempo-event-name", target = DGz.class,
            method = "dHm(Lcom/bitwig/base/io/sLI;LWq;ZZZDDLYpp;Ljava/util/function/Consumer;)Lcom/bitwig/samplefile/irM;",
            at = At.REPLACE_CALL, callOwner = DGz.class, call = "dHm(Lcom/bitwig/base/io/sLI;LWq;ZDD)Lcom/bitwig/samplefile/irM;",
            occurrence = 1)
    public static irM eventName(sLI path, Wq sample, boolean numbers, double min, double max) {
        irM stock = DGz.dHm(path, sample, numbers, min, max);
        // null: no tempo in the name; Bitwig goes on to its guess if the caller wants one (hooked above)
        return stock == null ? null : eventTempo("name", stock, path, sample);
    }

    private static irM eventTempo(String where, irM stock, sLI path, Wq sample) {
        try {
            if (!Options.takeover() || path == null || sample == null || path.zT()) return stock;
            File file = path.dHm();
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
            irM ours = r.bpm() > 0 ? sample.emA(r.bpm()) : null;
            log(where, file, r, bpm(stock), ours != null);
            return ours != null ? ours : stock;
        } catch (Throwable t) {
            MOD.log("tempo " + where + ": failed for " + path + ", using Bitwig's", t);
            return stock;
        }
    }

    /** Average tempo of warp markers (ijY: Gef() beats, beI() seconds), -1 when none. */
    private static double bpm(irM d) {
        if (d == null || d.emA() < 2) return -1;
        Q22 a = d.dHm(0), b = d.dHm(d.emA() - 1);
        double s = b.dHm() - a.dHm();
        return s > 0 ? 60 * (b.emA() - a.emA()) / s : -1;
    }

    // ---- the file's tempo (Mlq)

    /**
     * Mlq's call to anN.beI(File, min, max). Ours and Bitwig's run in parallel; once both are done the result completes
     * on the UI thread (Mlq's consumer opens an undoable change, the transients mod's crash note).
     */
    // 6.2: the tempo job's start step Phs.dHm(Wq, File); the call gained an owner and a Wn, passed through
    @Hook(target = Phs.class, method = "dHm(LWq;Ljava/io/File;)Ljava/util/concurrent/CompletionStage;", at = At.REPLACE_CALL,
            callOwner = Wq.class, call = "dHm(Ljava/io/File;DDLjava/lang/Object;LWn;)Ljava/util/concurrent/CompletableFuture;", occurrence = 1,
            id = "tempo-analysis")
    public static CompletableFuture<?> tempoAnalysis(Wq sample, File file, double min, double max, Object owner, Wn how) {
        CompletableFuture<?> stock = sample.dHm(file, min, max, owner, how);
        try {
            if (!Options.takeover() || file == null) return stock;
            Tempo.Params p = Options.params();
            CompletableFuture<Object> out = new CompletableFuture<>();
            CompletableFuture<Object> ours = job(sample, file, p, false).result().thenApply(r -> (Object) r).exceptionally(e -> e);
            // ours as soon as it's there: Bitwig's own analysis of a long song took a minute, and the import's events
            // get ours in this step (lateOnFile)
            ours.thenAccept(r -> {
                if (r instanceof Tempo.Result res && res.bpm() > 0) cKm.lRd().asyncExec(() -> {
                    if (out.isDone()) return;
                    OURS.put(sample, res.bpm());
                    out.complete(res.bpm());
                });
            });
            ours.thenCombine(stock.handle((t, e) -> e == null ? t : e), (r, t) -> new Object[] {r, t})
                    .thenAccept(both -> cKm.lRd().asyncExec(() -> {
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
    private record Pending(jIm event, double[] warp, kOK stretch) {}

    /** A file whose event guess gave up waiting: its analysis, Bitwig's tempo, the events made from it since. */
    private record Late(Job job, Wq sample, double bitwig, long until, List<Pending> events) {}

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

    private static void late(File file, Job job, Wq sample, double bitwig) {
        String key = file.getAbsolutePath();
        LATE.put(key, new Late(job, sample, bitwig, System.currentTimeMillis() + LATE_MS, Collections.synchronizedList(new ArrayList<>())));
        // the file's tempo step (lateOnFile) normally takes the events first; this one is for a file whose tempo was known
        job.result().whenComplete((r, x) -> TIMER.schedule(() -> cKm.lRd().asyncExec(() -> lateAlone(key)), FALLBACK_MS, TimeUnit.MILLISECONDS));
    }

    /**
     * The import makes an event from a file (ffm holds the warp the guess gave). When the file's guess gave up waiting:
     * ours done by now goes straight onto the new event, still outside the document, so it's part of the import's undo
     * step; else the event waits for ours (lateOnFile, lateAlone).
     */
    @Hook(id = "tempo-event-late", target = jIm.class, method = "dHm(LDGz;LkOK;DZ)LjIm;", at = At.WRAP_RETURN, allReturns = true)
    public static jIm created(@Return jIm a, @Arg(0) DGz src) {
        File f = null;
        try {
            sLI p = a == null || src == null ? null : src.dHm();
            f = p == null ? null : p.dHm();
            Late l = f == null ? null : LATE.get(f.getAbsolutePath());
            if (l != null && System.currentTimeMillis() <= l.until()) {
                CompletableFuture<Tempo.Result> r = l.job().result();
                if (!r.isDone()) pend(l, new Pending(a, warp(a), a.GCJ()));
                else if (!r.isCompletedExceptionally()) MOD.log("tempo late: " + f.getName() + ": " + apply(l, new Pending(a, warp(a), a.GCJ()), r.join()) + " (in the import)");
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
    private static final Map<jIm, Late> WAITING = Collections.synchronizedMap(new IdentityHashMap<>());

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
    @Hook(id = "tempo-event-copy", target = jIm.class, method = "b_(Lcom/bitwig/ramona/core/YQP;)V", at = At.BEFORE_RETURN)
    public static void copied(@This jIm copy, @Arg(0) YQP src) {
        try { // every copy in Bitwig goes through here: never throw, one map lookup when nothing waits
            if (!(src instanceof jIm s) || copy == null) return;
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
     * The file's tempo is set (automatic detection after the import, UI thread): the waiting events get ours now.
     * 6.2: the tempo job's arrive step has no undo context to add to, so this hands the events to lateAlone (the
     * import's undo step while it is the latest, else one of its own), after Bitwig's step.
     */
    @Hook(id = "tempo-event-late-file", target = Phs.class, method = "dHm(LWq;D)V", at = At.ENTRY)
    public static void lateOnFile(@This Phs tx) {
        try {
            dLi ref = tx.ftS();
            sLI p = ref == null ? null : ref.dHm();
            File f = p == null ? null : p.dHm();
            Late l = f == null ? null : LATE.get(f.getAbsolutePath());
            if (l == null || l.events().isEmpty() || !l.job().result().isDone()) return;
            if (MapHooks.running(f) != null) return; // the map decides the events' tempo first: lateAlone, once
            String key = f.getAbsolutePath();
            cKm.lRd().asyncExec(() -> lateAlone(key));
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
            map.whenComplete((m, x) -> cKm.lRd().asyncExec(() -> lateAlone(key)));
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
            jIm any = null;
            for (Pending e : l.events()) if (e.event().pav() != null && Tempo.lateApply(e.warp(), warp(e.event()), l.job().result().join().bpm(), l.bitwig())) any = e.event();
            if (any == null) {
                applyAll(f, l, "after the import"); // nothing to change: logs why, no undo step
                return;
            }
            boolean one = true;
            for (Pending e : l.events()) if (e.event().pav() != null && !ImportStep.same(any, e.event())) one = false;
            if (one && ImportStep.append(any, () -> applyAll(f, l, "after the import, in its undo step"))) return;
            if (any.KYe(tvR.class) instanceof tvR doc) doc.fJ3();
            if (!any.dHm("Detect Event Tempo", new Crr[0])) return;
            try {
                applyAll(f, l, "after the import, own undo step");
            } finally {
                any.ijj();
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
        jIm a = e.event();
        String what = "ours " + num(r.bpm()) + ", Bitwig " + num(l.bitwig());
        Tempo.Target t = Tempo.target(a.pav() != null, a.VDc() != null);
        if (t == Tempo.Target.GONE) return "event gone, " + what;
        if (a.GCJ() != e.stretch() || !Tempo.lateApply(e.warp(), warp(a), r.bpm(), l.bitwig()))
            return "left as it is (" + (r.bpm() <= 0 ? "no tempo of ours" : e.warp()[0] != 1 ? "not stretched"
                    : Math.abs(r.bpm() - l.bitwig()) <= 0.0005 ? "same tempo" : "tempo or stretch changed since the import") + "), " + what;
        PZf w = a.VDc();
        double s = a.V21(), end = a.qUE();
        Project.Place at = t == Tempo.Target.LIVE ? Project.place(a) : null; // its clip follows the new length
        double was = a.Ppp() - a.ioR();
        w.dHm(l.sample().emA(r.bpm()));
        double start = XL.dHm(w.emA(s));
        a.sxS(start);
        double len = XL.dHm(w.emA(end)) - start;
        jIm next = a.x3F(false);
        if (next != null) len = Math.min(len, next.ioR() - a.ioR());
        a.qyC(len);
        Project.fit(at, was, len);
        return "event tempo set, " + what + ", source " + r.source() + (t == Tempo.Target.UNPLACED ? ", before the event was placed" : "");
    }

    /** Tempo.lateApply's warp: 1 when stretched, then the warp map's seconds at content beats 0, 1, 16. */
    static double[] warp(jIm a) {
        PZf w = a.VDc();
        if (a.en_() || w == null) return new double[] {0};
        return new double[] {1, w.dHm(0.0), w.dHm(1.0), w.dHm(16.0)};
    }

    /** Mlq then lets the file name override the detected tempo; ours already weighed the name, so it stays. */
    // 6.2: the name override moved into the tempo job's arrive step, Phs.emA(Wq, D)
    @Hook(target = Phs.class, method = "emA(LWq;D)D", at = At.REPLACE_CALL,
            callOwner = Wq.class, call = "dHm(Ljava/lang/String;DDD)D", occurrence = 1, id = "tempo-name-pick")
    public static double namePick(Wq sample, String name, double detected, double min, double max) {
        Double ours = OURS.remove(sample);
        if (ours != null && ours == detected) return detected;
        return sample.dHm(name, detected, min, max);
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
    private static Job job(Wq sample, File file, Tempo.Params p, boolean onImport) {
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

    private static Tempo.Result detect(Wq sample, File file, Tempo.Params p) {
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

    static AudioDecoder.Source bitwigDecoder(Wq sample) {
        try {
            Method m = decoderOf;
            if (m == null) {
                m = Class.forName("io.github.fatyzzz.transients.BitwigDecoder").getDeclaredMethod("of", Wq.class);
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
