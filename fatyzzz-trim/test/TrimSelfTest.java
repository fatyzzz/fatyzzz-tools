package io.github.fatyzzz.trim;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.AudioFileFormat;

/** Offline checks for Trim.detect and TrimPlan. Prints TRIM_OK. */
public final class TrimSelfTest {
    static final int SR = 48000;

    public static void main(String[] args) throws Exception {
        Trim.Params p = new Trim.Params();
        int margin = SR * 2 / 1000;

        // silence, then a sound that rises without a click (10 ms linear ramp into a sine)
        float[] a = new float[SR];
        int on = SR / 2;
        for (int i = on; i < SR; i++) a[i] = (float) (Math.min(1, (i - on) / (SR * 0.01)) * Math.sin(2 * Math.PI * 440 * i / SR));
        Trim.Range r = Trim.detect(new float[][] {a}, SR, p);
        check("ramp start", r.soundFirst() >= on && r.soundFirst() < on + SR / 1000, r);
        check("ramp margin", r.first() == r.soundFirst() - margin, r);
        check("ramp end", r.last() == SR - 1 && r.length() == SR, r);

        // noise floor at -70 dB everywhere, sound at 0 dB from 0.3 s to 0.7 s
        Random rnd = new Random(1);
        float[] n = new float[SR];
        double floor = Math.pow(10, -70 / 20.0);
        for (int i = 0; i < SR; i++) n[i] = (float) (rnd.nextGaussian() * floor);
        for (int i = (int) (0.3 * SR); i < (int) (0.7 * SR); i++) n[i] += (float) Math.sin(2 * Math.PI * 220 * i / SR);
        r = Trim.detect(new float[][] {n, n}, SR, p);
        check("noise start", near(r.soundFirst(), 0.3 * SR, SR / 1000), r);
        check("noise end", near(r.soundLast(), 0.7 * SR, SR / 1000), r);

        // DC offset of 0.05 over everything: silence is still silence
        float[] d = new float[SR];
        for (int i = 0; i < SR; i++) d[i] = 0.05f + (i >= SR / 4 && i < SR * 3 / 4 ? (float) Math.sin(2 * Math.PI * 100 * i / SR) * 0.5f : 0);
        r = Trim.detect(new float[][] {d}, SR, p);
        check("dc start", near(r.soundFirst(), SR / 4, SR / 1000), r);
        check("dc end", near(r.soundLast(), SR * 3 / 4, SR / 1000), r);

        // codec priming: 2112 zero samples, then full-scale content from the first sample
        float[] pr = new float[SR];
        for (int i = 2112; i < SR; i++) pr[i] = (float) Math.sin(2 * Math.PI * 1000 * (i - 2112) / SR + 0.5);
        r = Trim.detect(new float[][] {pr}, SR, p);
        check("priming", r.soundFirst() == 2112 && r.first() == 2112 - margin, r);
        // absolute -90 dBFS (digital silence only): a quiet -80 dB rest before the priming end isn't cut
        Trim.Params abs = new Trim.Params();
        abs.absolute = true;
        abs.thresholdDb = -90;
        float[] rest = pr.clone();
        for (int i = 0; i < 2112; i++) rest[i] = 0;
        for (int i = 1000; i < 2112; i++) rest[i] = (float) (Math.pow(10, -80 / 20.0) * Math.sin(2 * Math.PI * 300 * i / SR));
        r = Trim.detect(new float[][] {rest}, SR, abs);
        check("absolute keeps rest", near(r.soundFirst(), 1000, 5), r);

        // reversed tail: an exponential decay played backwards rises from silence; -60 dB is reached 6.9 tau before the end
        float[] rev = new float[SR];
        double tau = 0.05;
        for (int i = 0; i < SR; i++) rev[i] = (float) (Math.exp(-(SR - 1 - i) / (tau * SR)) * Math.sin(2 * Math.PI * 500 * i / SR));
        r = Trim.detect(new float[][] {rev}, SR, p);
        double cross = SR - 1 - Math.log(1000) * tau * SR;
        // RMS window: a sine reaches the threshold ~3 dB (tau * ln 1.41) after its envelope
        check("reversed tail start", near(r.soundFirst(), cross + Math.log(Math.sqrt(2)) * tau * SR, SR * 0.005), r);
        check("reversed tail end", r.last() == SR - 1, r);
        // and forwards: the tail end is where the decay falls under -60 dB
        float[] fwd = new float[SR];
        for (int i = 0; i < SR; i++) fwd[i] = rev[SR - 1 - i];
        r = Trim.detect(new float[][] {fwd}, SR, p);
        check("decay end", near(r.soundLast(), SR - 1 - cross - Math.log(Math.sqrt(2)) * tau * SR, SR * 0.005), r);

        // a range inside the audio (the part an event plays) and silence
        r = Trim.detect(new float[][] {n}, SR, p, (int) (0.5 * SR), SR);
        check("subrange", r.first() == (int) (0.5 * SR) && near(r.soundLast(), 0.7 * SR, SR / 1000), r);
        check("silent", Trim.detect(new float[][] {new float[SR]}, SR, p) == null, null);
        check("noise only", Trim.detect(new float[][] {n}, SR, abs(-60), 0, SR / 4) == null, null);
        float[] nan = new float[100];
        java.util.Arrays.fill(nan, Float.NaN);
        check("nan is silence", Trim.detect(new float[][] {nan}, SR, p) == null, null);

        // from a file through transients' decoder (javax.sound path)
        File f = File.createTempFile("trim", ".wav");
        f.deleteOnExit();
        writeWav(f, a);
        r = Trim.detect(f, p, null);
        check("file", r.soundFirst() >= on && r.soundFirst() < on + SR / 1000 && r.sampleRate() == SR, r);

        plan();
        grid();
        gap();
        stems();
        System.out.println("TRIM_OK");
    }

