package io.github.fatyzzz.slice;

import bitwig.obf.tSF; // an audio clip's content; vws() its audio regions
import bitwig.obf.Yxn; // an event lane; beI(gZu,Z) take out, MgQ(gZu) sorted insert
import bitwig.obf.wAA; // the editor selection
import bitwig.obf.WIx; // a selected audio event item; BZt() its event
import bitwig.obf.UXF; // a lane; Gef(D,D,ee) makes room for an event at [start, end)
import bitwig.obf.fyL; // the selection model behind a menu; gm_() its Pws
import bitwig.obf.BJo; // the clip editor's selection when it is not a ZSE (seen on right-click there); bJ_() its items
import bitwig.obf.HGh; // a selection list; bJ_() its items
import bitwig.obf.XL;
import bitwig.obf.fH; // 6.2: tempo map, now a class the selection no longer is; fH.dHm(selection) gets it
import bitwig.obf.aqP;
import bitwig.obf.Xtb;
import bitwig.obf.aID; // a menu's selection view; unz() its GRp
import bitwig.obf.ogR;
import bitwig.obf.kOK; // stretch mode: beI = RAW, unz = Slice
import bitwig.obf.TRL; // a lane Bitwig's split accepts
import bitwig.obf.jIm;
import bitwig.obf.rjN;
import bitwig.obf.dOi;
import com.bitwig.ramona.core.yrj;
import bml.actions.ActionProvider;
import bml.actions.Actions;
import bml.actions.Menu;
import bml.notifications.Notifications;
import com.bitwig.flt.document.core.iface.tvR;
import com.bitwig.ramona.core.Crr;
import io.github.fatyzzz.slice.core.Declick;
import io.github.fatyzzz.slice.core.Declick.Part;
import io.github.fatyzzz.slice.core.Lf;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Right-click on audio events > Slice to Events with Fades: a Slice-mode event becomes one RAW event per slice, planned
 * by Declick.parts: each cut moved back to the LF zero crossing before the onset, each part ending where its audio
 * runs out (or on its last LF zero crossing when the next part comes first), fades sized from the low end. RAW plays
 * the source unstretched from the part's start, which is what Slice mode does, so timing stays the same. One undo step.
 */
public final class SliceActions implements ActionProvider {
    private static final Menu[] EVENT_MENUS = {
        Menu.selection("arranger_audio_note"), Menu.selection("arranger_clip_audio_note"),
        Menu.selection("launcher_audio_note"), Menu.selection("launcher_clip_audio_note"),
    };

    @Override
    public void declare(Actions a) {
        a.category("fatyzzz_slice", Options.TITLE);
        a.action("fatyzzz_slice_to_events", "fatyzzz Slice to Events with Fades").menuLabel("Slice to Events with Fades")
                .in(EVENT_MENUS).category("fatyzzz_slice").onRun(ctx -> run(ctx.selection()));
    }

    static void run(Object source) {
        try {
            apply(source);
        } catch (Throwable t) {
            SliceHooks.LOG.log("Slice to Events failed", t);
            toast("failed, see the log. Undo reverts any change");
        }
    }

    private static void apply(Object source) {
        wAA pws = source instanceof aID view && view.yIz() instanceof fyL y ? y.gF_() : null;
        List<jIm> todo = new ArrayList<>();
        List<List<Part>> plans = new ArrayList<>();
        int other = 0, none = 0;
        for (jIm a : regions(source)) {
            if (a.GCJ() != kOK.dvY || a.Yyd() == null || a.ec_() == null) { other++; continue; }
            double start = a.ioR(), end = a.Ppp();
            SliceEnv.Slots sl = SliceEnv.slots(a, start - a.lgg(), start, end);
            if (sl == null) { none++; continue; }
            Lf lf = SliceAudio.of(a, 3000); // the action may wait for the decode
            bitwig.obf.H1F tail = a.Yyd().pCS();
            Declick.Opts o = Options.opts(tail == null || tail == bitwig.obf.H1F.dHm);
            if (!Options.on()) o = Declick.Opts.auto(o.maxFade(), o.envelope(), o.tailNone());
            List<Part> p = new ArrayList<>();
            for (Part x : Declick.parts(sl.t(), sl.s(), sl.endSec(), lf, o)) {
                double b = sl.beat(x.start()), e = sl.beat(x.end());
                p.add(new Part(b, e, x.src(), SliceEnv.beats(sl.tempo(), b, x.fadeIn()), SliceEnv.beats(sl.tempo(), e - 1e-9, x.fadeOut())));
            }
            if (p.get(0).start() != start) p.set(0, new Part(start, p.get(0).end(), p.get(0).src(), 0, p.get(0).fadeOut()));
            if (p.size() < 2) { none++; continue; }
            todo.add(a);
            plans.add(p);
        }
        String note = (other > 0 ? ", " + other + " non-Slice events left alone" : "") + (none > 0 ? ", " + none + " without slices" : "");
        if (todo.isEmpty()) {
            toast(other > 0 && none == 0 ? "works on Slice mode only: set the event's Mode to Slice in the Inspector first" : "nothing to do: select audio events in Slice stretch mode" + note);
            return;
        }
        List<jIm> open = new ArrayList<>();
        int n = 0;
        try {
            for (jIm a : todo) {
                if (a.KYe(tvR.class) instanceof tvR doc) doc.fJ3();
                if (a.dHm("Slice to Events with Fades", new Crr[0])) open.add(a);
            }
            for (int i = 0; i < todo.size(); i++) {
                if (open.contains(todo.get(i))) n += split(todo.get(i), plans.get(i), pws);
            }
        } finally {
            for (int i = open.size() - 1; i >= 0; i--) open.get(i).ijj(); // nested: one undo step
        }
        toast(open.size() + " events cut into " + n + " RAW events" + note);
    }

