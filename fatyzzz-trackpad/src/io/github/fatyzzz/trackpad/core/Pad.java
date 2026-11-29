package io.github.fatyzzz.trackpad.core;

import java.util.function.Supplier;

/**
 * Bitwig-free state of "scroll over a control changes its value": the takeover guard, the open value edit (one undo
 * step), its end paths and the native gesture filter. Synchronized: the hooks run on Bitwig's UI thread, the native
 * monitor on the AppKit main thread (in practice the same thread). Times are System.nanoTime() values.
 *
 * <p>Pairing rule: an {@link Edit} comes from {@code begin} (which opened Bitwig's undo transaction) and gets exactly one
 * {@link Edit#end()}, always on the caller's thread, before any other edit begins.
 */
public final class Pad {
    /** One open value edit. move: value movement in drag pixels, positive = up. */
    public interface Edit {
        void move(double px);

        /** fine: Shift held (no soft snap). */
        default void move(double px, boolean fine) {
            move(px);
        }

        void end();
    }

    /** onNative result bits: DROP = swallow the event, SETTLE = call {@link #settle()} on the UI thread soon. */
    public static final int PASS = 0, DROP = 1, SETTLE = 2;
    /** NSEventPhase values. */
    public static final int BEGAN = 1, STATIONARY = 2, CHANGED = 4, ENDED = 8, CANCELLED = 16, MAY_BEGIN = 32;
    /** Idle end without a finger on the pad (or without the native monitor). */
    public static final long IDLE_NS = 250_000_000L;
    /** Idle end while the monitor says a finger rests on the pad: a lost "ended" must not leave the edit open forever. */
    public static final long FINGER_DOWN_NS = 3_000_000_000L;
    /** Fine adjustment with Shift: the factor Bitwig's own value drag uses (dPz). */
    public static final double FINE = 0.1;

    // raw scroll events (every window, before Bitwig dispatches them)
    private long lastMoveNs = Long.MIN_VALUE / 2;
    private long gapNs = Long.MAX_VALUE;
    private double rawDx, rawDy;
    private boolean rawPrecise;
    private boolean refused;
    /** The control the last edit was on, while every scroll event since went to it: a quick re-scroll keeps adjusting. */
    private Object lastOwner;
    private boolean unclaimed;

    // the open edit
    private Edit edit;
    private Object owner;
    private long lastEditNs;
    private long editGen;

    // native monitor (absent: all false/0, timeout mode)
    private boolean monitored, fingerDown, momentum;
    private long gen, liftedGen = -1, swallowGen = -1;

    /** Value movement in drag pixels for a wheel delta d (Bitwig's sign: positive = fingers up with natural scrolling). */
    public static double px(double d, double sensitivity, boolean invert, boolean fine) {
        return d * sensitivity * (invert ? -1 : 1) * (fine ? FINE : 1);
    }

    /** Each native scroll event, before Bitwig dispatches it. A still event (no delta) doesn't count as scrolling. */
    public synchronized void onRawWheel(double dx, double dy, boolean precise, long now, long delayNs) {
        rawDx = dx;
        rawDy = dy;
        rawPrecise = precise;
        if (dx == 0 && dy == 0) return;
        if (edit == null && unclaimed) lastOwner = null; // the previous event went elsewhere (a panel)
        unclaimed = true;
        gapNs = now - lastMoveNs;
        lastMoveNs = now;
        if (gapNs >= delayNs) refused = false;
    }

    /**
     * Bitwig's wheel hit test reached a control. True when it may take the scroll: the scroll started after delayNs
     * without scrolling (so never in the middle of a panel scroll or its inertia), or the control already has the edit.
     */
    public synchronized boolean mayTakeOver(Object widget, long delayNs, boolean modifierOk) {
        if (edit != null && owner == widget) return true;
        return modifierOk && (gapNs >= delayNs || (edit == null && widget == lastOwner));
    }

