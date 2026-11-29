package io.github.fatyzzz.trackpad;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

/**
 * [[NSHapticFeedbackManager defaultPerformer] performFeedbackPattern:NSHapticFeedbackPatternAlignment
 * performanceTime:NSHapticFeedbackPerformanceTimeNow] through FFM, as {@link NativeMonitor} calls AppKit. A Force Touch
 * trackpad plays it while a finger touches it; anything else ignores it. Unavailable: one log line, then silent.
 */
final class Haptic {
    private Haptic() {}

    private static final long ALIGNMENT = 1, NOW = 1;
    private static MethodHandle perform;
    private static MemorySegment performer, selPerform;
    private static boolean tried, broken;

    /** One alignment tick. UI thread. */
    static void tick() {
        if (broken) return;
        try {
            if (!tried) {
                tried = true;
                init();
            }
            perform.invokeExact(performer, selPerform, ALIGNMENT, NOW);
        } catch (Throwable t) {
            broken = true;
            Hooks.MOD.log("trackpad: haptic feedback unavailable (" + t + ")");
        }
    }

    private static void init() throws Throwable {
        Linker linker = Linker.nativeLinker();
        Arena arena = Arena.global();
        SymbolLookup objc = SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", arena);
        MemorySegment msgSend = objc.findOrThrow("objc_msgSend");
        MethodHandle getClass = linker.downcallHandle(objc.findOrThrow("objc_getClass"),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        MethodHandle sel = linker.downcallHandle(objc.findOrThrow("sel_registerName"),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        MethodHandle msgId = linker.downcallHandle(msgSend,
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        perform = linker.downcallHandle(msgSend, FunctionDescriptor.ofVoid(
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG));
        MemorySegment manager = (MemorySegment) getClass.invokeExact(arena.allocateFrom("NSHapticFeedbackManager"));
        if (manager.equals(MemorySegment.NULL)) throw new IllegalStateException("no NSHapticFeedbackManager");
        MemorySegment selDefault = (MemorySegment) sel.invokeExact(arena.allocateFrom("defaultPerformer"));
        selPerform = (MemorySegment) sel.invokeExact(arena.allocateFrom("performFeedbackPattern:performanceTime:"));
        performer = (MemorySegment) msgId.invokeExact(manager, selDefault); // a shared singleton, never released
        if (performer.equals(MemorySegment.NULL)) throw new IllegalStateException("no default haptic performer");
    }
}
