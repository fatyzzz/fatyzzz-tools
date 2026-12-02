package io.github.fatyzzz.audioquantize;

import bitwig.obf.MZX; // an audio event's warp timeline; beI(D)D content beat -> seconds, Gef(D)D seconds -> beat
import bitwig.obf.PiG; // an event lane; beI(gZu,Z) take out, MgQ(gZu) sorted insert
import bitwig.obf.WkW; // a lane; Gef(D,D,ee) makes room for an event at [start, end) (stock IKp TZF.beI before MgQ)
import bitwig.obf.aoP; // beI(D) rounds a beat position to Bitwig's grid, as every stock move and fade does
import bitwig.obf.ee;
import bitwig.obf.eg;
import bitwig.obf.YLc; // a selection model: FYv() clears, ymo(IqI) adds
import com.bitwig.ramona.core.IqI;
import bitwig.obf.Pws; // the editor selection
import bitwig.obf.Nr3; // an audio event's content: af() onsets, bcT() warp markers, Anf() reversed
import bitwig.obf.TKQ; // a selected audio event item; BZt() its event
import bitwig.obf.XAe; // beI(D,false) Settings > Behavior > "Import / processing stretch mode" (pref default_stretch_mode)
import bitwig.obf.kOT; // slice tail: sCA pingpong
import bitwig.obf.bYA; // audio quantize settings: kwH() onset sensitivity, Hqm() keep existing beat markers, qJX() humanize
import bitwig.obf.dMS; // one onset: ie() seconds, beI() strength
import bitwig.obf.er; // Gef(List,D,Z) insert index of a marker at a beat
import bitwig.obf.gZu;
import bitwig.obf.jzl; // a lane Bitwig's split accepts
import bitwig.obf.j2X; // warp mode: beI = RAW, Gef = STRETCH, unz = SLICE
import bitwig.obf.klW; // Bitwig's quantize grid (fG with swing): MgQ(D) nearest, unz(D) next after, byf(D) previous before
import bitwig.obf.oCa; // a warp marker: sCA(beat, seconds), ie() beat, beI() seconds
import bitwig.obf.poA; // an audio event
import com.bitwig.flt.document.core.master.IKp; // Gef(item) = the event's start in the editor's timeline
import bitwig.obf.TKq;
import bitwig.obf.snd;
import com.bitwig.ramona.core.m1k;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Marker;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Onset;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Params;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Point;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Timebase;
import io.github.fatyzzz.audioquantize.core.FBeats;
import io.github.fatyzzz.audioquantize.core.SliceCore;
import io.github.fatyzzz.audioquantize.core.SliceCore.Slice;
import io.github.fatyzzz.audioquantize.core.Stems;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Plans the quantize (reads only) and returns the edit. Positions as Bitwig's own audio quantize (zFE.beI) computes
 * them: timeline beat = event start + content beat - content offset.
 */
final class AudioQuantizer {
    private AudioQuantizer() {}

    static final String TITLE = "fatyzzz Audio Quantize";

    /**
     * original: the markers before edges were added; start: the event's start in the editor; timebase: editor beat +
     * seconds of audio -> editor beat (through the warp map; RAW in slice mode: the tempo map); item: its selection item.
     */
    private record Event(poA audio, MZX warp, double origin, List<Marker> markers, List<Marker> original,
                         List<Onset> onsets, double start, Timebase timebase, TKQ item) {
        double lo() { return markers.get(0).beat() + origin; }
        double hi() { return markers.get(markers.size() - 1).beat() + origin; }
    }

    static final double MIN_SLICE_SEC = 0.010;

    static Timebase timebase(MZX warp, double origin) {
        return (beat, ds) -> warp.Gef(warp.beI(beat - origin) + ds) + origin;
    }

