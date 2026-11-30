package io.github.fatyzzz.slice;

import bitwig.obf.anN; // a loaded sample: Bqk() disposed, dvk().Gef(File) the native decoder for the file it decodes
import bitwig.obf.poA;
import com.bitwig.flt.document.core.master.fRJ; // an event's sample ref: tWW() file, JTf() loaded sample
import com.bitwig.samplefile.Mlq;
import com.bitwig.samplefile.YEs; // native frame reader: MgQ() channels, BBg() rate, Gef() length known, sCA() frames, Gef(float[],int) read
import io.github.fatyzzz.slice.core.Lf;
import io.github.fatyzzz.slice.core.Stretch;
import io.github.fatyzzz.slice.core.Tail;
import java.io.File;
import java.lang.ref.SoftReference;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

/**
 * The LF view (Lf) of an event's audio file, decoded once on a background thread and kept (soft references). Reads
 * the samples with Bitwig's own native decoder the way fatyzzz-transients does (the file Bitwig actually decodes:
 * the original WAV/FLAC or its playback.wav), javax.sound for WAV/AIFF otherwise. Files over 10 minutes are skipped.
 */
final class SliceAudio {
    private SliceAudio() {}

    private static final int MAX_FRAMES = 48000 * 60 * 10;
    private static final Map<String, SoftReference<Lf>> DONE = new ConcurrentHashMap<>();
    private static final Map<String, CompletableFuture<Lf>> BUSY = new ConcurrentHashMap<>();
    private static final Map<String, Pick> TAILS = new ConcurrentHashMap<>(); // Auto picks per file, a few bytes each
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fatyzzz-slice-audio");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** The event's LF view, waiting at most waitMs for a decode (0: only what's ready); null when not (yet) there. */
    static Lf of(poA ev, long waitMs) {
        try {
            CompletableFuture<Lf> job = job(ev);
            if (job == null) return null;
            return waitMs <= 0 ? job.getNow(null) : job.get(waitMs, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception | LinkageError e) {
            SliceHooks.fail(e);
            return null;
        }
    }

    /** The decode of the event's file (done, running or started now); null without a file. Completes on POOL. */
    static CompletableFuture<Lf> job(poA ev) {
        fRJ ref = ev.GKF();
        File f = ref == null ? null : ref.tWW();
        return job(f, ref == null ? null : ref.JTf());
    }

    /** The Auto tail and stretch type of a file, from one look at its features (Tail.pick, Stretch.type). */
    record Pick(int tail, int type) {
        static final Pick NONE = new Pick(Tail.UNKNOWN, Stretch.UNKNOWN);
    }

    /** The Auto picks of the event's file (UNKNOWN when unreadable); null without a file. */
    static CompletableFuture<Pick> tail(poA ev) {
        fRJ ref = ev.GKF();
        return tail(ref == null ? null : ref.tWW(), ref == null ? null : ref.JTf());
    }

    /**
     * The Auto picks of f, classified on POOL after its decode (the pitch analysis takes tens of ms on a long file, so
     * never on the UI thread) and kept per file; null when f isn't a file.
     */
    static CompletableFuture<Pick> tail(File f, anN sample) {
        CompletableFuture<Lf> job = job(f, sample);
        if (job == null) return null;
        String key = key(f);
        Pick t = TAILS.get(key);
        if (t != null) return CompletableFuture.completedFuture(t);
        return job.thenApplyAsync(lf -> {
            // shortcut: no pick for files the decode can't read at import (an MP3 whose sample Bitwig hasn't loaded yet); retry later if that's common
            if (lf == null) return Pick.NONE;
            Pick p;
            try {
                Tail.Features x = Tail.features(lf);
                p = new Pick(Tail.pick(x), Stretch.type(x));
            } catch (Throwable x) {
                SliceHooks.LOG.log("Slice: Auto tail analysis failed for " + f + ", Bitwig's default kept: " + x);
                return Pick.NONE;
            }
            TAILS.put(key, p);
            return p;
        }, POOL);
    }

    private static String key(File f) {
        return f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
    }

    /** The decode of f, read through Bitwig's loaded sample when there is one; null when f isn't a file. */
    static CompletableFuture<Lf> job(File f, anN sample) {
        if (f == null || !f.isFile()) return null;
        String key = key(f);
        SoftReference<Lf> r = DONE.get(key);
        Lf lf = r == null ? null : r.get();
        if (lf != null) return CompletableFuture.completedFuture(lf);
        return BUSY.computeIfAbsent(key, k -> CompletableFuture.supplyAsync(() -> decode(sample, f), POOL)
                .whenComplete((v, x) -> {
                    if (v != null) DONE.put(k, new SoftReference<>(v));
                    BUSY.remove(k);
                }));
    }

    private static Lf decode(anN sample, File f) {
        try {
            float[] m = sample != null && !sample.Bqk() ? bitwig(sample, f) : null;
            int[] rate = {0};
            if (m == null) m = javaSound(f, rate);
            else rate[0] = lastRate;
            return m == null ? null : new Lf(m, rate[0]);
        } catch (Throwable t) {
            SliceHooks.LOG.log("Slice: couldn't read " + f + " for the low-end analysis, fixed fades used: " + t);
            return null;
        }
    }

    private static int lastRate; // only touched on POOL's single thread

    private static float[] bitwig(anN sample, File f) throws Exception {
        Mlq src = sample.dvk().Gef(f);
        if (!src.Gef().isFile()) return null;
        try (YEs r = src.beI()) {
            int ch = r.MgQ(), rate = r.BBg();
            long frames = r.Gef() ? r.sCA() : -1;
            if (ch < 1 || rate < 1 || frames > MAX_FRAMES) return null;
            float[] m = new float[(int) Math.max(1, frames < 0 ? 1 << 20 : frames)];
            float[] buf = new float[4096 * ch];
            int n = 0;
            for (int got; (got = r.Gef(buf, 4096)) > 0; ) {
                if (n + got > m.length) {
                    if (m.length >= MAX_FRAMES) return null;
                    m = java.util.Arrays.copyOf(m, Math.min(MAX_FRAMES, Math.max(m.length * 2, n + got)));
                }
                for (int i = 0; i < got; i++) {
                    float s = 0;
                    for (int c = 0; c < ch; c++) s += buf[i * ch + c];
                    m[n++] = Float.isFinite(s) ? s / ch : 0;
                }
            }
            lastRate = rate;
            return n == 0 ? null : java.util.Arrays.copyOf(m, n);
        }
    }

    private static float[] javaSound(File f, int[] rate) throws Exception {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(f)) {
            AudioFormat fm = in.getFormat();
            long frames = in.getFrameLength();
            if (frames <= 0 || frames > MAX_FRAMES) return null;
            int ch = fm.getChannels();
            AudioFormat pcm = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, fm.getSampleRate(), 16, ch, 2 * ch, fm.getSampleRate(), false);
            try (AudioInputStream s = AudioSystem.getAudioInputStream(pcm, in)) {
                float[] m = new float[(int) frames];
                byte[] b = new byte[4096 * 2 * ch];
                int n = 0;
                for (int got; (got = s.read(b)) > 0 && n < m.length; ) {
                    for (int i = 0; i + 2 * ch <= got && n < m.length; i += 2 * ch) {
                        float v = 0;
                        for (int c = 0; c < ch; c++) v += (short) ((b[i + 2 * c] & 0xff) | b[i + 2 * c + 1] << 8) / 32768f;
                        m[n++] = v / ch;
                    }
                }
                rate[0] = Math.round(fm.getSampleRate());
                return n == 0 ? null : java.util.Arrays.copyOf(m, n);
            }
        }
    }
}
