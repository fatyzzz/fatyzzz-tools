package io.github.fatyzzz.trackpad;

import bitwig.obf.dLl;
import bitwig.obf.dLm;
import bitwig.obf.dPw;
import bitwig.obf.dog;
import bitwig.obf.drf;
import bitwig.obf.dty;
import bitwig.obf.dvJ;
import bitwig.obf.dwF;
import bitwig.obf.eqw;
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.This;
import com.bitwig.base.geom.mLC;
import com.bitwig.mac_windowing_system.CocoaTopLevelWindowHandle;
import io.github.fatyzzz.trackpad.core.Pad;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Trackpad hooks (Bitwig 6.1.7 macOS names).
 * <ul>
 * <li>Scroll over a value control: dPw (the base of knobs, faders and number fields) answers Bitwig's wheel hit test,
 * both the mouse path beI and the "Trust trackpad gestures" path Gef, with a {@link ValueScroll} that drives Bitwig's own
 * value drag (dPz). The base answer is null, so returning null is exactly stock.</li>
 * <li>CocoaTopLevelWindowHandle (unobfuscated): the raw wheel event feeds the takeover guard and installs the native
 * monitor once; mouse down and window deactivation end an open edit.</li>
 * <li>Option + pinch: dty.beI(dLm) turns a pinch into a Ctrl+wheel zoom; with Option held its wheel call runs Bitwig's
 * zoom_in/out_vertically on the editor instead.</li>
 * </ul>
 */
public final class Hooks {
    private Hooks() {}

