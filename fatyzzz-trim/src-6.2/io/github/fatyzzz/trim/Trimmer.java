package io.github.fatyzzz.trim;

import bitwig.obf.tSF; // an audio clip's content; vws() its audio regions
import bitwig.obf.PZf; // an audio event's warp map: beI(D)D content beat -> seconds, Gef(D)D seconds -> content beat
import bitwig.obf.JJe; // an audio event's content: bcT() warp map, Anf() reversed
import bitwig.obf.wAA; // the editor selection; also the ee (tempo map) Bitwig's own start-edge change passes
import bitwig.obf.WIx; // a selected audio event item; BZt() its event
import bitwig.obf.fyL; // the selection model behind a menu; gm_() its Pws
import bitwig.obf.aqP; // the Inspector; UIe() its selection
import bitwig.obf.Xtb; // a selected clip; qVz() its content
import bitwig.obf.BJo; // the clip editor's selection when it is not a ZSE (seen on right-click there); bJ_() its items
import bitwig.obf.HGh; // a selection list; bJ_() its items
import bitwig.obf.XL; // beI(D) rounds a beat position as Bitwig's edits do
import bitwig.obf.aID; // a menu's selection view; unz() its GRp
import bitwig.obf.cKm; // EO().asyncExec: Bitwig's UI thread
import bitwig.obf.fH; // lY_() tempo map, sCA lane beat -> global beat, MgQ back
import bitwig.obf.YEq; // tempo map: beI beat -> seconds, Gef seconds -> beat
import bitwig.obf.jIm; // an audio event
import bml.api.Bml;
import bml.notifications.Notifications;
import com.bitwig.flt.document.core.iface.tvR;
import com.bitwig.flt.document.core.master.dLi; // an event's sample ref; tWW() its file
import com.bitwig.ramona.core.Crr;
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
    private record Job(jIm a, File file, AudioDecoder.Source source, double t0, double t1) {}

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
        wAA pws = source instanceof aID view && view.yIz() instanceof fyL y ? y.gF_() : null;
        List<Job> jobs = new ArrayList<>();
        int reversed = 0, raw = 0;
        for (jIm a : regions(source)) {
            JJe c = a.Yyd();
            if (c == null) continue;
            if (c.dvY()) { reversed++; continue; } // reversed audio: seconds fall as beats rise
            if (a.en_() && tempo(pws) == null) { raw++; continue; } // RAW plays in project time: needs the tempo map
            dLi ref = a.PPc();
            File f = ref == null ? null : ref.Ni2();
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
            cKm.lRd().asyncExec(() -> {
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
                              wAA pws, String note) {
        List<TrimPlan.Ev> evs = new ArrayList<>();
        List<jIm> events = new ArrayList<>();
        int silent = 0, changed = 0;
        for (int i = 0; i < jobs.size(); i++) {
            Job j = jobs.get(i);
            jIm a = j.a();
            Trim.Range r = ranges.get(i);
            if (a.Yyd() == null || a.ec_() == null) { changed++; continue; }
            double[] t = seconds(a, pws);
            if (Math.abs(t[0] - j.t0()) > 1e-9 || Math.abs(t[1] - j.t1()) > 1e-9) { changed++; continue; }
            if (r == null) silent++;
            double edge = start ? a.ioR() : a.Ppp();
            double target = r == null ? Double.NaN : beatAt(a, pws, start ? r.firstSeconds() : r.endSeconds());
            double gap = r == null ? 0 : start ? r.firstSeconds() - j.t0() : j.t1() - r.endSeconds();
            boolean fade = (start ? a.ek_() : a.yIz()) > 1e-9; // fade-in / fade-out length
            evs.add(new TrimPlan.Ev(edge, target, gap, fade));
            events.add(a);
        }
        double[] to = TrimPlan.plan(evs, start, separate, minGap);
        List<jIm> todo = new ArrayList<>();
        for (int i = 0; i < to.length; i++) if (!Double.isNaN(to[i])) todo.add(events.get(i));
        if (silent > 0) note += ", " + silent + " silent events left alone";
        if (changed > 0) note += ", " + changed + " events changed meanwhile, left alone";
        if (todo.isEmpty()) {
            toast("nothing to trim: no silence longer than " + Options.minSilenceMs + " ms, or a fade on that edge" + note);
            return;
        }
        String name = start ? "Trim Silence at Start" : "Trim Silence at End";
        List<jIm> open = new ArrayList<>();
        try {
            for (jIm a : todo) {
                if (a.KYe(tvR.class) instanceof tvR doc) doc.fJ3();
                if (a.dHm(name, new Crr[0])) open.add(a);
            }
            for (int i = 0; i < to.length; i++) {
                if (Double.isNaN(to[i])) continue;
                jIm a = events.get(i);
                if (!open.contains(a)) continue;
                if (start) a.dHm(to[i], true, fH.dHm(pws)); // Bitwig's start-edge change: content offset follows (6.2: the selection's tempo map)
                else a.frH(XL.dHm(to[i]));
            }
        } finally {
            for (int i = open.size() - 1; i >= 0; i--) open.get(i).ijj(); // nested: one undo step
        }
        toast(open.size() + " events trimmed" + note);
    }

    /** The audio regions of the selected audio events. */
    private static List<jIm> regions(Object source) {
        Set<jIm> out = new LinkedHashSet<>();
        List<?> items = null;
        try { // an editor view's selection, or the Inspector's (as fatyzzz Transients)
            if (source instanceof aID view) items = view.yIz() != null && view.yIz().fQe() instanceof HGh list ? list.bR_() : view.yIz().fQe() instanceof BJo cnf ? cnf.bR_() : null;
            else if (source instanceof aqP panel && panel.xbZ() != null) items = panel.xbZ().bR_(); // 6.2: UIe() is xbZ() (returns the class zL)
        } catch (RuntimeException ignored) {
            // no selection
        }
        if (items != null) for (Object it : items) {
            Object item = it instanceof Xtb clip ? clip.HSk() : it; // a selected clip: its audio events
            if (item instanceof tSF event) event.SVx().forEach(o -> { if (o instanceof jIm r) out.add(r); });
            else if (item instanceof jIm r) out.add(r);
            else if (item instanceof WIx t && t.dws() instanceof jIm r) out.add(r);
        }
        return new ArrayList<>(out);
    }

    private static YEq tempo(wAA pws) {
        fH e = fH.dHm(pws); // 6.2: the selection no longer is the tempo map, it hands it out (null-safe)
        return e == null ? null : e.Yri();
    }

    /** The audio seconds at the event's start and end. Stretched: through the warp map; RAW: content offset + project time. */
    static double[] seconds(jIm a, wAA pws) {
        if (a.en_()) {
            fH e = fH.dHm(pws); // 6.2: the selection's tempo map
            YEq t = e.Yri();
            double s = a.axb();
            return new double[] {s, s + t.dHm(e.dHm(a.Ppp())) - t.dHm(e.dHm(a.ioR()))};
        }
        PZf w = a.Yyd().jI2();
        double off = a.lgg();
        return new double[] {w.dHm(off), w.dHm(off + a.Ppp() - a.ioR())};
    }

    /** The lane beat where the event plays audio second sec (as fatyzzz-audio-quantize maps onsets). */
    static double beatAt(jIm a, wAA pws, double sec) {
        if (a.en_()) {
            fH e = fH.dHm(pws); // 6.2: the selection's tempo map
            YEq t = e.Yri();
            return e.emA(t.emA(t.dHm(e.dHm(a.ioR())) + sec - a.axb()));
        }
        return a.Yyd().jI2().emA(sec) + a.ioR() - a.lgg();
    }

    private static void toast(String what) {
        Notifications.toast(TITLE + ": " + what);
    }
}
