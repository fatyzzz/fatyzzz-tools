package io.github.fatyzzz.trackpad;

import io.github.fatyzzz.trackpad.core.Pad;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Optional;

/**
 * [NSEvent addLocalMonitorForEventsMatchingMask:NSEventMaskScrollWheel handler:] through the FFM API: gives the
 * touch phase and inertia flags Bitwig's own wheel event drops. The handler is a global ObjC block whose invoke is a
 * Java upcall; returning nil swallows the event (inertia after a value edit). Never removed: it lives as long as Bitwig.
 */
final class NativeMonitor {
    private NativeMonitor() {}

    private static final long SCROLL_WHEEL_MASK = 1L << 22; // NSEventMaskScrollWheel
    private static final int BLOCK_IS_GLOBAL = 1 << 28;
    private static MethodHandle msgLong, msgByte;
    private static MemorySegment selPhase, selMomentum, selPrecise;

    /** Installs the monitor. False (one log line) when FFM or the ObjC runtime isn't usable: timeout mode then. */
    static boolean installOrLog() {
        try {
            install();
            Hooks.MOD.log("trackpad: native gesture monitor on");
            return true;
        } catch (Throwable t) {
            Hooks.MOD.log("trackpad: native gesture monitor unavailable, using the 250 ms timeout (" + t + ")");
            return false;
        }
    }

    private static void install() throws Throwable {
        Linker linker = Linker.nativeLinker();
        Arena arena = Arena.global();
        SymbolLookup objc = SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", arena);
        MemorySegment msgSend = objc.findOrThrow("objc_msgSend");
        MethodHandle getClass = linker.downcallHandle(objc.findOrThrow("objc_getClass"),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        MethodHandle sel = linker.downcallHandle(objc.findOrThrow("sel_registerName"),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        // objc_msgSend is called with each exact prototype, as arm64 requires
        msgLong = linker.downcallHandle(msgSend,
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        msgByte = linker.downcallHandle(msgSend,
                FunctionDescriptor.of(ValueLayout.JAVA_BYTE, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        MethodHandle addMonitor = linker.downcallHandle(msgSend, FunctionDescriptor.of(ValueLayout.ADDRESS,
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
        selPhase = (MemorySegment) sel.invokeExact(arena.allocateFrom("phase"));
        selMomentum = (MemorySegment) sel.invokeExact(arena.allocateFrom("momentumPhase"));
        selPrecise = (MemorySegment) sel.invokeExact(arena.allocateFrom("hasPreciseScrollingDeltas"));
        MemorySegment selAdd = (MemorySegment) sel.invokeExact(arena.allocateFrom("addLocalMonitorForEventsMatchingMask:handler:"));
        MemorySegment nsEvent = (MemorySegment) getClass.invokeExact(arena.allocateFrom("NSEvent"));
        if (nsEvent.equals(MemorySegment.NULL)) throw new IllegalStateException("no NSEvent class");

        Optional<MemorySegment> isa = linker.defaultLookup().find("_NSConcreteGlobalBlock");
        if (isa.isEmpty()) isa = SymbolLookup.libraryLookup("/usr/lib/libSystem.B.dylib", arena).find("_NSConcreteGlobalBlock");
        MemorySegment invoke = linker.upcallStub(
                MethodHandles.lookup().findStatic(NativeMonitor.class, "handle",
                        MethodType.methodType(MemorySegment.class, MemorySegment.class, MemorySegment.class)),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS), arena);
        MemorySegment descriptor = arena.allocate(16, 8); // Block_descriptor_1 {reserved, size}
        descriptor.set(ValueLayout.JAVA_LONG, 8, 32);
        MemorySegment block = arena.allocate(32, 8); // Block_literal {isa, flags, reserved, invoke, descriptor}
        block.set(ValueLayout.ADDRESS, 0, isa.orElseThrow(() -> new IllegalStateException("no _NSConcreteGlobalBlock")));
        block.set(ValueLayout.JAVA_INT, 8, BLOCK_IS_GLOBAL);
        block.set(ValueLayout.ADDRESS, 16, invoke);
        block.set(ValueLayout.ADDRESS, 24, descriptor);

        MemorySegment monitor = (MemorySegment) addMonitor.invokeExact(nsEvent, selAdd, SCROLL_WHEEL_MASK, block);
        if (monitor.equals(MemorySegment.NULL)) throw new IllegalStateException("addLocalMonitor returned nil");
    }

    /** Block invoke (AppKit main thread): NSEvent *(^)(NSEvent *). Must never throw into native code. */
    private static MemorySegment handle(MemorySegment block, MemorySegment event) {
        try {
            boolean precise = (byte) msgByte.invokeExact(event, selPrecise) != 0;
            int phase = (int) (long) msgLong.invokeExact(event, selPhase);
            int momentum = (int) (long) msgLong.invokeExact(event, selMomentum);
            int r = Hooks.PAD.onNative(precise, phase, momentum, Options.ignoreMomentum());
            if ((r & Pad.SETTLE) != 0) Hooks.settleSoon();
            if ((r & Pad.DROP) != 0) return MemorySegment.NULL;
        } catch (Throwable t) {
            Hooks.logOnce("native monitor", t);
        }
        return event;
    }
}