    static final Bml.Mod MOD = Bml.mod(Options.MOD_ID);
    static final Pad PAD = new Pad();
    private static final AtomicBoolean MONITOR_TRIED = new AtomicBoolean();
    private static final AtomicBoolean TICK_PENDING = new AtomicBoolean();
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "fatyzzz-trackpad");
        t.setDaemon(true);
        return t;
    });
    private static final Runnable TICK = Hooks::tick, SETTLE = Hooks::settle, END = Hooks::end;

    static void logOnce(String what, Throwable t) {
        if (LOGGED.add(what)) MOD.log("trackpad: " + what + " failed (logged once)", t);
    }

    /** On Bitwig's UI thread: now when already there, else queued. */
    static void onUi(Runnable r) {
        drf app = drf.EO();
        if (app.isEventDispatchThread()) r.run();
        else app.asyncExec(r);
    }

    // ---- raw events (AppKit main thread, before Bitwig dispatches them)

    @Hook(id = "trackpad-raw-wheel", target = CocoaTopLevelWindowHandle.class,
            method = "handleMouseWheelEvent(JIIZFFFFFFFFFZZ)V", at = At.ENTRY)
    public static void rawWheel(@Arg(11) float scrollX, @Arg(12) float scrollY, @Arg(13) boolean precise) {
        try {
            if (!Options.values()) return;
            if (MONITOR_TRIED.compareAndSet(false, true)) PAD.setMonitored(NativeMonitor.installOrLog());
            PAD.onRawWheel(scrollX, scrollY, precise, System.nanoTime(), Options.delayNs());
        } catch (Throwable t) {
            logOnce("raw wheel", t);
        }
    }

    @Hook(id = "trackpad-mouse-down", target = CocoaTopLevelWindowHandle.class,
            method = "handleMouseButtonPressedEvent(JIIIZFFFFFFFI)V", at = At.ENTRY)
    public static void mouseDown() {
        endSoon();
    }

    @Hook(id = "trackpad-window-deactivated", target = CocoaTopLevelWindowHandle.class,
            method = "handleWindowDeactivatedEvent()V", at = At.ENTRY)
    public static void deactivated() {
        endSoon();
    }

    @Hook(id = "trackpad-window-close", target = CocoaTopLevelWindowHandle.class,
            method = "handleWindowWillCloseEvent()V", at = At.ENTRY)
    public static void closing() {
        endSoon();
    }

    static void settingOff() {
        endSoon();
    }

    private static void endSoon() {
        try {
            if (PAD.editing()) onUi(END);
        } catch (Throwable t) {
            logOnce("end edit", t);
        }
    }

    private static void end() {
        try {
            PAD.endEdit();
        } catch (Throwable t) {
            logOnce("end edit", t);
        }
    }

    /** From the native monitor (finger lifted, new touch, inertia over). */
    static void settleSoon() {
        drf.EO().asyncExec(SETTLE);
    }

    private static void settle() {
        try {
            PAD.settle();
        } catch (Throwable t) {
            logOnce("settle edit", t);
        }
    }

    // ---- scroll over a value control (UI thread)

    @Hook(id = "trackpad-value-wheel", target = dPw.class,
            method = "beI(DDLcom/bitwig/base/geom/mLC;Leqw;)Ldty;", at = At.OVERRIDE_INSTEAD)
    public static dty wheelHandler(@This dPw control, @Arg(2) mLC orientation, @Arg(3) eqw mods) {
        return claim(control, orientation, mods);
    }

    @Hook(id = "trackpad-value-wheel-trusted", target = dPw.class,
            method = "Gef(DDLcom/bitwig/base/geom/mLC;Leqw;)Ldty;", at = At.OVERRIDE_INSTEAD)
    public static dty trustedWheelHandler(@This dPw control, @Arg(2) mLC orientation, @Arg(3) eqw mods) {
        return claim(control, orientation, mods);
    }

    /** Vertical scroll only: horizontal stays with the panel (device chain pan). Null = stock. */
    private static dty claim(dPw control, mLC orientation, eqw mods) {
        try {
            if (!Options.values() || orientation == null || orientation.beI()) return null;
            boolean modOk = Options.modifierOk(mods == null ? 0 : mods.ymo());
            return PAD.mayTakeOver(control, Options.delayNs(), modOk) ? new ValueScroll(control) : null;
        } catch (Throwable t) {
            logOnce("wheel hit test", t);
            return null;
        }
    }

    /** One wheel event for a control that took the scroll. */
    static void wheel(dPw control, dLl e) {
        try {
            if (!Options.values()) {
                PAD.endEdit();
                return;
            }
            if (e.wGt() != null && e.wGt().beI()) return; // a mouse button is down: Bitwig's own drag has the control
            if (e.iFu() != null && e.iFu().beI()) return;
            boolean fine = e.ymo() != null && e.ymo().beI(); // Shift
            double px = Pad.px(e.kwH(), Options.sensitivity(), Options.invert(), fine);
            PAD.onWheel(control, px, fine, System.nanoTime(), () -> ValueEdit.begin(control, e));
            if (PAD.editing() && TICK_PENDING.compareAndSet(false, true)) TIMER.schedule(Hooks::tickSoon, Pad.IDLE_NS, TimeUnit.NANOSECONDS);
        } catch (Throwable t) {
            logOnce("value scroll", t);
        }
    }

    private static void tickSoon() {
        try {
            drf.EO().asyncExec(TICK);
        } catch (Throwable t) {
            TICK_PENDING.set(false);
            logOnce("idle timer", t);
        }
    }

    private static void tick() {
        TICK_PENDING.set(false);
        try {
            long left = PAD.tick(System.nanoTime());
            if (left > 0 && TICK_PENDING.compareAndSet(false, true)) TIMER.schedule(Hooks::tickSoon, left, TimeUnit.NANOSECONDS);
        } catch (Throwable t) {
            logOnce("idle end", t);
        }
    }

    // ---- Option + pinch (UI thread)

    /** Fingers apart by about 0.08 magnification per vertical zoom step (Bitwig's pinch wheel: -600 px per 1.0). */
    static final double PINCH_STEP_PX = 48;
    private static int pinchMods;
    private static double pinchAcc;
    private static long pinchLastNs;

    @Hook(id = "trackpad-pinch-mods", target = dty.class, method = "beI(LdLm;)V", at = At.ENTRY)
    public static void pinchMods(@Arg(0) dLm e) {
        try {
            pinchMods = e != null && e.ymo() != null ? e.ymo().ymo() : 0;
        } catch (Throwable t) {
            pinchMods = 0;
            logOnce("pinch modifiers", t);
        }
    }

    @Hook(id = "trackpad-option-pinch", target = dty.class, method = "beI(LdLm;)V", at = At.REPLACE_CALL,
            callOwner = dty.class, call = "beI(LdLl;)V", occurrence = 1)
    public static void pinch(dty handler, dLl e) {
        try {
            if ((pinchMods & 8) != 0 && Options.pinchZoom() && zoomVertically(handler.jQ_(), e.kwH())) return;
        } catch (Throwable t) {
            logOnce("option pinch", t);
        }
        handler.beI(e);
    }

    /** False when no editor under the pinch has the vertical zoom actions: the stock horizontal zoom runs then. */
    private static boolean zoomVertically(dwF widget, double d) {
        if (widget == null) return false;
        dog in = widget.MgQ(dvJ.MgQ), out = widget.MgQ(dvJ.BBg); // zoom_in_vertically, zoom_out_vertically
        if (in == null || out == null) return false;
        long now = System.nanoTime();
        if (now - pinchLastNs > 300_000_000L) pinchAcc = 0;
        pinchLastNs = now;
        pinchAcc += d; // negative = fingers apart = zoom in
        for (; pinchAcc <= -PINCH_STEP_PX; pinchAcc += PINCH_STEP_PX) in.mEL();
        for (; pinchAcc >= PINCH_STEP_PX; pinchAcc -= PINCH_STEP_PX) out.mEL();
        return true;
    }

}
