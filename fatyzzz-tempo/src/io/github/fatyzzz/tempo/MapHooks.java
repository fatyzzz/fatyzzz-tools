package io.github.fatyzzz.tempo;

import bitwig.obf.MZX; // an audio event's warp map: beI(Dr3) replace, Gef(D) seconds -> beat
import bitwig.obf.anN;
import bitwig.obf.aoP;
import bitwig.obf.drf;
import bitwig.obf.poA;
import com.bitwig.flt.document.core.iface.bMt;
import com.bitwig.ramona.core.dEy;
import com.bitwig.samplefile.Dr3;
import com.bitwig.samplefile.ijY;
import io.github.fatyzzz.tempo.core.Tempo;
import io.github.fatyzzz.tempo.core.TempoMap;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Tempo changes (README): after the import's own decision, the whole file's tempo map (TempoMap) is worked out in the
 * background and logged, always. With Settings "Tempo changes: Warp markers", a file with stable sections at different
 * tempos gets warp markers on the events its import made, so every beat lands on the event's grid: the event's tempo is
 * the first section's, sections are straight lines, ramps and jumps have a marker per beat. Written the way Detect Event
 * Tempo writes its warp (Tjg: MZX.beI(Dr3), then content start and length kept in seconds), only on events still
 * stretched with the single tempo the import gave them, in the import's undo step when the map is ready before the event
 * is placed (Bitwig places a copy of the event the import made, so the copy hook writes into that unplaced copy), else
 * once, on the placed events only, in one "Detect Tempo Map" step, and none when nothing changes. Called from Hooks
 * (prefetch, created, copied): no hooks of its own.
 */
final class MapHooks {
    private MapHooks() {}

    /** Content beats Hooks.warp samples (after its leading stretched flag). */
    private static final double[] PROBE = {0, 1, 16};

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fatyzzz-tempo-map");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** A file's map (null result: too short), and the import's tempo it started from. */
    private record Job(CompletableFuture<TempoMap.Result> map, CompletableFuture<Tempo.Result> imported) {}

