package io.github.fatyzzz.slice.core;

/**
 * Low-frequency view of one audio file (mono, source seconds): the signal low-passed at 150 Hz (2nd-order Butterworth,
 * run forward and backward, so zero phase and no time shift). Used to place cuts where the kick body / sub crosses
 * zero and to size fades from its period. No Bitwig types.
 */
public final class Lf {
    public static final double CUTOFF_HZ = 150;

    final float[] mono, lf;
    final int sr;

    public Lf(float[] mono, int sr) {
        this.mono = mono;
        this.sr = sr;
        this.lf = lowpass(mono, sr, CUTOFF_HZ);
    }

    static float[] lowpass(float[] x, int sr, double fc) {
        double w = 2 * Math.PI * fc / sr, c = Math.cos(w), al = Math.sin(w) / Math.sqrt(2), a0 = 1 + al;
        double b0 = (1 - c) / 2 / a0, b1 = (1 - c) / a0, a1 = -2 * c / a0, a2 = (1 - al) / a0;
        float[] y = new float[x.length];
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        for (int i = 0; i < x.length; i++) {
            double v = b0 * x[i] + b1 * x1 + b0 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x[i]; y2 = y1; y1 = v;
            y[i] = (float) v;
        }
        x1 = x2 = y1 = y2 = 0;
        for (int i = x.length - 1; i >= 0; i--) {
            double in = y[i], v = b0 * in + b1 * x1 + b0 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = in; y2 = y1; y1 = v;
            y[i] = (float) v;
        }
        return y;
    }

    int idx(double sec) {
        return (int) Math.max(0, Math.min(lf.length - 1, Math.round(sec * sr)));
    }

    /** The LF value at sec. */
    public double at(double sec) {
        return lf[idx(sec)];
    }

    /**
     * True when the 30 ms before sec carry real low end: LF level above -54 dBFS and at least a fifth of the full
     * band. Hats, snares without body and silence say false, so their fades stay short.
     */
    public boolean hasLow(double sec) {
        int i1 = idx(sec), i0 = Math.max(0, i1 - (int) (0.03 * sr));
        double l = 0, f = 0;
        for (int i = i0; i <= i1; i++) { l += lf[i] * lf[i]; f += mono[i] * mono[i]; }
        int n = i1 - i0 + 1;
        double lr = Math.sqrt(l / n), fr = Math.sqrt(f / n);
        return lr > 0.002 && lr > 0.2 * fr;
    }

    /**
     * True when sec starts a hit: the full band's 5 ms after it is at least `rise` times louder (RMS) than the 5 ms
     * before. A slice cut inside a held note or a sustained bass says false: it has no attack to keep.
     */
    public boolean attack(double sec, double rise) {
        int i = idx(sec), w = Math.max(1, sr / 200);
        double b = 0, a = 0;
        for (int j = Math.max(0, i - w); j < i; j++) b += mono[j] * mono[j];
        for (int j = i; j < Math.min(mono.length, i + w); j++) a += mono[j] * mono[j];
        return a > rise * rise * b;
    }

    /** True when the full-band sample at sec is within 10% of the peak of the 2 ms from there: a hard start won't click. */
    public boolean nearZero(double sec) {
        int i = idx(sec), i1 = Math.min(mono.length - 1, i + sr / 500);
        double m = 0;
        for (int j = i; j <= i1; j++) m = Math.max(m, Math.abs(mono[j]));
        return Math.abs(mono[i]) <= 0.1 * m;
    }

    /**
     * The longest ramp from sec, up to max seconds, that leaves the 1 ms attack's level: the peak of the full band
     * after the ramp is still at least 97% of the peak of the whole 1 ms.
     */
    public double ramp(double sec, double max) {
        int i = idx(sec), i1 = Math.min(mono.length - 1, i + sr / 1000), r = (int) (max * sr);
        double m = 0;
        for (int j = i; j <= i1; j++) m = Math.max(m, Math.abs(mono[j]));
        double tail = 0; // peak of [i + k, i1] for the largest k checked so far, growing as k falls
        for (int j = i1; j > i + r; j--) tail = Math.max(tail, Math.abs(mono[j]));
        for (int k = r; k > 0; k--) {
            tail = Math.max(tail, Math.abs(mono[Math.min(i1, i + k)]));
            if (tail >= 0.97 * m) return k / (double) sr;
        }
        return 0;
    }

    /** Period of the dominant LF around sec, from the zero-crossing spacing over the 60 ms before it; NaN if unclear. */
    public double period(double sec) {
        int i1 = idx(sec + 0.005), i0 = Math.max(1, idx(sec - 0.06));
        int first = -1, last = -1, n = 0;
        for (int i = i0; i <= i1; i++) {
            if ((lf[i - 1] < 0) != (lf[i] < 0)) {
                if (first < 0) first = i;
                last = i;
                n++;
            }
        }
        if (n < 3) return Double.NaN;
        double p = 2.0 * (last - first) / (n - 1) / sr;
        return p >= 1 / 400.0 && p <= 1 / 20.0 ? p : Double.NaN;
    }

    /** Peak |LF| within half a period p around sec. */
    public double peak(double sec, double p) {
        int i0 = idx(sec - p / 2), i1 = idx(sec + p / 2);
        double m = 0;
        for (int i = i0; i <= i1; i++) m = Math.max(m, Math.abs(lf[i]));
        return m;
    }

    /**
     * The last LF zero crossing at or before sec, no further back than maxBack (seconds, source time): of the two
     * samples around the sign change, the one nearer zero. NaN when there is none in reach. Never after sec.
     */
    public double zeroBefore(double sec, double maxBack) {
        int i = idx(sec), lo = Math.max(1, idx(sec - maxBack));
        for (int j = i; j >= lo; j--) {
            if ((lf[j - 1] < 0) != (lf[j] < 0) || lf[j - 1] == 0) {
                int k = refine(Math.abs(lf[j - 1]) <= Math.abs(lf[j]) ? j - 1 : j, i);
                if (k >= 0) return k / (double) sr; // else a filter artefact (pre-ring of the next hit): keep looking
            }
        }
        return Double.NaN;
    }

    /**
     * The full-band zero crossing nearest to LF crossing j, within 0.5 ms and not after max; -1 without one (then the
     * LF crossing isn't a real one, e.g. the zero-phase filter ringing ahead of a hit).
     */
    private int refine(int j, int max) {
        int r = Math.max(1, sr / 2000);
        for (int d = 0; d <= r; d++) {
            for (int k : new int[] {j - d, j + d}) {
                if (k < 1 || k > max) continue;
                if ((mono[k - 1] < 0) != (mono[k] < 0) || mono[k] == 0) return Math.abs(mono[k - 1]) < Math.abs(mono[k]) ? k - 1 : k;
            }
        }
        return -1;
    }
}