    /**
     * As fatyzzz-audio-quantize's split: Bitwig's single split at every boundary (the left part stays in the event),
     * then all parts out of the lane, and per part RAW, end, fades (rounded with aoP.beI), room on the lane, sorted
     * insert. Starts never move. Needs an open undo step.
     */
    static int split(jIm a, List<Part> plan, wAA pws) {
        for (int i = 1; i < plan.size(); i++) {
            double x = XL.dHm(plan.get(i).start()), prev = XL.dHm(plan.get(i - 1).start());
            if (!(x > prev && x < a.Ppp())) return 0; // stock split needs ie < x < oiY
        }
        Yxn lane = a.ec_();
        List<jIm> parts = new ArrayList<>();
        parts.add(a);
        jIm cur = a;
        for (int i = 1; i < plan.size(); i++) {
            jIm made = splitAt(plan.get(i).start(), (TRL) lane, cur, pws);
            if (made == null) throw new IllegalStateException("split failed at " + plan.get(i));
            parts.add(made);
            cur = made;
        }
        for (jIm s : parts) lane.dHm((ogR) s, false);
        for (int i = 0; i < parts.size(); i++) {
            jIm s = parts.get(i);
            Part x = plan.get(i);
            double dst = s.ioR(), end = XL.dHm(x.end());
            s.dHm(kOK.dHm); // RAW: Bitwig maps the content range to the source seconds it was playing
            // a pre-rolled part starts before its onset, where Bitwig's mapping follows the warp slope; put the source
            // start exactly on the planned zero crossing (SQL/y3f: the RAW content offset in seconds, as poA.beI(DDDPws))
            double got = s.axb(), want = x.src();
            if (i > 0 && Math.abs(got - want) > 1e-6 && Math.abs(got - want) < 0.05) s.EeZ(want);
            if (Options.debugLog) SliceHooks.LOG.log(String.format(java.util.Locale.ROOT,
                    "Slice to Events part %d: start %.6f end %.6f src planned %.6f, Bitwig %.6f, now %.6f", i, dst, end, want, got, s.axb()));
            s.frH(end);
            if (i > 0) s.dHm(XL.dHm(x.fadeIn()));
            if (i + 1 < parts.size()) s.emA(XL.dHm(x.fadeOut()));
            ((UXF) lane).emA(dst, end, fH.dHm(pws));
            lane.Ori((ogR) s);
        }
        return parts.size();
    }

    /**
     * Bitwig's single split of one event at beat x (hoV.beI(D,MSQ,jzl,List,Pws,Consumer) with MSQ null, inlined: 6.1
     * builds only have an older shape of it). The left part stays in a; returns the new right part, or null if x is
     * not inside a.
     */
    static jIm splitAt(double x, TRL lane, jIm a, wAA pws) {
        x = XL.dHm(x);
        if (!(x > a.ioR() && x < a.Ppp())) return null;
        jIm b = (jIm) a.nO_();
        yrj.dHm(b);
        fH tm = fH.dHm(pws); // 6.2: the selection's tempo map (6.1 passed the selection itself); null-safe
        b.dHm(x, true, tm);
        a.frH(x);
        a.emA((dOi) lane, tm);
        lane.dHm((ogR) b, lane.pBI(b.ioR()));
        b.dHm((dOi) lane, tm);
        if ((Object) b instanceof rjN t) t.bLe();
        return b;
    }

    /** The audio regions of the selected audio events (as fatyzzz-trim). */
    private static List<jIm> regions(Object source) {
        Set<jIm> out = new LinkedHashSet<>();
        List<?> items = null;
        try { // an editor view's selection, or the Inspector's (as fatyzzz Transients)
            if (source instanceof aID view) items = view.yIz() != null && view.yIz().fQe() instanceof HGh list ? list.bR_() : view.yIz().fQe() instanceof BJo cnf ? cnf.bR_() : null;
            else if (source instanceof aqP panel && panel.xbZ() != null) items = panel.xbZ().bR_();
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

    private static void toast(String what) {
        Notifications.toast(Options.TITLE + ": " + what);
    }
}
