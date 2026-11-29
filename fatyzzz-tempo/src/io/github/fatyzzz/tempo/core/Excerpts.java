package io.github.fatyzzz.tempo.core;

import io.github.fatyzzz.transients.core.AudioDecoder;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioSystem;

/**
 * A long file's tempo comes from a few excerpts instead of all of it: a 4-minute song took 0.6..1 s to analyse
 * (decode, onsets, tempogram) and missed the import's 300 ms. CANDIDATES windows of LEN_S seconds spread over the file
 * minus its intro and outro, the KEEP loudest of them analysed (breakdowns are the quiet parts). Songs over
 * Tempo.LOOP_MAX_S are decoded in ranges by ffmpeg (Bitwig's own decoder has no playback.wav yet on a fresh MP3 import).
 */
final class Excerpts {
    private Excerpts() {}

    /** Longer files are analysed in excerpts; shorter ones whole (a loop's length and all its hits matter). */
    static final double MIN_S = 40;
    static final double LEN_S = 12, EDGE = 0.15;
    static final int CANDIDATES = 5, KEEP = 3;
    /** Rate of the ranged decode, as AudioDecoder's ffmpeg path. */
    static final int RATE = 48000;

    /** Start (seconds) of each candidate window, spread evenly over [EDGE, 1 - EDGE] of the file. */
    static double[] candidates(double seconds) {
        double from = seconds * EDGE, span = seconds * (1 - 2 * EDGE) - LEN_S;
        if (span < 0) { from = Math.max(0, (seconds - LEN_S) / 2); span = 0; }
        double[] s = new double[CANDIDATES];
        for (int i = 0; i < s.length; i++) s[i] = from + span * i / (CANDIDATES - 1);
        return s;
    }

    /** Indices of the KEEP loudest windows (rms per candidate), in time order; earlier wins a tie. */
    static int[] pick(double[] rms) {
        Integer[] order = new Integer[rms.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> Double.compare(rms[b], rms[a]));
        int[] keep = new int[Math.min(KEEP, rms.length)];
        for (int i = 0; i < keep.length; i++) keep[i] = order[i];
        Arrays.sort(keep);
        return keep;
    }

    static double rms(float[] x) {
        double e = 0;
        for (float v : x) e += (double) v * v;
        return x.length == 0 ? 0 : Math.sqrt(e / x.length);
    }

    /** Length in seconds from the header (javax) or ffmpeg's report, -1 when unknown. */
    static double seconds(File f) {
        try {
            AudioFileFormat ff = AudioSystem.getAudioFileFormat(f);
            if (ff.getFrameLength() > 0 && ff.getFormat().getFrameRate() > 0) return ff.getFrameLength() / (double) ff.getFormat().getFrameRate();
        } catch (Exception | LinkageError e) {
            // not a format javax reads: ask ffmpeg
        }
        try {
            Process p = new ProcessBuilder(AudioDecoder.ffmpeg, "-hide_banner", "-nostdin", "-i", "file:" + f.getAbsolutePath())
                    .redirectErrorStream(true).start();
            watch(p, 10);
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                Pattern d = Pattern.compile("Duration: (\\d+):(\\d+):(\\d+(?:\\.\\d+)?)");
                for (String l; (l = r.readLine()) != null; ) {
                    Matcher m = d.matcher(l);
                    if (m.find()) return Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Double.parseDouble(m.group(3));
                }
            } finally {
                p.destroyForcibly();
            }
        } catch (IOException | RuntimeException e) {
            // no ffmpeg: unknown
        }
        return -1;
    }

    /**
     * Mono RATE Hz audio of [from, from + len) seconds of each start, decoded by one ffmpeg process per range, all
     * started at once. ffmpeg's input seek is sample-exact for PCM, FLAC and MP3 with a seek table, and decodes from the
     * frame before the seek point (accurate_seek); test/timing/SeekCheck.java compares it with a full decode.
     */
    static float[][] decode(File f, double[] from, double len) throws IOException {
        if (!new File(AudioDecoder.ffmpeg).canExecute()) throw new IOException("ffmpeg not found at " + AudioDecoder.ffmpeg);
        Process[] ps = new Process[from.length];
        try {
            for (int i = 0; i < ps.length; i++) {
                ps[i] = new ProcessBuilder(AudioDecoder.ffmpeg, "-v", "error", "-nostdin", "-ss", String.format(Locale.ROOT, "%.6f", from[i]),
                        "-t", String.format(Locale.ROOT, "%.6f", len), "-i", "file:" + f.getAbsolutePath(), "-vn", "-ac", "2",
                        "-ar", String.valueOf(RATE), "-f", "f32le", "-acodec", "pcm_f32le", "-")
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                watch(ps[i], 30);
            }
            float[][] out = new float[ps.length][];
            for (int i = 0; i < ps.length; i++) {
                out[i] = read(ps[i].getInputStream(), (int) Math.round(len * RATE));
                if (!ps[i].waitFor(10, TimeUnit.SECONDS) || ps[i].exitValue() != 0 || out[i].length == 0)
                    throw new IOException("ffmpeg couldn't decode " + f.getName() + " at " + from[i] + " s");
            }
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } finally {
            for (Process p : ps) if (p != null) p.destroyForcibly();
        }
    }

    /** A stalled volume must not hang the worker: reading ends when the process is killed. */
    private static void watch(Process p, long seconds) {
        CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS).execute(p::destroyForcibly);
    }

    /** Up to max stereo f32le frames, mixed to mono like AudioDecoder (mean of the channels, non-finite as 0). */
    private static float[] read(InputStream in, int max) throws IOException {
        byte[] b;
        try (in) {
            b = in.readNBytes(8 * max);
            in.transferTo(OutputStream.nullOutputStream()); // ffmpeg may write a few frames past -t: let it exit
        }
        ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        float[] m = new float[b.length / 8];
        for (int i = 0; i < m.length; i++) {
            float l = bb.getFloat(8 * i), r = bb.getFloat(8 * i + 4);
            m[i] = ((Float.isFinite(l) ? l : 0) + (Float.isFinite(r) ? r : 0)) / 2;
        }
        return m;
    }
}