    /**
     * Project time through the editor's tempo map, as Bitwig's own fades and RAW split do (poA.sCA/MgQ(D,ee),
     * poA.beI(D,Z,ee)): ee.sCA lane beat -> global beat, eg.beI beat -> seconds, eg.Gef seconds -> beat, ee.MgQ back.
     * Null without a tempo map. off: added to lane beats (editor timeline = lane + off).
     */
    static Timebase tempo(ee e, double off) {
        eg t = e == null ? null : e.lY_();
        if (t == null) return null;
        return (beat, ds) -> e.MgQ(t.Gef(t.beI(e.sCA(beat - off)) + ds)) + off;
    }

    /**
     * Bitwig's onsets of one event in the editor timeline, where the event starts at start. Warped: through the warp
     * map (content beat 0 at start - content offset). RAW plays its audio in project time: rawTempo (lane beat +
     * seconds) from the start, minus the content offset in seconds (SQL, as Bitwig's RAW split uses it).
     */
    static List<Onset> onsets(poA a, double start, Timebase rawTempo) {
        Nr3 content = a.p1J();
        MZX w = content.bcT();
        double dur = a.Bqd(), origin = start - a.qJX(), skip = rawTempo == null ? 0 : a.SQL();
        List<Onset> out = new ArrayList<>();
        for (Object x : content.af().beI()) {
            double t = ((dMS) x).ie();
            if (t < 0.001 || t > dur - 0.001) continue; // as Bitwig
            // shortcut: onset times are Bitwig's detector peaks, not refined back to the attack; Bitwig exposes
            // no onset strength curve (s3f holds only the picked onsets), so that needs our own audio decode
            double beat = rawTempo == null ? w.Gef(t) + origin : rawTempo.offset(start, t - skip);
            out.add(new Onset(beat, ((dMS) x).beI()));
        }
        return out;
    }

    /**
     * The edit, or null when Bitwig's own quantize should run (no selected event we can handle). amount: Bitwig's
     * dialog amount (the stored one for "Quantize Audio Again"). Events we can't handle are skipped and reported;
     * the others are still quantized. pws: the editor selection Tjg.byf got (slice mode needs it).
     */
    static Runnable plan(Collection<?> sel, IKp ikp, double amount, bYA s, klW grid, Pws pws) {
        boolean slice = Options.method == 1;
        if (slice && pws == null) {
            toast("slice mode found no editor selection, Bitwig's quantize ran instead");
            return null;
        }
        List<Event> events = new ArrayList<>();
        int reversed = 0, raw = 0, failed = 0;
        for (Object o : sel) { // the TKQ items, as zFE.beI iterates them; ikp.beI(sel) is the poA events, not items
            TKQ item = (TKQ) o;
            poA a = (poA) item.BZt();
            Nr3 content = a.p1J();
            MZX w = content.bcT();
            double dur = a.Bqd();
            if (content.Anf()) { reversed++; continue; } // reversed audio: seconds fall as beats rise
            if (!slice && a.ZRB()) rawMode(a, content, dur, pws); // RAW ignores markers: pick a mode before reading anything
            double start = ikp.Gef(item), origin = start - a.qJX();
            Timebase rawTempo = slice && a.ZRB() ? tempo(pws, start - a.ie()) : null;
            if (slice && a.ZRB() && rawTempo == null) { raw++; continue; } // RAW needs the tempo map
            List<Marker> original = new ArrayList<>();
            for (Object m : w.beI()) original.add(new Marker(((oCa) m).ie(), ((oCa) m).beI()));
            // fewer than 2 markers: add the content start and end markers first, as Bitwig's own code does
            List<Marker> markers = original.size() < 2 ? AudioQuantCore.withEdges(original, a.qJX(), a.jTT(), w::beI) : original;
            Timebase tb = rawTempo != null ? rawTempo : timebase(w, origin);
            events.add(new Event(a, w, origin, markers, original, onsets(a, start, rawTempo), start, tb, item));
        }
        String skipped = skipped(reversed, 0) + (raw > 0 ? ", " + raw + " RAW events skipped: no tempo map" : "");
        if (events.isEmpty()) {
            toast("Bitwig's quantize ran instead" + skipped);
            return null;
        }

        Params p = params(amount, s);
        AudioQuantCore.Grid g = grid(grid);
        boolean any = false;
        for (Event e : events) any |= !AudioQuantCore.strong(e.onsets(), p).isEmpty();
        if (!any) return () -> toast("no onsets above the sensitivity" + skipped);
        if (slice) return slices(events, p, g, pws, skipped);
        boolean keep = s.Hqm();
        Event ref = reference(events, p);
        Params rp = params(ref, p);
        double lo = Double.NEGATIVE_INFINITY, hi = Double.POSITIVE_INFINITY;
        for (Event e : events) { lo = Math.max(lo, e.lo()); hi = Math.min(hi, e.hi()); }
        boolean locked = Options.phaseLock && events.size() > 1 && hi > lo;
        List<Point> shared = locked ? AudioQuantCore.buildMap(ref.onsets(), rp, g, ref.timebase(), lo, hi) : null;
        List<Event> todo = new ArrayList<>();
        List<List<Marker>> result = new ArrayList<>();
        int moved = 0;
        for (Event e : events) {
            try {
                List<Point> map = locked ? shared : AudioQuantCore.buildMap(e.onsets(), params(e, p), g, e.timebase(), e.lo(), e.hi());
                List<Marker> out = AudioQuantCore.apply(map, e.markers(), e.origin(), e.warp()::beI, keep);
                moved += AudioQuantCore.moved(map).size();
                todo.add(e);
                result.add(out);
            } catch (RuntimeException x) {
                failed++;
                LOG.log("Audio quantize skipped an event", x);
            }
        }
        String summary = skipped(reversed, failed);
        if (moved == 0) return () -> toast("nothing to move: check amount, catch window and min strength" + summary);
        int hits = moved;
        return () -> {
            for (int i = 0; i < todo.size(); i++) write(todo.get(i), result.get(i));
            toast("Warp: " + hits + " hits moved in " + todo.size() + " events" + summary);
        };
    }

