package io.github.fatyzzz.trim;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioSystem;

/**
 * Stems: parts of one song that must stay in time with each other, whose leading silence is the arrangement (a part
 * enters at bar N). A file is a stem when it comes from a stems or construction-kit folder or is named so, or when its
 * folder holds WAV/AIFFs of the same sample rate and length (within 1 ms); files of one insert are one group when they
 * are such siblings. Each file's own decision moved them apart: the codec-gap test finds the delay in a stem with a
 * sharp start and not in a soft one, and every stem has its own leading silence. So stems get one start: the codec
 * gap their members agree on, no silence trim, and with "Align to kick grid" one grid shift for all of them, from the
 * kicks of the drum stems among them and their siblings on disk. Other files keep {@link Trim#importStart}.
 */
final class Batch {
    private Batch() {}

    /** What the import asks for (Options at the time of the insert). */
    record Settings(boolean codec, boolean silence, boolean align, double maxMs) {}

    /**
     * A file's start check: the import start, and its onsets when align is on (null: off or not decoded). group: for
     * stems, the grid result all of them use, set by the first one analysed (null: not a stem).
     */
    record Start(Trim.Gap gap, GridAlign.Kicks kicks, AtomicReference<GridAlign.Result> group) {}

    /**
     * The import waits this long in all for the start checks of one burst of inserts (an insert of 40 files waits
     * 150 ms, not 150 ms per file); a check done later is applied then, on the UI thread (GapHooks.late).
     */
    static final long BUDGET_MS = 150;
    /** Inserts this far apart are separate bursts, each with its own BUDGET_MS. */
    static final long BURST_GAP_MS = 2000;
    /** Two threads: a drop of 40 songs queues 40 small header reads, never 40 decodes at once (each reads at most 30 s). */
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "fatyzzz-trim");
        t.setDaemon(true);
        return t;
    });
    /** Start checks per file (path, size, date, settings); a re-import of a file finds its result here. */
    private static final Map<String, CompletableFuture<Start>> STARTS = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CompletableFuture<Start>> e) {
            return size() > 256;
        }
    });
    private static long burstEnd, lastAsk;

    private static String key(File f, Settings s) {
        return f.getPath() + "|" + f.length() + "|" + f.lastModified() + "|" + s;
    }

    /**
     * Files inserted together (before their events are made): their checks start now on the pool, stems of one song
     * (see {@link #groups}) as one group sharing one start, every other file on its own.
     */
    static void prepare(List<File> files, Settings s) {
        Map<File, CompletableFuture<Start>> fresh = new LinkedHashMap<>();
        synchronized (STARTS) {
            for (File f : files) {
                String k = key(f, s);
                CompletableFuture<Start> j = STARTS.get(k);
                if (j != null && !j.isCompletedExceptionally()) continue;
                STARTS.put(k, j = new CompletableFuture<>());
                fresh.put(f, j);
            }
        }
        if (fresh.isEmpty()) return;
        POOL.execute(() -> { // header reads for the grouping: off the import thread too
            Set<File> grouped = new HashSet<>();
            for (List<File> g : groups(new ArrayList<>(fresh.keySet()))) {
                grouped.addAll(g);
                POOL.execute(() -> {
                    try {
                        Start r = stems(g, s);
                        for (File f : g) fresh.get(f).complete(r);
                    } catch (Throwable t) {
                        for (File f : g) fresh.get(f).completeExceptionally(t);
                    }
                });
            }
            for (Map.Entry<File, CompletableFuture<Start>> e : fresh.entrySet()) {
                if (!grouped.contains(e.getKey())) POOL.execute(() -> single(e.getKey(), s, e.getValue()));
            }
        });
    }

    /** The file's start check: the one its insert prepared, or a single-file check started now. */
    static CompletableFuture<Start> start(File f, Settings s) {
        String k = key(f, s);
        CompletableFuture<Start> j;
        synchronized (STARTS) {
            j = STARTS.get(k);
            if (j != null && !j.isCompletedExceptionally()) return j;
            STARTS.put(k, j = new CompletableFuture<>());
        }
        CompletableFuture<Start> job = j;
        POOL.execute(() -> single(f, s, job));
        return j;
    }

    private static void single(File f, Settings s, CompletableFuture<Start> out) {
        try {
            if (stem(f)) {
                out.complete(stems(List.of(f), s));
                return;
            }
            Trim.Gap g = Trim.importStart(f, s.codec(), s.silence(), s.maxMs());
            out.complete(new Start(g, s.align() ? Trim.kicks(f, g.sampleRate()) : null, null));
        } catch (Throwable t) {
            out.completeExceptionally(t);
        }
    }

    /** How long the import may still wait now: what is left of this burst's BUDGET_MS. */
    static synchronized long waitLeft() {
        long now = System.nanoTime() / 1000000;
        if (now - lastAsk > BURST_GAP_MS) burstEnd = now + BUDGET_MS;
        lastAsk = now;
        return Math.max(0, burstEnd - now);
    }

    /**
     * Groups of two or more files of one insert that look like stems of one song (same rate and length, or one stems
     * folder); files in none are left out (single() still treats a stem among them as one).
     */
    static List<List<File>> groups(List<File> files) {
        List<long[]> fmt = new ArrayList<>(); // frames, rate per file; {-1, 0} when not a readable WAV/AIFF
        for (File f : files) fmt.add(format(f));
        int n = files.size();
        int[] root = new int[n];
        for (int i = 0; i < n; i++) root[i] = i;
        for (int i = 0; i < n; i++) for (int j = i + 1; j < n; j++) {
            File a = files.get(i), b = files.get(j);
            boolean folder = stemNamed(a) && stemNamed(b) && kit(a) != null && kit(a).equals(kit(b));
            if (!a.equals(b) && (folder || sameLength(fmt.get(i), fmt.get(j)))) root[find(root, j)] = find(root, i);
        }
        Map<Integer, List<File>> by = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) by.computeIfAbsent(find(root, i), k -> new ArrayList<>()).add(files.get(i));
        List<List<File>> out = new ArrayList<>();
        for (List<File> g : by.values()) if (g.size() > 1) out.add(g);
        return out;
    }

    private static int find(int[] root, int i) {
        while (root[i] != i) i = root[i] = root[root[i]];
        return i;
    }

    /** Same sample rate and length within 1 ms, both readable WAV/AIFF. */
    private static boolean sameLength(long[] a, long[] b) {
        return a[0] > 0 && b[0] > 0 && a[1] == b[1] && Math.abs(a[0] - b[0]) <= Math.max(1, a[1] / 1000);
    }

    private static final Pattern STEM = Pattern.compile("(?i)(^|[^a-z])(stems?|construction[ _-]?kits?)([^a-z]|$)");
    private static final Pattern AUDIO = Pattern.compile("(?i).*\\.(wav|wave|aif|aiff|flac|mp3|m4a|aac|ogg)$");
    private static final Pattern DRUMS = Pattern.compile("(?i)kick|drum|perc|beat");

    /** Named as a stem, or in a stems or construction-kit folder (up to three levels up). */
    static boolean stemNamed(File f) {
        File d = f.getAbsoluteFile();
        for (int i = 0; i < 4 && d != null; i++, d = d.getParentFile()) if (STEM.matcher(d.getName()).find()) return true;
        return false;
    }

    /** The song folder of a stem: its folder, or the one above when that is a stems folder ("Song/Stems/x.wav"). */
    static File kit(File f) {
        File d = f.getAbsoluteFile().getParentFile();
        return d != null && d.getParentFile() != null && STEM.matcher(d.getName()).find() && !d.getName().matches("(?i).*kits?.*") ? d.getParentFile() : d;
    }

    /** A stem (see the class): named so, or its folder holds others of its rate and length. */
    static boolean stem(File f) {
        return stemNamed(f) || siblings(f).size() > 1;
    }

    /**
     * f and the stems next to it: for a named stem every audio file of its song folder and the folders in it (the mix
     * next to "Stems/"), else the WAV/AIFFs of f's folder with its rate and length.
     */
    static List<File> siblings(File f) {
        boolean named = stemNamed(f);
        File dir = named ? kit(f) : f.getAbsoluteFile().getParentFile();
        List<File> all = new ArrayList<>(), out = new ArrayList<>(List.of(f.getAbsoluteFile()));
        File[] top = dir == null ? null : dir.listFiles();
        if (top == null) return out;
        java.util.Arrays.sort(top);
        for (File o : top) {
            File[] in = named && o.isDirectory() ? o.listFiles() : new File[] {o};
            if (in != null) java.util.Arrays.sort(in);
            if (in != null) for (File x : in) if (x.isFile() && !x.getName().startsWith("._") && AUDIO.matcher(x.getName()).matches()) all.add(x);
        }
        if (all.size() > 64) return out; // shortcut: 64+ audio files is a library, not one song's stems
        long[] me = named ? null : format(f);
        for (File o : all) if (!o.equals(out.get(0)) && (named || sameLength(me, format(o)))) out.add(o);
        return out;
    }

    /**
     * The start of stems (a group of one insert, or a single stem): the codec gap their members agree on, no silence
     * trim, and with align the kicks of the drum stems (by name; all when none is named so) among them and their
     * siblings, for one grid shift shared by all.
     */
    static Start stems(List<File> group, Settings s) throws IOException {
        Trim.Gap g = shared(group, s.codec(), s.maxMs());
        if (!s.align()) return new Start(g, null, null);
        Set<File> src = new java.util.LinkedHashSet<>();
        for (File f : group) src.addAll(siblings(f));
        List<File> drums = new ArrayList<>();
        for (File f : src) if (DRUMS.matcher(f.getName()).find()) drums.add(f);
        if (drums.isEmpty()) drums.addAll(src);
        int sr = g.sampleRate() > 0 ? g.sampleRate() : Trim.codecGap(group.get(0), s.maxMs()).sampleRate();
        List<GridAlign.Kicks> ks = new ArrayList<>();
        for (File f : drums) {
            GridAlign.Kicks k = Trim.kicks(f, sr);
            if (k != null) ks.add(k);
        }
        return new Start(g, ks.isEmpty() ? null : GridAlign.merge(ks), new AtomicReference<>());
    }

    /** Frames and sample rate of a WAV/AIFF from its header, {-1, 0} for anything else. */
    private static long[] format(File f) {
        try {
            AudioFileFormat a = AudioSystem.getAudioFileFormat(f);
            return new long[] {a.getFrameLength(), Math.round(a.getFormat().getSampleRate())};
        } catch (Exception | LinkageError e) {
            return new long[] {-1, 0};
        }
    }

    /**
     * One start for a group: each member's codec gap (when codec); the members that found one must all agree, and
     * then every member moves by it, also those whose soft start hid it. Disagreeing members: nobody moves.
     */
    static Trim.Gap shared(List<File> group, boolean codec, double maxMs) throws IOException {
        String head = "stems group of " + group.size();
        if (!codec) return new Trim.Gap(0, 0, head + ", codec off, silence not trimmed in a group");
        Trim.Gap pick = null;
        int sr = 0;
        StringBuilder found = new StringBuilder();
        for (File f : group) {
            Trim.Gap g = Trim.codecGap(f, maxMs);
            if (sr <= 0) sr = g.sampleRate();
            if (g.samples() <= 0) continue;
            found.append(found.length() == 0 ? "" : ", ").append(f.getName()).append(' ').append(g.samples());
            if (pick == null) pick = g;
            else if (pick.samples() != g.samples() || pick.sampleRate() != g.sampleRate()) {
                return new Trim.Gap(0, sr, head + ", members disagree (" + found + "), none moved");
            }
        }
        if (pick == null) return new Trim.Gap(0, sr, head + ", no codec gap in any, silence not trimmed in a group");
        return new Trim.Gap(pick.samples(), pick.sampleRate(), head + ", codec " + pick.kind() + " " + pick.samples() + " found in "
                + found + ", applied to all, silence not trimmed in a group");
    }
}
