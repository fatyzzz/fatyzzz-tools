package io.github.fatyzzz.transients.core;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.SoftReference;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

/**
 * Decodes an audio file to mono float PCM, streamed straight into a float array (no whole-file byte buffer).
 * A caller can pass a first decoder (Bitwig's own, see BitwigDecoder) that feeds {@link #fromFrames}; when it has none
 * or it gives up, WAV/AIFF up to 30 minutes through javax.sound at the file's rate; anything else, longer or what javax refuses through
 * an ffmpeg binary to a raw f32le pipe at 48 kHz, halving the rate whenever the audio passes 30 minutes at the current
 * rate. Onset times are in seconds, so the rate doesn't matter. Callers that ask for it keep the result in a small
 * cache (soft references, at most 256 MB), keyed on path, size and modification time; concurrent decodes of one file
 * share the work.
 */
public final class AudioDecoder {
    private AudioDecoder() {}

    /** One channel: the mean of the file's channels (or their difference, when that's much louder). */
    public record Audio(float[] mono, int sampleRate) {
        public float[][] channels() {
            return new float[][] {mono};
        }
    }

    /** 30 minutes at 48 kHz: longer audio is decoded at a lower rate. */
    public static final int MAX_FRAMES = 48000 * 60 * 30;
    static final long CACHE_BYTES = 256L << 20;

    private record Entry(SoftReference<Audio> audio, long bytes) {}

    private static final LinkedHashMap<String, Entry> cache = new LinkedHashMap<>(16, 0.75f, true);
    private static long cacheBytes;
    private static final Map<String, CompletableFuture<Audio>> inFlight = new ConcurrentHashMap<>();

    /** Bitwig's bundled ffmpeg on macOS; settable for other installs. */
    public static volatile String ffmpeg = "/Applications/Bitwig Studio.app/Contents/MacOS/ffmpeg";

    /** A decoder tried before ours; returns null to fall back to javax.sound/ffmpeg. */
    public interface Source {
        Audio decode(File f) throws Exception;
    }

    /** Reads up to frames interleaved float frames into buf; returns how many, 0 at the end, negative on error. */
    public interface Frames {
        int read(float[] buf, int frames) throws IOException;
    }

    public static Audio decode(File f, boolean keep) throws IOException {
        return decode(f, keep, null);
    }

    /** keep: put the result in the cache (the Inspector and the menu do; automatic detection doesn't). first: may be null. */
    public static Audio decode(File f, boolean keep, Source first) throws IOException {
        String key = f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified();
        Audio a = cached(key);
        if (a != null) return a;
        CompletableFuture<Audio> mine = new CompletableFuture<>(), other = inFlight.putIfAbsent(key, mine);
        if (other != null) {
            a = join(other);
            if (keep) put(key, a);
            return a;
        }
        try {
            if (!f.isFile()) throw new IOException("no such file: " + f);
            try {
                a = first == null ? null : first.decode(f);
            } catch (Exception e) {
                a = null; // the Source logs its own failures
            }
            if (a == null) {
                try {
                    a = javaSound(f);
                } catch (Exception e) {
                    a = viaFfmpeg(f);
                }
            }
            if (keep) put(key, a);
            mine.complete(a);
            return a;
        } catch (Throwable t) {
            mine.completeExceptionally(t);
            throw t;
        } finally {
            inFlight.remove(key, mine);
        }
    }

