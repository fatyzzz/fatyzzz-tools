package io.github.fatyzzz.tempo.core;

import io.github.fatyzzz.transients.core.Detector;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Picks a file's tempo (README "How it works"): ACID chunk, then a "bpm" in the file name, then the audio. The audio
 * path estimates the tempo from the transients mod's onsets (phase coherence over a tempo grid, then a fine search),
 * tries a weak file-name number, snaps to a loop length (60*beats/length, beats a power of two) when one agrees with
 * the estimate and fits the onsets, and rounds to a whole (or half) BPM when close. Files of one length in one folder
 * (stems) share the tempo decided first. No Bitwig types.
 */
public final class Tempo {
    private Tempo() {}

    public static final class Params {
        public double lo = 70, hi = 180, snapTol = 0.3;
        public boolean snap = true, useName = true, tempogram = true;
    }

    /**
     * bpm: -1 when nothing is confident (use Bitwig's); how: where it came from; audio: the onset estimate (-1 if none);
     * conf: 1 for the author's tempo (ACID, name), else how well the onsets line up with bpm (phase-free, 0..1).
     */
    public record Result(double bpm, String how, double audio, double conf) {
        /** Short source for the log: tag, name, beats (onsets), length (loop length) or stems. */
        public String source() {
            return switch (how) {
                case "ACID chunk" -> "tag";
                case "file name", "file name number" -> "name";
                case "loop length" -> "length";
                case "onsets" -> "beats";
                default -> "stems";
            };
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%.3f BPM (%s, onset estimate %.3f, confidence %.2f)", bpm, how, audio, conf);
        }
    }

    /** A loop length to try: seconds, where its first beat is (seconds), and whether it's the file's raw length. */
    record Len(double seconds, double anchor, boolean raw) {}

    private static final double[] H = {1, 2, 4}, W = {1, 0.5, 0.25};
    private static final double WSUM = 1.75;
    /**
     * A loop length's tempo must be this close to the onset estimate (relative): 0.2 % = 0.27 BPM at 137, several times
     * the estimate's error on loops, and tighter than 16 beats of 90.5 with a 40 ms tail (0.39 %).
     */
    static final double LOOP_TOL = 0.002;
    /** Longest file the loop-length steps look at: long pack loops (32 bars at 90 = 85 s) are cut exactly too. */
    static final double LOOP_MAX_S = 120;
    /** Codec priming is at most this long: MP3 576..2257, AAC 1024..2112 samples. */
    static final double PRIMING_S = 0.06;
    /**
     * Octave prior (estimate and exact loops): log-normal around PRIOR_BPM, PRIOR_OCT octaves wide. Sample packs are
     * mostly 120..175 and label a 85/170 or 70/140 loop as the fast one about 4 times in 5 (corpus benchmark); the
     * onsets alone barely tell the two apart, so the prior leans fast. 120 / 1.5 before.
     */
    static final double PRIOR_BPM = 140, PRIOR_OCT = 1;
    private static final Map<String, Double> STEMS = new ConcurrentHashMap<>();

    /**
     * Files over LOOP_MAX_S are analysed in a window this long around their middle: a whole 5-minute song took seconds
     * per import. 90 s kept the whole-file tempo on 15 of 18 local songs (the rest: medleys, a choir).
     */
    static final double SONG_WINDOW_S = 90;

    /**
     * The import path: onsets and tempogram of the decoded audio, or of its middle SONG_WINDOW_S when it is longer than
     * LOOP_MAX_S (the loop-length steps don't run there, and a song keeps its tempo). The sound range is the whole file's.
     */
    public static Result detect(File f, String name, float[] mono, int sr, Params p) {
        float[] x = mono;
        int w = (int) (SONG_WINDOW_S * sr);
        if (mono.length > LOOP_MAX_S * sr) {
            int from = (mono.length - w) / 2;
            x = Arrays.copyOfRange(mono, from, from + w);
        }
        List<Detector.Onset> on = Detector.detect(new float[][] {x}, sr, new Detector.Params());
        return choose(f, name, SoundRange.of(mono, sr), sr, on, p.tempogram ? Tempogram.novelty(x, sr) : null, p);
    }

    /** f: the file (ACID chunk, folder for stems), may be null; name: its name; mono/sr: decoded audio; on: its onsets. */
    public static Result choose(File f, String name, float[] mono, int sr, List<Detector.Onset> on, Params p) {
        return choose(f, name, SoundRange.of(mono, sr), sr, on, p.tempogram ? Tempogram.novelty(mono, sr) : null, p);
    }