    /** Codec gap: MP3/AAC headers, gaps baked into PCM, musical rests, and never shifting twice. */
    static void gap() throws Exception {
        // MPEG-1 Layer III, 44.1 kHz, 128 kbit/s, stereo: the info tag would sit 32 bytes after the 4-byte header
        byte[] mp3 = new byte[400];
        mp3[0] = (byte) 0xff; mp3[1] = (byte) 0xfb; mp3[2] = (byte) 0x90;
        Trim.Gap g = CodecGap.mpeg(mp3);
        check("mp3 no tag", g.samples() == 1105 && g.sampleRate() == 44100, g);
        put(mp3, 36, "Info");
        put(mp3, 44, "LAME3.100");
        check("mp3 lame tag", CodecGap.mpeg(mp3).samples() == 0, CodecGap.mpeg(mp3));
        put(mp3, 36, "Xing");
        mp3[43] = 0x0f; // frames, bytes, TOC and quality fields before the encoder string
        put(mp3, 44, "\0\0\0\0\0\0\0\0\0");
        put(mp3, 156, "LAME");
        check("mp3 xing+lame", CodecGap.mpeg(mp3).samples() == 0, CodecGap.mpeg(mp3));
        put(mp3, 156, "Fhg ");
        check("mp3 other encoder", CodecGap.mpeg(mp3).samples() == 1105, CodecGap.mpeg(mp3));

        // the same frame behind an ID3v2 tag, read from a file
        byte[] id3 = new byte[10 + 300 + mp3.length];
        put(id3, 0, "ID3");
        id3[3] = 4; id3[8] = 300 >> 7; id3[9] = 300 & 0x7f;
        System.arraycopy(mp3, 0, id3, 310, mp3.length);
        File f = File.createTempFile("gap", ".mp3");
        f.deleteOnExit();
        java.nio.file.Files.write(f.toPath(), id3);
        check("mp3 file after id3", Trim.codecGap(f).samples() == 1105, Trim.codecGap(f));

        byte[] riff = {'R', 'I', 'F', 'F', 0, 0, 0, 0, (byte) 0xff, (byte) 0xf1, 0x50, (byte) 0x80};
        check("frame-like bytes in a wav", CodecGap.mpeg(riff).samples() == 0, CodecGap.mpeg(riff));
        byte[] adts = {(byte) 0xff, (byte) 0xf1, 0x50, (byte) 0x80};
        g = CodecGap.mpeg(adts);
        check("adts", g.samples() == 1024 && g.sampleRate() == 44100, g);

        byte[] moov = new byte[80];
        put(moov, 4, "mp4a");
        moov[32] = (byte) 0xac; moov[33] = 0x44;
        check("mp4 no edit list", CodecGap.moov(moov).samples() == 1024 && CodecGap.moov(moov).sampleRate() == 44100, CodecGap.moov(moov));
        put(moov, 40, "elst");
        moov[58] = 0x08; moov[59] = 0x40; // media_time 2112
        check("mp4 edit list", CodecGap.moov(moov).samples() == 0, CodecGap.moov(moov));

        // PCM: 1105 samples of digital silence, then a kick
        int sr = 44100;
        float[] kick = new float[sr];
        for (int i = 1105; i < sr; i++) kick[i] = (float) (0.9 * Math.exp(-(i - 1105) / (0.05 * sr)) * Math.sin(2 * Math.PI * 60 * (i - 1105) / sr));
        kick[1105] = 0.5f; // a kick's attack is loud at once
        check("pcm gap", Trim.pcmGap(new float[][] {kick, kick}, sr, 80) == 1105, null);
        // as LAME's decoder leaves it: digital silence, then ringing at -70 dBFS up to the kick
        float[] ring = kick.clone();
        for (int i = 340; i < 1105; i++) ring[i] = (float) (Math.pow(10, -70 / 20.0) * Math.sin(i * 0.3));
        check("pcm gap with ringing", Trim.pcmGap(new float[][] {ring}, sr, 80) == 1105, null);
        // a bar of rest before the kick is music
        float[] rest = new float[3 * sr];
        System.arraycopy(kick, 1105, rest, 2 * sr, sr - 1105);
        check("pcm musical rest", Trim.pcmGap(new float[][] {rest}, sr, 80) == 0, null);
        // a decoded gap is pre-echo and dither, not silence: noise at -70 dBFS up to the kick at 1105 is still the gap
        float[] noisy = kick.clone();
        Random rnd = new Random(2);
        for (int i = 0; i < 1105; i++) noisy[i] = (float) (rnd.nextGaussian() * Math.pow(10, -70 / 20.0));
        check("pcm noisy gap", Trim.pcmGap(new float[][] {noisy}, sr, 80) == 1105, null);
        // LAME's own decoder leaves 576
        float[] k576 = java.util.Arrays.copyOfRange(noisy, 1105 - 576, sr);
        check("pcm lame decoder gap", Trim.pcmGap(new float[][] {k576}, sr, 80) == 576, null);
        // a one-shot after its own short silence or room tone (not at a codec delay) is music: the old level rule
        // trimmed 238 corpus originals like this
        for (int lead : new int[] {300, 1000, 1210, 1600, 3000}) {
            float[] shot = new float[sr];
            for (int i = 0; i < lead; i++) shot[i] = lead == 1600 ? 0 : (float) (rnd.nextGaussian() * 1e-4);
            System.arraycopy(kick, 1105, shot, lead, sr - Math.max(lead, 1105));
            check("pcm one-shot after " + lead + " samples", Trim.pcmGap(new float[][] {shot}, sr, 80) == 0, null);
        }
        // Apple's ADTS decodes to 1984 exact zeros, then the music; ffmpeg's to sound at once or longer silence
        float[] apple = new float[4000];
        for (int i = 1984; i < 4000; i++) apple[i] = (float) (1e-3 * Math.sin(i * 0.05));
        check("apple aac priming", CodecGap.appleAac(new float[][] {apple, apple}) && Trim.pcmGap(new float[][] {apple}, sr, 80) == 2112, null);
        float[] longer = new float[4000];
        System.arraycopy(apple, 1984, longer, 2300, 1700);
        check("aac with its own silence", !CodecGap.appleAac(new float[][] {longer, longer}) && !CodecGap.appleAac(new float[][] {noisy}), null);
        // no MP3 frame grid in noise, nor in a band-limited (lofi, 15 kHz) signal with a quiet start
        float[] wide = new float[sr], band = new float[sr];
        for (int i = 0; i < sr; i++) wide[i] = (float) (rnd.nextGaussian() * 0.1);
        double[] fr = new double[60], ph = new double[60];
        for (int j = 0; j < 60; j++) { fr[j] = 2 * Math.PI * (40 + rnd.nextDouble() * 14960) / sr; ph[j] = rnd.nextDouble() * 6.3; }
        for (int i = 2000; i < sr; i++) for (int j = 0; j < 60; j++) band[i] += (float) (0.01 * Math.sin(fr[j] * i + ph[j]));
        check("no mp3 grid in noise", !CodecGap.rawMp3Decode(new float[][] {wide}, sr), null);
        check("no mp3 grid in a band-limited sound", !CodecGap.rawMp3Decode(new float[][] {band}, sr)
                && Trim.pcmGap(new float[][] {band}, sr, 80) == 0, null);
        // an onset a little after 1105 (a soft start, then a hit) isn't a gap
        float[] soft = new float[sr];
        for (int i = 0; i < 1050; i++) soft[i] = (float) (rnd.nextGaussian() * 1e-4);
        for (int i = 1050; i < 1180; i++) soft[i] = (float) (0.02 * Math.sin(i * 0.2));
        System.arraycopy(kick, 1105, soft, 1180, sr - 1180);
        check("pcm hit after a soft start", Trim.pcmGap(new float[][] {soft}, sr, 80) == 0, null);
        check("pcm no gap", Trim.pcmGap(new float[][] {java.util.Arrays.copyOfRange(kick, 1105, sr)}, sr, 80) == 0, null);

        // from a WAV file (48 kHz)
        float[] k48 = new float[SR / 2];
        for (int i = 1105; i < k48.length; i++) k48[i] = (float) (0.9 * Math.sin(2 * Math.PI * 60 * (i - 1105) / SR) + (i == 1105 ? 0.5 : 0));
        File w = File.createTempFile("gap", ".wav");
        w.deleteOnExit();
        writeWav(w, k48);
        g = Trim.codecGap(w);
        check("wav file gap", g.samples() == 1105 && g.sampleRate() == SR && g.kind().equals("pcm"), g);

        // applied once: an event already starting later in the file is left alone
        g = new Trim.Gap(1105, 44100, "mp3-no-info-tag");
        double first = Trim.gapToApply(0, g);
        check("apply new event", near(first, 1105 / 44100.0, 1e-12), g);
        check("already applied", Trim.gapToApply(first, g) == 0, g);
        check("offset set by hand", Trim.gapToApply(0.5, g) == 0, g);
        check("no gap", Trim.gapToApply(0, Trim.Gap.NONE) == 0, null);

        // leading silence after the gap: 2 ms kept before the sound, none when the sound is within 5 ms or past 500 ms
        float[] lead = new float[SR];
        for (int i = 1105 + SR / 10; i < SR; i++) lead[i] = (float) (0.5 * Math.sin(2 * Math.PI * 440 * i / SR + 1));
        int ls = Trim.leadStart(new float[][] {lead}, SR, 1105);
        check("lead silence", ls == 1105 + SR / 10 - SR * 2 / 1000, ls);
        float[] soon = new float[SR];
        for (int i = 1105 + SR / 1000 * 4; i < SR; i++) soon[i] = (float) (0.5 * Math.sin(2 * Math.PI * 440 * i / SR + 1));
        check("lead within 5 ms", Trim.leadStart(new float[][] {soon}, SR, 1105) == 1105, null);
        float[] late = new float[SR];
        for (int i = 1105 + SR * 6 / 10; i < SR; i++) late[i] = (float) (0.5 * Math.sin(2 * Math.PI * 440 * i / SR + 1));
        check("lead past 500 ms", Trim.leadStart(new float[][] {late}, SR, 1105) == -1, null);
    }

