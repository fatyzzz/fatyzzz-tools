package io.github.fatyzzz.engine;

import bml.api.Bml;
import bml.api.Hook;
import bml.api.At;
import bml.notifications.Notifications;
import bml.notifications.Severity;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads our native library into the audio engine (ji.iMb() builds the engine's ProcessBuilder and starts it) and tells
 * the user once when the library could not hook or nobody shows what it offers (Notice). Everything else is shown by
 * other mods (F-Beats: fatyzzz-slice's SliceHooks), which read the status file the library writes.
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
        watch(System.currentTimeMillis());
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

    // ---- one notice per launch per case ----

    private static final Set<String> TOLD = ConcurrentHashMap.newKeySet();
    private static final File STATUS = statusFile();

    // where the native library writes its status: %APPDATA% (Windows), XDG config (Linux), Application Support (macOS)
    private static File statusFile() {
        String home = System.getProperty("user.home");
        if (OS.startsWith("Windows")) return new File(System.getenv().getOrDefault("APPDATA", home), "fatyzzz-engine/status");
        if (OS.startsWith("Mac")) return new File(home, "Library/Application Support/fatyzzz-engine/status");
        String x = System.getenv("XDG_CONFIG_HOME");
        return new File(x != null && !x.isEmpty() ? x : home + "/.config", "fatyzzz-engine/status");
    }

    // "... pid=N" at the end of the status: is that process running
    private static boolean alive(String status) {
        int i = status.lastIndexOf("pid=");
        try {
            return i >= 0 && ProcessHandle.of(Long.parseLong(status.substring(i + 4).trim())).map(ProcessHandle::isAlive).orElse(false);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    // the status of the engine in use: written after this start, or by a process that is still running (the launch
    // hook also sees other child processes, so a start can be newer than the status of the engine that is in use)
    private static String status(long startedAt) {
        try {
            if (!SUPPORTED || !STATUS.isFile()) return null;
            String st = Files.readString(STATUS.toPath()).trim();
            return STATUS.lastModified() >= startedAt - 1000 || alive(st) ? st : null;
        } catch (Throwable t) {
            return null;
        }
    }

    // fatyzzz Stretch is loaded: it registers with the frameworks (BML's list) and sets a property (0.1.7 on)
    private static boolean stretch() {
        if (System.getProperty("fatyzzz.stretch") != null) return true;
        try {
            for (String f : new String[] {"action-menu-composition-framework", "preferences-composition-framework"})
                for (Bml.Registration r : Bml.registrations(f)) if ("fatyzzz-slice".equals(r.modId())) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    // Off the UI thread: give Bitwig's window and the library time (the status comes a moment after the engine start),
    // then say what is wrong, if anything. Nothing is shown when F-Beats is hooked and fatyzzz Stretch is there.
    private static void watch(long startedAt) {
        try {
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(8000);
                    String st = status(startedAt);
                    for (int i = 0; i < 30 && !Notice.settled(st); i++) {
                        Thread.sleep(500);
                        st = status(startedAt);
                    }
                    String msg = Notice.pick(st, stretch());
                    MOD.log("native status: " + st + (msg == null ? "" : " -> notice: " + msg));
                    if (msg != null && TOLD.add(msg)) { // a lasting message in Bitwig's notification centre (top right), not a toast
                        int c = msg.indexOf(": ");
                        Notifications.post(Severity.WARNING, c > 0 ? msg.substring(0, c) : "fatyzzz Engine", c > 0 ? msg.substring(c + 2) : msg);
                    }
                } catch (Throwable e) {
                    MOD.log("status notice failed", e);
                }
            }, "fatyzzz-engine-status");
            t.setDaemon(true);
            t.start();
        } catch (Throwable e) {
            MOD.log("status notice failed", e);
        }
    }
}
