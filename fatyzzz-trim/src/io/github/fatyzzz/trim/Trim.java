package io.github.fatyzzz.trim;

import io.github.fatyzzz.transients.core.AudioDecoder;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;

/**
 * Public API: finds where the sound in a piece of audio starts and ends (leading silence, near-silent pre-roll,
 * codec priming, trailing silence). It only measures; what to do with the range is the caller's choice. Plain Java,
 * no Bitwig names, safe from any thread.
 *
 * <p>Other mods (fatyzzz-tempo) put {@code {"id":"fatyzzz-trim"}} in their {@code requires} and call
 * {@code Trim.detect(...)}; all helper jars share Bitwig's class path.
 */
public final class Trim {
    private Trim() {}

    /** Detection settings. Defaults: −60 dB below the peak, 2 ms margin. */
    public static final class Params {
        /** Threshold in dB: relative to the analysed range's peak, or dBFS when {@link #absolute}. */
        public double thresholdDb = -60;
        /** true: thresholdDb is dBFS (e.g. −90 for digital silence and codec priming only). */
        public boolean absolute;
        /** Margin kept before the first sound and after the last one, in ms. */
        public double preRollMs = 2;
    }

    /**
     * The analysed audio: {@code length} samples at {@code sampleRate}. {@code soundFirst..soundLast} (inclusive) is
     * the detected sound; {@code first..last} is the same widened by the margin and kept inside the analysed range.
     * Sample indices count from the start of the arrays passed in.
     */
    public record Range(int first, int last, int soundFirst, int soundLast, int length, int sampleRate) {
        public double firstSeconds() { return (double) first / sampleRate; }
        /** End of the last kept sample. */
        public double endSeconds() { return (double) (last + 1) / sampleRate; }
        public double lengthSeconds() { return (double) length / sampleRate; }
    }

    /**
     * A codec gap: {@code samples} of encoder/decoder delay at {@code sampleRate} at the start of what Bitwig plays.
     * kind: where it came from ("mp3-no-info-tag", "aac-adts", "aac-adts-apple", "aac-mp4-no-edit-list", "pcm") or why it is 0
     * ("mp3-gapless", "aac-gapless", "none").
     */
    public record Gap(int samples, int sampleRate, String kind) {
        public static final Gap NONE = new Gap(0, 0, "none");
        public double seconds() { return sampleRate > 0 ? (double) samples / sampleRate : 0; }
    }

    /** Default for {@link #codecGap}: longest PCM gap tried. */
    public static final double GAP_MAX_MS = 80;

    /**
     * The codec gap of a file, the part a gapless decoder would skip. MP3/AAC: from the headers (no decoding).
     * WAV/AIFF: the music starting abruptly at an MP3 decoder's delay, as a file converted from MP3 has (see
     * CodecGap.pcm; delays over maxMs aren't tried); anything else is music and gives 0. Other formats (FLAC, OGG...): NONE.
     */
    public static Gap codecGap(File f, double maxMs) throws IOException {
        Gap g = CodecGap.header(f);
        if (g.kind().equals("aac-adts")) { // Apple's encoder primes 2112, the header doesn't say which encoder
            CodecGap.Head h = CodecGap.ffmpegHead(f, g.sampleRate(), (int) Math.ceil(2100 * 1000.0 / g.sampleRate()));
            if (h != null && CodecGap.appleAac(h.ch())) return new Gap(CodecGap.APPLE_AAC_GAP, g.sampleRate(), "aac-adts-apple");
        }
        if (!g.kind().equals("none")) return g;
        CodecGap.Head h = CodecGap.head(f, Math.max((int) maxMs + 20, 1220)); // the frame-grid test reads 1.2 s
        return h == null ? Gap.NONE : new Gap(CodecGap.pcm(h.ch(), h.sampleRate(), maxMs), h.sampleRate(), "pcm");
    }

    public static Gap codecGap(File f) throws IOException {
        return codecGap(f, GAP_MAX_MS);
    }

    /** Leading-silence trim on import: dBFS threshold, margin kept, longest silence removed, shortest left alone. */
    public static final double LEAD_DB = -72, LEAD_PRE_MS = 2, LEAD_MAX_MS = 500, LEAD_MIN_MS = 5;

