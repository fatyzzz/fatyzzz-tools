package io.github.fatyzzz.engine;

import bml.api.Bml;
import bml.api.Hook;
import bml.api.At;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/**
 * Loads our native library into the audio engine (ji.iMb() builds the engine's ProcessBuilder and starts it). That is
 * all this mod does in Java: what the library offers is shown by other mods (F-Beats: fatyzzz-slice's SliceHooks),
 * which read the status file the library writes.
 */
public final class Hooks {
    private Hooks() {}

    static final Bml.Mod MOD = Bml.mod("fatyzzz-engine");

    static final String OS = System.getProperty("os.name", ""), ARCH = System.getProperty("os.arch", "");
    // How the native library gets into the engine: macOS dylib (universal arm64 + x86_64, dyld picks the slice) via
    // DYLD_INSERT_LIBRARIES, Linux x64 .so via LD_PRELOAD, Windows x64 DLL injected after start (WinInject).
    // null = no native library here: every hook stays stock.
    static final String PLATFORM = OS.startsWith("Mac") && ARCH.matches("aarch64|arm64|x86_64|amd64") ? "mac"
            : OS.startsWith("Windows") && ARCH.matches("amd64|x86_64") ? "windows"
            : OS.startsWith("Linux") && ARCH.matches("amd64|x86_64") ? "linux" : null;
    static final boolean SUPPORTED = PLATFORM != null;

    static {
        // tells fatyzzz-slice that this version has no menu hooks of its own (0.1.5 had: slice then adds nothing)
        System.setProperty("fatyzzz.engine.runtime", "1");
        if (!SUPPORTED) MOD.log("no native library for " + OS + " " + ARCH + ": F-Beats off, Bitwig stays stock");
    }

    @Hook(id = "engine-env", target = bitwig.obf.ji.class, method = "iMb", at = At.REPLACE_CALL,
            callOwner = ProcessBuilder.class, call = "start", occurrence = 1)
    public static Process start(ProcessBuilder pb) throws IOException {
        if (!SUPPORTED) return pb.start();
        if (PLATFORM.equals("windows")) return startWindows(pb);
        boolean linux = PLATFORM.equals("linux");
        String var = linux ? "LD_PRELOAD" : "DYLD_INSERT_LIBRARIES";
        try {
            Path lib = MOD.resource(linux ? "so" : "dylib").toAbsolutePath();
            if (lib.toFile().isFile()) {
                Map<String, String> env = pb.environment();
                String old = env.get(var);
                String val = old == null || old.isEmpty() ? lib.toString() : old + ":" + lib;
                env.put(var, val);
                MOD.log("engine " + var + "=" + val);
            } else {
                MOD.log("engine library missing: " + lib);
            }
        } catch (Throwable t) {
            MOD.log("could not set " + var, t);
        }
        return pb.start();
    }

    // Windows has no preload variable: start the engine, then LoadLibraryW our DLL into it (WinInject, kernel32 via FFM)
    private static Process startWindows(ProcessBuilder pb) throws IOException {
        Process p = pb.start();
        try {
            Path dll = MOD.resource("dll").toAbsolutePath();
            if (!dll.toFile().isFile()) {
                MOD.log("engine library missing: " + dll);
                return p;
            }
            Thread t = new Thread(() -> {
                boolean ok = WinInject.inject(p.pid(), dll, 10000);
                MOD.log("engine DLL " + dll + (ok ? " loaded into pid " : " NOT loaded into pid ") + p.pid());
            }, "fatyzzz-engine-inject");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            MOD.log("could not inject the engine DLL", t);
        }
        return p;
    }
}