    /**
     * The warp mode a RAW event gets. Bitwig default: as Bitwig's quantize, Settings > Behavior > Defaults > "Import /
     * processing stretch mode" (Stretch unless changed). Slice: Slice, tail Ping-pong:
     * moved hits keep their attack, gaps are filled. Elastique Pro / Stretch / Repitch: always that.
     * F-Beats: fatyzzz-engine's mode when it is playing (FBeats.live), else Slice.
     * Auto: F-Beats (else Slice) for percussive or chopped audio, Elastique Pro for sustained (Material on the decoded file; the
     * onset rate, AudioQuantCore.percussive, when the file can't be read); stems (Stems.reason) always Elastique Pro.
     */
    private static void rawMode(poA a, Nr3 content, double dur, Pws pws) {
        int mode = Options.rawMode;
        String stem = mode == Options.RAW_AUTO ? Stems.reason(a.GKF() == null ? null : a.GKF().tWW()) : null;
        if (stem != null) {
            mode = Options.RAW_ELASTIQUE;
            LOG.log("Auto: stem (" + stem + ") -> Elastique Pro");
        } else if (mode == Options.RAW_AUTO) {
            Boolean m = AudioMaterial.percussive(a, playing(a, pws));
            int n = content.af().beI().size();
            boolean perc = m != null ? m : AudioQuantCore.percussive(n, dur);
            boolean fb = perc && FBeats.live();
            mode = fb ? Options.RAW_FBEATS : perc ? Options.RAW_SLICE : Options.RAW_ELASTIQUE; // élastique Pro keeps vocals/pads cleaner than Stretch
            LOG.log("Auto warp mode: " + (m != null ? "material" : n + " onset(s) in " + String.format("%.2f", dur) + " s") + " -> " + (fb ? "F-Beats" : perc ? "Slice" : "Elastique Pro"));
        }
        if (mode == Options.RAW_FBEATS && FBeats.live()) { // hidden mode id 4, F-Beats only while fatyzzz-engine plays it
            a.beI(j2X.MgQ);
            return;
        }
        if (mode == Options.RAW_SLICE || mode == Options.RAW_FBEATS) {
            a.beI(j2X.unz);
            content.Gef(kOT.sCA);
            return;
        }
        j2X m = mode == Options.RAW_ELASTIQUE ? j2X.ymo : mode == Options.RAW_STRETCH ? j2X.Gef : mode == Options.RAW_REPITCH ? j2X.BBg : XAe.beI(dur, false);
        a.beI(m == j2X.beI ? j2X.Gef : m);
    }

