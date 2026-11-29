package io.github.fatyzzz.transients.core;

import java.util.ArrayList;
import java.util.List;

/**
 * The "Classic" algorithm: the two-envelope trigger of MK Slicer (based on EUGEN27771's Drums to MIDI) in the variant of
 * Mr. Frenkie's REAPER Transient Detector, reimplemented from its published behaviour.
 * Chain: channel mean, analysis rate clamp(sr, 44100, 48000), zero-phase brickwall FFT band-pass (overlap-save), full-wave
 * rectifier, fast (1/10 ms) and slow (7/15 ms) one-pole envelopes, trigger on the first sample where fast > gate and
 * fast/slow > ratio, dead time with slow = fast, Reduce. No backtrack: positions are where the trigger fired, minus one
 * sample, as in the original.
 */
public final class Classic {
    private Classic() {}

    static final int N = 16384, HOP = 14336, MARGIN = 1024;
    private static final double EPS = 1e-12;

    /** Required fast/slow ratio: 10 dB at Sensitivity 1 down to 2 dB at 10. */
    public static double ratio(double sensitivity) {
        double s = Detector.clamp((sensitivity - 1) / 9, 0, 1);
        return Math.pow(10, (2 + 8 * (1 - s)) / 20);
    }

    /** Gate on the fast envelope: Threshold dB relative to the band-limited peak, lowered by Gain dB. */
    public static double gate(double peak, double thresholdDb, double gainDb) {
        return peak * Math.pow(10, thresholdDb / 20) / Math.pow(10, gainDb / 20);
    }

    /** Dead time after a trigger, samples. */
    public static int hold(double retrigMs, double sr) {
        return (int) Math.floor(Math.max(0, retrigMs) / 1000 * sr);
    }

    static List<Detector.Onset> detect(float[][] ch, int sampleRate, Detector.Params p) {
        int n0 = ch[0].length;
        float[] mono = new float[n0];
        for (float[] c : ch) for (int i = 0; i < n0; i++) mono[i] += Detector.fin(c[i]) / ch.length;
        int sr = Math.max(44100, Math.min(48000, sampleRate));
        float[] x = resample(mono, sampleRate, sr);
        double[] buf = bandpass(x, sr, p.lowCut, p.highCut);
        for (int i = 0; i < buf.length; i++) buf[i] = Math.abs(buf[i]);

        List<double[]> pts = trigger(buf, sr, p);
        double[] st = new double[pts.size()];
        for (int i = 0; i < st.length; i++) st[i] = pts.get(i)[1];
        boolean[] keep = Detector.reduce(st, p.reduce);
        double len = buf.length / (double) sr, max = 0;
        // Reduce ranks by the fast envelope at the trigger, as the original. The strength Bitwig gets is the band-limited
        // peak over the 30 ms after the trigger (MK Slicer uses 15 ms; the brickwall filter pre-rings, so a loud sharp hit
        // can fire up to ~15 ms early and a 15 ms window would miss its peak). The fast envelope at the trigger sits just
        // above the gate on every hit, so it doesn't rank hits by level at all.
        double[] vel = new double[st.length];
        for (int i = 0; i < st.length; i++) if (keep[i]) max = Math.max(max, vel[i] = Detector.peakAfter(buf, (int) pts.get(i)[0], sr, 30));
        List<Detector.Onset> out = new ArrayList<>();
        for (int i = 0; i < st.length; i++) {
            double t = (pts.get(i)[0] - 1) / sr;
            if (keep[i] && t > 0 && t < len) out.add(new Detector.Onset(t, Detector.strength(vel[i], max)));
        }
        return out;
    }

