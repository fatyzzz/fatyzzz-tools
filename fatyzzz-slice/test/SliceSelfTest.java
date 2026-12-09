import io.github.fatyzzz.slice.core.PcmFile;
import io.github.fatyzzz.slice.core.Declick;
import io.github.fatyzzz.slice.core.Declick.Opts;
import io.github.fatyzzz.slice.core.Declick.Part;
import io.github.fatyzzz.slice.core.Declick.Pt;
import io.github.fatyzzz.slice.core.Declick.Win;
import io.github.fatyzzz.slice.core.Lf;
import io.github.fatyzzz.slice.core.Stems;
import io.github.fatyzzz.slice.core.Stretch;
import io.github.fatyzzz.slice.core.Tail;
import java.util.List;
import java.util.Locale;
import java.util.Arrays;
import java.util.Random;
import java.util.function.DoubleUnaryOperator;

/**
 * Checks for the slice declick with synthetic loops, rendered the way Slice mode plays them (slot k plays source
 * s[k] + (t - t[k]) at normal speed, silence after the slice's audio with tail None). Compares the old fixed 2 ms
 * linear dip with the new plan at every join: max sample step and max kink (second difference; a pure 50 Hz tone
 * has about 4e-5 per unit amplitude, a corner or cut is orders above). Prints the numbers and SLICE_OK.
 */
public final class SliceSelfTest {
    static final int SR = 48000;
    static final double OLD_HALF = 0.002;

    public static void main(String[] args) {
        units();

        float[] kick = kickLoop();
        Lf lf = new Lf(kick, SR);
        double[] on = {0, 0.25, 0.737, 1.261, 1.75};
        double len = 2.5;

        // LF analysis on the kick tail: ~20 ms period, low end found, crossing never after the asked time
        check(Math.abs(lf.period(0.74) - 1 / 47.0) < 0.002, "47 Hz period " + lf.period(0.74));
        check(lf.hasLow(0.74), "kick tail has low end");
        double z = lf.zeroBefore(0.7437, 0.02);
        check(z <= 0.7437 && 0.7437 - z < 0.0101, "zero crossing before " + z);

        double[] moved = new double[on.length];
        for (int j = 0; j < on.length; j++) moved[j] = j == 0 ? 0 : on[j] + (j % 2 == 1 ? -0.01 : 0.01);
        compare("kick moved +-10 ms", kick, lf, moved, on, len);
        compare("kick slowed 0.8x", kick, lf, scale(on, 1 / 0.8), on, len / 0.8);
        compare("kick sped 1.25x", kick, lf, scale(on, 1 / 1.25), on, len / 1.25);

        // unmoved loop: nothing to do (the old dip thumped here)
        check(Declick.windows(on, on, len, lf, Opts.auto(0.02, 1, true)).isEmpty(), "continuous: no windows");
        List<Part> same = Declick.parts(on, on, len, lf, Opts.auto(0.02, 1, true));
        for (Part p : same) check(p.fadeIn() == 0 && p.fadeOut() == 0, "continuous parts: no fades " + p);

        // hats only: no low end, so every fade is the 2 ms minimum and there's no pre-roll
        float[] hats = hatLoop();
        Lf hl = new Lf(hats, SR);
        double[] hon = new double[16], hmv = new double[16];
        for (int j = 0; j < 16; j++) { hon[j] = j * 0.125; hmv[j] = j == 0 ? 0 : hon[j] + (j % 2 == 1 ? -0.01 : 0.01); }
        for (double[] tt : new double[][] {hmv, scale(hon, 1 / 0.8), scale(hon, 1 / 1.25)}) {
            List<Win> w = Declick.windows(tt, hon, tt[15] + 0.2, hl, Opts.auto(0.02, 1, true));
            check(!w.isEmpty(), "hats: windows");
            for (Win x : w) check(x.fadeOut() <= 0.003 + 1e-9 && x.fadeIn() <= 0.003 + 1e-9, "hats crisp " + x);
            List<Part> ps = Declick.parts(tt, hon, tt[15] + 0.2, hl, Opts.auto(0.02, 1, true));
            for (int j = 0; j < ps.size(); j++) {
                Part p = ps.get(j);
                check(p.fadeIn() <= 0.003 + 1e-9 && p.fadeOut() <= 0.003 + 1e-9, "hat part fades " + p);
                check(Math.abs(p.start() - tt[j]) < 1e-12, "hat parts: no pre-roll " + p);
            }
        }
        System.out.println("hats: all fades <= 3 ms, no pre-roll");

        // attacks start at full gain: every fade-in is at most 0.3 ms
        for (Win v : Declick.windows(scale(on, 1 / 0.8), on, len / 0.8, lf, Opts.auto(0.02, 1, true)))
            check(v.fadeIn() <= 0.0003 + 1e-9, "attack fade-in <= 0.3 ms " + v);
        // Grain/Ping-pong fill: full gain up to a short fade at the switch (no decay, no long dip before the next hit)
        float[] tone = new float[SR];
        for (int i = 0; i < SR; i++) tone[i] = (float) (0.5 * Math.sin(2 * Math.PI * 47 * i / SR));
        Lf tl = new Lf(tone, SR);
        double[] ts = {0, 0.4}, tt2 = {0, 0.5};
        List<Win> dw = Declick.windows(tt2, ts, 0.8, tl, Opts.auto(0.02, 1, false));
        check(dw.size() == 1 && dw.get(0).a1() == 0.5 && dw.get(0).fadeOut() <= 0.005 + 1e-9 && dw.get(0).value(0.49) == 1, "fill: short fade at the switch " + dw);
        List<Win> dn = Declick.windows(tt2, ts, 0.8, tl, Opts.auto(0.02, 1, true));
        check(dn.get(0).a1() <= 0.4 && dn.get(0).fadeOut() > 0.015, "tail None: one LF period ending where the audio runs out " + dn);
        System.out.printf(Locale.ROOT, "fill fade at the switch %.1f ms, tail None fade %.1f ms%n", dw.get(0).fadeOut() * 1000, dn.get(0).fadeOut() * 1000);
        // a slice starting inside a held bass note has no attack: it fades in (a step there clicked on 31% of bass-loop joins)
        check(dn.get(0).fadeIn() >= 0.002, "held note start fades in " + dn);
        // a cut (1.25x) inside the bass: a 3/4-period fade ending at the switch (no 40 ms hole before the hit)
        List<Win> dc = Declick.windows(new double[] {0, 0.32}, ts, 0.8, tl, Opts.auto(0.02, 1, true));
        double per = 1 / 47.0;
        check(dc.size() == 1 && Math.abs(dc.get(0).a1() - 0.32) < 1e-9 && dc.get(0).fadeOut() <= 0.8 * per && dc.get(0).fadeOut() >= 0.6 * per, "cut: short hole " + dc);
        // Fixed 2 ms: at least a quarter period on a bass (2 ms stopped it with a click), the fixed length without low end
        List<Win> df = Declick.windows(new double[] {0, 0.32}, ts, 0.8, tl, new Opts(0.002, 0.002, 0.02, 1, true));
        check(Math.abs(df.get(0).fadeOut() - per / 4) < 0.002, "fixed on a bass: quarter period " + df);
        tails();
        stems();
        stretchNames();
        check(pcmVsJavax() == null, "PcmFile vs javax.sound: " + pcmVsJavax());
        pcmHandMade();
        System.out.println("SLICE_OK");
    }