    /** The file seconds a RAW event plays (content offset + its length in project time, as fatyzzz-trim); null without a tempo map. */
    private static double[] playing(poA a, Pws pws) {
        try {
            eg t = pws == null ? null : ((ee) pws).lY_();
            if (t == null) return null;
            double s = a.SQL();
            return new double[] {s, s + t.beI(((ee) pws).sCA(a.oiY())) - t.beI(((ee) pws).sCA(a.ie()))};
        } catch (RuntimeException e) {
            return null;
        }
    }

    static final bml.api.Bml.Mod LOG = bml.api.Bml.mod(Options.MOD_ID);

    private static String skipped(int reversed, int failed) {
        StringBuilder b = new StringBuilder();
        if (reversed > 0) b.append(", ").append(reversed).append(" reversed events skipped");
        if (failed > 0) b.append(", ").append(failed).append(" events skipped, see the log");
        return b.toString();
    }

    /** Bitwig's own grid lines, swing included: klW MgQ = nearest, unz = next after, byf = previous before. */
    private static AudioQuantCore.Grid grid(klW k) {
        return new AudioQuantCore.Grid() {
            public double nearest(double x) { return finite(k.MgQ(x)); }
            public double next(double x) { return finite(k.unz(x)); }
            public double prev(double x) { return finite(k.byf(x)); }
        };
    }

    private static double finite(double v) {
        if (!Double.isFinite(v)) throw new IllegalStateException("no quantize grid");
        return v;
    }

    /**
     * Slice mode: per event, a cut at every strong onset, moved where the warp map would put it (same matcher and
     * settings, no anchors, no stretch limit), each slice ending at the next one or where its own audio ends, fades
     * on every cut. Runs inside Bitwig's open "Quantize Audio" undo step. pre: what was skipped before planning.
     */
    private static Runnable slices(List<Event> events, Params p, AudioQuantCore.Grid g, Pws pws, String pre) {
        Params sp = unlimited(p);
        List<Cut> todo = new ArrayList<>();
        int moved = 0, failed = 0, outside = 0;
        for (Event e : events) {
            try {
                double start = e.start(), end = start + e.audio().oiY() - e.audio().ie(), off = start - e.audio().ie();
                List<Point> map = AudioQuantCore.buildMap(e.onsets(), sp, g, e.timebase(), start, end);
                List<Point> cuts = new ArrayList<>();
                for (Onset o : AudioQuantCore.strong(e.onsets(), sp)) cuts.add(new Point(o.beat(), AudioQuantCore.map(map, o.beat())));
                List<Slice> plan = plan(start, end, cuts, tempo(pws, off), e.timebase());
                if (!inside(e.audio(), plan, off)) { outside++; continue; }
                for (Slice x : plan) if (Math.abs(x.dst() - x.src()) > 1e-6) moved++;
                todo.add(new Cut(e.audio(), plan, off, e.item()));
            } catch (RuntimeException x) {
                failed++;
                LOG.log("Slice quantize skipped an event", x);
            }
        }
        String summary = pre + skipped(0, failed) + outsideNote(outside);
        if (moved == 0) return () -> toast("nothing to move: check amount, catch window and min strength" + summary);
        return () -> toast(apply(todo, pws) + " slices" + summary);
    }

