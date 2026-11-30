package io.github.fatyzzz.slice;

import bitwig.obf.CaY; // one event's playback piece (see SliceEnv)
import bitwig.obf.EPz; // builds the engine's event list; beI(List,CaY,poA,DDDI) = an audio event's expression envelopes
import bitwig.obf.Tl;
import bitwig.obf.aoP;
import bitwig.obf.ffm; // the sample file being inserted
import bitwig.obf.hql; // Bitwig's envelope builder: hql(voice, list, expression type), type 5 = Fade
import bitwig.obf.j2X;
import bitwig.obf.poA; // an audio event; dL_() fade-in, unz() fade-out, ckt() length
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import bml.api.This;
import com.bitwig.ramona.core.ytz;
import java.util.List;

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
    private static final String METHOD = "beI(Ljava/util/List;LCaY;LpoA;DDDI)V";

    /** The call being built (BEFORE_RETURN takes objects only, REPLACE_CALL only the call's own arguments). */
    private static final class Cur {
        List<Object> list;
        CaY ctx;
        poA ev;
        int voice;
    }

    private static final ThreadLocal<Cur> CUR = ThreadLocal.withInitial(Cur::new);
    private static int failures;

    /** One log line per failure, the first few only (this runs for every played event). */
    static void fail(Throwable t) {
        if (failures++ < 5) LOG.log("Slice declick failed, Bitwig's own envelope used", t);
    }

    @Hook(id = "slice-declick-enter", target = EPz.class, method = METHOD, at = At.ENTRY)
    public static void enter(@Arg(0) List<Object> list, @Arg(1) CaY ctx, @Arg(2) poA ev, @Arg(6) int voice) {
        Cur c = CUR.get();
        c.list = list;
        c.ctx = ctx;
        c.ev = ev;
        c.voice = voice;
    }

    /** Bitwig's call poA.beI(builder, -preRoll, pieceLength, -offset, length, step, pieceStart), decorated for Slice. */
    @Hook(id = "slice-declick-fade", target = EPz.class, method = METHOD, at = At.REPLACE_CALL, callOwner = poA.class,
            call = "beI(Ljava/lang/Object;DDDDDD)V", occurrence = 1)
    public static void fade(poA ev, Object builder, double a, double b, double c, double len, double step, double base) {
        Object use = builder;
        try {
            CaY ctx = CUR.get().ctx;
            if (ctx != null && builder instanceof Tl t) {
                Tl w = SliceEnv.wrap(t, ev, ctx, base + c, base + c + len);
                if (w != null) use = w;
            }
        } catch (Throwable x) {
            fail(x);
            use = builder;
        }
        ev.beI(use, a, b, c, len, step, base); // the original call, exactly once
    }

    /**
     * Slice events without fades get no envelope from Bitwig: build a flat one (gain 1) over the same span, notched.
     * The arguments come from the ENTRY stash: the return's stack map frame declares the locals dead.
     */
    @Hook(id = "slice-declick-nofade", target = EPz.class, method = METHOD, at = At.BEFORE_RETURN)
    public static void noFade() {
        Cur cur = CUR.get();
        List<Object> list = cur.list;
        CaY ctx = cur.ctx;
        poA ev = cur.ev;
        int voice = cur.voice;
        cur.list = null;
        cur.ctx = null;
        cur.ev = null;
        try {
            if (list == null || ctx == null || ev == null) return;
            if (!Options.on() || ev.jTs() != j2X.unz) return;
            if (Math.abs(ev.dL_()) > 1e-6 || ev.unz() > 1e-6) return; // Bitwig built it (as EPz tests)
            // the span Nur.beI would draw: local [max(-preRoll, -offset), min(pieceLength, length - offset)] + pieceStart
            double base = ctx.MgQ(), c = aoP.beI(-ctx.sCA()), from = aoP.beI(-ctx.tWW()), to = ctx.Gef() - base;
            double start = base + c, end = base + c + ev.ckt();
            double s0 = base + Math.max(from, c), e0 = base + Math.min(to, c + ev.ckt());
            if (!(e0 > s0)) return;
            Tl env = SliceEnv.wrap(new hql(voice, list, 5), ev, ctx, start, end);
            if (env == null) return;
            env.beI(s0, 1, null, null);
            env.beI(e0, 1);
            env.beI();
        } catch (Throwable x) {
            fail(x);
        }
    }

    /**
     * Tail and stretch mode for new audio (NewTail): Bitwig's one factory for an audio event made from a file; fatyzzz-trim hooks it too.
     * allReturns (single areturn) so @Arg is legal: the file comes from ffm, the event's ref isn't resolved yet here.
     */
    @Hook(id = "slice-tail-on-import", target = poA.class, method = "beI(Lffm;Lj2X;DZ)LpoA;", at = At.WRAP_RETURN, allReturns = true)
    public static poA created(@Return poA a, @Arg(0) ffm src) {
        try {
            if (a != null && (Options.newTail != 0 || Options.stretch)) NewTail.apply(a, src);
        } catch (Throwable t) {
            LOG.log("Slice tail for new audio failed, Bitwig's default kept", t);
        }
        return a;
    }

    /** Bitwig copies an event (copy.b_(source)); a drag's drop copies the preview: NewTail's late pick follows the copy. */
    @Hook(id = "slice-tail-on-copy", target = poA.class, method = "b_(Lcom/bitwig/ramona/core/ytz;)V", at = At.ENTRY)
    public static void copied(@This poA copy, @Arg(0) ytz src) {
        try {
            NewTail.copied(copy, src);
        } catch (Throwable t) {
            LOG.log("Slice tail for new audio: tracking a copy failed", t);
        }
    }
}