    /** Stems.reason: separated/exported song parts are stems (Auto keeps them out of Slice), loops and one-shots aren't. */
    static void stems() {
        String cache = "/Users/u/Library/Application Support/BML/mods/audio-analysis-runtime/runtime/cache/stems/a665/htdemucs/Song/";
        for (String s : new String[] {"vocals", "drums", "bass", "other"})
            check(Stems.reason(cache + s + ".wav", -1, 0) != null, "separation cache: " + s);
        check(Stems.reason("/Users/u/separated/htdemucs/Song/drums.wav", 5, 0) != null, "Demucs CLI output folder");
        check(Stems.reason("/Users/u/Music/Song/Song - Drums.wav", 234, 3) != null, "stem name with siblings");
        check(Stems.reason("/Users/u/Music/Song/Song (Instrumental).wav", 234, 0) != null, "long stem name alone");
        check(Stems.reason("/Users/u/Music/Song/Song_vox.wav", 35, 2) != null, "35 s stem name with siblings");
        check(Stems.reason("/Users/u/Music/Song/Track 3.wav", 200, 2) != null, "long same-length siblings");
        check(Stems.reason("/Users/u/Music/Track 3.wav", 200, 0) == null, "a single full mix");
        check(Stems.reason("/Users/u/Music/Song/bass.wav", 40, 0) == null, "40 s, stem name, no siblings");
        // drum loops up to 16 bars stay with the Auto pick (Ping-pong), siblings or not
        check(Stems.reason("/V/Drum Loops/KSHMR Acoustic Drum Loop 09 - 100BPM.wav", 16 * 4 * 60 / 100.0, 12) == null, "named loop, 16 bars");
        check(Stems.reason("/V/breaks/TCP_2022-04_break_1.wav", 16 * 4 * 60 / 100.0, 20) == null, "break, 16 bars at 100");
        check(Stems.reason("/V/halftime/HT_70_beat_3.wav", 16 * 4 * 60 / 70.0, 20) == null, "16 bars at 70 BPM");
        check(Stems.reason("/V/kits/drums_128_full.wav", 8 * 4 * 60 / 128.0, 9) == null, "8-bar drums kit file");
        check(Stems.reason("/V/loops/tp_174_bass_loop_ghoop.wav", 90, 3) == null, "long bass loop named loop");
        check(Stems.reason("/V/shots/Kick 01.wav", 0.4, 30) == null, "one-shot");
        check(Stems.reason(null, 100, 3) == null, "no file");
        String kit = "/V/LONELINESS PACK 3/1. [LON] Construction Kits (4)/1. Song 150 BPM [F]/";
        check(Stems.reason(kit + "Stems/Screech.wav", 12.8, 0) != null, "8-bar part in a kit's Stems folder");
        check(Stems.reason(kit + "FULL.wav", 64, 0) != null, "the mix of a construction kit");
        check(Stems.reason("/V/Song/STEMS/Lead.wav", 25.6, 0) != null, "stems folder");
        check(Stems.reason("/V/Stems/a/b/c/Lead.wav", 25.6, 0) == null, "stems folder four levels up");
        check(Stems.reason("/V/Stemsy Pack/Lead.wav", 25.6, 0) == null, "folder word that only starts with stem");
        // headers and folders on disk
        try {
            java.nio.file.Path d = java.nio.file.Files.createTempDirectory("sliceselftest"); // not "stems-": that folder name makes every file in it a stem
            java.io.File song = d.resolve("song").toFile(), lone = d.resolve("lone").toFile(), sep = d.resolve("htdemucs").toFile();
            song.mkdir(); lone.mkdir(); sep.mkdir();
            int sr = 8000, n = 31 * sr;
            wav(new java.io.File(song, "Song_vocals.wav"), sr, n);
            wav(new java.io.File(song, "Song_drums.wav"), sr, n);
            wav(new java.io.File(lone, "Song_bass.wav"), sr, n);
            wav(new java.io.File(lone, "Other take.wav"), sr, n + 100);
            wav(new java.io.File(sep, "drums.wav"), sr, 2 * sr);
            check(Stems.reason(new java.io.File(song, "Song_vocals.wav")) != null, "two same-length named WAVs");
            check(Stems.reason(new java.io.File(lone, "Song_bass.wav")) == null, "31 s, a sibling 100 frames off");
            check(Stems.reason(new java.io.File(sep, "drums.wav")) != null, "short file in a Demucs folder");
            check(Stems.reason(new java.io.File(lone, "missing.wav")) == null, "missing file");
            System.out.println("stems: " + Stems.reason(new java.io.File(song, "Song_vocals.wav")));
            for (java.io.File dir : new java.io.File[] {song, lone, sep}) { for (java.io.File f : dir.listFiles()) f.delete(); dir.delete(); }
            d.toFile().delete();
        } catch (java.io.IOException e) {
            throw new AssertionError("stems temp files: " + e);
        }
    }

