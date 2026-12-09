import io.github.fatyzzz.transients.core.PcmFile;
import io.github.fatyzzz.transients.core.Classic;
import io.github.fatyzzz.transients.core.Detector;
import io.github.fatyzzz.transients.core.Detector.Onset;
import io.github.fatyzzz.transients.core.Detector.Params;
import java.util.List;
import java.util.Random;

/** Synthetic-signal checks for the detector. Prints TRANS_OK when all pass. Run: test/run.sh */
public final class TransientSelfTest {
    static final int SR = 48000;
    static int fails;

    public static void main(String[] a) {
        clicks();
        drums();
        steadyTones();
        nonFinite();
        sampleRates();
        stereoOpposite();
        bassLegato();
        padSlowAttack();
        hatsWithGhosts();
        sustained();
        hatsOverPad();
        padAirSteps();
        flams();
        retrig();
        cuts();
        timing();
        reduceMath();
        reduceSpectral();
        gateRelative();
        offset();
        classicMath();
        classicTrigger();
        classicGolden();
        classicSignals();
        velocityRanking();
        compare();
        decoder();
        decoderFloatNaN();
        fromFrames();
        fromFramesEdges();
        sources();
        priming();
        check("PcmFile vs javax.sound " + pcmVsJavax(), pcmVsJavax() == null, null);
        if (fails > 0) { System.out.println("TRANS_FAILED " + fails); System.exit(1); }
        System.out.println("TRANS_OK");
    }

    static final double[] CLICK_AT = {0.25, 0.61, 1.0034, 1.5, 1.87, 2.3333};

    static float[] clickSignal() {
        float[] x = new float[SR * 3];
        for (double t : CLICK_AT) { int i = (int) Math.round(t * SR); x[i] = 0.9f; x[i + 1] = -0.5f; x[i + 2] = 0.3f; }
        return x;
    }

    static void clicks() {
        matches("clicks", run(clickSignal(), new Params()), CLICK_AT, 0.002);
    }

    static final double[] DRUM_AT = {0.3, 0.8, 1.2, 1.65, 2.1, 2.55};

