package io.github.fatyzzz.tempo.core;

/**
 * Coarse tempo from the audio itself, independent of the transient list: a multi-band spectral-flux novelty curve
 * (log magnitude, half-wave rectified, each band whitened by a decaying peak follower) at 100 frames/s, and its
 * circular autocorrelation summed over the beat's multiples up to 32 beats plus the half beat. The file is treated as a
 * loop (circular), and the long multiples let a 4/8/16-bar repetition vote for the beat that divides it, which keeps
 * soft pads and synth lines off 4:3 / 5:4 subdivision peaks. Corpus (tune half): the coarse tempo is within 2 % of the
 * label (or its octave) on 92 % of the files, against 70 % for the onset-coherence scan.
 */
final class Tempogram {
    private Tempogram() {}

    static final int FPS = 100, WIN = 2048;
    static final double[] EDGES = {30, 150, 400, 1000, 2500, 6000, 16000};
    /** (multiple of the beat period, weight). */
    static final double[][] HARM = {{1, 1}, {2, .7}, {4, .6}, {8, .5}, {16, .4}, {32, .3}, {.5, .3}};

    /** Novelty curve of mono audio at FPS frames per second (empty when shorter than a frame). */
    static float[] novelty(float[] x, int sr) {
        double hop = sr / (double) FPS;
        int frames = (int) ((x.length + WIN / 2.0) / hop);
        if (frames < 2) return new float[0];
        double[] win = new double[WIN];
        for (int i = 0; i < WIN; i++) win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / WIN);
        int bins = WIN / 2 + 1, nb = EDGES.length - 1;
        int[] band = new int[bins];
        for (int k = 0; k < bins; k++) {
            double f = k * (double) sr / WIN;
            band[k] = -1;
            for (int b = 0; b < nb; b++) if (f >= EDGES[b] && f < EDGES[b + 1]) band[k] = b;
        }
        Fft fft = new Fft(WIN);
        double[] re = new double[WIN], im = new double[WIN], prev = new double[bins], cur = new double[bins], peak = new double[nb];
        double[] env = new double[frames];
        java.util.Arrays.fill(peak, 1e-6);
        for (int fr = 0; fr < frames; fr++) {
            int start = (int) (fr * hop) - WIN / 2;
            for (int i = 0; i < WIN; i++) {
                int j = start + i;
                re[i] = j >= 0 && j < x.length ? x[j] * win[i] : 0;
                im[i] = 0;
            }
            fft.transform(re, im);
            double[] flux = new double[nb];
            for (int k = 0; k < bins; k++) {
                if (band[k] < 0) continue; // outside the bands: never read, skipping it saves a third of the logs
                cur[k] = Math.log(1 + 100 * Math.sqrt(re[k] * re[k] + im[k] * im[k]));
                if (fr > 0 && cur[k] > prev[k]) flux[band[k]] += cur[k] - prev[k];
            }
            double e = 0;
            for (int b = 0; b < nb; b++) {
                peak[b] = Math.max(flux[b], Math.max(peak[b] * 0.997, 1e-6));
                e += flux[b] / peak[b];
            }
            env[fr] = e;
            double[] t = prev; prev = cur; cur = t;
        }
        // minus the local mean over 0.4 s, half-wave rectified
        int k = Math.min(FPS * 4 / 10, frames - 1) | 1, h = k / 2;
        double[] pre = new double[frames + 1];
        for (int i = 0; i < frames; i++) pre[i + 1] = pre[i] + env[i];
        float[] out = new float[frames];
        for (int i = 0; i < frames; i++) {
            double m = (pre[Math.min(frames, i + h + 1)] - pre[Math.max(0, i - h)]) / k;
            out[i] = (float) Math.max(0, env[i] - m);
        }
        return out;
    }

    /** Circular autocorrelation of env (mean removed), normalized to 1 at lag 0. */
    static double[] circularAcf(float[] env) {
        int n = env.length, m = Integer.highestOneBit(Math.max(1, 2 * n - 1)) << 1;
        double mean = 0;
        for (float v : env) mean += v;
        mean /= Math.max(1, n);
        double[] re = new double[m], im = new double[m];
        for (int i = 0; i < n; i++) re[i] = env[i] - mean;
        Fft fft = new Fft(m);
        fft.transform(re, im);
        for (int i = 0; i < m; i++) { re[i] = re[i] * re[i] + im[i] * im[i]; im[i] = 0; }
        fft.transform(re, im); // power spectrum is real and even: forward = inverse up to scale
        double[] a = new double[n];
        for (int i = 0; i < n; i++) a[i] = re[i] + (i > 0 ? re[n - i] : 0);
        double z = a[0] > 1e-12 ? a[0] : 1;
        for (int i = 0; i < n; i++) a[i] /= z;
        return a;
    }

    /** The coarse tempo in [lo, hi] (0.1 BPM grid, octave prior as in Tempo), -1 when the curve is too short or flat. */
    static double best(float[] env, double lo, double hi, double priorBpm, double priorOct) {
        return best(env == null ? null : new float[][] {env}, lo, hi, priorBpm, priorOct);
    }

    /** Same over the curves of several excerpts: their autocorrelations (cut to the shortest) are averaged. */
    static double best(float[][] envs, double lo, double hi, double priorBpm, double priorOct) {
        if (envs == null || envs.length == 0) return -1;
        int len = Integer.MAX_VALUE;
        for (float[] e : envs) len = Math.min(len, e == null ? 0 : e.length);
        if (len < FPS / 2) return -1;
        double[] a = new double[len];
        for (float[] e : envs) {
            double[] c = circularAcf(e.length == len ? e : java.util.Arrays.copyOf(e, len));
            for (int i = 0; i < len; i++) a[i] += c[i] / envs.length;
        }
        if (a[0] <= 0) return -1;
        // scanned a little past the range: a peak just outside (2x 90.5 = 181) must not win as the range's edge
        double from = lo * 0.97;
        int n = (int) Math.round((hi * 1.03 - from) / 0.1) + 1;
        double[] sc = new double[n];
        for (int i = 0; i < n; i++) {
            double b = from + i * 0.1, oct = Math.log(b / priorBpm) / Math.log(2);
            sc[i] = score(a, b) * Math.exp(-oct * oct / (2 * priorOct * priorOct));
        }
        double best = -1, bestS = -Double.MAX_VALUE;
        for (int i = 1; i < n - 1; i++) {
            double b = from + i * 0.1;
            if (b >= lo && b <= hi && sc[i] >= sc[i - 1] && sc[i] >= sc[i + 1] && sc[i] > bestS) { bestS = sc[i]; best = b; }
        }
        return best;
    }

    static double score(double[] a, double bpm) {
        double lag = 60.0 * FPS / bpm, s = 0;
        for (double[] h : HARM) s += h[1] * at(a, lag * h[0]);
        return s;
    }

    static double at(double[] a, double lag) {
        int n = a.length;
        double l = lag % n;
        int i = (int) l;
        double f = l - i;
        return (1 - f) * a[i] + f * a[(i + 1) % n];
    }

    /** Iterative radix-2 complex FFT (size a power of two). */
    static final class Fft {
        final int n;
        final int[] rev;
        final double[] cos, sin;

        Fft(int n) {
            this.n = n;
            rev = new int[n];
            int bits = Integer.numberOfTrailingZeros(n);
            for (int i = 0; i < n; i++) rev[i] = bits == 0 ? 0 : Integer.reverse(i) >>> (32 - bits);
            cos = new double[n / 2];
            sin = new double[n / 2];
            for (int i = 0; i < n / 2; i++) { cos[i] = Math.cos(2 * Math.PI * i / n); sin[i] = -Math.sin(2 * Math.PI * i / n); }
        }

        void transform(double[] re, double[] im) {
            for (int i = 0; i < n; i++) {
                int j = rev[i];
                if (j > i) { double t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
            }
            for (int size = 2; size <= n; size <<= 1) {
                int half = size >> 1, step = n / size;
                for (int s = 0; s < n; s += size) {
                    for (int k = 0, t = 0; k < half; k++, t += step) {
                        int a = s + k, b = a + half;
                        double wr = cos[t], wi = sin[t];
                        double xr = re[b] * wr - im[b] * wi, xi = re[b] * wi + im[b] * wr;
                        re[b] = re[a] - xr; im[b] = im[a] - xi;
                        re[a] += xr; im[a] += xi;
                    }
                }
            }
        }
    }
}