    static void put(byte[] b, int at, String s) {
        byte[] x = s.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        System.arraycopy(x, 0, b, at, x.length);
    }

    /** Stems that start together are trimmed together; fades, short gaps and silent events are left alone. */
    static void plan() {
        List<TrimPlan.Ev> stems = List.of(new TrimPlan.Ev(0, 1.0, 0.5, false), new TrimPlan.Ev(0, 0.5, 0.25, false),
                new TrimPlan.Ev(0, Double.NaN, 0, false), new TrimPlan.Ev(8, 9, 0.5, false));
        double[] t = TrimPlan.plan(stems, true, false, 0.01);
        check("together", t[0] == 0.5 && t[1] == 0.5 && Double.isNaN(t[2]) && t[3] == 9, null);
        t = TrimPlan.plan(stems, true, true, 0.01);
        check("separate", t[0] == 1.0 && t[1] == 0.5 && Double.isNaN(t[2]) && t[3] == 9, null);
        t = TrimPlan.plan(List.of(new TrimPlan.Ev(4, 3.0, 0.5, false), new TrimPlan.Ev(4, 3.5, 0.2, false)), false, false, 0.01);
        check("end together", t[0] == 3.5 && t[1] == 3.5, null);
        t = TrimPlan.plan(List.of(new TrimPlan.Ev(0, 1, 0.5, true), new TrimPlan.Ev(0, 1, 0.5, false)), true, false, 0.01);
        check("fade keeps group", Double.isNaN(t[0]) && Double.isNaN(t[1]), null);
        t = TrimPlan.plan(List.of(new TrimPlan.Ev(0, 0.01, 0.005, false)), true, false, 0.01);
        check("short gap", Double.isNaN(t[0]), null);
        t = TrimPlan.plan(List.of(new TrimPlan.Ev(2, 1.5, 0, false)), true, false, 0);
        check("never outwards", Double.isNaN(t[0]), null);
    }

