package io.github.fatyzzz.tempo.core;

import io.github.fatyzzz.transients.core.AudioDecoder;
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
            if (how.startsWith("loop length")) return "length";
            return switch (how) {
                case "ACID chunk" -> "tag";
                case "file name", "file name number", "folder name" -> "name";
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
     * The import path for a file: tags and names, then a long song's excerpts (ranged decode), else all of the decoded
     * audio. audio: the file decoded; named: the file whose name, tags and folder count; first: a decoder tried first
     * (Bitwig's), may be null.
     */
    public static Result analyze(File audio, File named, Params p, AudioDecoder.Source first) throws java.io.IOException {
        Result m = meta(named, named.getName(), 0, p);
        // no decoding: a long file on a slow drive took longer than the import waits. A name's tempo on a loop is
        // checked against the audio below (detect), so only a tag skips it here; long files return in detectLong.
        if (m != null && !fromName(m)) return m;
        try {
            Result r = detectLong(audio, named, p);
            if (r != null) return r;
        } catch (java.io.IOException e) {
            // no ffmpeg or a range it can't decode: all of it, below
        }
        AudioDecoder.Audio a = AudioDecoder.decode(audio, false, first);
        return detect(named, named.getName(), a.mono(), a.sampleRate(), p);
    }

    /**
     * Ours finished after the import kept Bitwig's: it goes onto an event made by that import only while the event is
     * still stretched with the warp the import gave it (the user hasn't changed its tempo or stretch), and only when it
     * differs from Bitwig's. warp: 1 when stretched, then the warp map's seconds at a few content beats (Hooks.warp).
     */
    public static boolean lateApply(double[] atImport, double[] now, double ours, double bitwig) {
        return ours > 0 && Math.abs(ours - bitwig) > 0.0005 && atImport != null && atImport.length > 0 && atImport[0] == 1
                && Arrays.equals(atImport, now);
    }

    /** Where a late change to an import's event goes. */
    public enum Target {
        /** In a project: its own undo step (or the file tempo's). */
        LIVE,
        /**
         * Not in a project (waj() null) but still has its warp: not placed yet (a multi-file insert places its events
         * after the group analysis), a drag preview or a copy in the air, or deleted. Changed directly, so it lands in
         * the insert's or the drop's undo step; a dead preview is never seen again.
         */
        UNPLACED,
        /** No warp map left: nothing to change. */
        GONE
    }

    public static Target target(boolean inProject, boolean hasWarp) {
        return inProject ? Target.LIVE : hasWarp ? Target.UNPLACED : Target.GONE;
    }

    /**
     * The import path on decoded audio: onsets and tempogram of all of it, or of a few excerpts (Excerpts) when it is
     * longer than Excerpts.MIN_S. Onsets keep their time in the file, so the loop-length steps still fit them; the
     * sound range is the whole file's.
     */
    public static Result detect(File f, String name, float[] mono, int sr, Params p) {
        double seconds = mono.length / (double) sr;
        Result m = meta(f, name, seconds, p);
        if (m != null && trusted(m, seconds)) return remember(f, mono.length, sr, m); // no onsets needed
        if (seconds <= Excerpts.MIN_S) {
            List<Detector.Onset> on = Detector.detect(new float[][] {mono}, sr, new Detector.Params());
            return choose(f, name, SoundRange.of(mono, sr), sr, on, p.tempogram ? Tempogram.novelty(mono, sr) : null, p);
        }
        double[] from = Excerpts.candidates(seconds);
        float[][] parts = new float[from.length][];
        for (int i = 0; i < from.length; i++) {
            int a = (int) (from[i] * sr);
            from[i] = a / (double) sr;
            parts[i] = Arrays.copyOfRange(mono, a, Math.min(mono.length, a + (int) (Excerpts.LEN_S * sr)));
        }
        return excerpts(f, name, SoundRange.of(mono, sr), sr, from, parts, p);
    }

    /**
     * The import path for a song over LOOP_MAX_S, without decoding all of it: ranged decodes of the excerpts. audio: the
     * file decoded; named: the file whose name, tags and folder count (a group's mix: its first file). null when the
     * file isn't that long or its length is unknown: decode it whole and call detect.
     */
    public static Result detectLong(File audio, File named, Params p) throws java.io.IOException {
        double seconds = Excerpts.seconds(audio);
        if (seconds <= LOOP_MAX_S) return null;
        int frames = (int) Math.round(seconds * Excerpts.RATE);
        Result m = meta(named, named.getName(), seconds, p);
        if (m != null) return remember(named, frames, Excerpts.RATE, m);
        double[] from = Excerpts.candidates(seconds);
        float[][] parts = Excerpts.decode(audio, from, Excerpts.LEN_S);
        return excerpts(named, named.getName(), new SoundRange.Range(frames, 0, 0, 0, 0, frames), Excerpts.RATE, from, parts, p);
    }

    /** choose() on the KEEP loudest of the candidate excerpts (parts, starting at from seconds). */
    static Result excerpts(File f, String name, SoundRange.Range range, int sr, double[] from, float[][] parts, Params p) {
        double[] rms = new double[parts.length];
        for (int i = 0; i < parts.length; i++) rms[i] = Excerpts.rms(parts[i]);
        // the excerpts in parallel: the import is waiting, and each one is a third of the work
        List<Part> done = Arrays.stream(Excerpts.pick(rms)).parallel().mapToObj(i -> new Part(
                Detector.detect(new float[][] {parts[i]}, sr, new Detector.Params()).stream()
                        .map(o -> new Detector.Onset(o.time() + from[i], o.strength())).toList(),
                p.tempogram ? Tempogram.novelty(parts[i], sr) : null)).toList();
        List<Detector.Onset> on = new ArrayList<>();
        for (Part d : done) on.addAll(d.on());
        return choose(f, name, range, sr, on, p.tempogram ? done.stream().map(Part::nov).toArray(float[][]::new) : null, p);
    }

    /** One excerpt's onsets (time in the file) and novelty curve. */
    private record Part(List<Detector.Onset> on, float[] nov) {}

    /** f: the file (ACID chunk, folder for stems), may be null; name: its name; mono/sr: decoded audio; on: its onsets. */
    public static Result choose(File f, String name, float[] mono, int sr, List<Detector.Onset> on, Params p) {
        return choose(f, name, SoundRange.of(mono, sr), sr, on, p.tempogram ? Tempogram.novelty(mono, sr) : null, p);
    }

    /** Same, from the decoded audio's sound range (frames = its length) and novelty curve (Tempogram.novelty, may be null). */
    public static Result choose(File f, String name, SoundRange.Range range, int sr, List<Detector.Onset> on, float[] nov, Params p) {
        return choose(f, name, range, sr, on, nov == null ? null : new float[][] {nov}, p);
    }

    /** Same, with the novelty curves of several excerpts of the file (their tempograms are averaged). */
    static Result choose(File f, String name, SoundRange.Range range, int sr, List<Detector.Onset> on, float[][] nov, Params p) {
        int frames = range.frames();
        double seconds = frames / (double) sr;
        Result m = meta(f, name, seconds, p);
        if (m != null && trusted(m, seconds)) return remember(f, frames, sr, m);

        double[] t = new double[on.size()], s = new double[on.size()];
        for (int i = 0; i < t.length; i++) { t[i] = on.get(i).time(); s[i] = Math.max(1e-3, on.get(i).strength()); }
        double tg = p.tempogram ? Tempogram.best(nov, p.lo, p.hi, PRIOR_BPM, PRIOR_OCT) : -1;
        double est = estimate(t, s, p.lo, p.hi), ta = pick(est, tg, t, s, p), bpm = ta;
        String how = "onsets";
        double w = p.useName ? Meta.weakName(name, ta) : -1;
        if (p.useName) for (String d : Meta.folders(f)) if (w <= 0) w = Meta.weakName(d, ta);
        if (w > 0) { bpm = w; how = "file name number"; }
        else if (seconds <= LOOP_MAX_S) {
            // without an onset estimate a whole-BPM loop length (octave by the prior) beats the tempogram's octave
            double l = est > 0 ? loopSnap(ta, lengths(range, sr, name), t, s) : -1;
            if (l <= 0) l = wholeLoop(seconds, est, t, s, p);
            if (l <= 0 && est <= 0 && ta > 0) l = loopSnap(ta, lengths(range, sr, name), t, s);
            if (l > 0) { bpm = foldLoop(l, seconds, t, s); how = "loop length"; }
        }
        bpm = snap(bpm, p);
        if (m != null) { // a loop with a tempo in its name: the name wins unless the audio clearly says otherwise
            if (!nameWrong(m.bpm(), bpm, how, seconds, t, s)) return remember(f, frames, sr, m);
            return remember(f, frames, sr, new Result(bpm, String.format(Locale.ROOT, "loop length, not the name's %.0f", m.bpm()), ta,
                    t.length >= 4 ? coherence(t, s, bpm) : 0));
        }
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

    /** Loops up to this long get a tempo from their name checked against the audio (pack names lie). */
    static final double NAME_CHECK_S = 30;

    static boolean fromName(Result m) {
        return m.how().equals("file name") || m.how().equals("folder name");
    }

    /** A tag, or a name on a file too long (or of unknown length) to check, is used as is. */
    static boolean trusted(Result m, double seconds) {
        return !fromName(m) || seconds <= 0 || seconds > NAME_CHECK_S;
    }

    /**
     * The name's tempo is wrong only when everything else agrees on another one: the audio's tempo comes from the loop
     * length (whole bars), is more than 5 % away and no simple ratio (2, 3:2, 4:3, 5:4, 8:5) of the name's, the length is no whole number of bars at the name's
     * tempo, and the onsets fit the audio's tempo at least as well. ("POCKET_DRUMLOOP_140BPM", 8.74 s: 16 beats of 110.)
     */
    static boolean nameWrong(double named, double audio, String how, double seconds, double[] t, double[] s) {
        if (audio <= 0 || !how.equals("loop length")) return false;
        double r = audio / named;
        if (Math.abs(r - 1) < 0.05) return false; // a near tempo: the length is cut a little off, the name is right
        // simple ratios: a busy part reads 5:4 or 8:5 of the beat (corpus: names right on such loops)
        for (double k : new double[] {0.5, 0.625, 2.0 / 3, 0.75, 0.8, 1.25, 4.0 / 3, 1.5, 1.6, 2}) if (Math.abs(r / k - 1) < 0.01) return false;
        if (wholeBars(seconds, named)) return false;
        return t.length < 4 || coherence(t, s, audio) >= coherence(t, s, named);
    }

    /** seconds is 1, 2, 3, 4, 6, 8, 12, 16, 24 or 32 bars of 4 beats at bpm, within 1.5 % (tails, codec priming). */
    static boolean wholeBars(double seconds, double bpm) {
        double beats = seconds * bpm / 60;
        for (int bars : new int[] {1, 2, 3, 4, 6, 8, 12, 16, 24, 32}) if (Math.abs(beats / (4.0 * bars) - 1) < 0.015) return true;
        return false;
    }

    /**
     * The author's tempo, no audio needed: the ACID chunk (seconds unknown, 0: its tempo field only), a "bpm" in the file
     * name, then in its folders' names, nearest first (a kit's "Song 150 BPM/Stems/Bass.wav"). null when none.
     */
    public static Result meta(File f, String name, double seconds, Params p) {
        double v = Meta.acid(f, seconds);
        if (v > 0) return new Result(v, "ACID chunk", -1, 1);
        if (!p.useName) return null;
        if ((v = Meta.strongName(name)) > 0) return new Result(v, "file name", -1, 1);
        for (String d : Meta.folders(f)) if ((v = Meta.strongName(d)) > 0) return new Result(v, "folder name", -1, 1);
        return null;
    }

    /**
     * meta() of files Bitwig analyses as one (same length, dropped together: it mixes them and gives all the mix's
     * tempo): the tempo most of them carry, the first one's on a tie. null when none carries one.
     */
    public static Result groupMeta(List<File> files, double seconds, Params p) {
        Map<Double, Integer> votes = new java.util.LinkedHashMap<>();
        Map<Double, Result> first = new java.util.HashMap<>();
        for (File g : files) {
            Result r = meta(g, g.getName(), seconds, p);
            if (r == null) continue;
            votes.merge(r.bpm(), 1, Integer::sum);
            first.putIfAbsent(r.bpm(), r);
        }
        Double best = null;
        for (Map.Entry<Double, Integer> e : votes.entrySet()) if (best == null || e.getValue() > votes.get(best)) best = e.getKey();
        return best == null ? null : first.get(best);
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
