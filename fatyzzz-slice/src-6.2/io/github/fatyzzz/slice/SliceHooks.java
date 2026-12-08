package io.github.fatyzzz.slice;

import bitwig.obf.Ssl; // constant text value: ATz.beI(String)
import bitwig.obf.Mlr; // text value of a widget
import bitwig.obf.asY; // warp mode menu (clip Inspector, preferences)
import bitwig.obf.cVj; // dropdown button base; k_/l_(Object) = title of a value, iF_() = title of the shown value
import bitwig.obf.dcH; // menu item
import bitwig.obf.ddn; // a popup menu being built
import bitwig.obf.cOY; // widget base; static Gef(Vyh, Supplier, boolean) binds a text
import bitwig.obf.OmQ; // one event's playback piece (see SliceEnv)
import bitwig.obf.RV; // builds the engine's event list; beI(List,CaY,poA,DDDI) = an audio event's expression envelopes
import bitwig.obf.weo;
import bitwig.obf.XL;
import bitwig.obf.DGz; // the sample file being inserted
import bitwig.obf.kJN; // Bitwig's envelope builder: hql(voice, list, expression type), type 5 = Fade
import bitwig.obf.kOK;
import bitwig.obf.jIm; // an audio event; dL_() fade-in, unz() fade-out, ckt() length
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import bml.api.This;
import com.bitwig.ramona.core.YQP;
import io.github.fatyzzz.slice.core.FBeats;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Slice-mode declick in playback. EPz.beI(List,CaY,poA,DDDI) sends an audio event's Fade envelope (expression 5)
 * through poA.beI(Object,DDDDDD) with a fresh hql builder, but only when the event has a fade-in or fade-out. We
 * replace that call to hand Bitwig a decorator (SliceEnv) instead, and at the method's (single) return build the
 * envelope ourselves for Slice events without fades. Every other event, and any failure, gets Bitwig's own envelope.
 * Nothing is written to the project.
 */
public final class SliceHooks {
    private SliceHooks() {}

    static final Bml.Mod LOG = Bml.mod(Options.MOD_ID);
    private static final String METHOD = "dHm(Ljava/util/List;LOmQ;LjIm;DDDI)V";

    /** The call being built (BEFORE_RETURN takes objects only, REPLACE_CALL only the call's own arguments). */
    private static final class Cur {
        List<Object> list;
        OmQ ctx;
        jIm ev;
        int voice;
    }

    private static final ThreadLocal<Cur> CUR = ThreadLocal.withInitial(Cur::new);
    private static int failures;

    /** One log line per failure, the first few only (this runs for every played event). */
    static void fail(Throwable t) {
        if (failures++ < 5) LOG.log("Slice declick failed, Bitwig's own envelope used", t);
    }

    @Hook(id = "slice-declick-enter", target = RV.class, method = METHOD, at = At.ENTRY)
    public static void enter(@Arg(0) List<Object> list, @Arg(1) OmQ ctx, @Arg(2) jIm ev, @Arg(6) int voice) {
        Cur c = CUR.get();
        c.list = list;
        c.ctx = ctx;
        c.ev = ev;
        c.voice = voice;
        if (ev != null && ev.GCJ() == FBEATS) fbeatsClip(ev);
    }

    /** Bitwig's call poA.beI(builder, -preRoll, pieceLength, -offset, length, step, pieceStart), decorated for Slice. */
    @Hook(id = "slice-declick-fade", target = RV.class, method = METHOD, at = At.REPLACE_CALL, callOwner = jIm.class,
            call = "dHm(Ljava/lang/Object;DDDDDD)V", occurrence = 1)
    public static void fade(jIm ev, Object builder, double a, double b, double c, double len, double step, double base) {
        Object use = builder;
        try {
            OmQ ctx = CUR.get().ctx;
            if (ctx != null && builder instanceof weo t) {
                weo w = SliceEnv.wrap(t, ev, ctx, base + c, base + c + len);
                if (w != null) use = w;
            }
        } catch (Throwable x) {
            fail(x);
            use = builder;
        }
        ev.dHm(use, a, b, c, len, step, base); // the original call, exactly once
    }