    /**
     * A synthetic song for GridAlign: kicks on beats (breaks of 4 bars every 16, syncopated kick on the 8th before
     * beat 3 when sync), snares on 2 and 4, hats on 8ths humanized +-3 ms, swung 16ths (late by swing) when swing > 0,
     * all delayed by delay; tempo from bpm to bpmEnd (linear drift when they differ). Returns {all, weights, kicks, weights}.
     */
    static double[][] song(double bpm, double bpmEnd, double delay, boolean sync, double swing, long seed) {
        Random r = new Random(seed);
        java.util.List<double[]> all = new java.util.ArrayList<>(), kick = new java.util.ArrayList<>();
        double beat = 0, t = 0;
        for (int b = 0; t < 100; b++) {
            double P = 60 / (bpm + (bpmEnd - bpm) * t / 100);
            boolean brk = b % 64 >= 48;
            if (!brk) { all.add(new double[] {t + delay, 1.8}); kick.add(new double[] {t + delay, 1.8}); }
            if (sync && !brk && b % 4 == 1) { all.add(new double[] {t + P / 2 + delay, 1.6}); kick.add(new double[] {t + P / 2 + delay, 1.6}); }
            if (b % 2 == 1) all.add(new double[] {t + delay, 1.5});
            for (int h = 0; h < 2; h++) all.add(new double[] {t + h * P / 2 + delay + (r.nextDouble() - 0.5) * 0.006, 0.6});
            if (swing > 0) for (int h = 0; h < 2; h++) all.add(new double[] {t + (2 * h + 1) * P / 4 + swing + delay, 0.5});
            t += P;
            beat++;
        }
        all.sort((a, b) -> Double.compare(a[0], b[0]));
        double[][] out = new double[4][];
        out[0] = all.stream().mapToDouble(a -> a[0]).toArray();
        out[1] = all.stream().mapToDouble(a -> a[1] * a[1]).toArray();
        out[2] = kick.stream().mapToDouble(a -> a[0]).toArray();
        out[3] = kick.stream().mapToDouble(a -> a[1] * a[1]).toArray();
        return out;
    }