    /** Same, from the decoded audio's sound range (frames = its length) and novelty curve (Tempogram.novelty, may be null). */
    public static Result choose(File f, String name, SoundRange.Range range, int sr, List<Detector.Onset> on, float[] nov, Params p) {
        int frames = range.frames();
        double seconds = frames / (double) sr;
        double meta = Meta.acid(f, seconds);
        if (meta > 0) return remember(f, frames, sr, new Result(meta, "ACID chunk", -1, 1));
        if (p.useName && (meta = Meta.strongName(name)) > 0) return remember(f, frames, sr, new Result(meta, "file name", -1, 1));

        double[] t = new double[on.size()], s = new double[on.size()];
        for (int i = 0; i < t.length; i++) { t[i] = on.get(i).time(); s[i] = Math.max(1e-3, on.get(i).strength()); }
        double tg = p.tempogram ? Tempogram.best(nov, p.lo, p.hi, PRIOR_BPM, PRIOR_OCT) : -1;
        double est = estimate(t, s, p.lo, p.hi), ta = pick(est, tg, t, s, p), bpm = ta;
        String how = "onsets";
        double w = p.useName ? Meta.weakName(name, ta) : -1;
        if (w > 0) { bpm = w; how = "file name number"; }
        else if (seconds <= LOOP_MAX_S) {
            // without an onset estimate a whole-BPM loop length (octave by the prior) beats the tempogram's octave
            double l = est > 0 ? loopSnap(ta, lengths(range, sr, name), t, s) : -1;
            if (l <= 0) l = wholeLoop(seconds, est, t, s, p);
            if (l <= 0 && est <= 0 && ta > 0) l = loopSnap(ta, lengths(range, sr, name), t, s);
            if (l > 0) { bpm = foldLoop(l, seconds, t, s); how = "loop length"; }
        }
        bpm = snap(bpm, p);
        // An onset tempo with a weak peak is wrong on pack loops more often than right (vocals, pads, synth lines);
        // Bitwig's own guess is the better fallback then.
        if (how.equals("onsets") && bpm > 0 && peakRatio(t, s, bpm) < GATE_PEAK) { bpm = -1; how = "weak onset tempo"; }

        String key = stemKey(f, frames, sr);
        Double same = key == null ? null : STEMS.get(key);
        // a stem of the same length next to it already has a tempo: keep it unless this file's onsets clearly disagree.
        // Not over this file's own loop length: same-length files in one folder are often unrelated loops of one pack,
        // and the first one's octave slip would spread to all of them.
        if (same != null && same != bpm && !how.equals("loop length") && fit(t, s, same, 0) >= (bpm > 0 ? fit(t, s, bpm, 0) : 0) - 0.1) {
            bpm = same;
            how = "same length as a file next to it";
        }
        return remember(f, frames, sr, new Result(bpm, how, ta, bpm > 0 && t.length >= 4 ? coherence(t, s, bpm) : 0));
    }

    private static Result remember(File f, int frames, int sr, Result r) {
        String key = stemKey(f, frames, sr);
        if (key != null && r.bpm() > 0) STEMS.putIfAbsent(key, r.bpm());
        return r;
    }

    private static String stemKey(File f, int frames, int sr) {
        File dir = f == null ? null : f.getAbsoluteFile().getParentFile();
        return dir == null ? null : frames + "/" + sr + "/" + dir.getPath();
    }

    /** Clears the same-length cache (tests). */
    static void forgetStems() {
        STEMS.clear();
    }

    /**
     * Onset tempo in [lo, hi]: maximizes phase coherence over beats, 8ths and 16ths, coarse (0.05 BPM, with the
     * octave prior) then fine (0.002 BPM, no prior). -1 with under 4 onsets or no clear peak.
     */
    static double estimate(double[] t, double[] s, double lo, double hi) {
        if (t.length < 4 || hi <= lo) return -1;
        // scanned a little past the range: a peak just outside (2x 90.5 = 181) must not win as the range's edge
        double from = lo * 0.97;
        int n = (int) Math.round((hi * 1.03 - from) / 0.05) + 1, best = -1;
        double[] sc = new double[n];
        for (int i = 0; i < n; i++) {
            double bpm = from + i * 0.05, oct = Math.log(bpm / PRIOR_BPM) / Math.log(2);
            sc[i] = coherence(t, s, bpm) * Math.exp(-oct * oct / (2 * PRIOR_OCT * PRIOR_OCT));
        }
        for (int i = 1; i < n - 1; i++) {
            double bpm = from + i * 0.05;
            if (bpm >= lo && bpm <= hi && sc[i] >= sc[i - 1] && sc[i] >= sc[i + 1] && (best < 0 || sc[i] > sc[best])) best = i;
        }
        if (best < 0) return -1;
        double[] sorted = sc.clone();
        Arrays.sort(sorted);
        if (sc[best] < 1.5 * sorted[n / 2]) return -1; // flat: pads, noise, too few hits
        double c = from + best * 0.05, top = -1, at = c;
        for (double b = c - 0.5; b <= c + 0.5; b += 0.002) {
            if (b < lo || b > hi) continue;
            double v = coherence(t, s, b);
            if (v > top) { top = v; at = b; }
        }
        return at;
    }