    /** A silent 8-bit mono WAV of n frames. */
    static void wav(java.io.File f, int sr, int n) throws java.io.IOException {
        javax.sound.sampled.AudioFormat fmt = new javax.sound.sampled.AudioFormat(sr, 8, 1, true, false);
        javax.sound.sampled.AudioInputStream in = new javax.sound.sampled.AudioInputStream(new java.io.ByteArrayInputStream(new byte[n]), fmt, n);
        javax.sound.sampled.AudioSystem.write(in, javax.sound.sampled.AudioFileFormat.Type.WAVE, f);
    }

    /** Old vs new on one arrangement of the kick loop; asserts the new plan is far cleaner. */
    static void compare(String name, float[] x, Lf lf, double[] t, double[] s, double end) {
        int n = t.length;
        double[][] none = render(x, t, s, end, v -> 1, true);
        double[][] old = render(x, t, s, end, v -> oldGain(t, s, v), true);
        List<Win> w = Declick.windows(t, s, end, lf, Opts.auto(0.02, 1, true));
        double[][] env = render(x, t, s, end, v -> Declick.gain(w, v), true);
        List<Win> w0 = Declick.windows(t, s, end, null, Opts.auto(0.02, 1, true));
        double[][] blind = render(x, t, s, end, v -> Declick.gain(w0, v), true);
        List<Part> ps = Declick.parts(t, s, end, lf, Opts.auto(0.02, 1, true));
        double[][] raw = renderParts(x, ps, end);
        if (System.getenv("SLICE_DEBUG") != null) System.out.println(name + " " + ps + "\n" + w);
        double[][] m = {metrics(none, t, s), metrics(old, t, s), metrics(env, t, s), metrics(blind, t, s), metrics(raw, t, s)};
        System.out.printf(Locale.ROOT, "%-19s step / kink / thump:  no fade %s | old 2 ms dip %s | envelope %s | envelope unanalysed %s | events %s%n",
                name, fmt(m[0]), fmt(m[1]), fmt(m[2]), fmt(m[3]), fmt(m[4]));
        check(m[2][1] < 0.05 * m[1][1] && m[2][2] < 0.35 * m[1][2], name + ": envelope not far below the old dip");
        check(m[2][0] <= m[1][0] * 1.01, name + ": envelope step above the old dip");
        check(m[4][1] < 0.3 * m[1][1] && m[4][2] < 0.5 * m[1][2], name + ": events not far below the old dip");
        check(m[4][0] <= m[1][0] * 1.01, name + ": events step above the old dip");
        check(m[3][1] < m[1][1] && m[3][2] < m[1][2], name + ": unanalysed envelope not better than the old dip");
        for (Win v : w) check(v.fadeOut() <= 0.02 + 1e-9 && v.fadeIn() <= 0.02 + 1e-9, "fades within max " + v);
        for (int j = 1; j < n; j++) check(ps.get(j).start() <= t[j] + 1e-12, "pre-roll never after the onset");
    }

