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
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioSystem;

/**
 * Stems dropped together: WAV/AIFFs of one insert with the same sample rate and length (within a sample), as a stem
 * split of one song gives. Each file's own decision moved them apart: the codec-gap test finds the delay in a stem
 * with a sharp start and not in a soft one, and every stem has its own leading silence (a vocal starts bars in). So a
 * group gets one start: the codec gap its members agree on, no silence trim and no grid alignment. Files outside a
 * group keep {@link Trim#importStart}.
 */
final class Batch {
    private Batch() {}

    /** What the import asks for (Options at the time of the insert). */
    record Settings(boolean codec, boolean silence, boolean align, double maxMs) {}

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
    private static final Map<String, CompletableFuture<Trim.Gap>> STARTS = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CompletableFuture<Trim.Gap>> e) {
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
        Map<File, CompletableFuture<Trim.Gap>> fresh = new LinkedHashMap<>();
        synchronized (STARTS) {
            for (File f : files) {
                String k = key(f, s);
                CompletableFuture<Trim.Gap> j = STARTS.get(k);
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
                        Trim.Gap r = shared(g, s.codec(), s.maxMs());
                        for (File f : g) fresh.get(f).complete(r);
                    } catch (Throwable t) {
                        for (File f : g) fresh.get(f).completeExceptionally(t);
                    }
                });
            }
            for (Map.Entry<File, CompletableFuture<Trim.Gap>> e : fresh.entrySet()) {
                if (!grouped.contains(e.getKey())) POOL.execute(() -> single(e.getKey(), s, e.getValue()));
            }
        });
    }

    /** The file's start check: the one its insert prepared, or a single-file check started now. */
    static CompletableFuture<Trim.Gap> start(File f, Settings s) {
        String k = key(f, s);
        CompletableFuture<Trim.Gap> j;
        synchronized (STARTS) {
            j = STARTS.get(k);
            if (j != null && !j.isCompletedExceptionally()) return j;
            STARTS.put(k, j = new CompletableFuture<>());
        }
        CompletableFuture<Trim.Gap> job = j;
        POOL.execute(() -> single(f, s, job));
        return j;
    }

    private static void single(File f, Settings s, CompletableFuture<Trim.Gap> out) {
        try {
            out.complete(Trim.importStart(f, s.codec(), s.silence(), s.align(), s.maxMs()));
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

    /** Groups of two or more files that look like stems of one song; files in none are left out. */
    static List<List<File>> groups(List<File> files) {
        List<long[]> fmt = new ArrayList<>(); // frames, rate per file; {-1, 0} when not a readable WAV/AIFF
        for (File f : files) fmt.add(format(f));
        List<List<File>> out = new ArrayList<>();
        boolean[] used = new boolean[files.size()];
        for (int i = 0; i < files.size(); i++) {
            if (used[i] || fmt.get(i)[0] <= 0) continue;
            List<File> g = new ArrayList<>(List.of(files.get(i)));
            for (int j = i + 1; j < files.size(); j++) {
                long[] a = fmt.get(i), b = fmt.get(j);
                if (!used[j] && b[0] > 0 && a[1] == b[1] && Math.abs(a[0] - b[0]) <= 1 && !files.get(i).equals(files.get(j))) {
                    used[j] = true;
                    g.add(files.get(j));
                }
            }
            if (g.size() > 1) out.add(g);
        }
        return out;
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
