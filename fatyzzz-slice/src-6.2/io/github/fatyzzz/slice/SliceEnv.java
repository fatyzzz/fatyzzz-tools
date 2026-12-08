package io.github.fatyzzz.slice;

import bitwig.obf.OmQ; // one event's playback piece: MgQ() piece start, gNZ() content offset, sCA() piece start - event start, tWW() pre-roll
import bitwig.obf.rFO;
import bitwig.obf.nLb; // a clip; iqe() schedules the rebuild of its engine data (YfP), as any property change does
import bitwig.obf.PZf; // an audio event's warp map: beI(D) content beat -> seconds, Gef(D) seconds -> content beat
import bitwig.obf.JJe; // an audio event's content: af() onsets, bcT() warp map, xDy() slice tail mode, Anf() reversed
import bitwig.obf.aF1;
import bitwig.obf.weo; // an envelope sink: beI(t,v,..) first point, beI(t,v) ramp to a point, beI() end
import bitwig.obf.XL; // beI(D) rounds a beat position as Bitwig does
import bitwig.obf.o3K; // one onset: ie() seconds
import bitwig.obf.cKm; // EO().asyncExec: Bitwig's UI thread
import bitwig.obf.YEq; // tempo map: beI beat -> seconds, Gef seconds -> beat
import bitwig.obf.fH; // 6.2: context tempo map; static dHm(document), Yri() its YEq
import com.bitwig.flt.document.core.iface.tvR; // the project document
import bitwig.obf.RYn; // slice division: beI onsets, Gef 1/32, sCA 1/16, MgQ 1/8, BBg 1/4
import bitwig.obf.kOK; // stretch mode; unz = Slice
import bitwig.obf.H1F; // slice tail mode: beI none, Gef grain, sCA pingpong
import bitwig.obf.jIm; // an audio event
import io.github.fatyzzz.slice.core.Declick;
import io.github.fatyzzz.slice.core.Declick.Win;
import io.github.fatyzzz.slice.core.Lf;
import io.github.fatyzzz.slice.core.Declick.Pt;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Wraps Bitwig's Fade envelope builder (hql) for a Slice-mode event: collects the points Bitwig computes, multiplies
 * in the declick windows (Declick.windows: LF-aware fades at every slice join, Transient Envelope) and flushes the
 * result to Bitwig's builder. Playback only.
 *
 * <p>Time base (EPz.beI(List,CaY,poA,DDDI) and poA.beI(Object,DDDDDD) -> Nur.beI): envelope times are local + the
 * piece start (CaY.MgQ), where the event starts at local -CaY.sCA and ends at local ckt - sCA; that is, the same beats
 * as the event's own position. Bitwig sends the event's warp markers in that base too: content beat c at
 * c + MgQ - gNZ (EPz.Gef(List,CaY,D,I)). So a boundary at source second s sits at warp(s) + MgQ - gNZ.
 */
final class SliceEnv implements weo {
    private static final int LOG_POINTS = 16;

    private final weo out;
    private final List<Win> wins;
    private final String info; // null: no debug log
    private final List<Pt> pts = new ArrayList<>();
    private aF1 sia;
    private rFO fav;

    private SliceEnv(weo out, List<Win> wins, String info) {
        this.out = out;
        this.wins = wins;
        this.info = info;
    }

    /**
     * Slots of a Slice-mode event spanning [start, end) (beats, the base where content beat 0 sits at origin): slot k
     * plays from beat[k] (output second t[k]) at source second s[k]; slot 0 starts at the event start. Slice plays each
     * slice unstretched, so output seconds come from the tempo map (120 BPM without one).
     * shortcut: the tempo map is read with these beats as project beats (exact at a constant tempo; a clip's own
     * offset inside the arrangement is not added), fine unless the tempo changes inside a slice.
     */
    record Slots(double[] beat, double[] t, double[] s, double endSec, YEq tempo) {
        double sec(double beat) { return tempo == null ? beat / 2 : tempo.dHm(beat); }
        double beat(double sec) { return tempo == null ? sec * 2 : tempo.emA(sec); }

        /** A window in output seconds as beats. */
        Win beats(Win w) { return new Win(beat(w.a0()), beat(w.a1()), beat(w.b0()), beat(w.b1())); }
    }

    /**
     * The decorator for a Slice-mode event whose envelope spans [start, end) of the event (envelope beats), or null
     * when there is nothing to change (other mode, declick off, no join needs a fade): use Bitwig's builder as is.
     */
    static weo wrap(weo out, jIm ev, OmQ ctx, double start, double end) {
        if (!Options.on() || ev.GCJ() != kOK.dvY) return null;
        Slots sl = slots(ev, ctx.Ori() - ctx.sWl(), start, end);
        if (sl == null) return null;
        H1F tail = ev.Yyd().pCS();
        Lf lf = SliceAudio.of(ev, 0); // never wait on the playback path; null until decoded (then 5 ms fades)
        if (lf == null) refreshWhenDecoded(ev);
        List<Win> w = Declick.windows(sl.t, sl.s, sl.endSec, lf, Options.opts(tail == null || tail == H1F.dHm));
        double fi = Math.max(0, ev.ek_()), fo = Math.max(0, ev.yIz()); // Bitwig's fade-in / fade-out (beats)
        List<Win> wb = new ArrayList<>();
        for (Win x : w) wb.add(sl.beats(x));
        wb = Declick.outsideFades(wb, start, end, fi, fo);
        if (wb.isEmpty()) return null;
        String info = !Options.debugLog ? null : String.format(Locale.ROOT,
                "event ie %.6f oiY %.6f fadeIn %.6f fadeOut %.6f | env %.6f..%.6f | ctx MgQ %.6f gNZ %.6f sCA %.6f tWW %.6f"
                        + " | rate %s tail %s | lf %s | slots %s | windows %s",
                ev.ioR(), ev.Ppp(), ev.ek_(), ev.yIz(), start, end, ctx.Ori(), ctx.sWl(), ctx.Yri(), ctx.Ni2(),
                ev.bRJ(), tail, lf != null, first(sl.beat), wb.size() > LOG_POINTS ? wb.subList(0, LOG_POINTS) + "..." : wb);
        return new SliceEnv(out, wb, info);
    }

