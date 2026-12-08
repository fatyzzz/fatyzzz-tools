package io.github.fatyzzz.tempo;

import bitwig.obf.wLm; // automation points: byf() its events (IET.xDy() is a different list, always 0 here)
import bitwig.obf.tSF; // an arranger clip (its events play inside it)
import bitwig.obf.MQH; // a track: CGR() its arranger timeline
import bitwig.obf.wOq;
import bitwig.obf.cKm;
import bitwig.obf.fH;
import bitwig.obf.dnw; // an automation lane
import bitwig.obf.jIm;
import bitwig.obf.TQH; // a track's arranger timeline: Gef(from, to, ckR, RYp, ee) walks the events playing in a range
import com.bitwig.flt.document.core.iface.aHT;
import com.bitwig.flt.document.core.master.rYr; // the project: jPe() its master, sCA(v3r, from, to) Apply Tempo Curve to Arranger
import io.github.fatyzzz.tempo.core.TempoMap;

/**
 * "Tempo changes: Project tempo" and Set Project Tempo from Track (README): the project's tempo follows an event's warp,
 * written by Bitwig's own Apply Tempo Curve to Arranger (TzU.sCA -> CmH.Gef with master.lbk): over the event's range,
 * on its track's timeline, a step of tempo per warp segment (its beats over its minutes), replacing the tempo
 * automation in that range only. The warp then plays at ratio 1 everywhere: the audio isn't stretched and its beats
 * are the project's (core.ProjectTempo models it). Inside the caller's undo step: sCA's own step nests in it.
 */
final class Project {
    private Project() {}

    /** What a write over the event's range meets: is it on its track's timeline, tempo automation already, other audio overlapping. */
    record Check(boolean onTimeline, boolean automated, int others) {}

    /** Where its track timeline plays an event: arranger beats, and the arranger clip it plays in (null: none). */
    record Place(double start, double end, tSF clip) {}

    private static final double ALL = 1e7; // beats: the whole timeline

    /**
     * UI thread: the event's place on its track timeline (the walk Bitwig's write makes, so a launcher clip's event
     * isn't on it: null). The event's own ie()/oiY() are inside its clip, not arranger beats.
     */
    static Place place(jIm a) {
        rYr p = a.Wdk();
        if (p == null || a.pav() == null || !(a.KYe(MQH.class) instanceof MQH t)) return null; // waj null: an import's copy, not placed yet
        // 6.2: the arranger selection is no longer a tempo map (fH), it has one
        Place[] out = {null};
        t.sP().emA(-ALL, ALL, wOq.Yri, (ev, x, i, start, d6, len, d10, d12, b, d14, d16) -> {
            if (ev == a && out[0] == null) out[0] = new Place(start, start + len, x instanceof tSF c ? c : null);
        }, fH.dHm(p.fJV().lLG()));
        return out[0];
    }

    /** UI thread, a placed event. */
    static Check check(jIm a) {
        Place at = place(a);
        if (at == null) return new Check(false, false, 0);
        rYr p = a.Wdk();
        int[] others = {0};
        // every other event Bitwig's write would follow too
        ((MQH) a.KYe(MQH.class)).sP().emA(at.start(), at.end(), wOq.Yri, (ev, x, i, start, d6, len, d10, d12, b, d14, d16) -> {
            if (ev != a && ev instanceof jIm && start < at.end() - 1e-9 && start + len > at.start() + 1e-9) others[0]++;
        }, fH.dHm(p.fJV().lLG()));
        return new Check(true, points(p) > 0, others[0]);
    }

    /**
     * A new warp changed the event's length from was to len beats: the arranger clip that was just this event (as an
     * import makes it) follows, up to the next audio on the lane, so a song that got longer isn't cut at the clip's end.
     */
    static void fit(Place at, double was, double len) {
        if (at == null || at.clip() == null) return;
        tSF c = at.clip();
        double s = c.ioR();
        if (Math.abs(s - at.start()) > 1e-6 || Math.abs(c.Ppp() - at.end()) > 1e-6 || Math.abs(at.end() - at.start() - was) > 1e-6) return;
        double[] next = {ALL};
        ((MQH) c.KYe(MQH.class)).sP().emA(at.end() - 1e-6, ALL, wOq.Yri, (ev, x, i, start, d6, l, d10, d12, b, d14, d16) -> {
            if (x != c && start >= at.end() - 1e-6) next[0] = Math.min(next[0], start);
        }, fH.dHm(c.Wdk().fJV().lLG()));
        c.qyC(Math.min(len, next[0] - s));
    }

    /** How many points the project's tempo automation has (0: no lane yet). */
    static int points(rYr p) {
        var master = p.kkq();
        dnw lane = master.aGw().Yri((aHT) master.oQO().gYF());
        return lane == null ? 0 : ((wLm) lane.Ori().sWl()).qyC().size();
    }