    /** One event to split: positions minus off = lane beats; item: its selection item (null: none). */
    record Cut(poA audio, List<Slice> plan, double off, TKQ item) {}

    /**
     * Fades and the minimum slice length are fixed times; their beats are taken at each position through the
     * project tempo map as Bitwig's own split fades are (event warp when there is none).
     */
    static List<Slice> plan(double start, double end, List<Point> cuts, Timebase tempo, Timebase event) {
        Timebase t = tempo != null ? tempo : event;
        return SliceCore.plan(start, end, cuts, x -> beats(t, x, MIN_SLICE_SEC), x -> beats(t, x, Options.fadeMs / 1000.0));
    }

    /** Every cut, rounded as the split rounds it, lies strictly inside the piece it splits (stock: ie < x < oiY). */
    static boolean inside(poA a, List<Slice> plan, double off) {
        double prev = a.ie();
        for (int i = 1; i < plan.size(); i++) {
            double x = aoP.beI(plan.get(i).src() - off);
            if (!(x > prev && x < a.oiY())) return false;
            prev = x;
        }
        return true;
    }

    static String outsideNote(int n) {
        return n > 0 ? ", " + n + " events skipped: a cut fell outside the event" : "";
    }

    /** Splits and moves every event, then selects all new slices as Bitwig's split does. Returns the slice count. */
    static int apply(List<Cut> todo, Pws pws) {
        List<IqI> items = new ArrayList<>();
        int n = 0;
        for (Cut c : todo) {
            List<poA> parts = split(c.audio(), c.plan(), c.off(), pws);
            n += parts.size();
            if (c.item() != null && pws != null) {
                for (poA part : parts) items.add(part.beI(c.item().UIe(), c.item().ymo(), pws)); // as Tjg.beI(YLc,pVr,Pb,int)
            }
        }
        if (!items.isEmpty()) {
            YLc y = pws.XUO(); // as hoV after a split: clear, then add every new item
            y.FYv();
            items.forEach(y::ymo);
        }
        return n;
    }

    /** dSec at beat, in beats (through tb). */
    static double beats(Timebase tb, double beat, double dSec) {
        return Math.abs(tb.offset(beat, dSec) - beat);
    }

    /**
     * Bitwig's single split of one event at beat x (hoV.beI(D,MSQ,jzl,List,Pws,Consumer) with MSQ null, inlined: 6.1
     * builds only have an older shape of it). The left part stays in a; returns the new right part, or null if x is
     * not inside a.
     */
    static poA splitAt(double x, jzl lane, poA a, Pws pws) {
        x = aoP.beI(x);
        if (!(x > a.ie() && x < a.oiY())) return null;
        poA b = (poA) a.ni_();
        m1k.beI(b);
        b.beI(x, true, pws);
        a.wGt(x);
        a.Gef((snd) lane, pws);
        lane.beI((gZu) b, lane.ymo(b.ie()));
        b.beI((snd) lane, pws);
        if ((Object) b instanceof TKq t) t.el();
        return b;
    }

    /**
     * Splits one event as planned (positions minus off = lane beats), then moves every slice the way Bitwig's audio
     * quantize (zFE) moves events: all out of the lane first, then per slice start, end, fades (all rounded with
     * aoP.beI), make room on the lane, sorted insert. Bitwig's single split keeps the left part in the event and
     * hands over the new right part. Cuts must have passed inside(). Needs an open undo step. pws may be null (the
     * split and the lane accept that). Returns the slices, left to right.
     */
    static List<poA> split(poA a, List<Slice> plan, double off, Pws pws) {
        PiG lane = a.IDq();
        List<poA> parts = new ArrayList<>();
        parts.add(a);
        poA cur = a;
        for (int i = 1; i < plan.size(); i++) {
            poA made = splitAt(plan.get(i).src() - off, (jzl) lane, cur, pws);
            if (made == null) throw new IllegalStateException("split failed at " + plan.get(i));
            parts.add(made);
            cur = made;
        }
        for (poA s : parts) lane.beI((gZu) s, false);
        for (int i = 0; i < parts.size(); i++) {
            poA s = parts.get(i);
            Slice x = plan.get(i);
            double dst = aoP.beI(x.dst() - off), end = aoP.beI(x.end() - off);
            s.scr(dst);
            s.wGt(end);
            if (i > 0) s.beI(aoP.beI(x.fadeIn()));
            if (i + 1 < parts.size()) s.Gef(aoP.beI(x.fadeOut()));
            ((WkW) lane).Gef(dst, end, pws);
            lane.MgQ((gZu) s);
        }
        return parts;
    }