    static GridAlign.Result align(double[][] s, double origin, double hint) {
        return GridAlign.analyse(s[0], s[1], s[2], s[3], origin, hint);
    }

    static void grid() {
        GridAlign.Result g = align(song(128, 128, 0.012, false, 0, 1), 0, Double.NaN);
        check("grid 12 ms", near(g.shift(), 0.012, 0.0002) && near(g.bpm(), 128, 0.001), g.log());
        g = align(song(128, 128, 0, false, 0, 2), 0, Double.NaN);
        check("grid on time", g.shift() == 0 && near(g.x(), 0, 0.0005), g.log());
        g = align(song(124, 124, 0.025, false, 0, 3), 0.004, Double.NaN); // origin: the grid starts where the music does
        check("grid origin", near(g.shift(), 0.021, 0.0002), g.log());
        g = align(song(126, 126, 0.007, true, 0, 4), 0, Double.NaN);
        check("grid syncopated", near(g.shift(), 0.007, 0.0002), g.log());
        g = align(song(100, 100, 0.006, false, 0.02, 5), 0, Double.NaN);
        check("grid swing", near(g.shift(), 0.006, 0.0002) && near(g.swing(), 0.026, 0.001), g.log());
        g = align(song(127.93, 127.93, 0.015, false, 0, 6), 0, GridAlign.nameBpm("Track_128bpm_Fmin.wav"));
        check("grid name tempo off", near(g.shift(), 0.015, 0.0002) && near(g.bpm(), 127.93, 0.002), g.log());
        g = align(song(126, 130, 0.012, false, 0, 7), 0, Double.NaN);
        check("grid tempo drift", g.shift() == 0, g.log());
        g = align(song(128, 128, 0.060, false, 0, 8), 0, Double.NaN);
        check("grid musical offset", g.shift() == 0, g.log());
        g = align(song(128, 128, 0.0005, false, 0, 9), 0, Double.NaN);
        check("grid under 1 ms", g.shift() == 0, g.log());
        Random r = new Random(10);
        double[] rt = new double[400], rw = new double[400];
        for (int i = 0; i < 400; i++) { rt[i] = i * 0.25 + r.nextDouble() * 0.2; rw[i] = 1; }
        g = GridAlign.analyse(rt, rw, rt, rw, 0, Double.NaN);
        check("grid random onsets", g.shift() == 0, g.log());
        check("name bpm", GridAlign.nameBpm("035_Full_Mix_122bpm_C") == 122 && GridAlign.nameBpm("Last Song 162.500bpm 03") == 162.5
                && Double.isNaN(GridAlign.nameBpm("Kit_05_(Key_F#)")) && GridAlign.nameBpm("x 90 BPM") == 90, null);
    }

