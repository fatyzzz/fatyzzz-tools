package io.github.fatyzzz.trim;

import bitwig.obf.DyF; // an audio clip's content; vws() its audio regions
import bitwig.obf.MZX; // an audio event's warp map: beI(D)D content beat -> seconds, Gef(D)D seconds -> content beat
import bitwig.obf.Nr3; // an audio event's content: bcT() warp map, Anf() reversed
import bitwig.obf.Pws; // the editor selection; also the ee (tempo map) Bitwig's own start-edge change passes
import bitwig.obf.TKQ; // a selected audio event item; BZt() its event
import bitwig.obf.YLc; // the selection model behind a menu; gm_() its Pws
import bitwig.obf.aMo; // the Inspector; UIe() its selection
import bitwig.obf.eOj; // a selected clip; qVz() its content
import bitwig.obf.Cnf; // the clip editor's selection when it is not a ZSE (seen on right-click there); bJ_() its items
import bitwig.obf.ZSE; // a selection list; bJ_() its items
import bitwig.obf.aoP; // beI(D) rounds a beat position as Bitwig's edits do
import bitwig.obf.bju; // a menu's selection view; unz() its GRp
import bitwig.obf.drf; // EO().asyncExec: Bitwig's UI thread
import bitwig.obf.ee; // lY_() tempo map, sCA lane beat -> global beat, MgQ back
import bitwig.obf.eg; // tempo map: beI beat -> seconds, Gef seconds -> beat
import bitwig.obf.poA; // an audio event
import bml.api.Bml;
import bml.notifications.Notifications;
import com.bitwig.flt.document.core.iface.bMt;
import com.bitwig.flt.document.core.master.fRJ; // an event's sample ref; tWW() its file
import com.bitwig.ramona.core.dEy;
import io.github.fatyzzz.transients.core.AudioDecoder;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Trims the selected audio events' start (or end) edge to their first (last) sound. Only the edge moves, as when
 * dragging it: the audio stays where it is on the timeline. The start goes through poA.beI(start, true, ee), the
 * call Bitwig's own "Change Start of Audio Event" (DyF) makes: it shifts the content offset with the start (beats
 * when stretched, seconds through the tempo map when RAW). The end is poA.wGt(end), which keeps the start.
 */
final class Trimmer {
    private Trimmer() {}