    /**
     * Set Project Tempo from Track (TempoActions), on demand, one undo step: per selected event (on a track timeline),
     * its file's tempo map as warp markers when the event still has one tempo (a warp of its own stays), then the
     * project tempo from its warp over its range, replacing the tempo automation there only. The map: this session's or
     * the disk cache's (MapHooks.known); a file never worked out is analysed now, off the UI thread, with a toast, and
     * the write follows on the UI thread.
     */
    static void fromTrack(java.util.List<jIm> events) {
        java.util.List<jIm> todo = live(events);
        if (todo.isEmpty()) {
            toast(events.isEmpty() ? "select an audio event on a track and use its right-click menu (the Commander gives no selection)" : "the event isn't on a track timeline (or isn't stretched)");
            return;
        }
        java.util.Map<jIm, TempoMap.Result> maps = java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());
        java.util.List<java.util.concurrent.CompletableFuture<?>> work = new java.util.ArrayList<>();
        for (jIm a : todo) {
            java.io.File f = file(a);
            if (f == null || !oneTempo(a)) continue;
            TempoMap.Result m = MapHooks.known(f);
            if (m != null) maps.put(a, m);
            else work.add(MapHooks.detectNow(f, Hooks.refDecoder(a.PPc()), tempo(a)).thenAccept(r -> { if (r != null) maps.put(a, r); }));
        }
        if (work.isEmpty()) {
            write(todo, maps);
            return;
        }
        bml.notifications.Notifications.toast("fatyzzz Tempo: analysing the tempo map of " + (work.size() == 1 ? "the file" : work.size() + " files") + "\u2026");
        java.util.concurrent.CompletableFuture.allOf(work.toArray(java.util.concurrent.CompletableFuture[]::new)).whenComplete((v, x) -> cKm.lRd().asyncExec(() -> {
            if (x != null) Hooks.MOD.log("tempo: Set Project Tempo from Track: a tempo map failed, that event keeps its warp", x);
            java.util.List<jIm> still = live(todo); // the user may have moved on meanwhile
            if (still.isEmpty()) toast("the event is gone");
            else write(still, maps);
        }));
    }

    /** Placed, stretched events on a track timeline, in time order. UI thread. */
    private static java.util.List<jIm> live(java.util.List<jIm> events) {
        java.util.List<jIm> todo = new java.util.ArrayList<>();
        for (jIm a : events) if (a.pav() != null && a.VDc() != null && check(a).onTimeline()) todo.add(a);
        todo.sort(java.util.Comparator.comparingDouble(jIm::ioR));
        return todo;
    }

    private static java.io.File file(jIm a) {
        return a.PPc() == null ? null : a.PPc().Ni2();
    }

    /** The tempo of an event with one tempo (oneTempo): content beats 0 to 16 over their seconds. */
    private static double tempo(jIm a) {
        double[] w = Hooks.warp(a);
        return w[3] > w[1] ? 60 * 16 / (w[3] - w[1]) : -1;
    }

    /** One undo step: maps with tempo changes as markers onto events still at one tempo, then the project tempo from each. */
    private static void write(java.util.List<jIm> todo, java.util.Map<jIm, TempoMap.Result> maps) {
        java.util.List<jIm> open = new java.util.ArrayList<>();
        int mapped = 0;
        try {
            for (jIm a : todo) {
                if (a.KYe(com.bitwig.flt.document.core.iface.tvR.class) instanceof com.bitwig.flt.document.core.iface.tvR doc) doc.fJ3();
                if (a.dHm("Set Project Tempo from Track", new com.bitwig.ramona.core.Crr[0])) open.add(a); // nested: one undo step
            }
            for (jIm a : open) {
                java.io.File f = file(a);
                TempoMap.Result m = maps.get(a);
                if (f != null && m != null && m.kind() == TempoMap.Kind.CHANGES && oneTempo(a)) {
                    Hooks.MOD.log("tempo map: " + f.getName() + ": " + MapHooks.markers(a, m, a) + " (Set Project Tempo from Track)");
                    mapped++;
                }
                Hooks.MOD.log("tempo map: " + write(a));
            }
        } catch (Throwable t) {
            Hooks.MOD.log("tempo: Set Project Tempo from Track failed", t);
            toast("project tempo not changed: " + t);
            return;
        } finally {
            for (int i = open.size() - 1; i >= 0; i--) open.get(i).ijj();
        }
        toast(open.isEmpty() ? "project tempo not changed: Bitwig refused the undo step"
                : "project tempo follows " + (open.size() == 1 ? "the event" : open.size() + " events")
                        + (mapped > 0 ? " (tempo map of " + mapped + " files)" : ""));
    }

    /** Stretched with one tempo: content beats 0, 1, 16 on a line (its warp is Bitwig's, or Off's, not markers). */
    private static boolean oneTempo(jIm a) {
        double[] w = Hooks.warp(a);
        return w.length == 4 && w[0] == 1 && Math.abs((w[3] - w[1]) - 16 * (w[2] - w[1])) < 1e-6;
    }

    private static void toast(String s) {
        Hooks.MOD.log("tempo: Set Project Tempo from Track: " + s);
        bml.notifications.Notifications.toast("fatyzzz Tempo: " + s);
    }

    /** The project tempo from the event's warp over its range; check first. Returns what it did, for the log and toast. */
    static String write(jIm a) {
        rYr p = a.Wdk();
        if (p == null || !(a.KYe(MQH.class) instanceof MQH t)) return "project tempo not changed (the event isn't on a track)";
        Place at = place(a);
        if (at == null) return "project tempo not changed (the event isn't on its track's timeline)";
        int before = points(p);
        p.Yri(t.sP(), at.start(), at.end());
        // the new points land when the undo step closes, so only the count before is known here
        return String.format(java.util.Locale.ROOT, "project tempo follows the event, beats %.2f to %.2f (the tempo automation had %d points)",
                at.start(), at.end(), before);
    }
}