    /**
     * Per join: max |step| and max |kink| (second difference) of the mix from 30 ms before the earlier of the switch
     * and the audio end up to the sample before the switch (the next slice starts at full gain, its attack is its
     * own), and the thump: the outgoing slice alone, high-passed at 120 Hz (4th order), from there to 30 ms after the switch, i.e. what ending that slice adds above a 47 Hz kick body (a hard
     * cut gives about 0.1, a clean tail about 0.003).
     */
    static double[] metrics(double[][] slots, double[] t, double[] s) {
        double[] y = new double[slots[0].length];
        for (double[] v : slots) for (int i = 0; i < y.length; i++) y[i] += v[i];
        double step = 0, kink = 0, thump = 0;
        for (int j = 1; j < t.length; j++) {
            double audioEnd = t[j - 1] + (s[j] - s[j - 1]);
            int i0 = (int) Math.round((Math.min(t[j], audioEnd) - 0.03) * SR), i1 = (int) Math.round(t[j] * SR);
            for (int i = Math.max(1, i0); i <= Math.min(y.length - 2, i1 - 2); i++) { // the outgoing side only: y[i1] is the next attack
                step = Math.max(step, Math.abs(y[i] - y[i - 1]));
                kink = Math.max(kink, Math.abs(y[i + 1] - 2 * y[i] + y[i - 1]));
            }
            double[] hp = highpass(highpass(slots[j - 1], 120), 120);
            for (int i = Math.max(0, i0); i < Math.min(y.length, i1 + (int) (0.03 * SR)); i++) thump = Math.max(thump, Math.abs(hp[i]));
        }
        return new double[] {step, kink, thump};
    }

    /** 2nd-order Butterworth high-pass, causal. */
    static double[] highpass(double[] x, double fc) {
        double w = 2 * Math.PI * fc / SR, c = Math.cos(w), al = Math.sin(w) / Math.sqrt(2), a0 = 1 + al;
        double b0 = (1 + c) / 2 / a0, b1 = -(1 + c) / a0, a1 = -2 * c / a0, a2 = (1 - al) / a0;
        double[] y = new double[x.length];
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        for (int i = 0; i < x.length; i++) {
            double v = b0 * x[i] + b1 * x1 + b0 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x[i]; y2 = y1; y1 = v;
            y[i] = v;
        }
        return y;
    }

    static String fmt(double[] v) {
        return String.format(Locale.ROOT, "%.4f / %.5f / %.4f", v[0], v[1], v[2]);
    }

    /** Each slot's output on its own (Slice mode: slot k plays s[k] + (t - t[k]), silence after its audio with tail None). */
    static double[][] render(float[] x, double[] t, double[] s, double end, DoubleUnaryOperator g, boolean tailNone) {
        int len = (int) Math.round(end * SR);
        double[][] y = new double[t.length][len];
        int k = 0;
        for (int i = 0; i < len; i++) {
            double tt = i / (double) SR;
            while (k + 1 < t.length && tt >= t[k + 1] - 1e-12) k++;
            double pos = s[k] + (tt - t[k]);
            if (tailNone && k + 1 < t.length && pos >= s[k + 1] - 1e-12) continue;
            y[k][i] = sample(x, pos) * g.applyAsDouble(tt);
        }
        return y;
    }

    /** Each RAW part's output, with Bitwig-style linear fades (the worst case for corners). */
    static double[][] renderParts(float[] x, List<Part> ps, double end) {
        int len = (int) Math.round(end * SR);
        double[][] y = new double[ps.size()][len];
        for (int k = 0; k < ps.size(); k++) {
            Part p = ps.get(k);
            for (int i = (int) Math.round(p.start() * SR); i < Math.round(p.end() * SR) && i < len; i++) {
                double tt = i / (double) SR, u = tt - p.start(), g = 1;
                if (p.fadeIn() > 0) g = Math.min(g, u / p.fadeIn());
                if (p.fadeOut() > 0) g = Math.min(g, (p.end() - tt) / p.fadeOut());
                y[k][i] = sample(x, p.src() + u) * Math.max(0, g);
            }
        }
        return y;
    }

