package io.github.fatyzzz.tempo.core;

/**
 * Where the sound is in a decoded file: digital silence at both ends and the first..last audible sample.
 * shortcut: replace with fatyzzz-trim API once it lands (it returns the sound range and raw length); keep this class the only place that measures it.
 */
public final class SoundRange {
    private SoundRange() {}

    /** -90 dBFS: anything quieter is digital silence (encoder padding, zero fill), never music. */
    static final double DIGITAL = Math.pow(10, -90 / 20.0);
    /** Audible: a 5 ms window peaking at least -60 dB below the file's peak. */
    static final double AUDIBLE = Math.pow(10, -60 / 20.0);

    /** Zero fill (codec padding, a loop cut long): exact zeros or under 24-bit resolution. */
    static final double ZERO = 0x1p-24;

    /**
     * frames: raw length; lead/tail: digital silence at the start/end; zeros: zero fill at the end; first/last: audible
     * span [first, last). All in samples.
     */
    public record Range(int frames, int lead, int tail, int zeros, int first, int last) {}

    public static Range of(float[] x, int sr) {
        int n = x.length, lead = 0, tail = 0;
        while (lead < n && Math.abs(x[lead]) <= DIGITAL) lead++;
        while (tail < n - lead && Math.abs(x[n - 1 - tail]) <= DIGITAL) tail++;
        int zeros = 0;
        while (zeros < tail && Math.abs(x[n - 1 - zeros]) <= ZERO) zeros++;
        double peak = 0;
        for (float v : x) peak = Math.max(peak, Math.abs(v));
        int w = Math.max(1, sr / 200), first = n, last = 0;
        double gate = Math.max(DIGITAL, peak * AUDIBLE);
        for (int i = 0; i < n; i += w) {
            double m = 0;
            for (int j = i; j < Math.min(n, i + w); j++) m = Math.max(m, Math.abs(x[j]));
            if (m < gate) continue;
            if (first == n) first = i;
            last = Math.min(n, i + w);
        }
        if (first == n) first = last = 0;
        return new Range(n, lead, tail, zeros, first, last);
    }
}
