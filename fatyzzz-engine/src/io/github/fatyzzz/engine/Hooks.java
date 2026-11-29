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

    // The native library is macOS arm64 only: anywhere else every hook leaves Bitwig exactly as stock.
    static final boolean SUPPORTED = System.getProperty("os.name", "").startsWith("Mac")
            && System.getProperty("os.arch", "").matches("aarch64|arm64");

    @Hook(id = "engine-env", target = bitwig.obf.ji.class, method = "iMb", at = At.REPLACE_CALL,
            callOwner = ProcessBuilder.class, call = "start", occurrence = 1)
    public static Process start(ProcessBuilder pb) throws IOException {
        if (!SUPPORTED) return pb.start();
        try {
            Path lib = MOD.resource("dylib").toAbsolutePath();
            if (lib.toFile().isFile()) {
                Map<String, String> env = pb.environment();
                String old = env.get("DYLD_INSERT_LIBRARIES");
                String val = old == null || old.isEmpty() ? lib.toString() : old + ":" + lib;
                env.put("DYLD_INSERT_LIBRARIES", val);
                injectedAt = System.currentTimeMillis();
                MOD.log("engine DYLD_INSERT_LIBRARIES=" + val);
            } else {
                MOD.log("engine library missing: " + lib);
            }
        } catch (Throwable t) {
            MOD.log("could not set DYLD_INSERT_LIBRARIES", t);
        }
        return pb.start();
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
    private static final File STATUS = new File(System.getProperty("user.home"), "Library/Application Support/fatyzzz-engine/status");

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