    static Trim.Params abs(double db) {
        Trim.Params p = new Trim.Params();
        p.absolute = true;
        p.thresholdDb = db;
        return p;
    }

    static boolean near(double x, double want, double tol) {
        return Math.abs(x - want) <= tol;
    }

    /** A stem split of one tagless MP3 decode: each stem starts at the decoder's 1105, in its own way. */
    static float[] stem(int len, String kind) {
        float[] x = new float[len];
        int from = switch (kind) { case "pad" -> 1105 + SR / 4; case "vocal" -> 1105 + 4 * SR; default -> 1105; };
        for (int i = from; i < len; i++) {
            double t = (i - from) / (double) SR;
            x[i] = (float) switch (kind) {
                case "drums" -> 0.9 * Math.sin(2 * Math.PI * 60 * t) * Math.exp(-(t % 0.5) / 0.08) + (i == from ? 0.5 : 0);
                case "bass" -> 0.5 * Math.min(1, t / 0.05) * Math.sin(2 * Math.PI * 55 * t);
                default -> 0.3 * Math.min(1, t / 0.2) * Math.sin(2 * Math.PI * 330 * t);
            };
        }
        return x;
    }

    static File temp(String name, float[] x) throws Exception {
        File d = java.nio.file.Files.createTempDirectory("stems").toFile();
        d.deleteOnExit();
        File f = new File(d, name);
        f.deleteOnExit();
        writeWav(f, x);
        return f;
    }