    /**
     * Where a new event's content should start, in samples of what Bitwig plays: the codec gap (when codec), then,
     * when silence, past leading silence under {@link #LEAD_DB} dBFS, keeping {@link #LEAD_PRE_MS} before the first
     * sound. The silence is left alone when the sound comes within {@link #LEAD_MIN_MS} or not within
     * {@link #LEAD_MAX_MS}. kind says what was found and why anything was skipped (for the log).
     */
    public static Gap importStart(File f, boolean codec, boolean silence, double maxMs) throws IOException {
        Gap g = codecGap(f, maxMs);
        int gap = codec ? g.samples() : 0, sr = g.sampleRate();
        String kind = codec ? "codec " + g.kind() + " " + g.samples() : "codec off";
        if (!silence) return new Gap(gap, sr, kind + ", silence off");
        if (sr <= 0) return new Gap(gap, sr, kind + ", silence skipped: format not read");
        int ms = (int) Math.ceil(gap * 1000.0 / sr + LEAD_MAX_MS + 20);
        CodecGap.Head h = g.kind().equals("pcm") ? CodecGap.head(f, ms) : CodecGap.ffmpegHead(f, sr, ms);
        if (h == null) return new Gap(gap, sr, kind + ", silence skipped: not decoded");
        int start = leadStart(h.ch(), sr, gap);
        if (start < 0) return new Gap(gap, sr, kind + ", silence skipped: no sound within " + (int) LEAD_MAX_MS + " ms");
        if (start == gap) return new Gap(gap, sr, kind + ", silence skipped: sound within " + (int) LEAD_MIN_MS + " ms");
        return new Gap(start, sr, kind + ", silence " + (start - gap));
    }

    /**
     * {@link #importStart(File, boolean, boolean, double)}, then, when align, past a whole-track delay found on the beat
     * grid (see GridAlign: songs of 30 s or more, 1..30 ms, strong agreement). The grid starts at the first sound when
     * silence was trimmed (the 2 ms margin stays) and at the start otherwise. kind gets the grid's log text.
     */
    public static Gap importStart(File f, boolean codec, boolean silence, boolean align, double maxMs) throws IOException {
        Gap g = importStart(f, codec, silence, maxMs);
        if (!align) return g;
        GridAlign.Result r = grid(f, g);
        if (r == null) return new Gap(g.samples(), g.sampleRate(), g.kind() + ", grid skipped: not decoded");
        int add = (int) Math.round(r.shift() * g.sampleRate());
        return new Gap(g.samples() + add, g.sampleRate(), g.kind() + ", " + r.log());
    }

    /** The grid check for a file whose import start is g (first {@link GridAlign#READ_S} s, as Bitwig plays it), or null. */
    static GridAlign.Result grid(File f, Gap g) {
        int sr = g.sampleRate();
        if (sr <= 0) return null;
        CodecGap.Head h = CodecGap.ffmpegHead(f, sr, (int) (GridAlign.READ_S * 1000));
        if (h == null) return null;
        boolean trimmed = g.kind().matches(".*, silence \\d+$");
        double origin = (g.samples() + (trimmed ? Math.round(LEAD_PRE_MS * sr / 1000) : 0)) / (double) sr;
        return GridAlign.measure(h.ch(), sr, origin, GridAlign.nameBpm(f.getName()));
    }

    /** The start past leading silence from sample gap on (see importStart): gap when there is too little, -1 when too much. */
    static int leadStart(float[][] ch, int sr, int gap) {
        Params p = new Params();
        p.absolute = true;
        p.thresholdDb = LEAD_DB;
        p.preRollMs = LEAD_PRE_MS;
        Range r = detect(ch, sr, p, gap, gap + (int) (LEAD_MAX_MS * sr / 1000) + 1);
        if (r == null) return -1;
        if (r.soundFirst() - gap < LEAD_MIN_MS * sr / 1000) return gap;
        return r.first();
    }

    /** The PCM rule of {@link #codecGap} on samples already decoded: the gap in samples, 0 when the start is music. */
    public static int pcmGap(float[][] ch, int sampleRate, double maxMs) {
        return CodecGap.pcm(ch, sampleRate, maxMs);
    }

    /**
     * The content start offset to add to a new event, in seconds of audio: the gap when the event still starts at
     * the file's first sample (contentStartSec under 1 ms), else 0. An event that starts anywhere else was already
     * fixed or set by hand, so it is never shifted a second time (every shift is at least 3 ms).
     */
    public static double gapToApply(double contentStartSec, Gap g) {
        if (g.samples() <= 0) return 0;
        // 1 ms, not half a sample: a stretched event's start goes through beats and the warp map
        return Math.abs(contentStartSec) < 0.001 ? g.seconds() : 0;
    }

