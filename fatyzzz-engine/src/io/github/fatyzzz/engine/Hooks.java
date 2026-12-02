package io.github.fatyzzz.engine;

import bitwig.obf.aPl; // warp mode menu (clip Inspector, preferences)
import bitwig.obf.dLy; // menu item
import bitwig.obf.dMt; // a popup menu being built
import bitwig.obf.j2X; // warp mode
import bitwig.obf.dwF; // widget base; static Gef(Vyh, Supplier, boolean) binds a text
import bitwig.obf.ATz; // constant text value: ATz.beI(String)
import bitwig.obf.JW; // text value of a widget
import bitwig.obf.dDu; // dropdown button base; k_/l_(Object) = title of a value, iF_() = title of the shown value
import bml.api.Arg;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import bml.api.At;
import bml.api.This;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Loads our native library into the audio engine (ji.iMb() builds the engine's ProcessBuilder and starts it) and adds
 * F-Beats to the warp mode menu.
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

    // F-Beats = hidden warp mode id 4 (j2X.MgQ, stock "Stretch HD 24"), rendered by our native library. Offered only
    // while the library reports the mode as taken over; without it the menu is stock and such clips play stock HD 24.
    static final j2X FBEATS = j2X.MgQ;

    // accepted values of the warp mode menu: append ours
    @Hook(id = "fbeats-accept", target = aPl.class, method = "dNa", at = At.WRAP_RETURN, allReturns = true)
    public static List accepted(@Return List modes) {
        try {
            if (modes == null || modes.contains(FBEATS) || !fbeatsLive()) return modes;
            List out = new ArrayList(modes);
            out.add(FBEATS);
            return out;
        } catch (Throwable t) {
            MOD.log("F-Beats accept failed, stock warp modes", t);
            return modes;
        }
    }

    // the menu: one more item after the GRANULAR group (added directly: the group helper drops unlicensed ids)
    @Hook(id = "fbeats-menu", target = aPl.class, method = "beI(LdMt;)V", at = At.REPLACE_CALL, callOwner = aPl.class,
            call = "beI(LdMt;Ljava/lang/String;[Lj2X;)V", occurrence = 1)
    public static void group(aPl self, dMt menu, String title, j2X[] modes) {
        self.beI(menu, title, modes);
        try {
            if (!fbeatsLive()) return;
            // what aPl.beI(dMt, j2X) does, with our title and description instead of the ones of id 4
            dLy item = menu.beI("", () -> self.Heb(FBEATS));
            dwF.Gef(item.GGt(), () -> "F-Beats", true);
            dwF.Gef(item.Iba(), () -> "Slices at onsets, transients untouched (fatyzzz)", false);
        } catch (Throwable t) {
            MOD.log("F-Beats menu item failed, stock warp menu", t);
        }
    }

    // title of a value: menu item (k_/l_) and the closed dropdown (iF_); stock title of id 4 is "Stretch UHD"
    @Hook(id = "fbeats-title", target = dDu.class, method = "k_(Ljava/lang/Object;)LJW;", at = At.WRAP_RETURN, allReturns = true)
    public static JW title(@Return JW title, @This dDu self, @Arg(0) Object value) {
        return ours(self, value) ? ATz.beI("F-Beats") : title;
    }

    @Hook(id = "fbeats-title-long", target = dDu.class, method = "l_(Ljava/lang/Object;)LJW;", at = At.WRAP_RETURN, allReturns = true)
    public static JW titleLong(@Return JW title, @This dDu self, @Arg(0) Object value) {
        return ours(self, value) ? ATz.beI("F-Beats") : title;
    }

    @Hook(id = "fbeats-button", target = dDu.class, method = "iF_()LJW;", at = At.WRAP_RETURN, allReturns = true)
    public static JW button(@Return JW title, @This dDu self) {
        try {
            return self instanceof aPl && ours(self, self.Iba()) ? ATz.beI("F-Beats") : title;
        } catch (Throwable t) {
            return title;
        }
    }

    private static boolean ours(dDu self, Object value) {
        return value == FBEATS && self instanceof aPl && fbeatsLive();
    }

    static boolean fbeatsLive() {
        return nativeHooked() && fbeats;
    }

    private static volatile boolean fbeats;

    // "... pid=N" at the end of the status: is that process running
    private static boolean alive(String status) {
        int i = status.lastIndexOf("pid=");
        try {
            return i >= 0 && ProcessHandle.of(Long.parseLong(status.substring(i + 4).trim())).map(ProcessHandle::isAlive).orElse(false);
        } catch (NumberFormatException e) {
            return false;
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
            String st = t != 0 ? Files.readString(STATUS.toPath()).trim() : "";
            // written after the engine start, or by a process that is still running: the launch hook also sees other
            // child processes, so injectedAt can be newer than the status of the engine that is in use
            h = st.startsWith("hooked") && (STATUS.lastModified() >= t - 1000 || alive(st));
            fbeats = h && st.contains("fbeats");
        } catch (Throwable ignored) {
        }
        if (h != hooked) MOD.log("native render hook " + (h ? "live: F-Beats clips use it" : "not live: F-Beats clips play stock HD 24"));
        hooked = h;
        checkedAt = now;
        return h;
    }
}