    static final String TITLE = "fatyzzz Trim";
    private static final Bml.Mod MOD = Bml.mod(Options.MOD_ID);
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fatyzzz-trim");
        t.setDaemon(true);
        return t;
    });

    /** One event to analyse: t0..t1 the audio seconds it plays (read on the UI thread). */
    private record Job(poA a, File file, AudioDecoder.Source source, double t0, double t1) {}

    static void run(Object source, boolean start) {
        try {
            plan(source, start);
        } catch (Throwable t) {
            MOD.log("Trim failed", t);
            toast("failed, see the log. Undo reverts any change");
        }
    }

    private static void plan(Object source, boolean start) {
        if (source == null) {
            toast("from a shortcut or the Commander there's no event to act on; use the audio event's right-click menu");
            return;
        }
        Pws pws = source instanceof bju view && view.unz() instanceof YLc y ? y.gm_() : null;
        List<Job> jobs = new ArrayList<>();
        int reversed = 0, raw = 0;
        for (poA a : regions(source)) {
            Nr3 c = a.p1J();
            if (c == null) continue;
            if (c.Anf()) { reversed++; continue; } // reversed audio: seconds fall as beats rise
            if (a.ZRB() && tempo(pws) == null) { raw++; continue; } // RAW plays in project time: needs the tempo map
            fRJ ref = a.GKF();
            File f = ref == null ? null : ref.tWW();
            if (f == null) continue;
            double[] t = seconds(a, pws);
            jobs.add(new Job(a, f, Trim.bitwigSource(ref), t[0], t[1]));
        }
        String skipped = (reversed > 0 ? ", " + reversed + " reversed events skipped" : "")
                + (raw > 0 ? ", " + raw + " RAW events skipped: no tempo map" : "");
        if (jobs.isEmpty()) { toast("select audio events first" + skipped); return; }
        Trim.Params p = Options.params();
        double minGap = Options.minSilenceMs / 1000.0;
        boolean separate = Options.separate;
        POOL.execute(() -> {
            Map<File, AudioDecoder.Audio> audio = new HashMap<>();
            List<Trim.Range> ranges = new ArrayList<>();
            List<String> failed = new ArrayList<>();
            for (Job j : jobs) {
                Trim.Range r = null;
                try {
                    AudioDecoder.Audio a = audio.get(j.file());
                    if (a == null) audio.put(j.file(), a = AudioDecoder.decode(j.file(), true, j.source()));
                    int sr = a.sampleRate();
                    r = Trim.detect(a.channels(), sr, p, (int) Math.floor(j.t0() * sr), (int) Math.ceil(j.t1() * sr));
                } catch (Throwable e) {
                    failed.add(j.file().getName() + " (" + e.getMessage() + ")");
                }
                ranges.add(r);
            }
            drf.EO().asyncExec(() -> {
                try {
                    apply(jobs, ranges, start, separate, minGap, pws, skipped
                            + (failed.isEmpty() ? "" : ", couldn't read " + String.join(", ", failed)));
                } catch (Throwable t) {
                    MOD.log("Trim failed", t);
                    toast("failed, see the log. Undo reverts any change");
                }
            });
        });
    }

    /** UI thread. Events deleted or changed since the menu ran are left alone. One undo step for all. */
    private static void apply(List<Job> jobs, List<Trim.Range> ranges, boolean start, boolean separate, double minGap,
                              Pws pws, String note) {
        List<TrimPlan.Ev> evs = new ArrayList<>();
        List<poA> events = new ArrayList<>();
        int silent = 0, changed = 0;
        for (int i = 0; i < jobs.size(); i++) {
            Job j = jobs.get(i);
            poA a = j.a();
            Trim.Range r = ranges.get(i);
            if (a.p1J() == null || a.IDq() == null) { changed++; continue; }
            double[] t = seconds(a, pws);
            if (Math.abs(t[0] - j.t0()) > 1e-9 || Math.abs(t[1] - j.t1()) > 1e-9) { changed++; continue; }
            if (r == null) silent++;
            double edge = start ? a.ie() : a.oiY();
            double target = r == null ? Double.NaN : beatAt(a, pws, start ? r.firstSeconds() : r.endSeconds());
            double gap = r == null ? 0 : start ? r.firstSeconds() - j.t0() : j.t1() - r.endSeconds();
            boolean fade = (start ? a.dL_() : a.unz()) > 1e-9; // fade-in / fade-out length
            evs.add(new TrimPlan.Ev(edge, target, gap, fade));
            events.add(a);
        }
        double[] to = TrimPlan.plan(evs, start, separate, minGap);
        List<poA> todo = new ArrayList<>();
        for (int i = 0; i < to.length; i++) if (!Double.isNaN(to[i])) todo.add(events.get(i));
        if (silent > 0) note += ", " + silent + " silent events left alone";
        if (changed > 0) note += ", " + changed + " events changed meanwhile, left alone";
        if (todo.isEmpty()) {
            toast("nothing to trim: no silence longer than " + Options.minSilenceMs + " ms, or a fade on that edge" + note);
            return;
        }
        String name = start ? "Trim Silence at Start" : "Trim Silence at End";
        List<poA> open = new ArrayList<>();
        try {
            for (poA a : todo) {
                if (a.BBg(bMt.class) instanceof bMt doc) doc.FCy();
                if (a.beI(name, new dEy[0])) open.add(a);
            }
            for (int i = 0; i < to.length; i++) {
                if (Double.isNaN(to[i])) continue;
                poA a = events.get(i);
                if (!open.contains(a)) continue;
                if (start) a.beI(to[i], true, (ee) pws); // Bitwig's start-edge change: content offset follows
                else a.wGt(aoP.beI(to[i]));
            }
        } finally {
            for (int i = open.size() - 1; i >= 0; i--) open.get(i).xgz(); // nested: one undo step
        }
        toast(open.size() + " events trimmed" + note);
    }

    /** The audio regions of the selected audio events. */
    private static List<poA> regions(Object source) {
        Set<poA> out = new LinkedHashSet<>();
        List<?> items = null;
        try { // an editor view's selection, or the Inspector's (as fatyzzz Transients)
            if (source instanceof bju view) items = view.unz() != null && view.unz().ogS() instanceof ZSE list ? list.bJ_() : view.unz().ogS() instanceof Cnf cnf ? cnf.bJ_() : null;
            else if (source instanceof aMo panel && panel.UIe() != null) items = panel.UIe().bJ_();
        } catch (RuntimeException ignored) {
            // no selection
        }
        if (items != null) for (Object it : items) {
            Object item = it instanceof eOj clip ? clip.qVz() : it; // a selected clip: its audio events
            if (item instanceof DyF event) event.vws().forEach(o -> { if (o instanceof poA r) out.add(r); });
            else if (item instanceof poA r) out.add(r);
            else if (item instanceof TKQ t && t.BZt() instanceof poA r) out.add(r);
        }
        return new ArrayList<>(out);
    }

    private static eg tempo(Pws pws) {
        return pws == null ? null : ((ee) pws).lY_();
    }

    /** The audio seconds at the event's start and end. Stretched: through the warp map; RAW: content offset + project time. */
    static double[] seconds(poA a, Pws pws) {
        if (a.ZRB()) {
            ee e = pws;
            eg t = e.lY_();
            double s = a.SQL();
            return new double[] {s, s + t.beI(e.sCA(a.oiY())) - t.beI(e.sCA(a.ie()))};
        }
        MZX w = a.p1J().bcT();
        double off = a.qJX();
        return new double[] {w.beI(off), w.beI(off + a.oiY() - a.ie())};
    }

    /** The lane beat where the event plays audio second sec (as fatyzzz-audio-quantize maps onsets). */
    static double beatAt(poA a, Pws pws, double sec) {
        if (a.ZRB()) {
            ee e = pws;
            eg t = e.lY_();
            return e.MgQ(t.Gef(t.beI(e.sCA(a.ie())) + sec - a.SQL()));
        }
        return a.p1J().bcT().Gef(sec) + a.ie() - a.qJX();
    }

    private static void toast(String what) {
        Notifications.toast(TITLE + ": " + what);
    }
}