    /** RMS window: short enough for attacks, long enough that noise peaks under the threshold don't count. */
    static final double WINDOW_MS = 2;

    /** The whole audio. Null when nothing reaches the threshold (silent). */
    public static Range detect(float[][] ch, int sampleRate, Params p) {
        return detect(ch, sampleRate, p, 0, ch.length == 0 ? 0 : ch[0].length);
    }

    /**
     * Only samples from..to-1 (e.g. the part an event plays). Each channel's mean over that range is removed first
     * (DC offset); NaN and infinity count as silence. Null when nothing reaches the threshold.
     */
    public static Range detect(float[][] ch, int sampleRate, Params p, int from, int to) {
        if (ch.length == 0 || sampleRate < 1) throw new IllegalArgumentException("no audio");
        int len = ch[0].length;
        from = Math.max(0, from);
        to = Math.min(len, to);
        if (to <= from) return null;
        double[] dc = new double[ch.length];
        for (int c = 0; c < ch.length; c++) {
            double s = 0;
            for (int i = from; i < to; i++) s += clean(ch[c][i]);
            dc[c] = s / (to - from);
        }
        double peak = 0;
        for (int i = from; i < to; i++) peak = Math.max(peak, level(ch, dc, i));
        double thr = Math.pow(10, p.thresholdDb / 20) * (p.absolute ? 1 : peak);
        if (peak <= 0 || peak < thr) return null;
        int w = Math.max(1, (int) Math.round(sampleRate * WINDOW_MS / 1000));
        int a = -1, b = -1;
        for (int s = from; s < to; s += w) {
            int e = Math.min(to, s + w);
            double sum = 0;
            for (int i = s; i < e; i++) {
                double v = level(ch, dc, i);
                sum += v * v;
            }
            if (Math.sqrt(sum / (e - s)) < thr) continue;
            if (a < 0) a = s;
            b = e;
        }
        if (a < 0) return null;
        int sf = a, sl = b - 1;
        while (sf < b - 1 && level(ch, dc, sf) < thr) sf++;
        while (sl > sf && level(ch, dc, sl) < thr) sl--;
        int m = (int) Math.round(Math.max(0, p.preRollMs) * sampleRate / 1000);
        return new Range(Math.max(from, sf - m), Math.min(to - 1, sl + m), sf, sl, len, sampleRate);
    }

    private static double clean(float v) {
        return Float.isFinite(v) ? v : 0;
    }

    /** The loudest channel at i, DC removed. */
    private static double level(float[][] ch, double[] dc, int i) {
        double m = 0;
        for (int c = 0; c < ch.length; c++) m = Math.max(m, Math.abs(clean(ch[c][i]) - dc[c]));
        return m;
    }

    /**
     * A file, decoded by fatyzzz-transients' decoder (mono mix; WAV/AIFF at the file's rate, other formats through
     * ffmpeg at 48 kHz, so read seconds from the Range, not samples). first: tried before that decoder, may be null
     * (see {@link #bitwigSource}). Null when silent.
     */
    public static Range detect(File f, Params p, AudioDecoder.Source first) throws IOException {
        AudioDecoder.Audio a = AudioDecoder.decode(f, true, first);
        return detect(a.channels(), a.sampleRate(), p);
    }

    /**
     * Bitwig's own decoder for an event's sample ref ({@code com.bitwig.flt.document.core.master.fRJ}, from the audio
     * event's {@code GKF()}), the same file and reader Bitwig plays, or null. Call on Bitwig's UI thread.
     */
    // shortcut: transients' BitwigDecoder.of(fRJ) is package-private, so it is reached by reflection; switch to a
    // direct call once transients makes it public
    public static AudioDecoder.Source bitwigSource(Object sampleRef) {
        if (sampleRef == null) return null;
        try {
            Class<?> c = Class.forName("io.github.fatyzzz.transients.BitwigDecoder");
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals("of") && m.getParameterCount() == 1 && m.getParameterTypes()[0].isInstance(sampleRef)) {
                    m.setAccessible(true);
                    return (AudioDecoder.Source) m.invoke(null, sampleRef);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // no Bitwig decoder: AudioDecoder falls back to javax.sound/ffmpeg
        }
        return null;
    }
}
