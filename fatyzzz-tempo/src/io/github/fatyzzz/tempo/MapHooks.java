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
import io.github.fatyzzz.tempo.core.MapCache;
import io.github.fatyzzz.tempo.core.ProjectTempo;
import io.github.fatyzzz.tempo.core.Tempo;
import io.github.fatyzzz.tempo.core.TempoMap;
import io.github.fatyzzz.transients.core.AudioDecoder;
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
 * background and logged, always. With "Tempo changes: Off" (default), a file with tempo changes gets one tempo on the
 * events its import made: the first section's (TempoMap.Result.eventTempo), so its start lines up with the project grid,
 * not the whole-file estimate. With Settings "Tempo changes: Warp markers", a file with stable sections at different
 * tempos gets warp markers on the events its import made, so every beat lands on the event's grid: the event's tempo is
 * the first section's, sections are straight lines, ramps and jumps have a marker per beat. Written the way Detect Event
 * Tempo writes its warp (Tjg: MZX.beI(Dr3), then content start and length kept in seconds), only on events still
 * stretched with the single tempo the import gave them, in the import's undo step when the map is ready before the event
 * is placed (Bitwig places a copy of the event the import made, so the copy hook writes into that unplaced copy), else
 * once, on the placed events only, in one "Detect Tempo Map" step, and none when nothing changes. With "Tempo changes:
 * Project tempo", the same markers and the project's tempo follows them (Project), so the audio plays unstretched: only
 * on placed events (the project tempo needs the event on its track), once the maps of all files of the import are done,
 * and only when that's unambiguous (ProjectTempo.refusal); else the events get what Off gives and a toast says why.
 * Called from Hooks (prefetch, created, copied): no hooks of its own.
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
    private record Job(CompletableFuture<TempoMap.Result> map, CompletableFuture<Tempo.Result> imported, anN sample, boolean snap) {}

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

    /** The files one import brings (start calls less than Hooks.BURST_GAP_MS apart): Project tempo decides once for all of them. */
    private static final class Burst {
        final List<Job> jobs = new ArrayList<>();
        boolean decided, written;
        String why; // the decision: null when the project tempo may follow
    }

    private static Burst burst;
    private static long lastStart;
    private static final Map<Job, Burst> BURSTS = Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static void join(Job j) {
        synchronized (BURSTS) {
            long now = System.currentTimeMillis();
            if (burst == null || now - lastStart > Hooks.BURST_GAP_MS) burst = new Burst();
            lastStart = now;
            if (!burst.jobs.contains(j)) burst.jobs.add(j);
            BURSTS.put(j, burst);
        }
    }

    /**
     * The job's map, and those of the files of its import, are done (Project tempo needs them all).
     * shortcut: a file whose start comes after the others' maps finished (an import spread over more than a map's time)
     * isn't counted; fine for a drop, which starts them all at once.
     */
    private static boolean ready(Job j) {
        if (!j.map().isDone()) return false;
        Burst b = BURSTS.get(j);
        synchronized (BURSTS) {
            if (b != null) for (Job x : b.jobs) if (!x.map().isDone()) return false;
        }
        return true;
    }

    private static CompletableFuture<?> allMaps(Job j) {
        Burst b = BURSTS.get(j);
        synchronized (BURSTS) {
            return b == null ? j.map() : CompletableFuture.allOf(b.jobs.stream().map(Job::map).toArray(CompletableFuture[]::new));
        }
    }

    /** Songs with tempo changes among the files of j's import (stems of one song count once: ProjectTempo.songs). */
    private static int changeMaps(Job j) {
        Burst b = BURSTS.get(j);
        List<TempoMap.Result> maps = new ArrayList<>();
        synchronized (BURSTS) {
            for (Job x : b == null ? List.of(j) : b.jobs) {
                TempoMap.Result m = x.map().isDone() && !x.map().isCompletedExceptionally() ? x.map().join() : null;
                if (m != null && m.kind() == TempoMap.Kind.CHANGES) maps.add(m);
            }
        }
        return ProjectTempo.songs(maps);
    }

    private static String key(File f) {
        return f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
    }

    /** The import's metadata step for a file (Hooks.prefetch): its map once the import's tempo is decided. */
    static void start(anN sample, File file, CompletableFuture<Tempo.Result> imported) {
        String k = key(file);
        synchronized (JOBS) {
            Job j = JOBS.get(k);
            if (j != null && !j.map().isCompletedExceptionally()) {
                join(j);
                return;
            }
            Tempo.Params p = Options.params();
            // after the import's decision: never competes with the 300 ms the import waits for ours
            CompletableFuture<TempoMap.Result> map = imported.handle((r, x) -> r).thenApplyAsync(r -> {
                try {
                    double hint = r != null && r.bpm() > 0 ? r.bpm() : -1;
                    TempoMap.Result m = MapCache.read(CACHE, file);
                    boolean hit = m != null;
                    if (!hit) {
                        m = TempoMap.detect(file, Hooks.bitwigDecoder(sample), hint, p.lo, p.hi);
                        if (m != null) store(file, m);
                    }
                    if (m != null) Hooks.MOD.log("tempo map: " + file.getName() + ": " + m.log() + note(m, r, p.snap) + (hit ? " [cached]" : ""));
                    return m;
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, POOL);
            Job job = new Job(map, imported, sample, p.snap);
            JOBS.put(k, job);
            join(job);
            map.whenComplete((m, x) -> {
                if (x != null) {
                    Hooks.MOD.log("tempo map: failed for " + file.getName(), x);
                    take(job);
                } else if (m != null && m.kind() == TempoMap.Kind.CHANGES) {
                    if (Options.tempoChanges() == 2) allMaps(job).whenComplete((y, z) -> drf.EO().asyncExec(() -> late(job)));
                    else drf.EO().asyncExec(() -> late(job));
                } else take(job);
            });
        }
    }

    // ---- disk cache: a relaunch would take the whole decode again (~2.5 s for a song), so the map came after the import

    /** Cache folder: Library/Caches (macOS), LOCALAPPDATA (Windows), XDG cache (Linux). */
    private static final File CACHE = cacheDir();

    private static File cacheDir() {
        String home = System.getProperty("user.home"), os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return new File(System.getenv().getOrDefault("LOCALAPPDATA", home), "fatyzzz-tempo/maps");
        if (os.contains("mac")) return new File(home, "Library/Caches/fatyzzz-tempo/maps");
        String x = System.getenv("XDG_CACHE_HOME");
        return new File(x != null && !x.isEmpty() ? x : home + "/.cache", "fatyzzz-tempo/maps");
    }

    /** Keyed by the file only (MapCache), so Set Project Tempo from Track finds it after a relaunch. */
    private static void store(File f, TempoMap.Result m) {
        try {
            MapCache.write(CACHE, f, m);
        } catch (Exception e) {
            Hooks.MOD.log("tempo map: can't write the cache for " + f.getName(), e);
        }
    }

    /** The file's map, while it is still being worked out; else null. */
    static CompletableFuture<TempoMap.Result> running(File f) {
        Job j = JOBS.get(key(f));
        return j != null && !j.map().isDone() ? j.map() : null;
    }

    /** The file's finished map gives its events their tempo (first section or markers): a late whole-file tempo is not needed. */
    static boolean takes(File f) {
        Job j = JOBS.get(key(f));
        TempoMap.Result m = j == null || !j.map().isDone() || j.map().isCompletedExceptionally() ? null : j.map().join();
        return m != null && m.kind() == TempoMap.Kind.CHANGES && (Options.tempoChanges() != 1 || TempoMap.writable(m.markers()));
    }

    /** The import's single tempo is not exact for a file whose tempo moves. */
    private static String note(TempoMap.Result m, Tempo.Result r, boolean snap) {
        if (m.single() || r == null || r.bpm() <= 0) return "";
        String off;
        if (Options.tempoChanges() >= 1 && m.kind() == TempoMap.Kind.CHANGES) off = "";
        else {
            double e = eventTempo(m, r, snap);
            off = e == r.bpm() ? "; Tempo changes is Off, events keep it" + (m.kind() == TempoMap.Kind.CHANGES ? " (the " + r.source() + "'s tempo, near the first section)" : "")
                    : String.format(Locale.ROOT, "; Tempo changes is Off, events get %.2f (first section)", e);
        }
        return String.format(Locale.ROOT, " (the import's %.3f is not exact for this file%s)", r.bpm(), off);
    }

    /** Tempo changes Off: the events' one tempo (the import's when it stands). */
    private static double eventTempo(TempoMap.Result m, Tempo.Result r, boolean snap) {
        double bpm = r != null ? r.bpm() : -1;
        boolean author = r != null && ("tag".equals(r.source()) || "name".equals(r.source()));
        return m.eventTempo(bpm, author, snap);
    }

    /**
     * Will apply change this event? Still the import's tempo, and markers to write (mode 1, 2: Warp markers, Project
     * tempo) or a tempo other than its own (0, Off; its own may still be Bitwig's: a late whole-file tempo waits for the
     * map and is skipped for it).
     */
    private static boolean changes(Pending p, TempoMap.Result m, int mode) {
        if (!untouched(p)) return false;
        if (mode >= 1) return TempoMap.writable(m.markers());
        double e = eventTempo(m, p.job().imported().getNow(null), p.job().snap());
        double[] w = Hooks.warp(p.event());
        double now = w.length >= 4 && w[3] > w[1] ? 60 * PROBE[2] / (w[3] - w[1]) : -1;
        return e > 0 && (now <= 0 || Math.abs(e - now) > 0.0005);
    }

    /** The import made an event from a file (Hooks.created, after its own tempo step). */
    static void created(poA a, File f) {
        if (a == null || f == null) return;
        Job job = JOBS.get(key(f));
        if (job == null) return;
        Pending p = new Pending(a, Hooks.warp(a), f, job, a);
        CompletableFuture<TempoMap.Result> m = job.map();
        int mode = Options.tempoChanges();
        if (!m.isDone()) pend(p);
        else if (!m.isCompletedExceptionally() && m.join() != null && m.join().kind() == TempoMap.Kind.CHANGES) {
            if (mode == 2) pend(p); // the project tempo needs the placed event: late, once placed
            else Hooks.MOD.log("tempo map: " + f.getName() + ": " + apply(p, m.join(), mode) + " (in the import)");
        }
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
        int mode = Options.tempoChanges();
        if (mode != 2 && copy.waj() == null && copy.Ml2() != null) { // unplaced: a direct write lands in the insert's (or drop's) undo step
            TempoMap.Result m;
            try {
                m = p.job().map().get(COPY_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                pend(c); // still running: the late step
                return;
            } catch (Exception e) {
                return; // failed: start logs it and drops the pending events
            }
            done(p.origin());
            if (m == null || m.kind() != TempoMap.Kind.CHANGES) return;
            if (src.waj() == null) apply(p, m, mode); // never placed itself: no log line of its own
            Hooks.MOD.log("tempo map: " + c.file().getName() + ": " + apply(c, m, mode) + " (in the import, before the event was placed)");
            return;
        }
        pend(c);
    }

    private static void pend(Pending p) {
        PENDING.put(p.event(), p);
        if (Options.tempoChanges() == 2) ImportStep.watch(p.event(), () -> placed(p.event()));
        else ImportStep.watch(p.event());
    }

    /** Project tempo: a waiting event is placed (UI thread); its map and its import's done: now. Else the last map does it. */
    private static void placed(poA a) {
        Pending p = PENDING.get(a);
        if (p != null && ready(p.job())) late(p.job());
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
     * ones (TempoMap.lateTargets), only when one of them changes: in the import's undo step while that is the latest one
     * (ImportStep), else in one step of its own; none placed: directly, as at creation. Project tempo: only once an event
     * is placed and all maps of the import are done (placed, start call again), then decides (project) for the import.
     */
    private static void late(Job job) {
        int mode = Options.tempoChanges();
        if (mode == 2) {
            TempoMap.Result r = job.map().getNow(null);
            if (!ready(job) || r == null || r.kind() != TempoMap.Kind.CHANGES) return;
            boolean placed = false;
            synchronized (PENDING) {
                for (Pending p : PENDING.values()) placed |= p.job() == job && p.event().waj() != null;
            }
            if (!placed) return; // placing calls again
        }
        Map<poA, List<Pending>> families = new LinkedHashMap<>();
        for (Pending p : take(job)) families.computeIfAbsent(p.origin(), k -> new ArrayList<>()).add(p);
        List<Pending> events = new ArrayList<>();
        for (List<Pending> f : families.values()) events.addAll(TempoMap.lateTargets(f, p -> p.event().waj() != null));
        if (events.isEmpty()) return;
        TempoMap.Result m = job.map().join();
        poA any = null;
        boolean refused = false;
        for (Pending p : events) if (Tempo.target(p.event().waj() != null, p.event().Ml2() != null) == Tempo.Target.LIVE && changes(p, m, mode)) any = p.event();
        final poA target = mode == 2 ? any : null;
        String why = target == null ? null : project(job, target);
        int eff = mode == 2 && (target == null || why != null) ? 0 : mode;
        boolean write = eff == 2 && firstWrite(job); // stems of one song: markers on each, the project tempo from the first
        if (eff != mode) { // Off instead: does anything change then?
            any = null;
            for (Pending p : events) if (Tempo.target(p.event().waj() != null, p.event().Ml2() != null) == Tempo.Target.LIVE && changes(p, m, 0)) any = p.event();
        }
        Runnable all = () -> {
            for (Pending p : events) {
                Tempo.Target t = Tempo.target(p.event().waj() != null, p.event().Ml2() != null);
                Hooks.MOD.log("tempo map: " + p.file().getName() + ": " + (t == Tempo.Target.GONE ? "event gone" : apply(p, m, eff))
                        + (t == Tempo.Target.UNPLACED ? " (before the event was placed)" : " (after the import)"));
            }
            if (write) Hooks.MOD.log("tempo map: " + Project.write(target));
        };
        try {
            boolean one = any != null;
            for (Pending p : events) if (one && p.event().waj() != null && !ImportStep.same(any, p.event())) one = false;
            if (one && ImportStep.append(any, () -> {
                Hooks.MOD.log("tempo map: in the import's undo step:");
                all.run();
            })) {
                any = null; // closed by append
                return;
            }
            if (any != null) {
                if (any.BBg(bMt.class) instanceof bMt doc) doc.FCy();
                if (!any.beI(eff == 2 ? "Set Project Tempo from Track" : eff == 1 ? "Detect Tempo Map" : "Detect Event Tempo", new dEy[0])) {
                    any = null;
                    refused = true;
                }
            }
            if (refused) { // no undo step: leave the live events, the rest only logs
                for (Pending p : events) if (Tempo.target(p.event().waj() != null, p.event().Ml2() != null) != Tempo.Target.LIVE)
                    Hooks.MOD.log("tempo map: " + p.file().getName() + ": " + (Tempo.target(p.event().waj() != null, p.event().Ml2() != null) == Tempo.Target.GONE ? "event gone" : apply(p, m, eff)));
                return;
            }
            all.run(); // any == null: no live event changes, so apply only logs why
        } catch (Throwable x) {
            Hooks.MOD.log("tempo map: writing warp markers failed, events keep one tempo", x);
        } finally {
            if (any != null) any.xgz();
        }
    }

    /**
     * Project tempo, once per import (UI thread, target placed, all its maps done): null when the project's tempo may
     * follow target (ProjectTempo.refusal), else why not, toasted once; the other files of the import get the same answer.
     */
    private static String project(Job job, poA target) {
        Burst b = BURSTS.get(job);
        String why;
        synchronized (BURSTS) {
            if (b != null && b.decided) return b.why;
        }
        try {
            Project.Check c = Project.check(target);
            why = ProjectTempo.refusal(changeMaps(job), c.automated(), c.onTimeline(), c.others());
        } catch (Throwable t) {
            Hooks.MOD.log("tempo map: can't read the project tempo", t);
            why = "the project tempo can't be read";
        }
        synchronized (BURSTS) {
            if (b != null) {
                b.decided = true;
                b.why = why;
            }
        }
        if (why != null) {
            Hooks.MOD.log("tempo map: project tempo not changed: " + why + "; the events get what Tempo changes Off gives");
            bml.notifications.Notifications.toast("Project tempo not changed: " + why + ". Use right-click \u2192 Set Project Tempo from Track");
        }
        return why;
    }

    private static boolean firstWrite(Job job) {
        Burst b = BURSTS.get(job);
        synchronized (BURSTS) {
            if (b == null) return true;
            boolean first = !b.written;
            b.written = true;
            return first;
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

    /** The map onto one event (see the class comment): markers, or with Tempo changes Off one tempo. Returns what it did, for the log. */
    private static String apply(Pending p, TempoMap.Result m, int mode) {
        poA a = p.event();
        if (!untouched(p)) return "left as it is (not stretched, or its tempo changed since the import), " + m.log();
        if (mode == 0) {
            if (!changes(p, m, 0)) return "left as it is (Tempo changes is Off, the import's tempo stands), " + m.log();
            double e = eventTempo(m, p.job().imported().getNow(null), p.job().snap());
            write(a, p.job().sample().Gef(e), p.origin());
            return String.format(Locale.ROOT, "event tempo %.2f (first section, as Tempo changes Off), %s", e, m.log());
        }
        return markers(a, m, p.origin());
    }

    /** The map's warp markers onto the event (Warp markers, Project tempo, Set Project Tempo from Track). For the log. */
    static String markers(poA a, TempoMap.Result m, poA origin) {
        double[][] mk = m.markers();
        if (!TempoMap.writable(mk)) return "left as it is (no usable markers), " + m.log();
        List<ijY> list = new ArrayList<>(mk.length);
        for (double[] x : mk) list.add(new ijY(x[0], x[1])); // (content beat, seconds in the file)
        Dr3 d = new Dr3(list);
        if (!d.beI()) return "left as it is (Bitwig refused the markers), " + m.log();
        write(a, d, origin);
        return String.format(Locale.ROOT, "%d warp markers, event tempo %.2f (first section), %s", mk.length, m.first(), m.log());
    }

    /** The file's finished map, from this session or the disk cache (Set Project Tempo from Track); else null (not worked out yet). */
    static TempoMap.Result known(File f) {
        Job j = JOBS.get(key(f));
        TempoMap.Result m = j == null ? null : j.map().getNow(null);
        return m != null ? m : MapCache.read(CACHE, f);
    }

    /** The file's map worked out now off the UI thread (and cached), hint: the event's tempo (its octave). Null result: too short. */
    static CompletableFuture<TempoMap.Result> detectNow(File f, AudioDecoder.Source decoder, double hint) {
        Tempo.Params p = Options.params();
        return CompletableFuture.supplyAsync(() -> {
            try {
                TempoMap.Result m = MapCache.read(CACHE, f);
                if (m != null) return m;
                m = TempoMap.detect(f, decoder, hint, p.lo, p.hi);
                if (m != null) {
                    store(f, m);
                    Hooks.MOD.log("tempo map: " + f.getName() + ": " + m.log() + " (worked out for Set Project Tempo from Track)");
                }
                return m;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, POOL);
    }

    /** A new warp onto the event, as Detect Event Tempo does: content start and length kept in seconds (not past the next event). */
    private static void write(poA a, Dr3 d, poA origin) {
        MZX w = a.Ml2();
        double s = a.odI(), end = a.oHY(); // the content's seconds before, kept
        Project.Place at = Project.place(a); // its clip, before the length changes
        double was = a.oiY() - a.ie();
        w.beI(d);
        double start = aoP.beI(w.Gef(s));
        a.CKj(start);
        double len = aoP.beI(w.Gef(end)) - start;
        poA next = a.iMb(false);
        if (next != null) len = Math.min(len, next.ie() - a.ie());
        a.Bqk(len);
        Project.fit(at, was, len);
        trim(a, origin);
    }

    private static java.lang.reflect.Method trimHook;
    private static boolean noTrim;

    /**
     * fatyzzz Trim's kick-grid step ran at the import with the import's tempo: it runs again on the new one, in this
     * undo step (its GapHooks.retempo; it acts only on events its import aligned, once). By reflection: Trim is optional.
     */
    private static void trim(poA a, poA origin) {
        if (noTrim) return;
        try {
            if (trimHook == null) trimHook = Class.forName("io.github.fatyzzz.trim.GapHooks").getMethod("retempo", Object.class, Object.class);
            trimHook.invoke(null, a, origin);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (trimHook == null) noTrim = true; // not installed
        }
    }
}