    /**
     * Slice events without fades get no envelope from Bitwig: build a flat one (gain 1) over the same span, notched.
     * The arguments come from the ENTRY stash: the return's stack map frame declares the locals dead.
     */
    @Hook(id = "slice-declick-nofade", target = RV.class, method = METHOD, at = At.BEFORE_RETURN)
    public static void noFade() {
        Cur cur = CUR.get();
        List<Object> list = cur.list;
        OmQ ctx = cur.ctx;
        jIm ev = cur.ev;
        int voice = cur.voice;
        cur.list = null;
        cur.ctx = null;
        cur.ev = null;
        try {
            if (list == null || ctx == null || ev == null) return;
            if (!Options.on() || ev.GCJ() != kOK.dvY) return;
            if (Math.abs(ev.ek_()) > 1e-6 || ev.yIz() > 1e-6) return; // Bitwig built it (as EPz tests)
            // the span Nur.beI would draw: local [max(-preRoll, -offset), min(pieceLength, length - offset)] + pieceStart
            double base = ctx.Ori(), c = XL.dHm(-ctx.Yri()), from = XL.dHm(-ctx.Ni2()), to = ctx.emA() - base;
            double start = base + c, end = base + c + ev.dqG();
            double s0 = base + Math.max(from, c), e0 = base + Math.min(to, c + ev.dqG());
            if (!(e0 > s0)) return;
            weo env = SliceEnv.wrap(new kJN(voice, list, 5), ev, ctx, start, end);
            if (env == null) return;
            env.dHm(s0, 1, null, null);
            env.dHm(e0, 1);
            env.dHm();
        } catch (Throwable x) {
            fail(x);
        }
    }

    /**
     * Tail and stretch mode for new audio (NewTail): Bitwig's one factory for an audio event made from a file; fatyzzz-trim hooks it too.
     * allReturns (single areturn) so @Arg is legal: the file comes from ffm, the event's ref isn't resolved yet here.
     */
    @Hook(id = "slice-tail-on-import", target = jIm.class, method = "dHm(LDGz;LkOK;DZ)LjIm;", at = At.WRAP_RETURN, allReturns = true)
    public static jIm created(@Return jIm a, @Arg(0) DGz src) {
        try {
            if (a != null && (Options.newTail != 0 || Options.stretch)) NewTail.apply(a, src);
        } catch (Throwable t) {
            LOG.log("Slice tail for new audio failed, Bitwig's default kept", t);
        }
        return a;
    }

    /** Bitwig copies an event (copy.b_(source)); a drag's drop copies the preview: NewTail's late pick follows the copy. */
    @Hook(id = "slice-tail-on-copy", target = jIm.class, method = "b_(Lcom/bitwig/ramona/core/YQP;)V", at = At.ENTRY)
    public static void copied(@This jIm copy, @Arg(0) YQP src) {
        try {
            NewTail.copied(copy, src);
        } catch (Throwable t) {
            LOG.log("Slice tail for new audio: tracking a copy failed", t);
        }
    }

    // ---- F-Beats in the warp mode menu ----
    // F-Beats is the hidden warp mode id 4 (j2X.MgQ, stock "Stretch HD 24") rendered by fatyzzz-engine's native
    // library. It is offered only while that library reports the mode as taken over (FBeats.live); otherwise the menu
    // is stock and such clips play stock HD 24.

    static final kOK FBEATS = kOK.Ori;

    static {
        System.setProperty("fatyzzz.stretch", "1"); // fatyzzz-engine: someone shows F-Beats in the menu
    }

    // projects (their documents) already checked for F-Beats clips that play stock
    private static final Set<Object> TOLD = Collections.newSetFromMap(new WeakHashMap<>());