    /** Dialog amount and humanize times our settings. */
    static Params params(double amount, bYA s) {
        boolean anchors = Options.anchors;
        return new Params(Math.max(0, Math.min(1, amount)) * Options.strength / 100.0, s.qJX(), Options.window / 100.0,
                1 - s.kwH(), Options.minStrength / 100.0, anchors ? 0.005 : 0, anchors ? 0.030 : 0,
                Options.maxStretch / 100.0, Options.deadZoneMs / 1000.0, Options.maxMoveMs / 1000.0,
                Options.flams ? 1 / 64.0 : 0, Options.matching == 1);
    }

    /**
     * Slice playback cuts at the markers and never stretches, so a Slice event needs no transient anchors and no
     * stretch limit (with them, close hits stopped halfway), and catches every hit as Bitwig's quantize does (a
     * +25 ms push at 140 BPM sits right between two 1/16 lines). No dead zone either: moving a slice 1 ms costs
     * nothing, leaving it 1 ms off is audible against the grid. Measured on the demo loop: see test/aq_measure.py.
     */
    private static Params params(Event e, Params p) {
        if (e.audio().jTs() != j2X.unz) return p;
        Params u = unlimited(p);
        return new Params(u.strength(), u.humanize(), 1, u.cut(), u.minRel(), 0, 0, u.maxStretch(), 0,
                u.maxMoveSec(), u.flamBeats(), u.smart());
    }

    private static Params unlimited(Params p) {
        return new Params(p.strength(), p.humanize(), p.catchWindow(), p.cut(), p.minRel(), 0, 0, 1000,
                p.deadZoneSec(), p.maxMoveSec(), p.flamBeats(), p.smart());
    }

    /** The event with the most strong onsets (first selected on a tie): its hits define the shared map. */
    private static Event reference(List<Event> events, Params p) {
        Event best = events.get(0);
        int most = -1;
        for (Event e : events) {
            int n = AudioQuantCore.strong(e.onsets(), p).size();
            if (n > most) { most = n; best = e; }
        }
        return best;
    }

    /** Replaces the interior warp markers, the same calls Bitwig's audio quantize makes. */
    private static void write(Event e, List<Marker> markers) {
        if (markers.equals(e.markers())) return;
        MZX w = e.warp();
        for (Marker m : List.of(markers.get(0), markers.get(markers.size() - 1))) {
            if (!e.original().contains(m)) w.MgQ((gZu) oCa.sCA(m.beat(), m.seconds())); // edge marker, as Bitwig adds it
        }
        List<?> current = new ArrayList<>(w.beI());
        for (int i = 1; i + 1 < current.size(); i++) w.beI((gZu) current.get(i), true);
        for (int i = 1; i + 1 < markers.size(); i++) {
            Marker m = markers.get(i);
            w.sCA(oCa.sCA(m.beat(), m.seconds()), er.Gef(w.beI(), m.beat(), true));
        }
    }

    static void toast(String what) {
        LOG.log(what); // every outcome lands in Bitwig's log too, so a silent run can be told apart from a skipped one
        bml.notifications.Notifications.toast(TITLE + ": " + what);
    }
}