    /**
     * The onset estimate unless the tempogram points elsewhere than its octaves: the onsets alone slip to 5:4 / 4:3 /
     * 3:2 subdivisions of soft material, while their octave choice is as good as the tempogram's and their period finer.
     */
    static double pick(double est, double tg, double[] t, double[] s, Params p) {
        if (tg <= 0) return est;
        if (est > 0) for (double m : new double[] {1, 2, 0.5}) if (Math.abs(tg * m / est - 1) <= 0.02) return est;
        return refine(t, s, tg, p);
    }

    /**
     * The tempogram's coarse tempo (0.1 BPM grid) made exact with the onsets: the best coherence within 1 % of it
     * (0.002 BPM steps). As is with under 4 onsets.
     */
    static double refine(double[] t, double[] s, double tg, Params p) {
        if (t.length < 4) return tg;
        double top = -1, at = tg;
        for (double b = Math.max(p.lo, tg * 0.99); b <= Math.min(p.hi, tg * 1.01); b += 0.02) {
            double v = coherence(t, s, b);
            if (v > top) { top = v; at = b; }
        }
        double c = at;
        for (double b = Math.max(p.lo, c - 0.02); b <= Math.min(p.hi, c + 0.02); b += 0.002) {
            double v = coherence(t, s, b);
            if (v > top) { top = v; at = b; }
        }
        return at;
    }

    /** Phase-free alignment of the onsets with a grid of this tempo, 0..1. */
    static double coherence(double[] t, double[] s, double bpm) {
        double sum = 0, tot = 0;
        for (double v : s) tot += v;
        for (int h = 0; h < H.length; h++) {
            double k = 2 * Math.PI * H[h] * bpm / 60, re = 0, im = 0;
            for (int i = 0; i < t.length; i++) { re += s[i] * Math.cos(k * t[i]); im += s[i] * Math.sin(k * t[i]); }
            sum += W[h] * Math.hypot(re, im) / tot;
        }
        return sum / WSUM;
    }

    /** How well the onsets sit on a grid of this tempo starting at anchor (seconds): -1..1. */
    static double fit(double[] t, double[] s, double bpm, double anchor) {
        if (t.length == 0) return 0;
        double sum = 0, tot = 0;
        for (double v : s) tot += v;
        for (int h = 0; h < H.length; h++) {
            double k = 2 * Math.PI * H[h] * bpm / 60, re = 0;
            for (int i = 0; i < t.length; i++) re += s[i] * Math.cos(k * (t[i] - anchor));
            sum += W[h] * re / tot;
        }
        return sum / WSUM;
    }

    /**
     * Lengths a loop may have. Leading silence belongs to a stem, so: the raw length; minus zero fill at the end (a
     * decay under -90 dB isn't padding: the end of a loop can't be told from it, so the estimate decides);
     * for MP3/AAC/OGG also minus priming (short digital silence) at the start; and the audible span, anchored at its
     * first sound.
     */
    static List<Len> lengths(SoundRange.Range r, int sr, String name) {
        List<Len> out = new ArrayList<>();
        double raw = r.frames() / (double) sr, lead = r.lead() / (double) sr, zeros = r.zeros() / (double) sr;
        out.add(new Len(raw, 0, true));
        if (zeros > 0) out.add(new Len(raw - zeros, 0, false));
        if (lossy(name) && lead > 0 && lead <= PRIMING_S) out.add(new Len(raw - lead - zeros, lead, false));
        if (r.last() > r.first()) out.add(new Len((r.last() - r.first()) / (double) sr, r.first() / (double) sr, false));
        return out;
    }

    static boolean lossy(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return n.matches(".*\\.(mp3|m4a|aac|mp4|ogg|oga|opus)$");
    }