    /** The previous version: a linear 2 ms V at every boundary, plus a 2 ms fade-out where a slice's audio runs out. */
    static double oldGain(double[] t, double[] s, double v) {
        double g = 1;
        for (int j = 1; j < t.length; j++) {
            g *= Math.min(1, Math.abs(v - t[j]) / OLD_HALF);
            double e = t[j - 1] + (s[j] - s[j - 1]);
            if (e < t[j] - OLD_HALF) g *= v <= e - OLD_HALF ? 1 : v < e ? (e - v) / OLD_HALF : v < t[j] ? 0 : 1;
        }
        return g;
    }

    static double sample(float[] x, double sec) {
        int i = (int) Math.round(sec * SR);
        return i >= 0 && i < x.length ? x[i] : 0;
    }

    static double[] scale(double[] a, double f) {
        double[] o = new double[a.length];
        for (int i = 0; i < a.length; i++) o[i] = Math.round(a[i] * f * SR) / (double) SR;
        return o;
    }

    /** 47 Hz kick body with a 300 ms decay and a 2 kHz click 1 ms after each hit, at 0.25, 0.737, 1.261, 1.75 s. */
    static float[] kickLoop() {
        float[] x = new float[(int) (2.5 * SR)];
        for (double h : new double[] {0.25, 0.737, 1.261, 1.75}) {
            for (int i = (int) Math.round(h * SR); i < x.length; i++) {
                double u = i / (double) SR - h;
                double v = 0.8 * Math.exp(-u / 0.3) * Math.sin(2 * Math.PI * 47 * u);
                if (u >= 0.001 && u < 0.003) v += 0.3 * Math.sin(Math.PI * (u - 0.001) / 0.002) * Math.sin(2 * Math.PI * 2000 * u);
                x[i] += (float) v;
            }
        }
        return x;
    }

    /** High-passed noise bursts (30 ms decay) every 125 ms. */
    static float[] hatLoop() {
        Random r = new Random(1);
        float[] x = new float[(int) (2.5 * SR)];
        for (int k = 0; k < 16; k++) {
            int i0 = (int) Math.round(k * 0.125 * SR);
            double prev = 0;
            for (int i = i0; i < Math.min(x.length, i0 + SR / 5); i++) {
                double nz = r.nextGaussian() * 0.3;
                x[i] += (float) ((nz - prev) * Math.exp(-(i - i0) / (0.03 * SR)));
                prev = nz;
            }
        }
        return x;
    }