    /** Stems dropped together move by one shared codec gap and keep their own silence; other files stay per file. */
    static void stems() throws Exception {
        int len = 6 * SR;
        List<File> st = new ArrayList<>();
        for (String k : new String[] {"drums", "bass", "pad", "vocal"}) st.add(temp(k + ".wav", stem(k.equals("bass") ? len + 1 : len, k)));
        // each file on its own: the bug, every stem a different start
        java.util.Set<Integer> own = new java.util.HashSet<>();
        for (File f : st) own.add(Trim.importStart(f, true, true, false, 80).samples());
        check("stems on their own disagree " + own, own.size() > 1, null);
        List<List<File>> g = Batch.groups(st);
        check("one stem group of 4", g.size() == 1 && g.get(0).size() == 4, g);
        Trim.Gap sh = Batch.shared(g.get(0), true, 80);
        check("stems share 1105", sh.samples() == 1105 && sh.sampleRate() == SR, sh);
        check("stems codec off", Batch.shared(g.get(0), false, 80).samples() == 0, null);
        // a member with LAME's 576 against the drums' 1105: nobody moves
        float[] k576 = new float[len];
        for (int i = 576; i < len; i++) k576[i] = (float) (0.9 * Math.sin(2 * Math.PI * 60 * (i - 576) / SR) + (i == 576 ? 0.5 : 0));
        List<File> clash = List.of(st.get(0), temp("other.wav", k576));
        Trim.Gap c = Batch.shared(clash, true, 80);
        check("stems disagree, none moved", c.samples() == 0 && c.kind().contains("disagree"), c);
        // 40 different songs (lengths differ by more than a sample): no group, each its own codec gap and silence
        List<File> songs = new ArrayList<>();
        Random rnd = new Random(5);
        for (int i = 0; i < 40; i++) {
            float[] x = stem(SR + 100 * i + rnd.nextInt(50), i % 2 == 0 ? "drums" : "pad");
            songs.add(temp("song" + i + ".wav", x));
        }
        check("40 songs, no group", Batch.groups(songs).isEmpty(), null);
        // mixed: 4 stems + 6 songs -> one group of the 4
        List<File> mixed = new ArrayList<>(songs.subList(0, 6));
        mixed.addAll(2, st);
        g = Batch.groups(mixed);
        check("mixed batch: one group of the stems", g.size() == 1 && new java.util.HashSet<>(g.get(0)).equals(new java.util.HashSet<>(st)), g);
        // through the import's scheduling: stems get the group's start, songs their own (codec 1105 or silence)
        Batch.Settings set = new Batch.Settings(true, true, false, 80);
        Batch.prepare(mixed, set);
        for (File f : st) {
            Trim.Gap r = Batch.start(f, set).get(10, java.util.concurrent.TimeUnit.SECONDS);
            check("prepared stem " + f.getName(), r.samples() == 1105 && r.kind().startsWith("stems group of 4"), r);
        }
        for (int i = 0; i < 6; i++) {
            Trim.Gap r = Batch.start(songs.get(i), set).get(10, java.util.concurrent.TimeUnit.SECONDS);
            Trim.Gap want = Trim.importStart(songs.get(i), true, true, false, 80);
            check("prepared song " + i, r.samples() == want.samples() && !r.kind().startsWith("stems"), r);
        }
        // one budget per burst of inserts, not per file
        long first = Batch.waitLeft();
        Thread.sleep(200);
        check("burst budget", first > 100 && first <= Batch.BUDGET_MS && Batch.waitLeft() == 0, first);
    }

    static void check(String what, boolean ok, Object r) {
        if (!ok) throw new AssertionError(what + " failed: " + r);
        System.out.println("ok " + what + (r == null ? "" : " " + r));
    }

    static void writeWav(File f, float[] x) throws Exception {
        byte[] b = new byte[x.length * 2];
        for (int i = 0; i < x.length; i++) {
            int v = (int) Math.round(Math.max(-1, Math.min(1, x[i])) * 32767);
            b[2 * i] = (byte) v;
            b[2 * i + 1] = (byte) (v >> 8);
        }
        AudioFormat fmt = new AudioFormat(SR, 16, 1, true, false);
        AudioSystem.write(new AudioInputStream(new java.io.ByteArrayInputStream(b), fmt, x.length), AudioFileFormat.Type.WAVE, f);
    }
}