    /**
     * An F-Beats event is being sent to the engine. If F-Beats isn't playing, say so once per opened project: off
     * this thread, after giving the engine 20 s to report (at startup the project can load before it does).
     */
    static void fbeatsClip(jIm ev) {
        try {
            if (FBeats.live()) return;
            Object doc = ev.pav();
            if (doc == null) return;
            synchronized (TOLD) {
                if (!TOLD.add(doc)) return;
            }
            Thread t = new Thread(() -> {
                try {
                    for (int i = 0; i < 20; i++) {
                        Thread.sleep(1000);
                        if (FBeats.live()) return;
                    }
                    String msg = FBeats.projectNotice(true, false, false);
                    LOG.log(msg);
                    bml.notifications.Notifications.post(bml.notifications.Severity.WARNING, "fatyzzz Stretch", msg); // lasting, in the notification centre
                } catch (Throwable e) {
                    LOG.log("F-Beats project notice failed", e);
                }
            }, "fatyzzz-stretch-fbeats-notice");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** fatyzzz-engine 0.1.5 added the item itself; from 0.1.6 it sets this property and leaves the menu to us. */
    static boolean on() {
        return System.getProperty("fatyzzz.engine.runtime") != null && FBeats.live();
    }

    // accepted values of the warp mode menu: append ours
    @Hook(id = "fbeats-accept", target = asY.class, method = "mrB()Ljava/util/List;", at = At.WRAP_RETURN, allReturns = true)
    public static List accepted(@Return List modes) {
        try {
            if (modes == null || modes.contains(FBEATS) || !on()) return modes;
            List out = new ArrayList(modes);
            out.add(FBEATS);
            return out;
        } catch (Throwable t) {
            LOG.log("F-Beats accept failed, stock warp modes", t);
            return modes;
        }
    }

    // the menu: one more item after the GRANULAR group, which is right before the SPECTRAL group's call (added
    // directly: the group helper drops unlicensed ids). Not the GRANULAR call itself: fatyzzz-engine 0.1.5 replaces it.
    @Hook(id = "fbeats-menu", target = asY.class, method = "dHm(Lddn;)V", at = At.REPLACE_CALL, callOwner = asY.class,
            call = "dHm(Lddn;Ljava/lang/String;[LkOK;)V", occurrence = 2)
    public static void group(asY self, ddn menu, String title, kOK[] modes) {
        try {
            if (on()) {
                // what aPl.beI(dMt, j2X) does, with our title and description instead of the ones of id 4
                dcH item = menu.dHm("", () -> self.v2m(FBEATS));
                cOY.emA(item.Z(), () -> "F-Beats", true);
                cOY.emA(item.lHE(), () -> "Slices at onsets, transients untouched (fatyzzz)", false);
            }
        } catch (Throwable t) {
            LOG.log("F-Beats menu item failed, stock warp menu", t);
        }
        self.dHm(menu, title, modes);
    }

    // title of a value: menu item (k_/l_) and the closed dropdown (iF_); stock title of id 4 is "Stretch UHD"
    @Hook(id = "fbeats-title", target = cVj.class, method = "h_(Ljava/lang/Object;)LMlr;", at = At.WRAP_RETURN, allReturns = true)
    public static Mlr title(@Return Mlr title, @This cVj self, @Arg(0) Object value) {
        return ours(self, value) ? Ssl.dHm("F-Beats") : title;
    }

    @Hook(id = "fbeats-title-long", target = cVj.class, method = "x3F(Ljava/lang/Object;)LMlr;", at = At.WRAP_RETURN, allReturns = true)
    public static Mlr titleLong(@Return Mlr title, @This cVj self, @Arg(0) Object value) {
        return ours(self, value) ? Ssl.dHm("F-Beats") : title;
    }

    @Hook(id = "fbeats-button", target = cVj.class, method = "jb_()LMlr;", at = At.WRAP_RETURN, allReturns = true)
    public static Mlr button(@Return Mlr title, @This cVj self) {
        try {
            return self instanceof asY && ours(self, self.pb()) ? Ssl.dHm("F-Beats") : title;
        } catch (Throwable t) {
            return title;
        }
    }

    private static boolean ours(cVj self, Object value) {
        return value == FBEATS && self instanceof asY && on();
    }
}