    /** File key -> map job; a later import of the same file reuses it. */
    private static final Map<String, Job> JOBS = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Job> e) {
            return size() > 32;
        }
    });

    /** An event made from a mapped file before its map was ready: its warp then; origin: the event the import made (shared by its copies). */
    private record Pending(poA event, double[] warp, File file, Job job, poA origin) {}

    /** How long an unplaced copy of a pending event (the insert placing it, a drop) waits for the map: then it stays one undo step. */
    static final long COPY_WAIT_MS = 1500;

    /** Event -> its pending entry, for the event and its copies (a drag drops a copy of the preview). Empty between imports. */
    private static final Map<poA, Pending> PENDING = Collections.synchronizedMap(new IdentityHashMap<>());

    private static String key(File f) {
        return f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
    }

    /** The import's metadata step for a file (Hooks.prefetch): its map once the import's tempo is decided. */
    static void start(anN sample, File file, CompletableFuture<Tempo.Result> imported) {
        String k = key(file);
        synchronized (JOBS) {
            Job j = JOBS.get(k);
            if (j != null && !j.map().isCompletedExceptionally()) return;
            Tempo.Params p = Options.params();
            // after the import's decision: never competes with the 300 ms the import waits for ours
            CompletableFuture<TempoMap.Result> map = imported.handle((r, x) -> r).thenApplyAsync(r -> {
                try {
                    double hint = r != null && r.bpm() > 0 ? r.bpm() : -1;
                    TempoMap.Result m = TempoMap.detect(file, Hooks.bitwigDecoder(sample), hint, p.lo, p.hi);
                    if (m != null) Hooks.MOD.log("tempo map: " + file.getName() + ": " + m.log() + note(m, r));
                    return m;
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, POOL);
            Job job = new Job(map, imported);
            JOBS.put(k, job);
            map.whenComplete((m, x) -> {
                if (x != null) {
                    Hooks.MOD.log("tempo map: failed for " + file.getName(), x);
                    take(job);
                } else if (m != null && m.kind() == TempoMap.Kind.CHANGES) drf.EO().asyncExec(() -> late(job));
                else take(job);
            });
        }
    }

    /** The import's single tempo is not exact for a file whose tempo moves. */
    private static String note(TempoMap.Result m, Tempo.Result r) {
        if (m.single() || r == null || r.bpm() <= 0) return "";
        return String.format(Locale.ROOT, " (the import's %.3f is not exact for this file%s)", r.bpm(),
                Options.tempoChanges() == 1 && m.kind() == TempoMap.Kind.CHANGES ? "" : "; Tempo changes is Off, events keep it");
    }

    /** The import made an event from a file (Hooks.created, after its own tempo step). */
    static void created(poA a, File f) {
        if (Options.tempoChanges() == 0 || a == null || f == null) return;
        Job job = JOBS.get(key(f));
        if (job == null) return;
        Pending p = new Pending(a, Hooks.warp(a), f, job, a);
        CompletableFuture<TempoMap.Result> m = job.map();
        if (!m.isDone()) PENDING.put(a, p);
        else if (!m.isCompletedExceptionally() && m.join() != null && m.join().kind() == TempoMap.Kind.CHANGES)
            Hooks.MOD.log("tempo map: " + f.getName() + ": " + apply(p, m.join()) + " (in the import)");
    }

    /**
     * Bitwig copies an event (Hooks.copied, after the fields are copied). An unplaced copy of a pending event (a single-file
     * insert places a copy of the factory's event, a drop copies the drag preview) waits up to COPY_WAIT_MS for the map
     * and gets the markers now, inside the insert's undo step; the unplaced source too, for any later copy of it. Then the
     * whole family is done, so the late step skips it. Else the copy waits with it, with the source's warp at import.
     */
    static void copied(poA copy, poA src) {
        if (PENDING.isEmpty()) return;
        Pending p = PENDING.get(src);
        if (p == null || PENDING.containsKey(copy)) return;
        Pending c = new Pending(copy, p.warp(), p.file(), p.job(), p.origin());
        if (copy.waj() == null && copy.Ml2() != null) { // unplaced: a direct write lands in the insert's (or drop's) undo step
            TempoMap.Result m;
            try {
                m = p.job().map().get(COPY_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                PENDING.put(copy, c); // still running: the late step
                return;
            } catch (Exception e) {
                return; // failed: start logs it and drops the pending events
            }
            done(p.origin());
            if (m == null || m.kind() != TempoMap.Kind.CHANGES) return;
            if (src.waj() == null) apply(p, m); // never placed itself: no log line of its own
            Hooks.MOD.log("tempo map: " + c.file().getName() + ": " + apply(c, m) + " (in the import, before the event was placed)");
            return;
        }
        PENDING.put(copy, c);
    }

    /** An event and its copies are done: the map went in with the copy. */
    private static void done(poA origin) {
        synchronized (PENDING) {
            PENDING.values().removeIf(x -> x.origin() == origin);
        }
    }

    private static List<Pending> take(Job job) {
        List<Pending> out = new ArrayList<>();
        synchronized (PENDING) {
            PENDING.values().removeIf(p -> p.job() == job && out.add(p));
        }
        return out;
    }

    /**
     * UI thread, the map is ready: the events made before it. Once per final event: of an event and its copies, the placed
     * ones (TempoMap.lateTargets), in one undo step only when one of them changes; none placed: directly, as at creation.
     */
    private static void late(Job job) {
        Map<poA, List<Pending>> families = new LinkedHashMap<>();
        for (Pending p : take(job)) families.computeIfAbsent(p.origin(), k -> new ArrayList<>()).add(p);
        List<Pending> events = new ArrayList<>();
        for (List<Pending> f : families.values()) events.addAll(TempoMap.lateTargets(f, p -> p.event().waj() != null));
        if (events.isEmpty()) return;
        TempoMap.Result m = job.map().join();
        poA any = null;
        boolean refused = false;
        if (TempoMap.writable(m.markers()))
            for (Pending p : events) if (Tempo.target(p.event().waj() != null, p.event().Ml2() != null) == Tempo.Target.LIVE && untouched(p)) any = p.event();
        try {
            if (any != null) {
                if (any.BBg(bMt.class) instanceof bMt doc) doc.FCy();
                if (!any.beI("Detect Tempo Map", new dEy[0])) {
                    any = null;
                    refused = true;
                }
            }
            for (Pending p : events) {
                Tempo.Target t = Tempo.target(p.event().waj() != null, p.event().Ml2() != null);
                if (t == Tempo.Target.LIVE && refused) continue; // no undo step: leave it
                // any == null and not refused: no live event changes, so apply only logs why
                Hooks.MOD.log("tempo map: " + p.file().getName() + ": " + (t == Tempo.Target.GONE ? "event gone" : apply(p, m))
                        + (t == Tempo.Target.UNPLACED ? " (before the event was placed)" : " (after the import)"));
            }
        } catch (Throwable x) {
            Hooks.MOD.log("tempo map: writing warp markers failed, events keep one tempo", x);
        } finally {
            if (any != null) any.xgz();
        }
    }

    /**
     * Still the single tempo the import gave it: stretched, and its warp at content beats 0, 1, 16 on one straight line
     * of the warp it had then, or of ours (Hooks' late tempo may have come in between).
     */
    private static boolean untouched(Pending p) {
        double[] now = Hooks.warp(p.event()), then = p.warp();
        if (now.length < 4 || now[0] != 1 || then.length < 4 || then[0] != 1) return false;
        Tempo.Result r = p.job().imported().getNow(null);
        double ours = r != null ? r.bpm() : -1, before = then[3] > 0 ? 60 * PROBE[2] / then[3] : -1;
        double[] sec = {now[1], now[2], now[3]};
        return TempoMap.untouched(PROBE, sec, before, ours);
    }

    /** The map's warp markers onto one event (see the class comment). Returns what it did, for the log. */
    private static String apply(Pending p, TempoMap.Result m) {
        poA a = p.event();
        if (!untouched(p)) return "left as it is (not stretched, or its tempo changed since the import), " + m.log();
        double[][] mk = m.markers();
        if (!TempoMap.writable(mk)) return "left as it is (no usable markers), " + m.log();
        List<ijY> list = new ArrayList<>(mk.length);
        for (double[] x : mk) list.add(new ijY(x[0], x[1])); // (content beat, seconds in the file)
        Dr3 d = new Dr3(list);
        if (!d.beI()) return "left as it is (Bitwig refused the markers), " + m.log();
        MZX w = a.Ml2();
        double s = a.odI(), end = a.oHY(); // the content's seconds before, kept
        w.beI(d);
        double start = aoP.beI(w.Gef(s));
        a.CKj(start);
        double len = aoP.beI(w.Gef(end)) - start;
        poA next = a.iMb(false);
        if (next != null) len = Math.min(len, next.ie() - a.ie());
        a.Bqk(len);
        return String.format(Locale.ROOT, "%d warp markers, event tempo %.2f (first section), %s", mk.length, m.first(), m.log());
    }
}
