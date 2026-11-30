package io.github.fatyzzz.tempo;

import bitwig.obf.dgR; // a document's undo manager: beI(jyE) of an object in it, Hqm() its history, GwM() in undo/redo, PJ3() a change is open
import bitwig.obf.dhb; // one undo step: appendChanges(Runnable) reopens it for more changes, BBg() is the latest step, MgQ() undone
import bitwig.obf.diF; // an undo history: wGt() its latest step
import bitwig.obf.drf;
import bitwig.obf.poA;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The undo step that placed an event, so a change that comes late (our tempo, the tempo map) goes into the import's
 * step instead of one of its own. Bitwig does the same with a file's tempo (Mlq gets the import's step and calls
 * dhQ.appendChanges): dhb.appendChanges reopens a closed step, runs the change, closes it again. Only while that step is
 * still the latest one: a user's action since (or an undo of the import) means the change gets its own step, never
 * merged into someone else's.
 */
final class ImportStep {
    private ImportStep() {}

    /** Event -> the step that placed it (null while not placed yet). */
    private static final Map<poA, dhb> STEPS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "fatyzzz-tempo-step");
        t.setDaemon(true);
        return t;
    });
    static final long POLL_MS = 50, POLL_N = 200;

    /**
     * An event waiting for a late change: once it is placed, its document's latest step is the one that placed it (looked up
     * on the next UI task, then every POLL_MS until it is placed and no change is open, at most POLL_N times; append looks
     * too, while that runs).
     */
    static void watch(poA a) {
        if (a == null || STEPS.containsKey(a)) return;
        STEPS.put(a, null);
        poll(a, 0);
    }

    /** Run once the event is placed and its step known (UI thread); never when that isn't found within the polls. */
    private static final Map<poA, Runnable> ON_PLACED = Collections.synchronizedMap(new WeakHashMap<>());

    /** watch, then placed on the UI thread once a is placed (Tempo changes: Project tempo waits for the placed event). */
    static void watch(poA a, Runnable placed) {
        if (a == null) return;
        ON_PLACED.put(a, placed);
        boolean known = STEPS.get(a) != null;
        watch(a);
        if (known) drf.EO().asyncExec(() -> fire(a));
    }

    private static void fire(poA a) {
        Runnable r = ON_PLACED.remove(a);
        if (r == null) return;
        try {
            r.run();
        } catch (Throwable t) {
            Hooks.MOD.log("tempo: a change after placing an event failed", t);
        }
    }

    private static void poll(poA a, int n) {
        drf.EO().asyncExec(() -> {
            if (STEPS.get(a) != null || capture(a) != null) {
                fire(a);
                return;
            }
            if (n < POLL_N) TIMER.schedule(() -> poll(a, n + 1), POLL_MS, TimeUnit.MILLISECONDS);
            else { // gave up: a late change gets its own step (append must not take a later step)
                STEPS.remove(a);
                if (a.waj() != null) fire(a); // placed, step not found: the change gets a step of its own
                else ON_PLACED.remove(a);
            }
        });
    }

    /** UI thread: a placed event's document's latest step, the one that placed it when called right after; null if not yet. */
    private static dhb capture(poA a) {
        try {
            if (a.waj() == null) return null;
            dgR u = dgR.beI((com.bitwig.ramona.core.jyE) a); // the static lookup (beI(ytz) is an instance method)
            diF h = u == null || u.GwM() || u.PJ3() ? null : u.Hqm();
            dhb s = h == null ? null : h.wGt();
            if (s != null) STEPS.put(a, s);
            return s;
        } catch (Throwable t) {
            Hooks.MOD.log("tempo: can't read the undo step of a new event, a late change gets its own", t);
            return null;
        }
    }

    /** UI thread: runs change inside the step that placed a, if it is still the latest; false (nothing run) otherwise. */
    static boolean append(poA a, Runnable change) {
        dhb s = a == null ? null : STEPS.get(a);
        if (s == null && a != null && STEPS.containsKey(a)) s = capture(a); // placed less than POLL_MS ago: not polled yet
        dgR u = s == null ? null : s.byf();
        String no = s == null ? "its placing step is not known" : u == null || u.GwM() || u.PJ3() ? "a change or undo is running"
                : s.MgQ() ? "the import was undone" : !s.BBg() ? "an undo step came after the import" : null;
        if (no != null) {
            Hooks.MOD.log("tempo: a late change gets its own undo step: " + no);
            return false;
        }
        s.appendChanges(change);
        return true;
    }

    /** The same step placed a and b (both known). */
    static boolean same(poA a, poA b) {
        dhb s = STEPS.get(a);
        return s != null && s == STEPS.get(b);
    }
}
