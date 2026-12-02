package io.github.fatyzzz.slice.core;

import java.io.File;
import java.nio.file.Files;

/**
 * Is fatyzzz F-Beats (the fatyzzz-engine mod's warp mode, Bitwig's hidden mode id 4) playing in the running audio
 * engine? Read off the status file its native library writes ("hooked fbeats pid=N"), so there is no dependency on
 * that mod: not installed, switched off or refused by its checks all read as false, and the caller falls back to
 * Slice. Same file in slice/ and audio-quantize/ (package line aside).
 */
public final class FBeats {
    private FBeats() {}

    private static final File STATUS = statusFile();
    private static volatile long checkedAt;
    private static volatile boolean live;

    // as fatyzzz-engine's Hooks.statusFile: %APPDATA% (Windows), XDG config (Linux), Application Support (macOS)
    private static File statusFile() {
        String home = System.getProperty("user.home"), os = System.getProperty("os.name", "");
        if (os.startsWith("Windows")) return new File(System.getenv().getOrDefault("APPDATA", home), "fatyzzz-engine/status");
        if (os.startsWith("Mac")) return new File(home, "Library/Application Support/fatyzzz-engine/status");
        String x = System.getenv("XDG_CONFIG_HOME");
        return new File(x != null && !x.isEmpty() ? x : home + "/.config", "fatyzzz-engine/status");
    }

    /** True while the engine process that reported the F-Beats hook is running (checked at most once a second). */
    public static boolean live() {
        long now = System.currentTimeMillis();
        if (now - checkedAt < 1000) return live;
        boolean l = false;
        try {
            l = STATUS.isFile() && live(Files.readString(STATUS.toPath()));
        } catch (Throwable ignored) {
        }
        checkedAt = now;
        return live = l;
    }

    /** The status text says the hook is in and names a process that is running. */
    public static boolean live(String status) {
        String st = status.trim();
        int i = st.lastIndexOf("pid=");
        if (!st.startsWith("hooked") || !st.contains("fbeats") || i < 0) return false;
        try {
            return ProcessHandle.of(Long.parseLong(st.substring(i + 4).trim())).map(ProcessHandle::isAlive).orElse(false);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static final String PROJECT_NOTICE = "This project has F-Beats clips. They play as Bitwig's Stretch HD 24"
            + " until fatyzzz Engine works.";

    /** What to say about a project: only when it has F-Beats clips, F-Beats isn't playing and it wasn't said yet. */
    public static String projectNotice(boolean hasClips, boolean live, boolean told) {
        return hasClips && !live && !told ? PROJECT_NOTICE : null;
    }
}
