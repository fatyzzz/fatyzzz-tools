package io.github.fatyzzz.tempo;

import bitwig.obf.anN;
import bitwig.obf.drf;
import bitwig.obf.ffm;
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import com.bitwig.base.io.Lpf;
import com.bitwig.flt.document.core.master.Mlq;
import com.bitwig.samplefile.Dr3;
import com.bitwig.samplefile.ijY;
import io.github.fatyzzz.tempo.core.Tempo;
import io.github.fatyzzz.transients.core.AudioDecoder;
import java.io.File;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Takeover of an audio file's tempo. Bitwig sets a tempo on two paths:
 * <ul>
 * <li>The audio event's warp (import with stretching, Detect Event Tempo): ffm's static metadata step
 * beI(Lpf,anN,ZZZ,DD,mtQ,Consumer) (.asd, REX/Apple Loop, ACID, AudioloopMetadata, then the file name via
 * beI(Lpf,anN,Z,DD)) and, when that finds nothing, the guess beI(Lpf,anN,D,Z,D,D,D) (beat analysis, then "Estimate
 * tempo and beats using onsets"). ffm calls both on import, Tjg on Detect Event Tempo (the guess only). We replace the
 * file name's result and the guess's result with ours when confident; tag metadata and Bitwig's result stay as the
 * fallback.</li>
 * <li>The file's tempo (automatic when unknown, Detect Tempo on the file): Mlq asks anN.beI(File, min, max).</li>
 * </ul>
 * Every decision is one log line: file, our bpm, Bitwig's bpm, source (tag/name/beats/length/stems), confidence.
 */
public final class Hooks {
    private Hooks() {}

    static final Bml.Mod MOD = Bml.mod(Options.MOD_ID);
    private static final Map<anN, Double> OURS = Collections.synchronizedMap(new WeakHashMap<>());
    /** One analysis per file (path, size, date, settings): the name step, the guess and Mlq may all ask during one import. */
    private record Job(CompletableFuture<Tempo.Result> result, boolean onImport) {}

    private static final Map<String, Job> RECENT = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Job> e) {
            return size() > 64;
        }
    });
    /**
     * How long an import waits for ours after Bitwig's own step is done: the analysis starts at the metadata step's
     * entry and runs beside Bitwig's, but a long song from a slow drive took seconds and held the new event back.
     * Later, the event keeps Bitwig's tempo and the file's tempo (Mlq) still gets ours. Per burst of imports (asks
     * less than BURST_GAP_MS apart), not per file: a drop of 40 songs waits 300 ms in all, not 40 times.
     */
    static final long IMPORT_WAIT_MS = 300, BURST_GAP_MS = 2000;
    private static long burstEnd, lastAsk;

    /** What is left of this burst's IMPORT_WAIT_MS. */
    static synchronized long waitLeft() {
        long now = System.nanoTime() / 1000000;
        if (now - lastAsk > BURST_GAP_MS) burstEnd = now + IMPORT_WAIT_MS;
        lastAsk = now;
        return Math.max(0, burstEnd - now);
    }
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "fatyzzz-tempo");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    // ---- the audio event's warp. Both methods run off the UI thread and block on Bitwig's analysis; the import waits for them.

    /** Import's metadata step starts: begin our analysis now, beside Bitwig's. */
    @Hook(id = "tempo-event-prefetch", target = ffm.class,
            method = "beI(Lcom/bitwig/base/io/Lpf;LanN;ZZZDDLmtQ;Ljava/util/function/Consumer;)Lcom/bitwig/samplefile/Dr3;",
            at = At.ENTRY)
    public static void prefetch(@Arg(0) Lpf path, @Arg(1) anN sample) {
        try {
            if (!Options.takeover() || path == null || sample == null || path.byf()) return;
            File file = path.beI();
            if (file != null) job(sample, file, Options.params(), true);
        } catch (Throwable t) {
            MOD.log("tempo prefetch: failed for " + path, t);
        }
    }

    /** Bitwig's guess (beat analysis or the onset estimate): ours when confident. */
    @Hook(id = "tempo-event-guess", target = ffm.class, method = "beI(Lcom/bitwig/base/io/Lpf;LanN;DZDDD)Lcom/bitwig/samplefile/Dr3;",
            at = At.WRAP_RETURN, allReturns = true)
    public static Dr3 eventGuess(@Return Dr3 stock, @Arg(0) Lpf path, @Arg(1) anN sample) {
        return eventTempo("guess", stock, path, sample);
    }

    /** Bitwig's tempo from the file name, when it found one: ours (which weighs the name too) decides. */
    @Hook(id = "tempo-event-name", target = ffm.class,
            method = "beI(Lcom/bitwig/base/io/Lpf;LanN;ZZZDDLmtQ;Ljava/util/function/Consumer;)Lcom/bitwig/samplefile/Dr3;",
            at = At.REPLACE_CALL, callOwner = ffm.class, call = "beI(Lcom/bitwig/base/io/Lpf;LanN;ZDD)Lcom/bitwig/samplefile/Dr3;",
            occurrence = 1)
    public static Dr3 eventName(Lpf path, anN sample, boolean numbers, double min, double max) {
        Dr3 stock = ffm.beI(path, sample, numbers, min, max);
        // null: no tempo in the name; Bitwig goes on to its guess if the caller wants one (hooked above)
        return stock == null ? null : eventTempo("name", stock, path, sample);
    }

    private static Dr3 eventTempo(String where, Dr3 stock, Lpf path, anN sample) {
        try {
            if (!Options.takeover() || path == null || sample == null || path.byf()) return stock;
            File file = path.beI();
            if (file == null || !file.isFile()) return stock;
            Job job = job(sample, file, Options.params(), false);
            Tempo.Result r;
            if (!job.onImport()) r = job.result().join(); // Detect Event Tempo: asked for ours, waits
            else try {
                r = job.result().get(waitLeft(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                MOD.log("tempo " + where + ": ours not ready for " + file.getName() + " within the import's " + IMPORT_WAIT_MS
                        + " ms, the event keeps Bitwig's (the file's tempo gets ours when done)");
                return stock;
            }
            Dr3 ours = r.bpm() > 0 ? sample.Gef(r.bpm()) : null;
            log(where, file, r, bpm(stock), ours != null);
            return ours != null ? ours : stock;
        } catch (Throwable t) {
            MOD.log("tempo " + where + ": failed for " + path + ", using Bitwig's", t);
            return stock;
        }
    }

    /** Average tempo of warp markers (ijY: Gef() beats, beI() seconds), -1 when none. */
    private static double bpm(Dr3 d) {
        if (d == null || d.Gef() < 2) return -1;
        ijY a = d.beI(0), b = d.beI(d.Gef() - 1);
        double s = b.beI() - a.beI();
        return s > 0 ? 60 * (b.Gef() - a.Gef()) / s : -1;
    }

    // ---- the file's tempo (Mlq)

    /**
     * Mlq's call to anN.beI(File, min, max). Ours and Bitwig's run in parallel; once both are done the result completes
     * on the UI thread (Mlq's consumer opens an undoable change, the transients mod's crash note).
     */
    @Hook(target = Mlq.class, method = "beI(LanN;ZZLdhQ;)Ljava/util/concurrent/CompletionStage;", at = At.REPLACE_CALL,
            callOwner = anN.class, call = "beI(Ljava/io/File;DD)Ljava/util/concurrent/CompletableFuture;", occurrence = 1,
            id = "tempo-analysis")
    public static CompletableFuture<?> tempoAnalysis(anN sample, File file, double min, double max) {
        CompletableFuture<?> stock = sample.beI(file, min, max);
        try {
            if (!Options.takeover() || file == null) return stock;
            Tempo.Params p = Options.params();
            CompletableFuture<Object> out = new CompletableFuture<>();
            CompletableFuture<Object> ours = job(sample, file, p, false).result().thenApply(r -> (Object) r).exceptionally(e -> e);
            ours.thenCombine(stock.handle((t, e) -> e == null ? t : e), (r, t) -> new Object[] {r, t})
                    .thenAccept(both -> drf.EO().asyncExec(() -> {
                        Object r = both[0], t = both[1];
                        double bitwig = t instanceof Double d ? d : -1;
                        if (r instanceof Tempo.Result res) {
                            log("file", file, res, bitwig, res.bpm() > 0);
                            if (res.bpm() > 0) {
                                OURS.put(sample, res.bpm());
                                out.complete(res.bpm());
                                return;
                            }
                        } else {
                            MOD.log("tempo file: failed for " + file.getName() + ", using Bitwig's " + bitwig, (Throwable) r);
                        }
                        if (t instanceof Throwable e) out.completeExceptionally(e); else out.complete(t);
                    }));
            return out;
        } catch (Throwable t) {
            return stock;
        }
    }

    /** Mlq then lets the file name override the detected tempo; ours already weighed the name, so it stays. */
    @Hook(target = Mlq.class, method = "beI(LanN;DZZLdhQ;)V", at = At.REPLACE_CALL,
            callOwner = anN.class, call = "beI(Ljava/lang/String;DDD)D", occurrence = 1, id = "tempo-name-pick")
    public static double namePick(anN sample, String name, double detected, double min, double max) {
        Double ours = OURS.remove(sample);
        if (ours != null && ours == detected) return detected;
        return sample.beI(name, detected, min, max);
    }

    // ---- detection

    private static void log(String where, File file, Tempo.Result r, double bitwig, boolean used) {
        MOD.log(String.format(Locale.ROOT, "tempo %s: %s for %s | ours %s, Bitwig %s, source %s, confidence %.2f, onset estimate %.3f",
                where, used ? "ours" : "Bitwig's", file.getName(), num(r.bpm()), num(bitwig), r.bpm() > 0 ? r.source() : "-",
                r.conf(), r.audio()));
    }

    private static String num(double bpm) {
        return bpm > 0 ? String.format(Locale.ROOT, "%.3f", bpm) : "none";
    }

    /** The file's analysis on POOL, started now unless already running or done; a failed one is retried next time. */
    private static Job job(anN sample, File file, Tempo.Params p, boolean onImport) {
        String key = file.getAbsolutePath() + "|" + file.length() + "|" + file.lastModified() + "|" + p.lo + "|" + p.hi + "|"
                + p.snap + "|" + p.useName;
        synchronized (RECENT) {
            Job j = RECENT.get(key);
            if (j == null || j.result().isCompletedExceptionally()) {
                RECENT.put(key, j = new Job(CompletableFuture.supplyAsync(() -> detect(sample, file, p), POOL), onImport));
            } else if (onImport && !j.onImport()) {
                RECENT.put(key, j = new Job(j.result(), true));
            }
            return j;
        }
    }

    private static Tempo.Result detect(anN sample, File file, Tempo.Params p) {
        try {
            AudioDecoder.Audio a = AudioDecoder.decode(file, false, bitwigDecoder(sample));
            return Tempo.detect(file, file.getName(), a.mono(), a.sampleRate(), p);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static volatile Method decoderOf;
    private static volatile boolean warned;

    /**
     * The transients mod's Source reading the sample with Bitwig's own decoder, or null (AudioDecoder then uses
     * javax.sound/ffmpeg). Reflection on purpose: transients' finished
     * helper.jar has its Bitwig names rewritten (bare anN), so tempo can't compile against its signatures.
     */
    private static AudioDecoder.Source bitwigDecoder(anN sample) {
        try {
            Method m = decoderOf;
            if (m == null) {
                m = Class.forName("io.github.fatyzzz.transients.BitwigDecoder").getDeclaredMethod("of", anN.class);
                m.setAccessible(true);
                decoderOf = m;
            }
            return (AudioDecoder.Source) m.invoke(null, sample);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (!warned) {
                warned = true;
                MOD.log("can't reach fatyzzz Transients' Bitwig decoder, decoding with javax/ffmpeg: " + e);
            }
            return null;
        }
    }
}