    /**
     * Auto tail for new audio: a dry kick None, loops with clear hits (hats, a 300 ms kick every 450 ms) Tail.DRUM_LOOP,
     * an 808 hit and slow 808 lines (one hit a second, alone or under a cymbal: the low end holds) Ping-pong, a pad and ringing cymbals Grain, silence unknown. The real pack check is TailPack.
     */
    static void tails() {
        float[] dry = new float[2 * SR], b808 = new float[4 * SR], pad = new float[4 * SR], cym = new float[4 * SR];
        Random r = new Random(2);
        for (int i = 0; i < dry.length; i++) { // 50 Hz kick, 40 ms decay, every 500 ms
            double u = (i % (SR / 2)) / (double) SR;
            dry[i] = (float) (0.9 * Math.exp(-u / 0.04) * Math.sin(2 * Math.PI * 50 * u));
        }
        for (int i = 0; i < b808.length; i++) { // 45 Hz 808, 1.2 s decay, every second
            double u = (i % SR) / (double) SR;
            b808[i] = (float) (0.9 * Math.exp(-u / 1.2) * Math.sin(2 * Math.PI * 45 * u));
        }
        double[] chord = {220, 277.2, 329.6}, chord2 = {246.9, 311.1, 370};
        for (int i = 0; i < pad.length; i++) { // two sustained chords with a soft attack, changing at 2 s
            double t = i / (double) SR, u = t % 2, v = 0;
            for (double f : t < 2 ? chord : chord2) v += Math.sin(2 * Math.PI * f * t);
            pad[i] = (float) (0.2 * Math.min(1, u / 0.05) * v);
        }
        double prev = 0;
        for (int i = 0; i < cym.length; i++) { // bright noise, 1.5 s decay, every second
            double u = (i % SR) / (double) SR, nz = r.nextGaussian() * 0.3;
            cym[i] = (float) ((nz - prev) * Math.exp(-u / 1.5));
            prev = nz;
        }
        float[] kicks = new float[3 * SR]; // the ringing kick (300 ms decay, 2 kHz click) every 450 ms
        for (int i = 0; i < kicks.length; i++) {
            double u = (i % (int) (0.45 * SR)) / (double) SR;
            kicks[i] = (float) (0.8 * Math.exp(-u / 0.3) * Math.sin(2 * Math.PI * 47 * u)
                    + (u >= 0.001 && u < 0.003 ? 0.3 * Math.sin(Math.PI * (u - 0.001) / 0.002) * Math.sin(2 * Math.PI * 2000 * u) : 0));
        }
        float[] drums = new float[4 * SR]; // 808 under a cymbal 6 dB down: the 808 line still holds the low end
        for (int i = 0; i < drums.length; i++) drums[i] = b808[i] + 0.5f * cym[i];
        Object[][] cases = {{"dry kick", dry, Tail.NONE}, {"hats", hatLoop(), Tail.DRUM_LOOP}, {"ringing kick loop", kicks, Tail.DRUM_LOOP},
                {"808 one-shot", Arrays.copyOf(b808, 2 * SR), Tail.PINGPONG}, {"808 loop", b808, Tail.PINGPONG}, {"pad", pad, Tail.GRAIN},
                {"cymbals", cym, Tail.GRAIN}, {"808 with cymbal", drums, Tail.PINGPONG}, {"sung shot", voice(0.5, 300, 300), Tail.GRAIN},
                {"sliding low voice", voice(1.5, 90, 150), Tail.GRAIN}, {"shaker loop", shakers(), Tail.DRUM_LOOP}};
        StringBuilder b = new StringBuilder("auto tail:");
        for (Object[] c : cases) {
            int got = Tail.pick(new Lf((float[]) c[1], SR));
            check(got == (int) c[2], "auto tail " + c[0] + ": " + got + " " + Tail.features(new Lf((float[]) c[1], SR)));
            Tail.Features f = Tail.features(new Lf((float[]) c[1], SR));
            int type = Stretch.type(f);
            check(type == STRETCH.get(c[0]), "stretch type " + c[0] + ": " + type + " " + f);
            check((type == Stretch.DRUM_LOOPS) == (got == Tail.DRUM_LOOP && !f.pitched()), "stretch drum loops are Tail's drum loops " + c[0]);
            b.append(' ').append(c[0]).append(' ').append(Tail.NAMES[got]).append('/').append(Stretch.TYPES[type]).append(',');
        }
        // a 1.5 s sung phrase: two syllables and a third cut off by the loop's end (Features.shortLoop)
        float[] phrase = new float[0];
        for (double[] s : new double[][] {{0.5, 220, 247}, {0.5, 294, 262}, {1.0, 220, 220}}) {
            float[] v = voice(s[0], s[1], s[2]);
            int keep = s[0] > 0.5 ? v.length / 2 : v.length, at = phrase.length;
            phrase = Arrays.copyOf(phrase, at + keep);
            System.arraycopy(v, 0, phrase, at, keep);
        }
        Tail.Features vf = Tail.features(new Lf(phrase, SR));
        check(vf.shortLoop() && Stretch.type(vf) == Stretch.MELODIC_LOOPS, "stretch type short vocal loop: " + vf);
        check(Tail.pick(new Lf(new float[SR], SR)) == Tail.UNKNOWN, "auto tail silence");
        check(Stretch.type(null) == Stretch.UNKNOWN, "stretch type of nothing");
        System.out.println(b.substring(0, b.length() - 1));
    }

    static final java.util.Map<Object, Integer> STRETCH = java.util.Map.ofEntries(java.util.Map.entry("dry kick", Stretch.ONESHOTS),
            java.util.Map.entry("hats", Stretch.DRUM_LOOPS), java.util.Map.entry("ringing kick loop", Stretch.MELODIC_LOOPS), // pure sine kicks read as played notes (Features.pitched)
            java.util.Map.entry("808 one-shot", Stretch.ONESHOTS), java.util.Map.entry("808 loop", Stretch.MELODIC_LOOPS),
            java.util.Map.entry("pad", Stretch.MELODIC_LOOPS), java.util.Map.entry("cymbals", Stretch.ONESHOTS), // two held chords: a short loop (Features.shortLoop); a wash: no loop
            java.util.Map.entry("808 with cymbal", Stretch.MELODIC_LOOPS), java.util.Map.entry("sung shot", Stretch.ONESHOTS),
            java.util.Map.entry("sliding low voice", Stretch.ONESHOTS), java.util.Map.entry("shaker loop", Stretch.DRUM_LOOPS));