    static float[] drumLoop(int sr) {
        Random r = new Random(1);
        float[] x = new float[sr * 3];
        for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * 0.003); // about -50 dBFS noise
        for (int h = 0; h < DRUM_AT.length; h++) {
            int s = (int) Math.round(DRUM_AT[h] * sr);
            double amp = h % 2 == 0 ? 0.8 : 0.35, f0 = h % 2 == 0 ? 70 : 180;
            for (int i = 0; i < sr / 3 && s + i < x.length; i++) {
                double t = i / (double) sr;
                double att = Math.min(1, i / (0.001 * sr)) * Math.min(1, (sr / 3 - i) / (0.02 * sr)); // soft end: no click
                x[s + i] += (float) (amp * att * (Math.exp(-t / 0.08) * Math.sin(2 * Math.PI * f0 * t * (1 + 2 * Math.exp(-t / 0.01)))
                        + 0.5 * Math.exp(-t / 0.015) * r.nextGaussian()));
            }
        }
        return x;
    }

    static void drums() {
        matches("drums", run(drumLoop(SR), new Params()), DRUM_AT, 0.005);
    }

    /** C1: a steady tone has one onset at most, whatever the rate and however it starts. */
    static void steadyTones() {
        check("steady 440 Hz sine from t=0 @48k", run(sine(440, SR, 0, 0), SR, new Params()).size() <= 1, run(sine(440, SR, 0, 0), SR, new Params()));
        check("steady 110 Hz sine from t=0 @48k", run(sine(110, SR, 0, 0), SR, new Params()).size() <= 1, run(sine(110, SR, 0, 0), SR, new Params()));
        check("steady 110 Hz sine from t=0 @44.1k", run(sine(110, 44100, 0, 0), 44100, new Params()).size() <= 1, run(sine(110, 44100, 0, 0), 44100, new Params()));
        List<Onset> o = run(sine(110, 44100, 0.5, 0.005), 44100, new Params());
        check("110 Hz sine, silence then 5 ms fade-in @44.1k: one onset at 0.5 s", o.size() == 1 && Math.abs(o.get(0).time() - 0.5) < 0.01, o);
    }

    /** 3 s of 0.5 sine at f, silent until start, then a linear fade-in of fade seconds. */
    static float[] sine(double f, int sr, double start, double fade) {
        float[] x = new float[sr * 3];
        int s = (int) (start * sr);
        for (int i = s; i < x.length; i++) {
            double g = fade > 0 ? Math.min(1, (i - s) / (fade * sr)) : 1;
            x[i] = (float) (0.5 * g * Math.sin(2 * Math.PI * f * (i - s) / sr));
        }
        return x;
    }

    /** M1: Inf/NaN samples neither poison strengths nor hide the rest of the file. */
    static void nonFinite() {
        float[] x = drumLoop(SR);
        x[(int) (1.3 * SR)] = Float.POSITIVE_INFINITY;
        List<Onset> o = run(x, new Params());
        boolean fin = true;
        for (Onset q : o) fin &= Double.isFinite(q.time()) && Double.isFinite(q.strength()) && q.strength() >= 0 && q.strength() <= 2;
        check("one +Inf sample: strengths finite in [0,2]", fin && !o.isEmpty(), o);
        matches("one +Inf sample: drums still found", o, DRUM_AT, 0.005);
        x = drumLoop(SR);
        x[SR] = Float.NaN;
        x[SR + 7] = Float.NEGATIVE_INFINITY;
        matches("NaN and -Inf samples: drums still found", run(x, new Params()), DRUM_AT, 0.005);
    }

    /** M2: the same drums at 44.1 kHz give the same onsets as at 48 kHz. */
    static void sampleRates() {
        matches("drums @44.1k", run(drumLoop(44100), 44100, new Params()), DRUM_AT, 0.005);
        matches("drums @88.2k", run(drumLoop(88200), 88200, new Params()), DRUM_AT, 0.005);
    }

    /** m6: a stereo file with L = -R is not silence. */
    static void stereoOpposite() {
        float[] l = drumLoop(SR), r = new float[l.length];
        for (int i = 0; i < l.length; i++) r[i] = -l[i];
        matches("stereo L = -R", Detector.detect(new float[][] {l, r}, SR, new Params()), DRUM_AT, 0.005);
    }

    /** Legato bass, phase-continuous note changes with vibrato and no level change: onsets at the changes only. */
    static final double[] LEGATO_AT = {0.25, 0.75, 1.25, 1.75, 2.25, 2.75};

    static void bassLegato() {
        matches("legato bass with vibrato: one onset per note", run(legato(), new Params()), LEGATO_AT, 0.02);
    }

    static float[] legato() {
        double[] notes = {55, 65.41, 82.41, 98, 73.42, 55}, at = LEGATO_AT;
        float[] x = new float[SR * 3 + SR / 4];
        double ph = 0;
        for (int i = (int) (at[0] * SR); i < x.length; i++) {
            double t = i / (double) SR;
            int k = Math.min(notes.length - 1, (int) ((t - at[0]) / 0.5));
            ph += 2 * Math.PI * notes[k] * (1 + 0.006 * Math.sin(2 * Math.PI * 5.5 * t)) / SR; // +-10 cents vibrato
            double v = 0;
            for (int h = 1; h <= 12; h++) v += Math.sin(h * ph) / h;
            x[i] = (float) (0.3 * Math.min(1, (i - at[0] * SR) / (0.003 * SR)) * v);
        }
        return x;
    }

    /** Pad chords with a 300 ms attack: at most one onset per chord. */
    static float[] pad() {
        double[][] chords = {{220, 277.18, 329.63}, {196, 246.94, 293.66}, {174.61, 220, 261.63}};
        double[] at = {0.2, 1.4, 2.6};
        float[] x = new float[SR * 4];
        for (int c = 0; c < chords.length; c++) {
            int s = (int) (at[c] * SR), len = (int) (1.1 * SR);
            for (int i = 0; i < len; i++) {
                double t = i / (double) SR, env = Math.min(1, t / 0.3) * Math.min(1, (len - i) / (0.3 * SR)), v = 0;
                for (double f : chords[c]) v += Math.sin(2 * Math.PI * f * t) + 0.3 * Math.sin(2 * Math.PI * 2.003 * f * t);
                x[s + i] += (float) (0.15 * env * v);
            }
        }
        return x;
    }

    static void padSlowAttack() {
        double[] at = {0.2, 1.4, 2.6};
        List<Onset> o = run(pad(), new Params());
        boolean ok = true;
        for (double t : at) {
            int n = 0;
            for (Onset q : o) if (q.time() >= t - 0.05 && q.time() < t + 1.15) n++;
            ok &= n <= 1;
        }
        check("pad, 300 ms attack: at most one onset per chord", ok && o.size() <= 3, o);
    }

    /** 16th hi-hats at 120 BPM with ghost notes at -16 dB: every hit found, accents stronger than ghosts. */
    static double[] hatTimes() {
        double[] at = new double[32];
        for (int h = 0; h < at.length; h++) at[h] = 0.5 + h * 0.125;
        return at;
    }

    static float[] hats() {
        Random r = new Random(3);
        int n = 32;
        double[] at = hatTimes();
        float[] x = new float[SR * 5];
        for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * 0.001);
        for (int h = 0; h < n; h++) {
            double amp = h % 4 == 0 ? 0.5 : h % 2 == 0 ? 0.25 : 0.08;
            int s = (int) Math.round(at[h] * SR);
            double prev = 0;
            for (int i = 0; i < SR / 20; i++) { // differentiated noise ~ high-passed, 12 ms decay
                double w = r.nextGaussian(), hp = w - prev;
                prev = w;
                x[s + i] += (float) (amp * Math.min(1, i / (0.0005 * SR)) * Math.exp(-i / (0.012 * SR)) * hp * 0.5);
            }
        }
        return x;
    }

    static void hatsWithGhosts() {
        int n = 32;
        double[] at = hatTimes();
        List<Onset> o = run(hats(), new Params());
        matches("hi-hat 16ths with ghosts", o, at, 0.003);
        boolean louder = o.size() == n;
        for (int h = 0; louder && h + 1 < n; h += 4) louder = o.get(h).strength() > o.get(h + 1).strength();
        check("hi-hat accents stronger than ghosts", louder, null);
    }

    static void sustained() {
        float[] x = new float[SR * 3];
        int s = SR / 2, e = SR * 5 / 2;
        for (int i = s; i < e; i++) {
            double env = Math.min(1, (i - s) / (0.005 * SR)) * Math.min(1, (e - i) / (0.05 * SR));
            x[i] = (float) (0.5 * env * (Math.sin(2 * Math.PI * 440 * i / SR) + 0.3 * Math.sin(2 * Math.PI * 1320 * i / SR)));
        }
        List<Onset> o = run(x, new Params());
        boolean ok = !o.isEmpty() && o.size() <= 1 && Math.abs(o.get(0).time() - 0.5) < 0.006;
        check("sustained tone: one onset at 0.5 s, none in the sustain", ok, o);
    }

    static final double[] HAT_AT = {0.6, 0.85, 1.1, 1.35, 1.6, 1.85, 2.1, 2.35};

    /**
     * Hats 18 dB under a loud steady chord: the whole-band envelope barely moves, only the band above 3 kHz jumps. Found on
     * the corpus benchmark (drums over pads and vocals); the whole-band envelope ratio alone missed them all.
     */
    static void hatsOverPad() {
        Random r = new Random(5);
        float[] x = new float[SR * 3];
        for (int i = 0; i < x.length; i++) {
            double t = i / (double) SR;
            x[i] = (float) (0.4 * Math.min(1, t / 0.3) * (Math.sin(2 * Math.PI * 220 * t) + Math.sin(2 * Math.PI * 277.18 * t) + Math.sin(2 * Math.PI * 329.63 * t)));
        }
        for (double at : HAT_AT) {
            int s = (int) (at * SR);
            double prev = 0;
            for (int i = 0; i < SR / 20; i++) {
                double w = r.nextGaussian(), v = w - prev; // differenced noise: a bright hat
                prev = w;
                x[s + i] += (float) (0.12 * Math.exp(-i / (0.015 * SR)) * v);
            }
        }
        // the chord's own fade-in at 0 is a real onset; only the hats are checked
        matches("hats 18 dB under a loud pad: all found", run(x, new Params()).stream().filter(o -> o.time() > 0.3).toList(), HAT_AT, 0.003);
    }

    /**
     * A loud chord whose air (bright noise 20+ dB under it) jumps up in steps and stays: band-only jumps that are no hits.
     * The per-band check took them for hats under a pad (pads on the corpus gave 15..30 onsets/s); only the fade-in counts.
     */
    static void padAirSteps() {
        Random r = new Random(13);
        float[] x = new float[SR * 3];
        double prev = 0;
        for (int i = 0; i < x.length; i++) {
            double t = i / (double) SR, w = r.nextGaussian(), air = w - prev;
            prev = w;
            double step = Math.pow(10, (Math.min(5, (int) (t / 0.45)) * 8 - 56) / 20.0); // +8 dB every 450 ms
            x[i] = (float) (0.4 * Math.min(1, t / 0.3) * (Math.sin(2 * Math.PI * 220 * t) + Math.sin(2 * Math.PI * 277.18 * t) + Math.sin(2 * Math.PI * 329.63 * t)) + step * air);
        }
        List<Onset> o = run(x, new Params()).stream().filter(q -> q.time() > 0.3).toList();
        check("pad air rising in steps: no onsets after the fade-in", o.isEmpty(), o);
    }

    static final double[] FLAM_AT = {0.5, 0.52, 1.0, 1.022, 1.5, 1.525, 2.0, 2.03};

    /** Snare flams, grace note 8 dB softer 20..30 ms before the main hit: both found (15 ms ones often merge into one). */
    static void flams() {
        Random r = new Random(9);
        float[] x = new float[SR * 3];
        for (int k = 0; k < FLAM_AT.length; k++) {
            int s = (int) (FLAM_AT[k] * SR);
            double g = k % 2 == 0 ? 0.4 : 1.0;
            for (int i = 0; i < SR / 5 && s + i < x.length; i++) {
                double t = i / (double) SR;
                x[s + i] += (float) (g * 0.5 * (Math.exp(-t / 0.04) * r.nextGaussian() * 0.6 + Math.exp(-t / 0.06) * Math.sin(2 * Math.PI * 190 * t)));
            }
        }
        matches("snare flams 20..30 ms: both hits found", run(x, new Params()), FLAM_AT, 0.003);
    }

    static void retrig() {
        float[] x = new float[SR * 2];
        double[] pair = {0.5, 0.52, 1.2, 1.225}; // 20 / 25 ms apart
        for (double t : pair) { int i = (int) Math.round(t * SR); x[i] = 0.8f; x[i + 1] = -0.4f; }
        Params p = new Params();
        p.retrigMs = 30;
        matches("retrig 30 ms", run(x, p), new double[] {0.5, 1.2}, 0.002);
        p.retrigMs = 5;
        matches("retrig 5 ms", run(x, p), pair, 0.002);
    }

    /** Reduce keeps the strongest R/500 (k = clamp(ceil((1 - R/500) n), 1, n), keep >= the k-th smallest), hand-computed. */
    static void reduceMath() {
        double[] s = new double[100];
        for (int i = 0; i < 100; i++) s[i] = (i * 37) % 100 + 1; // 1..100, shuffled
        int[][] want = {{500, 100}, {250, 51}, {52, 11}, {1, 1}, {499, 100}, {496, 100}, {494, 99}};
        for (int[] w : want) check("Reduce " + w[0] + " of 100 keeps " + w[1], count(Detector.reduce(s, w[0])) == w[1], null);
        // 250 of 4: k = ceil(0.5 * 4) = 2, cut = 2nd smallest = 3, so 3, 9, 9 stay and 1 goes
        boolean[] k = Detector.reduce(new double[] {3, 9, 1, 9}, 250);
        check("Reduce 250 of {3, 9, 1, 9} keeps 3, 9, 9 in place", k[0] && k[1] && !k[2] && k[3], null);
        check("Reduce with one onset keeps it", count(Detector.reduce(new double[] {0.1}, 1)) == 1, null);
        check("Reduce ties are all kept", count(Detector.reduce(new double[] {5, 5, 5, 1}, 1)) == 3, null);
    }

    static int count(boolean[] b) {
        int n = 0;
        for (boolean v : b) n += v ? 1 : 0;
        return n;
    }

    /** Spectral: Reduce 1 keeps only the loudest hit of the drum loop, 250 about half, 500 all. */
    static void reduceSpectral() {
        Params p = new Params();
        check("Reduce default 500", p.reduce == 500, null);
        p.reduce = 1;
        List<Onset> o = run(drumLoop(SR), p);
        check("spectral Reduce 1: one onset, a loud hit", o.size() == 1 && nearAny(o.get(0).time(), new double[] {0.3, 1.2, 2.1}), o);
        p.reduce = 250;
        o = run(drumLoop(SR), p);
        check("spectral Reduce 250: 4 of 6", o.size() == 4, o);
    }

    static boolean nearAny(double t, double[] at) {
        for (double a : at) if (Math.abs(t - a) < 0.005) return true;
        return false;
    }

    /** Threshold is relative to the band-limited peak: the same loop 30 dB quieter gives the same onsets; Gain lowers the gate. */
    static void gateRelative() {
        for (int alg = 0; alg < 2; alg++) {
            Params p = new Params();
            p.algorithm = alg;
            float[] x = toneBursts(), q = x.clone();
            for (int i = 0; i < q.length; i++) q[i] *= 0.0316f;
            String a = alg == 0 ? "spectral" : "classic";
            matches(a + ": tone bursts at -30 dB, same onsets", run(q, p), DRUM_AT, 0.003);
            // loud bursts at 0 dB, quiet ones at -20 dB: -10 dB rel. peak keeps only the loud ones
            p.thresholdDb = -10; p.gainDb = 0;
            matches(a + ": threshold -10 dB rel. peak, loud bursts only", run(x, p), new double[] {0.3, 1.2, 2.1}, 0.003);
            p.gainDb = 20; // gate -30 dB rel. peak: all of them again
            matches(a + ": gain 20 dB lowers the gate to -30 dB", run(x, p), DRUM_AT, 0.003);
        }
    }

    /** 1 kHz bursts at DRUM_AT, 1 ms attack, alternately 0.8 and 0.08 (-20 dB), over -80 dB noise. */
    static float[] toneBursts() {
        Random r = new Random(5);
        float[] x = new float[SR * 3];
        for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * 1e-4);
        for (int h = 0; h < DRUM_AT.length; h++) {
            int s = (int) Math.round(DRUM_AT[h] * SR), len = SR / 5;
            for (int i = 0; i < len; i++) {
                double e = Math.min(1, i / (0.001 * SR)) * Math.min(1, (len - i) / (0.02 * SR)) * Math.exp(-i / (0.06 * SR));
                x[s + i] += (float) ((h % 2 == 0 ? 0.8 : 0.08) * e * Math.sin(2 * Math.PI * 1000 * i / SR));
            }
        }
        return x;
    }

    /** Offset moves every onset; ones moved before the start are dropped. */
    static void offset() {
        double[] at = {0.005, 0.5, 1.2};
        float[] x = new float[SR * 2];
        for (double t : at) { int i = (int) Math.round(t * SR); x[i] = 0.8f; x[i + 1] = -0.4f; }
        Params p = new Params();
        p.offsetMs = 3;
        matches("offset +3 ms", run(x, p), new double[] {0.008, 0.503, 1.203}, 0.002);
        p.offsetMs = -10;
        matches("offset -10 ms, the first onset dropped", run(x, p), new double[] {0.49, 1.19}, 0.002);
    }

    /** Classic: ratio, gate and hold, hand-computed. */
    static void classicMath() {
        check("ratio S=1 -> 10 dB", Math.abs(Classic.ratio(1) - Math.pow(10, 0.5)) < 1e-12, null);
        check("ratio S=10 -> 2 dB", Math.abs(Classic.ratio(10) - Math.pow(10, 0.1)) < 1e-12, null);
        check("ratio S=6.4 -> 5.2 dB (x1.8197)", Math.abs(Classic.ratio(6.4) - 1.8197008586) < 1e-9, null);
        check("ratio clamps S to 1..10", Classic.ratio(0) == Classic.ratio(1) && Classic.ratio(12) == Classic.ratio(10), null);
        check("gate = peak * 10^((Thr - Gain)/20): 0.5, -37, 3.6 -> 0.0046652", Math.abs(Classic.gate(0.5, -37, 3.6) - 0.5 * Math.pow(10, -2.03)) < 1e-12, null);
        check("gate -20 dB, gain 0, peak 1 -> 0.1", Math.abs(Classic.gate(1, -20, 0) - 0.1) < 1e-12, null);
        check("hold 30 ms @48k = 1440 samples, 0.01 ms -> 0", Classic.hold(30, 48000) == 1440 && Classic.hold(0.01, 48000) == 0, null);
    }

    /**
     * Classic trigger on hand-made rectified buffers: a step from 0 to 1 at sample 100 fires at 100 (fast = 1 - e^(-1/48)
     * = 0.0206 > gate 0.0093, fast/slow = 0.0206/0.00297 = 6.9 > 1.82); a second step during the hold is ignored, one after
     * it fires again only if the fast envelope rises by the ratio over where it stands (slow is re-seeded to fast).
     */
    static void classicTrigger() {
        Params p = new Params();
        p.retrigMs = 30;
        double[] b = new double[2000];
        for (int i = 100; i < b.length; i++) b[i] = 1;
        List<double[]> t = Classic.trigger(b, 48000, p);
        check("step at 100 -> trigger at 100, strength = fast env 0.0206", t.size() == 1 && t.get(0)[0] == 100
                && Math.abs(t.get(0)[1] - (1 - Math.exp(-1 / 48.0))) < 1e-12, null);
        b = new double[8000];
        for (int i = 100; i < 200; i++) b[i] = 0.5;  // burst 1
        for (int i = 1000; i < 1100; i++) b[i] = 0.5; // 900 samples later: inside the 1440-sample hold
        for (int i = 5000; i < 6800; i++) b[i] = 1;   // after the hold, from near silence: fires; steady after it: nothing new
        t = Classic.trigger(b, 48000, p);
        check("bursts 100/1000/5000, hold 1440 -> triggers at 100 and 5000", t.size() == 2 && t.get(0)[0] == 100 && t.get(1)[0] == 5000, null);
        p.thresholdDb = 0; p.gainDb = 0; // gate = peak: fast never exceeds it
        check("gate at the peak -> no trigger", Classic.trigger(b, 48000, p).isEmpty(), null);
    }

    /** Classic golden output on the drum loop (fixed seed): sample positions are part of the spec, so they must not drift. */
    static void classicGolden() {
        Params p = new Params();
        p.algorithm = 1;
        List<Onset> o = run(drumLoop(SR), p);
        StringBuilder b = new StringBuilder();
        for (Onset q : o) b.append(Math.round(q.time() * SR)).append(' ');
        check("classic golden drums @48k: " + b, b.toString().equals(GOLDEN), null);
    }

    static final String GOLDEN = "14173 38380 57484 79202 86148 100569 122414 ";

    /**
     * Classic on the shared signals: clicks fire on the click sample (reported one sample early, as in the original); the
     * drum loop at five rates (88.2/96k analysed at 48k, 22.05k at 44.1k) finds every hit within 25 ms (the brickwall's
     * pre-ringing spans +-1024 samples and can fire that early on a quiet hit) with at most two extra triggers in decays.
     */
    static void classicSignals() {
        Params p = new Params();
        p.algorithm = 1;
        matches("classic clicks", run(clickSignal(), p), CLICK_AT, 0.001);
        for (int sr : new int[] {44100, 48000, 88200, 96000, 22050}) {
            List<Onset> o = run(drumLoop(sr), sr, p);
            int found = 0;
            for (double t : DRUM_AT) for (Onset q : o) if (Math.abs(q.time() - t) <= 0.025) { found++; break; }
            check("classic drums @" + sr + ": " + found + "/6 found, " + (o.size() - found) + " extra", found == 6 && o.size() <= 8, o);
        }
        // the resampler: a 1 kHz sine 22.05k -> 44.1k and 96k -> 48k stays a sine of the same amplitude and phase
        for (int[] r : new int[][] {{22050, 44100}, {96000, 48000}}) {
            float[] x = new float[r[0]];
            for (int i = 0; i < x.length; i++) x[i] = (float) (0.5 * Math.sin(2 * Math.PI * 1000 * i / r[0]));
            float[] y = Classic.resample(x, r[0], r[1]);
            double err = 0;
            for (int j = 100; j < y.length - 100; j++) err = Math.max(err, Math.abs(y[j] - 0.5 * Math.sin(2 * Math.PI * 1000 * j / r[1])));
            check(String.format("resample %d -> %d: %d samples, max error %.1e", r[0], r[1], y.length, err), y.length == r[1] && err < 1e-3, null);
        }
    }

    /**
     * Strength ranks hits by level: 12 noise bursts with levels 0..-33 dB in 3 dB steps, shuffled. Rank correlation of
     * strength with level must be at least 0.95 in both algorithms.
     */
    static void velocityRanking() {
        for (int v = 0; v < 4; v++) {
            int alg = v & 1;
            boolean mixed = v >= 2; // attacks alternate 0.5 / 12 ms: the level, not the attack speed, is the accent
            // Classic matches within 20 ms: its brickwall band-pass pre-rings, so a loud sharp hit can fire ~15 ms early
            Params p = new Params();
            p.algorithm = alg;
            p.thresholdDb = -50;
            int[] order = {5, 0, 9, 3, 11, 7, 1, 10, 4, 8, 2, 6};
            Random r = new Random(11);
            float[] x = new float[SR * 7];
            double[] at = new double[order.length], lvl = new double[order.length];
            for (int h = 0; h < order.length; h++) {
                at[h] = 0.4 + h * 0.5;
                lvl[h] = -3.0 * order[h];
                double amp = 0.8 * Math.pow(10, lvl[h] / 20);
                int s = (int) Math.round(at[h] * SR);
                for (int i = 0; i < SR / 5; i++) {
                    double att = mixed ? (h % 2 == 0 ? 0.0005 : 0.012) : 0.002;
                    double e = Math.min(1, i / (att * SR)) * Math.min(1, (SR / 5 - i) / (0.02 * SR)) * Math.exp(-i / (0.05 * SR));
                    x[s + i] += (float) (amp * e * (0.6 * r.nextGaussian() + Math.sin(2 * Math.PI * (300 + 40 * h) * i / SR)));
                }
            }
            List<Onset> o = run(x, p);
            double rho = Double.NaN;
            double[] st = new double[at.length];
            int found = 0;
            for (int h = 0; h < at.length; h++) for (Onset q : o) if (Math.abs(q.time() - at[h]) < (alg == 1 ? 0.02 : 0.01)) { st[h] = q.strength(); found++; break; }
            if (found == at.length) rho = spearman(lvl, st); // extra triggers (Classic, in decays) don't matter here
            check(String.format("%s strength vs level, 12 hits 0..-33 dB%s: rank corr %.3f", alg == 0 ? "spectral" : "classic",
                    mixed ? ", mixed attacks" : "", rho), rho >= 0.95, o);
        }
    }

    /** Not a check: hits found, false positives and timing error of both algorithms on the synthetic signals, default knobs. */
    static void compare() {
        System.out.println("compare (default knobs; hits found / expected, extra onsets, mean and max |error| over found hits):");
        for (int alg = 0; alg < 2; alg++) {
            Params p = new Params();
            p.algorithm = alg;
            int found = 0, want = 0, extra = 0;
            double sum = 0, worst = 0;
            Object[][] sigs = {{"clicks", clickSignal(), CLICK_AT, SR}, {"drums", drumLoop(SR), DRUM_AT, SR},
                    {"drums 44.1k", drumLoop(44100), DRUM_AT, 44100}, {"drums 88.2k", drumLoop(88200), DRUM_AT, 88200},
                    {"hats", hats(), hatTimes(), SR}, {"cuts", cutSignal(), new double[] {0.4, 0.9, 1.4, 1.9, 2.4}, SR},
                    {"legato", legato(), LEGATO_AT, SR}, {"pad", pad(), new double[] {0.2, 1.4, 2.6}, SR}};
            StringBuilder line = new StringBuilder();
            for (Object[] s : sigs) {
                double[] at = (double[]) s[2];
                if (s[0].equals("cuts")) { p.lowCut = 20; } else p.lowCut = 199;
                List<Onset> o = run((float[]) s[1], (int) s[3], p);
                int f = 0;
                double tol = s[0].equals("pad") ? 0.35 : 0.025;
                for (double t : at) {
                    double best = 1;
                    for (Onset q : o) best = Math.min(best, Math.abs(q.time() - t));
                    if (best <= tol) { f++; if (!s[0].equals("pad")) { sum += best; worst = Math.max(worst, best); } }
                }
                found += f; want += at.length; extra += Math.max(0, o.size() - f);
                line.append(String.format(" %s %d/%d+%d;", s[0], f, at.length, Math.max(0, o.size() - f)));
                if (s[0].equals("pad")) found -= f; // timing of a 300 ms swell isn't an error; count it apart
            }
            System.out.printf("  %-8s%s%n           total %d/%d hits (pad excluded), %d extra, timing mean %.2f ms, max %.2f ms%n", alg == 0 ? "Spectral" : "Classic",
                    line, found, want - 3, extra, sum / Math.max(1, found) * 1000, worst * 1000);
        }
    }

    static double spearman(double[] a, double[] b) {
        double[] ra = ranks(a), rb = ranks(b);
        double d = 0;
        int n = a.length;
        for (int i = 0; i < n; i++) d += (ra[i] - rb[i]) * (ra[i] - rb[i]);
        return 1 - 6 * d / (n * (double) (n * n - 1));
    }

    static double[] ranks(double[] v) {
        double[] r = new double[v.length];
        for (int i = 0; i < v.length; i++) for (double w : v) r[i] += w < v[i] ? 1 : w == v[i] ? 0.5 : 0;
        return r;
    }

    static float[] cutSignal() {
        float[] x = new float[SR * 3];
        double[] low = {0.4, 1.4, 2.4}, high = {0.9, 1.9};
        for (double t : low) { // 60 Hz bursts with a soft 5 ms attack
            int s = (int) (t * SR);
            for (int i = 0; i < SR / 4; i++) {
                double env = Math.min(1, i / (0.005 * SR)) * Math.min(1, (SR / 4 - i) / (0.02 * SR)) * Math.exp(-i / (0.1 * SR));
                x[s + i] += (float) (0.7 * env * Math.sin(2 * Math.PI * 60 * i / SR));
            }
        }
        for (double t : high) { // 8 kHz bursts
            int s = (int) (t * SR);
            for (int i = 0; i < SR / 20; i++) x[s + i] += (float) (0.5 * Math.min(1, i / (0.001 * SR)) * Math.exp(-i / (0.01 * SR)) * Math.sin(2 * Math.PI * 8000 * i / SR));
        }
        return x;
    }

    static void cuts() {
        float[] x = cutSignal();
        double[] low = {0.4, 1.4, 2.4}, high = {0.9, 1.9};
        Params p = new Params();
        // the threshold is relative to the loudest band-passed peak: with the lows cut, the 8 kHz bursts (0.5) set it, and
        // what's left of the 60 Hz bursts' 5 ms ramp corners sits about 35 dB below them, so -30 rather than -37
        p.thresholdDb = -30;
        p.lowCut = 20; p.highCut = 20000;
        matches("cuts open", run(x, p), new double[] {0.4, 0.9, 1.4, 1.9, 2.4}, 0.006);
        p.lowCut = 1000;
        matches("low cut 1 kHz", run(x, p), high, 0.003);
        p.lowCut = 20; p.highCut = 1000;
        matches("high cut 1 kHz", run(x, p), low, 0.006);
    }

    static void timing() {
        Random r = new Random(7);
        int n = SR * 180;
        float[][] st = {new float[n], new float[n]};
        for (int i = 0; i < n; i++) { st[0][i] = (float) (r.nextGaussian() * 0.01); st[1][i] = st[0][i]; }
        for (int s = 0; s + SR < n; s += SR / 4) for (int i = 0; i < 4000; i++) {
            float v = (float) (0.6 * Math.exp(-i / 800.0) * r.nextGaussian());
            st[0][s + i] += v; st[1][s + i] += v;
        }
        Params p = new Params();
        for (int k = 0; k < 3; k++) Detector.detect(st, SR, p); // warm up the JIT
        long t0 = System.nanoTime();
        List<Onset> o = Detector.detect(st, SR, p);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        int bursts = (n - SR) / (SR / 4); // the one at 0 s has no frame before it
        System.out.println("timing: 3 min stereo 48 kHz noise + " + bursts + " bursts -> " + o.size() + " onsets in " + ms + " ms");
        for (int k = 1, j = 0; k < bursts; k++) { // report misses
            while (j < o.size() && o.get(j).time() < k * 0.25 - 0.003) j++;
            if (j >= o.size() || Math.abs(o.get(j).time() - k * 0.25) > 0.003) System.out.println("  missed burst at " + k * 0.25 + " s");
        }
        check("timing < 600 ms, no misses or extras", ms < 600 && o.size() >= bursts - 1 && o.size() <= bursts, null);
    }

    /** 24-bit stereo WAV (written by javax.sound) through PcmFile, the same audio as FLAC through ffmpeg (skipped without ffmpeg). */
    static void decoder() {
        try {
            int n = SR * 2;
            double[] at = {0.5, 1.25};
            byte[] pcm = new byte[n * 6];
            for (double t : at) for (int c = 0; c < 2; c++) {
                int i = (int) Math.round(t * SR), v = (int) (0.8 * 8388607);
                pcm[i * 6 + c * 3] = (byte) v; pcm[i * 6 + c * 3 + 1] = (byte) (v >> 8); pcm[i * 6 + c * 3 + 2] = (byte) (v >> 16);
            }
            java.io.File dir = java.nio.file.Files.createTempDirectory("trans").toFile();
            java.io.File wav = new java.io.File(dir, "t.wav");
            javax.sound.sampled.AudioFormat fmt = new javax.sound.sampled.AudioFormat(SR, 24, 2, true, false);
            javax.sound.sampled.AudioSystem.write(new javax.sound.sampled.AudioInputStream(new java.io.ByteArrayInputStream(pcm), fmt, n),
                    javax.sound.sampled.AudioFileFormat.Type.WAVE, wav);
            io.github.fatyzzz.transients.core.AudioDecoder.Audio a = io.github.fatyzzz.transients.core.AudioDecoder.decode(wav, true);
            check("decode wav 24-bit stereo (" + a.mono().length + " frames @ " + a.sampleRate() + ")", a.mono().length == n && a.sampleRate() == SR, null);
            matches("onsets from wav", Detector.detect(a.channels(), a.sampleRate(), new Params()), at, 0.002);
            String ff = io.github.fatyzzz.transients.core.AudioDecoder.ffmpeg;
            if (!new java.io.File(ff).canExecute()) { System.out.println("skip ffmpeg (not at " + ff + ")"); return; }
            java.io.File flac = new java.io.File(dir, "t.flac");
            new ProcessBuilder(ff, "-v", "error", "-y", "-i", wav.getPath(), flac.getPath()).inheritIO().start().waitFor();
            long t0 = System.nanoTime();
            a = io.github.fatyzzz.transients.core.AudioDecoder.decode(flac, false);
            System.out.println("  ffmpeg decode " + (System.nanoTime() - t0) / 1_000_000 + " ms");
            matches("onsets from flac via ffmpeg", Detector.detect(a.channels(), a.sampleRate(), new Params()), at, 0.002);
        } catch (Exception e) {
            check("decoder: " + e, false, null);
        }
    }

    /** M1/M3: a 32-bit float stereo WAV with NaN and Inf samples streams in finite; two threads share one decode. */
    static void decoderFloatNaN() {
        try {
            int n = SR * 2;
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(n * 8).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n; i++) {
                float v = i == SR / 2 ? 0.8f : i == SR ? Float.NaN : i == SR + 7 ? Float.POSITIVE_INFINITY : 0;
                b.putFloat(v).putFloat(i == SR / 2 ? -0.8f : v); // L = -R at the click
            }
            java.io.File wav = java.io.File.createTempFile("trans", ".wav");
            wav.deleteOnExit();
            javax.sound.sampled.AudioFormat fmt = new javax.sound.sampled.AudioFormat(javax.sound.sampled.AudioFormat.Encoding.PCM_FLOAT, SR, 32, 2, 8, SR, false);
            javax.sound.sampled.AudioSystem.write(new javax.sound.sampled.AudioInputStream(new java.io.ByteArrayInputStream(b.array()), fmt, n),
                    javax.sound.sampled.AudioFileFormat.Type.WAVE, wav);
            var dec = new java.util.concurrent.ConcurrentLinkedQueue<Object>();
            Thread[] t = new Thread[2];
            for (int k = 0; k < 2; k++) (t[k] = new Thread(() -> {
                try { dec.add(io.github.fatyzzz.transients.core.AudioDecoder.decode(wav, false)); } catch (Exception e) { dec.add(e); }
            })).start();
            for (Thread th : t) th.join();
            Object[] got = dec.toArray();
            boolean finite = got[0] instanceof io.github.fatyzzz.transients.core.AudioDecoder.Audio a0 && a0.mono().length == n;
            if (finite) for (float v : ((io.github.fatyzzz.transients.core.AudioDecoder.Audio) got[0]).mono()) finite &= Float.isFinite(v);
            check("float wav with NaN/Inf decodes finite, " + n + " frames", finite, null);
            if (finite) {
                var a0 = (io.github.fatyzzz.transients.core.AudioDecoder.Audio) got[0];
                matches("onsets from L = -R float wav", Detector.detect(a0.channels(), a0.sampleRate(), new Params()), new double[] {0.5}, 0.002);
            }
            check("concurrent decodes of one file both succeed", got.length == 2 && got[1] instanceof io.github.fatyzzz.transients.core.AudioDecoder.Audio, null);
        } catch (Exception e) {
            check("decoder float: " + e, false, null);
        }
    }

    /** Bitwig's decoder path: interleaved frames in odd-sized chunks, NaN/Inf zeroed, mono mix, unknown length grows. */
    static void fromFrames() {
        try {
            int n = 10007, ch = 3;
            float[] src = new float[n * ch];
            src[(SR / 10) * ch] = 0.9f; src[(SR / 10) * ch + 1] = 0.9f; src[(SR / 10) * ch + 2] = 0.9f;
            src[5000 * ch + 1] = Float.NaN; src[6000 * ch + 2] = Float.NEGATIVE_INFINITY;
            for (long len : new long[] {n, -1}) {
                int[] pos = {0};
                var a = io.github.fatyzzz.transients.core.AudioDecoder.fromFrames((buf, max) -> {
                    int k = Math.min(Math.min(max, 777), n - pos[0]); // short reads like readAsManyInterleavedFloatFramesAsPossible
                    System.arraycopy(src, pos[0] * ch, buf, 0, k * ch);
                    pos[0] += k;
                    return k;
                }, ch, 44100, len);
                boolean ok = a.mono().length == n && a.sampleRate() == 44100 && Math.abs(a.mono()[SR / 10] - 0.9f) < 1e-6;
                for (float v : a.mono()) ok &= Float.isFinite(v);
                check("fromFrames 3 ch, length " + (len < 0 ? "unknown" : "known") + ": " + a.mono().length + " finite frames, click kept", ok, null);
            }
        } catch (Exception e) {
            check("fromFrames: " + e, false, null);
        }
    }

    /** A bogus header length must not allocate the whole cap (run.sh uses -Xmx256m); a negative read is an error, not the end. */
    static void fromFramesEdges() {
        try {
            int[] left = {10};
            var a = io.github.fatyzzz.transients.core.AudioDecoder.fromFrames((buf, max) -> {
                int k = Math.min(max, left[0]);
                left[0] -= k;
                return k;
            }, 2, SR, Integer.MAX_VALUE);
            check("fromFrames, header says MAX_VALUE frames, 10 read: " + a.mono().length + " frames", a.mono().length == 10, null);
        } catch (Throwable e) {
            check("fromFrames, header says MAX_VALUE frames: " + e, false, null);
        }
        boolean threw = false;
        try {
            int[] reads = {0};
            io.github.fatyzzz.transients.core.AudioDecoder.fromFrames((buf, max) -> reads[0]++ == 0 ? 10 : -1, 2, SR, 100);
        } catch (java.io.IOException e) {
            threw = true;
        } catch (Throwable e) {
            // wrong kind of failure
        }
        check("fromFrames, read returns 10 then -1: IOException", threw, null);
    }

    /** decode(f, keep, Source): a null or throwing Source falls back to javax; a Source's result is cached. */
    static void sources() {
        try {
            int n = 4800;
            java.io.File dir = java.nio.file.Files.createTempDirectory("trans").toFile();
            java.io.File[] wav = new java.io.File[3];
            for (int k = 0; k < 3; k++) {
                wav[k] = new java.io.File(dir, "s" + k + ".wav");
                javax.sound.sampled.AudioSystem.write(new javax.sound.sampled.AudioInputStream(new java.io.ByteArrayInputStream(new byte[n * 2]),
                        new javax.sound.sampled.AudioFormat(SR, 16, 1, true, false), n), javax.sound.sampled.AudioFileFormat.Type.WAVE, wav[k]);
            }
            var a = io.github.fatyzzz.transients.core.AudioDecoder.decode(wav[0], false, f -> null);
            check("Source returns null: WAV reader fallback, " + a.mono().length + " frames", a.mono().length == n, null);
            a = io.github.fatyzzz.transients.core.AudioDecoder.decode(wav[1], false, f -> { throw new java.io.IOException("boom"); });
            check("Source throws: WAV reader fallback, " + a.mono().length + " frames", a.mono().length == n, null);
            var mine = new io.github.fatyzzz.transients.core.AudioDecoder.Audio(new float[7], 1000);
            int[] calls = {0};
            io.github.fatyzzz.transients.core.AudioDecoder.Source src = f -> { calls[0]++; return mine; };
            var first = io.github.fatyzzz.transients.core.AudioDecoder.decode(wav[2], true, src);
            var again = io.github.fatyzzz.transients.core.AudioDecoder.decode(wav[2], true, src);
            check("Source result used and cached (" + calls[0] + " call)", first == mine && again == mine && calls[0] == 1, null);
        } catch (Exception e) {
            check("sources: " + e, false, null);
        }
    }

    /**
     * MP3/AAC start: Bitwig converts these with "ffmpeg -i src -f wav playback.wav" and analyses that file
     *, so our ffmpeg decode must start at the same sample. Skipped without ffmpeg.
     */
    static void priming() {
        String ff = io.github.fatyzzz.transients.core.AudioDecoder.ffmpeg;
        if (!new java.io.File(ff).canExecute()) { System.out.println("skip priming (no ffmpeg at " + ff + ")"); return; }
        try {
            java.io.File dir = java.nio.file.Files.createTempDirectory("trans").toFile(), wav = new java.io.File(dir, "click.wav");
            ffmpeg(ff, "-f", "lavfi", "-i", "aevalsrc='if(between(t,1,1.0005)+between(t,2,2.0005),0.9,0)':s=44100:d=3", "-ac", "2", wav.getPath());
            for (String[] enc : new String[][] {{"mp3", "libmp3lame"}, {"m4a", "aac"}}) {
                java.io.File f = new java.io.File(dir, "click." + enc[0]), pb = new java.io.File(dir, enc[0] + "-playback.wav");
                ffmpeg(ff, "-i", wav.getPath(), "-c:a", enc[1], "-b:a", "192k", f.getPath());
                ffmpeg(ff, "-i", f.getPath(), "-f", "wav", pb.getPath()); // Bitwig's own command (anN, 6.1.7)
                var bw = io.github.fatyzzz.transients.core.AudioDecoder.decode(pb, false); // 16-bit wav via javax
                var ours = io.github.fatyzzz.transients.core.AudioDecoder.decode(f, false); // via ffmpeg at 48 kHz
                double tb = first(bw), to = first(ours);
                check(String.format("%s start matches Bitwig's playback.wav: %.3f vs %.3f ms", enc[0], to * 1000, tb * 1000),
                        Math.abs(to - tb) < 0.0001 && Math.abs(tb - 1) < 0.001, null);
            }
        } catch (Exception e) {
            check("priming: " + e, false, null);
        }
    }

    static void ffmpeg(String ff, String... args) throws Exception {
        String[] cmd = new String[args.length + 4];
        cmd[0] = ff; cmd[1] = "-v"; cmd[2] = "error"; cmd[3] = "-y";
        System.arraycopy(args, 0, cmd, 4, args.length);
        if (new ProcessBuilder(cmd).inheritIO().start().waitFor() != 0) throw new java.io.IOException("ffmpeg " + String.join(" ", args));
    }

    /** Seconds to the first sample above 0.3. */
    static double first(io.github.fatyzzz.transients.core.AudioDecoder.Audio a) {
        float[] m = a.mono();
        for (int i = 0; i < m.length; i++) if (Math.abs(m[i]) > 0.3) return i / (double) a.sampleRate();
        return -1;
    }

    static List<Onset> run(float[] x, Params p) {
        return run(x, SR, p);
    }

    static List<Onset> run(float[] x, int sr, Params p) {
        return Detector.detect(new float[][] {x}, sr, p);
    }

    static void matches(String name, List<Onset> got, double[] want, double tol) {
        boolean ok = got.size() == want.length;
        double worst = 0;
        for (int i = 0; ok && i < want.length; i++) {
            double d = Math.abs(got.get(i).time() - want[i]);
            worst = Math.max(worst, d);
            ok = d <= tol;
        }
        check(name + String.format(" (worst %.2f ms)", worst * 1000), ok, got);
    }

    static void check(String name, boolean ok, List<Onset> got) {
        StringBuilder b = new StringBuilder();
        if (got != null) for (Onset o : got) b.append(String.format(" %.4f/%.2f", o.time(), o.strength()));
        System.out.println((ok ? "ok   " : "FAIL ") + name + (got == null ? "" : " ->" + b));
        if (!ok) fails++;
    }

    /** PcmFile against javax.sound's own decoding of files javax.sound wrote: WAV 16/24/float32 and AIFF 16, stereo. Null when all match. */
    static String pcmVsJavax() {
        java.util.Random r = new java.util.Random(7);
        var le = java.nio.ByteOrder.LITTLE_ENDIAN;
        try {
            for (String c : new String[] {"WAVE 16", "WAVE 24", "WAVE 32f", "AIFF 16"}) {
                int bits = Integer.parseInt(c.replaceAll("\\D", "")), ch = 2, n = 3000, bps = bits / 8;
                boolean fl = c.endsWith("f"), aiff = c.startsWith("AIFF");
                byte[] b = new byte[n * ch * bps];
                r.nextBytes(b);
                if (fl) for (int i = 0; i < n * ch; i++) java.nio.ByteBuffer.wrap(b).order(le).putFloat(4 * i, (float) r.nextGaussian());
                var fmt = new javax.sound.sampled.AudioFormat(fl ? javax.sound.sampled.AudioFormat.Encoding.PCM_FLOAT
                        : javax.sound.sampled.AudioFormat.Encoding.PCM_SIGNED, 44100, bits, ch, bps * ch, 44100, aiff);
                java.io.File f = java.io.File.createTempFile("pcmfile", aiff ? ".aif" : ".wav");
                f.deleteOnExit();
                javax.sound.sampled.AudioSystem.write(new javax.sound.sampled.AudioInputStream(new java.io.ByteArrayInputStream(b), fmt, n),
                        aiff ? javax.sound.sampled.AudioFileFormat.Type.AIFF : javax.sound.sampled.AudioFileFormat.Type.WAVE, f);
                float[] want = new float[n * ch], got = new float[n * ch];
                var asFloat = new javax.sound.sampled.AudioFormat(javax.sound.sampled.AudioFormat.Encoding.PCM_FLOAT, 44100, 32, ch, 4 * ch, 44100, false);
                try (var s = javax.sound.sampled.AudioSystem.getAudioInputStream(asFloat, javax.sound.sampled.AudioSystem.getAudioInputStream(f))) {
                    java.nio.ByteBuffer.wrap(s.readAllBytes()).order(le).asFloatBuffer().get(want);
                }
                try (PcmFile p = PcmFile.open(f)) {
                    int k = p.read(got, n + 1);
                    if (p.channels() != ch || p.sampleRate() != 44100 || p.frames() != n || k != n || p.read(got, 1) != 0) return c + ": header/length";
                    for (int i = 0; i < n * ch; i++) if (Math.abs(got[i] - want[i]) > 1e-6) return c + ": sample " + i + " " + got[i] + " vs " + want[i];
                }
            }
            return null;
        } catch (Exception e) {
            return e.toString();
        }
    }
}
