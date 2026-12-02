package io.github.fatyzzz.slice;

import bitwig.obf.DyF; // an audio clip's content; vws() its audio regions
import bitwig.obf.PiG; // an event lane; beI(gZu,Z) take out, MgQ(gZu) sorted insert
import bitwig.obf.Pws; // the editor selection
import bitwig.obf.TKQ; // a selected audio event item; BZt() its event
import bitwig.obf.WkW; // a lane; Gef(D,D,ee) makes room for an event at [start, end)
import bitwig.obf.YLc; // the selection model behind a menu; gm_() its Pws
import bitwig.obf.Cnf; // the clip editor's selection when it is not a ZSE (seen on right-click there); bJ_() its items
import bitwig.obf.ZSE; // a selection list; bJ_() its items
import bitwig.obf.aoP;
import bitwig.obf.aMo;
import bitwig.obf.eOj;
import bitwig.obf.bju; // a menu's selection view; unz() its GRp
import bitwig.obf.gZu;
import bitwig.obf.j2X; // stretch mode: beI = RAW, unz = Slice
import bitwig.obf.jzl; // a lane Bitwig's split accepts
import bitwig.obf.poA;
import bitwig.obf.TKq;
import bitwig.obf.snd;
import com.bitwig.ramona.core.m1k;
import bml.actions.ActionProvider;
import bml.actions.Actions;
import bml.actions.Menu;
import bml.notifications.Notifications;
import com.bitwig.flt.document.core.iface.bMt;
import com.bitwig.ramona.core.dEy;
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
        Pws pws = source instanceof bju view && view.unz() instanceof YLc y ? y.gm_() : null;
        List<poA> todo = new ArrayList<>();
        List<List<Part>> plans = new ArrayList<>();
        int other = 0, none = 0;
        for (poA a : regions(source)) {
            if (a.jTs() != j2X.unz || a.p1J() == null || a.IDq() == null) { other++; continue; }
            double start = a.ie(), end = a.oiY();
            SliceEnv.Slots sl = SliceEnv.slots(a, start - a.qJX(), start, end);
            if (sl == null) { none++; continue; }
            Lf lf = SliceAudio.of(a, 3000); // the action may wait for the decode
            bitwig.obf.kOT tail = a.p1J().xDy();
            Declick.Opts o = Options.opts(tail == null || tail == bitwig.obf.kOT.beI);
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
        List<poA> open = new ArrayList<>();
        int n = 0;
        try {
            for (poA a : todo) {
                if (a.BBg(bMt.class) instanceof bMt doc) doc.FCy();
                if (a.beI("Slice to Events with Fades", new dEy[0])) open.add(a);
            }
            for (int i = 0; i < todo.size(); i++) {
                if (open.contains(todo.get(i))) n += split(todo.get(i), plans.get(i), pws);
            }
        } finally {
            for (int i = open.size() - 1; i >= 0; i--) open.get(i).xgz(); // nested: one undo step
        }
        toast(open.size() + " events cut into " + n + " RAW events" + note);
    }

    /**
     * As fatyzzz-audio-quantize's split: Bitwig's single split at every boundary (the left part stays in the event),
     * then all parts out of the lane, and per part RAW, end, fades (rounded with aoP.beI), room on the lane, sorted
     * insert. Starts never move. Needs an open undo step.
     */
    static int split(poA a, List<Part> plan, Pws pws) {
        for (int i = 1; i < plan.size(); i++) {
            double x = aoP.beI(plan.get(i).start()), prev = aoP.beI(plan.get(i - 1).start());
            if (!(x > prev && x < a.oiY())) return 0; // stock split needs ie < x < oiY
        }
        PiG lane = a.IDq();
        List<poA> parts = new ArrayList<>();
        parts.add(a);
        poA cur = a;
        for (int i = 1; i < plan.size(); i++) {
            poA made = splitAt(plan.get(i).start(), (jzl) lane, cur, pws);
            if (made == null) throw new IllegalStateException("split failed at " + plan.get(i));
            parts.add(made);
            cur = made;
        }
        for (poA s : parts) lane.beI((gZu) s, false);
        for (int i = 0; i < parts.size(); i++) {
            poA s = parts.get(i);
            Part x = plan.get(i);
            double dst = s.ie(), end = aoP.beI(x.end());
            s.beI(j2X.beI); // RAW: Bitwig maps the content range to the source seconds it was playing
            // a pre-rolled part starts before its onset, where Bitwig's mapping follows the warp slope; put the source
            // start exactly on the planned zero crossing (SQL/y3f: the RAW content offset in seconds, as poA.beI(DDDPws))
            double got = s.SQL(), want = x.src();
            if (i > 0 && Math.abs(got - want) > 1e-6 && Math.abs(got - want) < 0.05) s.y3f(want);
            if (Options.debugLog) SliceHooks.LOG.log(String.format(java.util.Locale.ROOT,
                    "Slice to Events part %d: start %.6f end %.6f src planned %.6f, Bitwig %.6f, now %.6f", i, dst, end, want, got, s.SQL()));
            s.wGt(end);
            if (i > 0) s.beI(aoP.beI(x.fadeIn()));
            if (i + 1 < parts.size()) s.Gef(aoP.beI(x.fadeOut()));
            ((WkW) lane).Gef(dst, end, pws);
            lane.MgQ((gZu) s);
        }
        return parts.size();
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

    /** The audio regions of the selected audio events (as fatyzzz-trim). */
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

    private static void toast(String what) {
        Notifications.toast(Options.TITLE + ": " + what);
    }
}