    /** Stretch.byName: stems and long unnamed files are told before any decode, everything else by its audio. */
    static void stretchNames() {
        check(Stretch.byName("/M/Song/drums.wav", 200, "stem name with siblings") == Stretch.STEMS, "stem -> Stems");
        check(Stretch.byName("/M/Kit/Stems/Lead.wav", 12.8, "stems folder") == Stretch.STEMS, "short kit stem -> Stems");
        check(Stretch.byName("/M/Artist - Track.wav", 240, null) == Stretch.SONGS, "full mix -> Songs");
        check(Stretch.byName("/M/Acapella 128.wav", Stems.LOOP_MAX_S, null) == Stretch.SONGS, "long acapella -> Songs");
        check(Stretch.byName("/M/Bass Loop 174.wav", 90, null) == Stretch.UNKNOWN, "long file named loop: by audio");
        check(Stretch.byName("/M/break_1.wav", 40, null) == Stretch.UNKNOWN, "40 s break: by audio");
        check(Stretch.byName("/M/Kick.wav", 0.4, null) == Stretch.UNKNOWN, "one-shot: by audio");
        check(Stretch.byName(null, 300, null) == Stretch.UNKNOWN, "no file: by audio");
        check(io.github.fatyzzz.slice.core.FBeats.live("hooked fbeats pid=" + ProcessHandle.current().pid() + "\n")
                && !io.github.fatyzzz.slice.core.FBeats.live("hooked pid=" + ProcessHandle.current().pid())
                && !io.github.fatyzzz.slice.core.FBeats.live("hooked fbeats") && !io.github.fatyzzz.slice.core.FBeats.live("failed fbeats pid=1")
                && !io.github.fatyzzz.slice.core.FBeats.live("hooked fbeats pid=x"), "F-Beats status");
        check(io.github.fatyzzz.slice.core.FBeats.PROJECT_NOTICE.equals(io.github.fatyzzz.slice.core.FBeats.projectNotice(true, false, false))
                && io.github.fatyzzz.slice.core.FBeats.projectNotice(false, false, false) == null
                && io.github.fatyzzz.slice.core.FBeats.projectNotice(true, true, false) == null
                && io.github.fatyzzz.slice.core.FBeats.projectNotice(true, false, true) == null, "F-Beats project notice");
        check(Stretch.MODES[Stretch.DEFAULTS[Stretch.DRUM_LOOPS]].equals("F-Beats") && Stretch.MODES[Stretch.DEFAULTS[Stretch.ONESHOTS]].equals("RAW")
                && Stretch.MODES[Stretch.DEFAULTS[Stretch.SONGS]].equals("Elastique Pro") && Stretch.MODES[Stretch.DEFAULTS[Stretch.STEMS]].equals("Elastique Pro")
                && Stretch.MODES[Stretch.DEFAULTS[Stretch.MELODIC_LOOPS]].equals("Elastique Pro") && Stretch.DEFAULTS.length == Stretch.TYPES.length, "stretch defaults");
    }

    /** A sung note: 8 harmonics gliding from f0 to f1 Hz, 5 Hz vibrato, 60 ms attack, 150 ms release (no hit). */
    static float[] voice(double sec, double f0, double f1) {
        int n = (int) (sec * SR);
        float[] x = new float[n];
        double ph = 0;
        for (int i = 0; i < n; i++) {
            double t = i / (double) SR, f = f0 * Math.pow(f1 / f0, t / sec) * (1 + 0.01 * Math.sin(2 * Math.PI * 5 * t)), v = 0;
            ph += 2 * Math.PI * f / SR;
            for (int h = 1; h <= 8; h++) v += Math.sin(h * ph) / h;
            x[i] = (float) (0.4 * v * Math.min(1, t / 0.06) * Math.min(1, (sec - t) / 0.15));
        }
        return x;
    }

    /** A shaker: high noise bursts, 35 ms rise, 50 ms decay, 6 a second for 3 s (soft hits, no pitch). */
    static float[] shakers() {
        Random r = new Random(5);
        float[] x = new float[3 * SR];
        double prev = 0;
        for (int i = 0; i < x.length; i++) {
            double u = (i % (SR / 6)) / (double) SR, nz = r.nextGaussian() * 0.3;
            x[i] = (float) ((nz - prev) * Math.min(1, u / 0.035) * Math.exp(-u / 0.05));
            prev = nz;
        }
        return x;
    }