    private static Audio join(CompletableFuture<Audio> f) throws IOException {
        try {
            return f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof IOException io) throw io;
            if (c instanceof Error err) throw err;
            throw new IOException(c);
        }
    }

    private static Audio cached(String key) {
        synchronized (cache) {
            Entry e = cache.get(key);
            Audio a = e == null ? null : e.audio().get();
            if (e != null && a == null) { cache.remove(key); cacheBytes -= e.bytes(); }
            return a;
        }
    }

    private static void put(String key, Audio a) {
        long bytes = 4L * a.mono().length;
        if (bytes > CACHE_BYTES) return;
        synchronized (cache) {
            Entry old = cache.put(key, new Entry(new SoftReference<>(a), bytes));
            cacheBytes += bytes - (old == null ? 0 : old.bytes());
            for (Iterator<Entry> it = cache.values().iterator(); cacheBytes > CACHE_BYTES && it.hasNext(); ) {
                cacheBytes -= it.next().bytes();
                it.remove();
            }
        }
    }

    /** Interleaved float frames (Bitwig's decoder), with the same length cap and sanitizing as ours. frames: -1 if unknown. */
    public static Audio fromFrames(Frames in, int ch, int rate, long frames) throws IOException {
        if (ch < 1 || rate < 1) throw new IOException("bad format: " + ch + " channels, " + rate + " Hz");
        // start small and let Sink grow: the header's length may be bogus (streamed WAV with 0xFFFFFFFF)
        Sink k = new Sink((int) Math.min(frames < 0 ? 1 << 20 : frames, 1 << 22), rate);
        if (ch >= 2) k.side = new float[k.m.length];
        float[] buf = new float[4096 * ch], v = new float[ch];
        for (int r; (r = in.read(buf, 4096)) != 0; ) {
            if (r < 0) throw new IOException("decoder error " + r);
            for (int i = 0; i < r; i++) {
                System.arraycopy(buf, i * ch, v, 0, ch);
                k.mix(v, ch);
            }
        }
        if (k.n == 0) throw new IOException("no audio");
        return k.audio();
    }

    static Audio javaSound(File f) throws Exception {
        try (AudioInputStream src = AudioSystem.getAudioInputStream(f)) {
            AudioFormat in = src.getFormat();
            long frames = src.getFrameLength();
            // unknown or long: ffmpeg, whose 48 kHz halves to whole rates
            if (frames == AudioSystem.NOT_SPECIFIED || frames > MAX_FRAMES) throw new IOException("length");
            int ch = in.getChannels();
            AudioFormat fl = new AudioFormat(AudioFormat.Encoding.PCM_FLOAT, in.getSampleRate(), 32, ch, 4 * ch, in.getSampleRate(), false);
            try (AudioInputStream s = in.getEncoding().equals(AudioFormat.Encoding.PCM_FLOAT) && in.getSampleSizeInBits() == 32
                    && !in.isBigEndian() ? src : AudioSystem.getAudioInputStream(fl, src)) {
                Sink k = new Sink((int) frames, Math.round(in.getSampleRate()));
                k.read(s, ch);
                return k.audio();
            }
        }
    }

    static Audio viaFfmpeg(File f) throws IOException {
        if (!new File(ffmpeg).canExecute()) throw new IOException("can't decode " + f.getName() + ": ffmpeg not found at " + ffmpeg);
        // "file:" so no file name can read as an option or another protocol
        Process p = new ProcessBuilder(ffmpeg, "-v", "error", "-nostdin", "-i", "file:" + f.getAbsolutePath(), "-vn", "-ac", "2",
                "-ar", "48000", "-f", "f32le", "-acodec", "pcm_f32le", "-").redirectError(ProcessBuilder.Redirect.DISCARD).start();
        // watchdog: a stalled volume or odd container must not hang the worker; reading ends when ffmpeg is killed
        long limitS = 60 + f.length() / (1 << 20);
        AtomicBoolean timedOut = new AtomicBoolean();
        CompletableFuture.delayedExecutor(limitS, TimeUnit.SECONDS).execute(() -> {
            if (p.isAlive()) { timedOut.set(true); p.destroyForcibly(); }
        });
        try {
            Sink k = new Sink(1 << 20, 48000);
            try (InputStream in = p.getInputStream()) {
                k.read(in, 2);
            }
            if (!p.waitFor(10, TimeUnit.SECONDS) || timedOut.get()) throw new IOException("ffmpeg timed out on " + f.getName());
            if (p.exitValue() != 0 || k.n == 0) throw new IOException("ffmpeg couldn't decode " + f.getName());
            return k.audio();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } finally {
            p.destroyForcibly();
        }
    }

    /**
     * Mono float frames from interleaved little-endian f32, non-finite samples as silence. Two or more channels also
     * keep the side signal (first minus second), used instead when it's much louder than the mix (L = -R files, which
     * cancel in mono). Grows up to MAX_FRAMES; past that, averages pairs and halves the rate (only from 48 kHz,
     * javaSound never gets there).
     */
    static final class Sink {
        float[] m, side;
        int n, rate, step = 1, part;
        float acc, accS;
        double midE, sideE;

        Sink(int capacity, int rate) {
            m = new float[Math.max(1, Math.min(capacity, MAX_FRAMES))];
            this.rate = rate;
        }

        void read(InputStream in, int ch) throws IOException {
            if (ch >= 2 && side == null) side = new float[m.length];
            byte[] buf = new byte[1 << 16];
            float[] v = new float[ch];
            int have = 0, frame = 4 * ch;
            for (int r; (r = in.read(buf, have, buf.length - have)) > 0; ) {
                have += r;
                int whole = have - have % frame;
                for (int i = 0; i < whole; i += frame) {
                    for (int c = 0; c < ch; c++) {
                        int o = i + 4 * c;
                        v[c] = Float.intBitsToFloat((buf[o] & 0xff) | (buf[o + 1] & 0xff) << 8 | (buf[o + 2] & 0xff) << 16 | buf[o + 3] << 24);
                    }
                    mix(v, ch);
                }
                System.arraycopy(buf, whole, buf, 0, have - whole);
                have -= whole;
            }
        }

        /** One frame; non-finite samples become 0 (in place). */
        void mix(float[] v, int ch) throws IOException {
            float s = 0;
            for (int c = 0; c < ch; c++) {
                if (!Float.isFinite(v[c])) v[c] = 0;
                s += v[c];
            }
            add(s / ch, ch >= 2 ? (v[0] - v[1]) / 2 : 0);
        }

        private void add(float v, float sd) throws IOException {
            acc += v;
            accS += sd;
            if (++part < step) return;
            float s = acc / step, d = accS / step;
            acc = accS = 0;
            part = 0;
            midE += s * s;
            sideE += d * d;
            if (n == m.length) {
                if (n < MAX_FRAMES) {
                    int len = (int) Math.min(MAX_FRAMES, 2L * n);
                    m = java.util.Arrays.copyOf(m, len);
                    if (side != null) side = java.util.Arrays.copyOf(side, len);
                } else {
                    if (rate % 2 != 0 || rate <= 1000) throw new IOException("audio too long");
                    for (int i = 0; i < n / 2; i++) {
                        m[i] = (m[2 * i] + m[2 * i + 1]) / 2;
                        if (side != null) side[i] = (side[2 * i] + side[2 * i + 1]) / 2;
                    }
                    n /= 2;
                    rate /= 2;
                    step *= 2;
                }
            }
            if (side != null) side[n] = d;
            m[n++] = s;
        }

        Audio audio() {
            float[] a = side != null && sideE > 4 * midE ? side : m;
            return new Audio(n == a.length ? a : java.util.Arrays.copyOf(a, n), rate);
        }
    }
}
