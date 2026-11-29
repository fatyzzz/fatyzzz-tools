package io.github.fatyzzz.engine;

import bitwig.obf.Lwz; // audio event Inspector section; XdI() builds the Tail dropdown
import bitwig.obf.Xc1; // engine record of an audio event; beI(poA) packs Anf (bits 6-7 = tail in Slice mode)
import bitwig.obf.hlX; // enum dropdown: static beI(zJr, WG[] items, htt accessor)
import bitwig.obf.htt;
import bitwig.obf.j2X; // warp mode, unz = Slice
import bitwig.obf.kOT;
import bitwig.obf.poA;
import bitwig.obf.zJr;
import bml.api.Arg;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.At;
import bml.api.This;
import com.bitwig.ramona.core.WG;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Loads our native library into the audio engine (ji.iMb() builds the engine's ProcessBuilder and starts it) and adds
 * Beats+ to the audio event Tail dropdown (see BeatsPlus).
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
        if (!SUPPORTED) MOD.log("no native library for " + OS + " " + ARCH + ": Beats+ off, Bitwig stays stock");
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
                injectedAt = System.currentTimeMillis();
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
            injectedAt = System.currentTimeMillis();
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

    // Beats+ in the Tail dropdown (BeatsPlus): our items and accessor instead of kOT.values() + TXD
    @Hook(id = "tail-menu", target = Lwz.class, method = "XdI", at = At.REPLACE_CALL, callOwner = hlX.class,
            call = "beI(LzJr;[Lcom/bitwig/ramona/core/WG;Lhtt;)LhlX;", occurrence = 1)
    public static hlX menu(zJr owner, WG[] items, htt stock) {
        if (!SUPPORTED) return hlX.beI(owner, items, stock);
        try {
            return hlX.beI(owner, new WG[] {kOT.beI, kOT.Gef, kOT.sCA, BeatsPlus.ITEM}, new BeatsPlus.Access());
        } catch (Throwable t) {
            MOD.log("Beats+ menu failed, stock Tail menu used", t);
            return hlX.beI(owner, items, stock);
        }
    }

    @Hook(id = "beats-plus-flag", target = Xc1.class, method = "beI(LpoA;)V", at = At.BEFORE_RETURN)
    public static void flag(@This Xc1 x, @Arg(0) poA a) {
        try {
            if (a.jTs() == j2X.unz && BeatsPlus.marked(a.p1J()) && nativeHooked()) x.Anf |= 3 << 6;
        } catch (Throwable t) {
            MOD.log("Beats+ flag failed, clip plays Ping-pong", t);
        }
    }

    // engine start with our library (ms), 0 = not injected this session
    private static volatile long injectedAt;
    private static volatile long checkedAt;
    private static volatile boolean hooked;
    private static final File STATUS = statusFile();

    // where the native library writes its status: %APPDATA% (Windows), XDG config (Linux), Application Support (macOS)
    private static File statusFile() {
        String home = System.getProperty("user.home");
        if ("windows".equals(PLATFORM)) return new File(System.getenv().getOrDefault("APPDATA", home), "fatyzzz-engine/status");
        if ("linux".equals(PLATFORM)) {
            String x = System.getenv("XDG_CONFIG_HOME");
            return new File(x != null && !x.isEmpty() ? x : home + "/.config", "fatyzzz-engine/status");
        }
        return new File(home, "Library/Application Support/fatyzzz-engine/status");
    }

    /** The native render hook is live in the current engine: its status file says "hooked" and was written after the engine started. */
    static boolean nativeHooked() {
        long now = System.currentTimeMillis();
        if (now - checkedAt < 1000) return hooked;
        boolean h = false;
        try {
            long t = injectedAt;
            h = t != 0 && STATUS.lastModified() >= t - 1000 && Files.readString(STATUS.toPath()).startsWith("hooked");
        } catch (Throwable ignored) {
        }
        if (h != hooked) MOD.log("native render hook " + (h ? "live: Beats+ clips use it" : "not live: Beats+ clips play Ping-pong"));
        hooked = h;
        checkedAt = now;
        return h;
    }
}