    private static final Set<nLb> PENDING = ConcurrentHashMap.newKeySet();

    /**
     * The envelope just built used 5 ms fades because the decode isn't done, and nothing else rebuilds the clip's
     * engine data when it is: it stayed stale until any clip edit (RAW and back to Slice). So once the decode lands,
     * ask the clip to rebuild exactly as a property change does (Ggt.iqe: deferred Ggt.YfP, re-hash Fz.ha_, send when
     * changed). No document edit, no undo step. Only on success: a failed decode would retry and loop.
     */
    private static void refreshWhenDecoded(jIm ev) {
        CompletableFuture<Lf> job = SliceAudio.job(ev);
        nLb clip = ev.ed_();
        if (job == null || clip == null || !PENDING.add(clip)) return;
        job.whenComplete((v, x) -> cKm.lRd().asyncExec(() -> {
            PENDING.remove(clip);
            try {
                if (v != null && !clip.S_()) clip.Dls();
            } catch (Throwable t) {
                SliceHooks.fail(t);
            }
        }));
    }

    /** ds seconds at beat, in beats; 120 BPM when there's no tempo map. */
    static double beats(YEq t, double beat, double ds) {
        return t == null ? ds * 2 : Math.abs(t.emA(t.dHm(beat) + ds) - beat);
    }

    /** The slots of a Slice-mode event (see Slots), null when there's no interior boundary or it can't be planned. */
    static Slots slots(jIm a, double origin, double start, double end) {
        JJe c = a.Yyd();
        if (c == null || c.dvY()) return null; // reversed: seconds fall as beats rise
        PZf w = c.jI2();
        List<double[]> cuts = new ArrayList<>(); // {beat, source seconds}
        RYn d = a.bRJ();
        if (d == null || d == RYn.dHm) {
            double dur = a.Zne();
            for (Object x : c.EeZ().dHm()) {
                double s = ((o3K) x).ioR();
                if (s < 0.001 || s > dur - 0.001) continue; // as Bitwig
                cuts.add(new double[] {XL.dHm(w.emA(s) + origin), s});
            }
        } else {
            // shortcut: grid slices taken at multiples of the division in content beats (from content beat 0); check
            // with the debug log if Bitwig anchors them at the event start instead
            double step = d == RYn.emA ? 0.125 : d == RYn.Yri ? 0.25 : d == RYn.Ori ? 0.5 : 1;
            for (double k = Math.ceil((start - origin) / step); k * step + origin < end; k++) {
                cuts.add(new double[] {XL.dHm(k * step + origin), w.dHm(k * step)});
            }
        }
        cuts.sort((x, y) -> Double.compare(x[0], y[0]));
        List<double[]> in = new ArrayList<>();
        in.add(new double[] {start, w.dHm(start - origin)});
        for (double[] x : cuts) {
            double[] prev = in.get(in.size() - 1);
            if (x[0] <= prev[0] + 1e-9 || x[0] >= end - 1e-9 || x[1] <= prev[1]) continue; // edges, duplicates
            in.add(x);
        }
        if (in.size() < 2) return null;
        // 6.2: events no longer own a beat<->seconds map (6.1 poA.cOZ); take the document's, as Bitwig 6.2 does
        YEq t = a.KYe(tvR.class) instanceof tvR doc ? fH.dHm(doc).Yri() : null;
        int n = in.size();
        double[] beat = new double[n], ts = new double[n], src = new double[n];
        Slots sl = new Slots(beat, ts, src, 0, t);
        for (int i = 0; i < n; i++) { beat[i] = in.get(i)[0]; src[i] = in.get(i)[1]; ts[i] = sl.sec(beat[i]); }
        return new Slots(beat, ts, src, sl.sec(end), t);
    }

    @Override
    public void dHm(double t, double v, aF1 s, rFO f) {
        pts.clear();
        pts.add(new Pt(t, v));
        sia = s;
        fav = f;
    }

    @Override
    public void dHm(double t, double v) {
        pts.add(new Pt(t, v));
    }

    @Override
    public void dHm() {
        List<Pt> m = pts;
        try {
            m = Declick.merge(pts, wins);
            if (info != null) SliceHooks.LOG.log("Slice envelope: " + info + " | stock " + first(pts) + " | sent " + first(m));
        } catch (Throwable x) {
            SliceHooks.fail(x);
            m = pts;
        }
        if (m.isEmpty()) return;
        out.dHm(m.get(0).t(), m.get(0).v(), sia, fav);
        for (int i = 1; i < m.size(); i++) out.dHm(m.get(i).t(), m.get(i).v());
        out.dHm();
    }

    private static String first(List<Pt> p) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < Math.min(LOG_POINTS, p.size()); i++) b.append(String.format(Locale.ROOT, " (%.6f, %.4f)", p.get(i).t(), p.get(i).v()));
        return b.append(p.size() > LOG_POINTS ? " ... " + p.size() + " ]" : " ]").toString();
    }

    private static String first(double[] x) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < Math.min(LOG_POINTS, x.length); i++) b.append(String.format(Locale.ROOT, " %.6f", x[i]));
        return b.append(x.length > LOG_POINTS ? " ... " + x.length + " ]" : " ]").toString();
    }
}