    /**
     * A wheel event reached a control's handler. Begins the edit on the first event that moves mostly vertically (a
     * sideways pan over a knob is left alone until the next pause), never from inertia or after the finger lifted.
     * Returns whether the event changed the value.
     */
    public synchronized boolean onWheel(Object widget, double px, long now, Supplier<Edit> begin) {
        return onWheel(widget, px, false, now, begin);
    }

    /** {@link #onWheel(Object, double, long, Supplier)} with Shift (fine) passed on to the edit. */
    public synchronized boolean onWheel(Object widget, double px, boolean fine, long now, Supplier<Edit> begin) {
        if (edit != null && (owner != widget || stale())) endEdit();
        if (edit == null) {
            if (px == 0 || refused) return false;
            if (monitored && rawPrecise && (momentum || liftedGen == gen)) return false;
            if (Math.abs(rawDx) > Math.abs(rawDy)) {
                refused = true;
                return false;
            }
            Edit e = begin.get();
            if (e == null) return false;
            edit = e;
            owner = widget;
            editGen = gen;
        }
        lastEditNs = now;
        unclaimed = false;
        try {
            edit.move(px, fine);
        } catch (RuntimeException | Error t) {
            endEdit();
            throw t;
        }
        return true;
    }

    /** Idle check. Returns ns until the next check is due, or -1 when no edit is open (or it just ended). */
    public synchronized long tick(long now) {
        if (edit == null) return -1;
        long left = lastEditNs + (monitored && fingerDown ? FINGER_DOWN_NS : IDLE_NS) - now;
        if (left > 0) return left;
        endEdit();
        return -1;
    }

    /** Ends the edit if the native monitor says its gesture is over. UI thread. */
    public synchronized void settle() {
        if (edit != null && stale()) endEdit();
    }

    /** Ends the open edit, if any (mouse down, window change, setting off, timeout). UI thread. */
    public synchronized void endEdit() {
        Edit e = edit;
        if (e != null) lastOwner = owner;
        edit = null;
        owner = null;
        if (e != null) e.end();
    }

    public synchronized boolean editing() {
        return edit != null;
    }

    /** Whether the current touch is in its inertia (momentum phase seen since it began). */
    public synchronized boolean coasting() {
        return monitored && momentum;
    }

    public synchronized void setMonitored(boolean on) {
        monitored = on;
    }

    private boolean stale() {
        return monitored && (editGen != gen || editGen == liftedGen);
    }

    /**
     * The native monitor saw a scroll event (phase/momentumPhase from NSEvent). Tracks touches; while the gesture was a
     * value edit and ignoreMomentum is on, its inertia is dropped so Bitwig never sees it.
     */
    public synchronized int onNative(boolean precise, int phase, int momentumPhase, boolean ignoreMomentum) {
        if (!precise) return PASS;
        if (phase == MAY_BEGIN || (phase == BEGAN && !fingerDown)) {
            gen++; // a new touch: whatever the last one edited is over
            fingerDown = true;
            momentum = false;
            return edit != null ? SETTLE : PASS;
        }
        if (phase == BEGAN) return PASS; // after MAY_BEGIN: the same touch starts moving
        if (phase == ENDED || phase == CANCELLED) {
            fingerDown = false;
            if (edit != null && editGen == gen && ignoreMomentum) {
                liftedGen = gen;
                swallowGen = gen;
                return SETTLE;
            }
            return PASS;
        }
        if (momentumPhase != 0) {
            momentum = true;
            if (swallowGen == gen) return DROP;
            if (edit != null && editGen == gen) {
                if (ignoreMomentum) { // the edit outlived the lift (setting changed mid-gesture): stop here
                    liftedGen = gen;
                    swallowGen = gen;
                    return DROP | SETTLE;
                }
                if (momentumPhase == ENDED || momentumPhase == CANCELLED) {
                    liftedGen = gen;
                    return SETTLE;
                }
            }
        }
        return PASS;
    }
}