    static void units() {
        // merge with a flat stock line: stock span kept, a window's knots inside, raised cosine at its middle
        List<Win> w = List.of(new Win(0.9, 1, 1, 1.01));
        List<Pt> m = Declick.merge(List.of(new Pt(0, 1), new Pt(4, 1)), w);
        check(m.get(0).equals(new Pt(0, 1)) && m.get(m.size() - 1).equals(new Pt(4, 1)), "span " + m);
        check(m.contains(new Pt(1, 0)), "zero at the switch " + m);
        check(Math.abs(Declick.gain(w, 0.95) - 0.5) < 1e-9 && Declick.gain(w, 0.9) == 1 && Declick.gain(w, 1.005) < 0.51, "shape");
        for (int i = 1; i < m.size(); i++) check(m.get(i).t() > m.get(i - 1).t(), "sorted " + m);
        // knots outside the stock span are dropped, stock ramps are interpolated before multiplying
        m = Declick.merge(List.of(new Pt(0, 0), new Pt(0.95, 1)), w);
        check(m.get(m.size() - 1).t() == 0.95 && Math.abs(m.get(m.size() - 1).v() - 0.5) < 1e-9, "clamped " + m);
        // stock fades: windows reaching into them are dropped
        check(Declick.outsideFades(w, 0, 4, 0.95, 0).isEmpty() && Declick.outsideFades(w, 0, 4, 0.5, 0.5).size() == 1, "outside fades");
        // fixed mode: the fixed fade-out, no zero crossing search; the fade-in keeps the attack (0.3 ms unanalysed)
        List<Win> f = Declick.windows(new double[] {0, 1}, new double[] {0, 0.9}, 2, null, new Opts(0.004, 0.002, 0.02, 1, true));
        check(f.size() == 1 && Math.abs(f.get(0).fadeOut() - 0.004) < 1e-12 && Math.abs(f.get(0).fadeIn() - 0.0003) < 1e-12, "fixed " + f);
        check(Math.abs(f.get(0).a1() - 0.9) < 1e-12, "gap: fade ends where the audio runs out " + f);
        // loop tail modes (Grain / Ping-pong): the engine fills the gap, so the fade-out ends at the switch
        List<Win> g = Declick.windows(new double[] {0, 1}, new double[] {0, 0.9}, 2, null, Opts.auto(0.02, 1, false));
        check(g.size() == 1 && Math.abs(g.get(0).a1() - 1) < 1e-12, "loop tail: fade at the switch " + g);
        // transient envelope: every slice decays, attack kept
        List<Win> e = Declick.windows(new double[] {0, 1}, new double[] {0, 1}, 2, null, Opts.auto(0.02, 0.5, true));
        check(e.size() == 2 && Math.abs(e.get(0).a0() - 0.505) < 1e-9 && e.get(0).a1() == 1, "envelope " + e);
    }

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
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

    /** Formats javax.sound doesn't write: AIFF-C sowt and fl32, WAV extensible 24-bit, RF64 float; others must throw IOException. */
    static void pcmHandMade() {
        byte[] rate = {0x40, 0x0E, (byte) 0xAC, 0x44, 0, 0, 0, 0, 0, 0}; // 44100 as 80-bit extended
        check(Arrays.equals(pcm(riff(true, "FORM", 0, "AIFC", "COMM", 22, (short) 1, 2, (short) 16, rate, "sowt",
                "SSND", 12, 0, 0, new byte[] {(byte) 0xE8, 3, 0x18, (byte) 0xFC})), new float[] {1000 / 32767f, -1000 / 32768f}), "AIFF-C sowt");
        check(Arrays.equals(pcm(riff(true, "FORM", 0, "AIFC", "COMM", 22, (short) 1, 2, (short) 32, rate, "fl32",
                "SSND", 16, 0, 0, 0.5f, -0.25f)), new float[] {0.5f, -0.25f}), "AIFF-C fl32");
        check(Arrays.equals(pcm(riff(false, "RIFF", 0, "WAVE", "fmt ", 40, (short) 0xFFFE, (short) 1, 44100, 44100 * 3, (short) 3, (short) 24,
                (short) 22, (short) 24, 0, (short) 1, new byte[14], "data", 3, new byte[] {0, 0, 0x40, 0})), new float[] {0x400000 / 8388607f}), "WAV extensible 24");
        check(Arrays.equals(pcm(riff(false, "RF64", -1, "WAVE", "ds64", 28, 0L, 8L, 2L, 0, "fmt ", 16, (short) 3, (short) 1, 44100, 44100 * 4,
                (short) 4, (short) 32, "data", -1, 0.5f, -0.25f)), new float[] {0.5f, -0.25f}), "RF64 float");
        check(pcm(riff(false, "RIFF", 0, "WAVE", "fmt ", 16, (short) 2, (short) 1, 44100, 44100, (short) 1, (short) 4, "data", 2, (short) 0)) == null, "ADPCM refused");
        check(pcm("not a sound file".getBytes()) == null, "junk refused");
    }

    /** All samples of a mono file, null on IOException. */
    static float[] pcm(byte[] file) {
        try {
            java.io.File f = java.io.File.createTempFile("pcmfile", ".bin");
            f.deleteOnExit();
            java.nio.file.Files.write(f.toPath(), file);
            try (PcmFile p = PcmFile.open(f)) {
                float[] x = new float[(int) p.frames()];
                check(p.read(x, x.length) == x.length && p.sampleRate() == 44100, "PcmFile header");
                return x;
            }
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /** Strings as ASCII, numbers in the given byte order, byte arrays as they are. */
    static byte[] riff(boolean be, Object... v) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(256).order(be ? java.nio.ByteOrder.BIG_ENDIAN : java.nio.ByteOrder.LITTLE_ENDIAN);
        for (Object o : v) {
            if (o instanceof String s) b.put(s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            else if (o instanceof Short s) b.putShort(s);
            else if (o instanceof Integer i) b.putInt(i);
            else if (o instanceof Long l) b.putLong(l);
            else if (o instanceof Float x) b.putFloat(x);
            else b.put((byte[]) o);
        }
        return Arrays.copyOf(b.array(), b.position());
    }
}
