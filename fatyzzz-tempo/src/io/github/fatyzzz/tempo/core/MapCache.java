package io.github.fatyzzz.tempo.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;

/**
 * Disk cache of tempo maps (MapHooks): a relaunch would take the whole decode again (~2.5 s for a song). Keyed by the
 * file only (path, size, date), so Set Project Tempo from Track finds the map after a relaunch without knowing the
 * tempo the import started from.
 */
public final class MapCache {
    private MapCache() {}

    /** Oldest maps go when there are more than this (a few hundred bytes to a few kB each). */
    public static final int MAX = 2000;

    /** The cache file of f's map in dir (v3: keyed by the file only; v4: sections snapped to whole BPM). */
    public static File file(File dir, File f) {
        String k = f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified() + "|v4";
        try {
            byte[] h = MessageDigest.getInstance("SHA-1").digest(k.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 12; i++) b.append(String.format("%02x", h[i]));
            return new File(dir, b + ".txt");
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }

    /** f's cached map, or null (none, or unreadable: deleted, so it is worked out again). */
    public static TempoMap.Result read(File dir, File f) {
        File c = file(dir, f);
        if (c == null || !c.isFile()) return null;
        try {
            return TempoMap.parse(Files.readString(c.toPath()));
        } catch (Exception e) {
            c.delete();
            return null;
        }
    }

    /** Stores f's map (atomic), then drops the oldest beyond MAX. */
    public static void write(File dir, File f, TempoMap.Result m) throws IOException {
        File c = file(dir, f);
        if (c == null) return;
        Files.createDirectories(dir.toPath());
        File tmp = new File(dir, c.getName() + ".tmp");
        Files.writeString(tmp.toPath(), m.toText());
        Files.move(tmp.toPath(), c.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        File[] all = dir.listFiles((d, n) -> n.endsWith(".txt"));
        if (all != null && all.length > MAX) {
            Arrays.sort(all, Comparator.comparingLong(File::lastModified));
            for (int i = 0; i < all.length - MAX; i++) all[i].delete();
        }
    }
}