    /**
     * 60*beats/length for each length and beats 4, 8, 16 .. 256 within LOOP_TOL of the estimate, scored by grid fit times
     * closeness; the raw length wins near-ties. End silence longer than a beat is a rest, not padding. -1 when none qualifies.
     */
    static double loopSnap(double ta, List<Len> lens, double[] t, double[] s) {
        double best = -1, bestScore = 0, beat = 60 / ta, raw = lens.get(0).seconds();
        for (Len l : lens) {
            if (!l.raw() && l.anchor() == 0 && raw - l.seconds() > beat) continue;
            for (int beats = 4; beats <= 256; beats *= 2) {
                double bpm = 60 * beats / l.seconds(), d = (bpm - ta) / ta;
                if (Math.abs(d) > LOOP_TOL) continue;
                double f = fit(t, s, bpm, l.anchor());
                if (f <= 0.2) continue;
                double score = f * Math.exp(-(d / 0.001) * (d / 0.001)) * (l.raw() ? 1.05 : 1);
                if (score > bestScore) { bestScore = score; best = bpm; }
            }
        }
        return best;
    }

    /**
     * A file cut to exactly 4, 8, 16 .. 256 beats of a whole BPM is a loop at that tempo even when the onsets point
     * elsewhere (a syncopated break reads 175 for 140, a bass line 105) or give no tempo at all (pads, risers, a stem
     * with a few hits). Candidates in [lo, hi] within 0.01 BPM of a whole number whose onsets line up at least 0.3 as
     * well as the estimate's (no estimate: all); of those, the best fit with the octave prior. -1 when none.
     */
    static double wholeLoop(double seconds, double ta, double[] t, double[] s, Params p) {
        double best = -1, bestD = Double.MAX_VALUE, cEst = ta > 0 ? coherence(t, s, ta) : 0;
        for (int beats = 4; beats <= 256; beats *= 2) {
            double bpm = 60 * beats / seconds, oct = Math.log(bpm / PRIOR_BPM) / Math.log(2);
            if (bpm < p.lo || bpm > p.hi || Math.abs(bpm - Math.round(bpm)) > 0.01) continue;
            double c = t.length > 0 ? coherence(t, s, bpm) : 1, d = -c * Math.exp(-oct * oct / (2 * PRIOR_OCT * PRIOR_OCT));
            if (c >= 0.3 * cEst && d < bestD) { bestD = d; best = bpm; }
        }
        return best;
    }

    /**
     * A loop length fits every octave equally, so a loop-length tempo goes into [88, 176) when the onsets line up at
     * least half as well there: pack loops labelled 70..87 are rarer than their doubles, and 176+ rarer than halves
     * (DnB 172..175 stays). Corpus benchmark: +1.7 % exact on the tune half, +1 % on the held-out half; 85 instead
     * of 88 halves 170..175 loops and loses 15 %.
     */
    static double foldLoop(double l, double seconds, double[] t, double[] s) {
        if (t.length < 4) return l;
        double c = coherence(t, s, l);
        if (l < 88 && coherence(t, s, 2 * l) >= 0.5 * c) return 2 * l;
        if (l >= 176 && seconds * l / 120 >= 4 && coherence(t, s, l / 2) >= 0.5 * c) return l / 2;
        return l;
    }

    /**
     * Onset tempo peak over the median of the 70..180 scan below which an onset-only tempo abstains. Tune half: 8 of the
     * 9 files it removes were wrong. Wave 2 only gated files that weren't a whole number of beats long (2.6); the
     * length condition kept more wrong ones than right. The DP beat tracker's beat consistency and the tempogram's peak
     * height separated right from wrong worse than this ratio.
     */
    static final double GATE_PEAK = 2.4;

    /** How far the onsets' fit at this tempo stands out: its coherence over the median coherence of 70..180 BPM. */
    static double peakRatio(double[] t, double[] s, double bpm) {
        double[] v = new double[221];
        for (int i = 0; i < v.length; i++) v[i] = coherence(t, s, 70 + i * 0.5);
        Arrays.sort(v);
        return coherence(t, s, bpm) / v[v.length / 2];
    }

    /** When snapping: a whole BPM within snapTol, else a half BPM within 0.05, else as is. */
    static double snap(double bpm, Params p) {
        if (bpm <= 0 || !p.snap) return bpm;
        double whole = Math.round(bpm), half = Math.round(bpm * 2) / 2.0;
        if (Math.abs(bpm - whole) <= p.snapTol) return whole;
        return Math.abs(bpm - half) <= 0.05 ? half : bpm;
    }
}