    /** Trigger on a rectified band signal; {sample index, fast envelope at the trigger} in time order, before Reduce. */
    public static List<double[]> trigger(double[] buf, double sr, Detector.Params p) {
        List<double[]> pts = new ArrayList<>();
        double peak = 0;
        for (double v : buf) peak = Math.max(peak, v);
        if (buf.length == 0 || !(peak > 0)) return pts;
        double gate = gate(peak, p.thresholdDb, p.gainDb), ratio = ratio(p.sensitivity);
        int hold = hold(p.retrigMs, sr);
        double aF = coef(sr, 0.001), rF = coef(sr, 0.010), aS = coef(sr, 0.007), rS = coef(sr, 0.015);
        double fast = buf[0], slow = buf[0];
        long cnt = hold + 1L;
        if (fast > gate && fast / Math.max(slow, EPS) > ratio) cnt = 0; // ratio > 1, so never: kept as in the original
        for (int i = 1; i < buf.length; i++) {
            double x = buf[i];
            fast = x + (fast < x ? aF : rF) * (fast - x);
            slow = x + (slow < x ? aS : rS) * (slow - x);
            if (cnt <= hold) { cnt++; slow = fast; continue; }
            if (fast > gate && fast / Math.max(slow, EPS) > ratio) { pts.add(new double[] {i, fast}); cnt = 0; }
        }
        return pts;
    }

    private static double coef(double sr, double t) {
        return Math.exp(-1 / (sr * t));
    }

    /**
     * Brickwall band-pass, zero phase: bins kLo..kHi of 16384-point FFTs pass at unity, the rest are zeroed; overlap-save
     * with 1024-sample margins each side, hop 14336.
     */
    static double[] bandpass(float[] x, double sr, double low, double high) {
        int n = x.length, half = N / 2;
        double binW = sr / N, hiF = high > 0 && high <= sr / 2 ? high : sr / 2;
        int kLo = (int) Detector.clamp(Math.floor(low / binW), 0, half), kHi = (int) Detector.clamp(Math.ceil(hiF / binW), 0, half);
        if (kLo > kHi) { int t = kLo; kLo = kHi; kHi = t; }
        double[] out = new double[n], re = new double[N], im = new double[N];
        Detector.Fft fft = new Detector.Fft(N);
        for (int start = 0; start < n; start += HOP) {
            for (int j = 0; j < N; j++) {
                int i = start - MARGIN + j;
                re[j] = i >= 0 && i < n ? x[i] : 0;
                im[j] = 0;
            }
            fft.transform(re, im);
            for (int k = 0; k <= half; k++) {
                if (k >= kLo && k <= kHi) continue;
                re[k] = im[k] = 0;
                re[(N - k) & (N - 1)] = im[(N - k) & (N - 1)] = 0;
            }
            for (int j = 0; j < N; j++) im[j] = -im[j]; // inverse FFT by conjugation
            fft.transform(re, im);
            for (int j = 0; j < HOP && start + j < n; j++) out[start + j] = re[MARGIN + j] / N;
        }
        return out;
    }

    /** Windowed-sinc (Hann, 32 zero crossings) sample-rate conversion; low-passes below the lower Nyquist. */
    public static float[] resample(float[] x, int from, int to) {
        if (from == to) return x;
        double ratio = (double) to / from, fc = 0.5 * Math.min(1, ratio) * 0.97; // cycles per input sample
        int w = (int) Math.ceil(16 / Math.min(1, ratio));
        float[] y = new float[(int) Math.floor(x.length * ratio)];
        for (int j = 0; j < y.length; j++) {
            double t0 = j / ratio, s = 0, ws = 0;
            for (int i = (int) Math.ceil(t0 - w), e = (int) Math.floor(t0 + w); i <= e; i++) {
                double d = i - t0, a = 2 * fc * d;
                double h = (a == 0 ? 1 : Math.sin(Math.PI * a) / (Math.PI * a)) * (0.5 + 0.5 * Math.cos(Math.PI * d / w));
                ws += h;
                if (i >= 0 && i < x.length) s += h * x[i];
            }
            y[j] = (float) (s / ws);
        }
        return y;
    }
}
