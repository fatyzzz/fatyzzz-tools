package io.github.fatyzzz.engine;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Windows: loads fatyzzz_engine.dll into the just-started audio engine with kernel32 through FFM
 * (OpenProcess, VirtualAllocEx, WriteProcessMemory, CreateRemoteThread(LoadLibraryW)). Same as engine-win/src/fz_inject.cpp.
 * Called from Hooks.start() after pb.start() when os.name starts with "Windows". Never throws.
 */
final class WinInject {
    private WinInject() {}

    private static final int PROCESS_ACCESS = 0x0002 | 0x0008 | 0x0010 | 0x0020 | 0x0400; // CREATE_THREAD|VM_OPERATION|VM_READ|VM_WRITE|QUERY_INFORMATION
    private static final int MEM_COMMIT_RESERVE = 0x3000, MEM_RELEASE = 0x8000, PAGE_READWRITE = 0x04;

    /** true when LoadLibraryW returned a module in the target (the DLL then logs to %APPDATA%\fatyzzz-engine). */
    static boolean inject(long pid, Path dll, int timeoutMs) {
        Linker l = Linker.nativeLinker();
        try (Arena a = Arena.ofConfined()) {
            SymbolLookup k = SymbolLookup.libraryLookup("kernel32", a);
            MethodHandle openProcess = h(l, k, "OpenProcess", FunctionDescriptor.of(ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT));
            MethodHandle allocEx = h(l, k, "VirtualAllocEx", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, JAVA_INT, JAVA_INT));
            MethodHandle freeEx = h(l, k, "VirtualFreeEx", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG, JAVA_INT));
            MethodHandle write = h(l, k, "WriteProcessMemory", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS));
            MethodHandle remote = h(l, k, "CreateRemoteThread",
                    FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS, JAVA_INT, ADDRESS));
            MethodHandle wait = h(l, k, "WaitForSingleObject", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
            MethodHandle exitCode = h(l, k, "GetExitCodeThread", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
            MethodHandle close = h(l, k, "CloseHandle", FunctionDescriptor.of(JAVA_INT, ADDRESS));
            // kernel32 is mapped at the same address in every process of this boot, so our LoadLibraryW is the target's
            MemorySegment loadLibrary = k.find("LoadLibraryW").orElseThrow();

            MemorySegment proc = (MemorySegment) openProcess.invokeExact(PROCESS_ACCESS, 0, (int) pid);
            if (proc.address() == 0) return fail("OpenProcess failed");
            try {
                byte[] path = (dll.toAbsolutePath() + "\0").getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
                MemorySegment local = a.allocate(path.length);
                local.copyFrom(MemorySegment.ofArray(path));
                MemorySegment mem = (MemorySegment) allocEx.invokeExact(proc, MemorySegment.NULL, (long) path.length, MEM_COMMIT_RESERVE, PAGE_READWRITE);
                if (mem.address() == 0) return fail("VirtualAllocEx failed");
                try {
                    if ((int) write.invokeExact(proc, mem, local, (long) path.length, MemorySegment.NULL) == 0) return fail("WriteProcessMemory failed");
                    MemorySegment t = (MemorySegment) remote.invokeExact(proc, MemorySegment.NULL, 0L, loadLibrary, mem, 0, MemorySegment.NULL);
                    if (t.address() == 0) return fail("CreateRemoteThread failed");
                    try {
                        if ((int) wait.invokeExact(t, timeoutMs) != 0) return fail("LoadLibraryW did not return in " + timeoutMs + " ms");
                        MemorySegment code = a.allocate(ValueLayout.JAVA_INT);
                        int ok = (int) exitCode.invokeExact(t, code);
                        // the thread exit code is the low 32 bits of the HMODULE: 0 = load failed
                        return ok != 0 && code.get(ValueLayout.JAVA_INT, 0) != 0 || fail("LoadLibraryW returned NULL");
                    } finally {
                        int ignored = (int) close.invokeExact(t);
                    }
                } finally {
                    int ignored = (int) freeEx.invokeExact(proc, mem, 0L, MEM_RELEASE);
                }
            } finally {
                int ignored = (int) close.invokeExact(proc);
            }
        } catch (Throwable e) {
            Hooks.MOD.log("engine DLL injection failed", e);
            return false;
        }
    }

    private static MethodHandle h(Linker l, SymbolLookup k, String name, FunctionDescriptor d) {
        return l.downcallHandle(k.find(name).orElseThrow(() -> new IllegalStateException("kernel32!" + name)), d);
    }

    private static boolean fail(String why) {
        Hooks.MOD.log("engine DLL injection: " + why);
        return false;
    }
}
