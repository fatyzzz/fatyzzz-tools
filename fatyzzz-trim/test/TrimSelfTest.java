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

        // from a file through transients' decoder (WAV reader path)
        File f = File.createTempFile("trim", ".wav");
        f.deleteOnExit();
        writeWav(f, a);
        r = Trim.detect(f, p, null);
        check("file", r.soundFirst() >= on && r.soundFirst() < on + SR / 1000 && r.sampleRate() == SR, r);

        plan();
        late();
        grid();
        tempoChanges();
        retempo();
        gap();
        stems();
        kitStems();
        check("PcmFile vs javax.sound", pcmVsJavax() == null, pcmVsJavax());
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
        realFile();
    }

    /** The file from the live bug (ID3v2 with a cover, no info tag, "LAME" deep in the data), when TRIM_REAL_FILE names it. */
    static void realFile() throws Exception {
        String path = System.getenv("TRIM_REAL_FILE");
        File f = path == null ? null : new File(path);
        if (f == null || !f.isFile()) { System.out.println("skip real file: absent"); return; }
        Trim.Gap g = Trim.codecGap(f);
        check("real file gap", g.samples() == 1105 && g.sampleRate() == 44100 && g.kind().equals("mp3-no-info-tag"), g);
        if (!new File(io.github.fatyzzz.transients.core.AudioDecoder.ffmpeg).canExecute()) { System.out.println("skip real file start: no ffmpeg"); return; }
        Trim.Gap s = Trim.importStart(f, true, true, Trim.GAP_MAX_MS);
        // raw decode: first sample over -80 dBFS at 3249, over -40 dBFS at 4095; the start must be just before the sound
        check("real file start", s.samples() > 3249 - 2 * 88 && s.samples() < 4095 && s.sampleRate() == 44100, s);
        check("real file codec only", Trim.importStart(f, true, false, 80).samples() == 1105, null);
        // a WAV made from it (ffmpeg's raw decode) is found by its MP3 frame grid; 7 samples off the grid it is music
        float[][] raw = CodecGap.ffmpegHead(f, 44100, 1300).ch();
        check("real file decode on the mp3 grid", CodecGap.rawMp3Decode(raw, 44100) && Trim.pcmGap(raw, 44100, 80) == 1105, null);
        float[][] off = {java.util.Arrays.copyOfRange(raw[0], 7, raw[0].length), java.util.Arrays.copyOfRange(raw[1], 7, raw[1].length)};
        check("real file decode off the grid", !CodecGap.rawMp3Decode(off, 44100) && Trim.pcmGap(off, 44100, 80) == 0, null);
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
     * A synthetic track for GridAlign at sr: kicks (a falling sine with a click, starting at phase 0, so the first
     * sample is the attack start) on every beat (breaks of 2 bars every 16) and on the 8th before beat 3 when sync,
     * noise snares on 2 and 4, quiet hats on 8ths, a bass sine underneath from the first kick on; true tempo bpm, the kicks off the grid by
     * delay (s), the first beat at first (s). Returns the stereo audio; kickAt(beat) gives where each kick starts.
     */
    static float[][] track(double bpm, double delay, double first, boolean sync, double len, long seed) {
        Random r = new Random(seed);
        int n = (int) (len * SR);
        float[] x = new float[n];
        int b0 = (int) Math.round((first + delay) * SR); // silence before the first kick
        for (int i = b0; i < n; i++) x[i] = (float) (0.08 * Math.sin(2 * Math.PI * 55 * (i - b0) / SR) * Math.min(1, (i - b0) / (0.2 * SR)));
        double P = 60 / bpm;
        for (int b = 0; first + b * P < len - 1; b++) {
            double t = first + b * P;
            boolean brk = b % 64 >= 56;
            if (!brk) kick(x, t + delay);
            if (sync && !brk && b % 4 == 1) kick(x, t + P / 2 + delay);
            if (b % 2 == 1) burst(x, t + delay, 0.4, 0.12, r);
            for (int h = 0; h < 2; h++) burst(x, t + h * P / 2 + delay, 0.06, 0.02, r);
        }
        return new float[][] {x, x.clone()};
    }

    static void kick(float[] x, double t) {
        int s = (int) Math.round(t * SR);
        double ph = 0;
        for (int k = 0; k < SR / 4 && s + k < x.length; k++) {
            double f = 50 + 120 * Math.exp(-k / (0.03 * SR));
            x[s + k] += (float) (0.7 * Math.sin(ph) * Math.exp(-k / (0.12 * SR)) + (k < SR / 2000 ? 0.15 * Math.sin(2 * Math.PI * 3000 * k / SR) : 0));
            ph += 2 * Math.PI * f / SR;
        }
    }

    static void burst(float[] x, double t, double amp, double dur, Random r) {
        int s = (int) Math.round(t * SR);
        for (int k = 0; k < dur * SR && s + k < x.length; k++) x[s + k] += (float) (amp * (r.nextDouble() * 2 - 1) * Math.exp(-k / (dur * SR / 4)));
    }

    /**
     * The grid step on a synthetic track as the import runs it: content start at origin (s), an event tempo of
     * eventBpm (a constant warp map). Checks that the kick at 13.1 (beat 48) lands on its line within 0.1 ms.
     */
    static GridAlign.Result gridCase(String what, double bpm, double eventBpm, double delay, double first, double origin, boolean sync) {
        float[][] a = track(bpm, delay, first, sync, 70, what.hashCode());
        GridAlign.Kicks k = GridAlign.kicks(a, SR);
        double spb = 60 / eventBpm;
        GridAlign.Result g = GridAlign.analyse(k, t -> t / spb, b -> b * spb, origin);
        double start = origin + (Double.isNaN(g.shift()) ? 0 : g.shift());
        // the true kick start nearest bar 13.1 after the move, against where 13.1 now is
        double line = start + 48 * spb, P = 60 / bpm, beat = Math.round((line - first - delay) / P);
        double truth = first + beat * P + delay;
        check(what + ": kick at 13.1 within 0.1 ms (" + String.format(java.util.Locale.ROOT, "%+.3f ms", (truth - line) * 1000) + ")",
                Math.abs(truth - line) <= 0.0001 && Math.abs(g.after()) <= 0.0001, g.log());
        return g;
    }

    static void grid() {
        // attack starts: a kick on silence, on a bass, right after another kick's tail; within 3 samples (0.06 ms)
        for (double floor : new double[] {0, 0.08, 0.3}) {
            float[] x = new float[SR];
            for (int i = 0; i < SR; i++) x[i] = (float) (floor * Math.sin(2 * Math.PI * 55 * i / SR));
            kick(x, 0.3);
            kick(x, 0.5);
            float[][] ch = {x};
            int e1 = GridAlign.attack(ch, SR, (int) (0.302 * SR)) - (int) Math.round(0.3 * SR);
            int e2 = GridAlign.attack(ch, SR, (int) (0.497 * SR)) - (int) Math.round(0.5 * SR);
            check("attack start, floor " + floor, Math.abs(e1) <= 3 && Math.abs(e2) <= 3, e1 + " " + e2);
        }
        GridAlign.Result g = gridCase("late 0.3 ms", 120, 120, 0.0003, 0.1, 0.1, false);
        check("late 0.3 ms: trimmed", near(g.shift(), 0.0003, 0.0001) && g.unit() == 1, g.log());
        g = gridCase("late 7 ms", 120, 120, 0.007, 0.1, 0.1, false);
        check("late 7 ms: trimmed", near(g.shift(), 0.007, 0.0001), g.log());
        g = gridCase("late 25 ms", 128, 128, 0.025, 0.05, 0.05, false);
        check("late 25 ms: trimmed", near(g.shift(), 0.025, 0.0001), g.log());
        g = gridCase("early 5 ms after a trimmed silence", 120, 120, -0.005, 0.1, 0.1, false);
        check("early 5 ms: starts earlier", near(g.shift(), -0.005, 0.0001), g.log());
        g = gridCase("early 5 ms at the file start", 120, 120, -0.005, 0.5, 0, false); // the first kick at 495 ms
        check("early 5 ms at the start: trims to the next beat", near(g.shift(), 0.495, 0.0001) && g.log().contains("next beat"), g.log());
        // the live warp map clamps beats before the file start to 0 s: early kicks must not give a negative content start
        g = GridAlign.analyse(GridAlign.kicks(track(120, -0.0003, 0.5, false, 70, 12), SR), t -> t * 2, b -> Math.max(0, b) / 2, 0);
        check("early 0.3 ms at the start, clamped map: next beat, never earlier", near(g.shift(), 0.4997, 0.0001) && g.beats() > 0, g.log());
        g = gridCase("syncopated", 126, 126, 0.007, 0.1, 0.1, true);
        check("syncopated: trimmed", near(g.shift(), 0.007, 0.0001), g.log());
        g = GridAlign.analyse(GridAlign.kicks(track(119.98, 0.007, 0.1, false, 70, 13), SR), t -> t * 2, b -> b / 2, 0.1);
        check("tempo off: drift reported, not aligned", g.log().contains("drift") && Double.isNaN(g.shift()), g.log());
        // kicks early, the start can't go earlier and there is music before the next beat: left alone
        float[][] a = track(120, -0.005, 0.5, false, 70, 11);
        for (int i = 0; i < SR / 4; i++) a[0][i] = a[1][i] = (float) (0.3 * Math.sin(2 * Math.PI * 440 * i / SR));
        g = GridAlign.analyse(GridAlign.kicks(a, SR), t -> t * 2, b -> b / 2, 0);
        check("early, music before the next beat: left alone", Double.isNaN(g.shift()) && g.log().contains("would cut music"), g.log());
        // no grid: random hits
        Random r = new Random(10);
        float[] x = new float[60 * SR];
        for (double t = 0.1; t < 59; t += 0.15 + r.nextDouble() * 0.6) kick(x, t);
        g = GridAlign.analyse(GridAlign.kicks(new float[][] {x}, SR), t -> t * 2, b -> b / 2, 0);
        check("random hits: no grid", Double.isNaN(g.x()) && g.log().startsWith("skipped"), g.log());
    }

    /**
     * A late check result: the factory's event (never placed) and the copy Bitwig placed get it once, on the copy; a
     * second application changes nothing (content no longer at the file start), so it opens no undo step.
     */
    static void late() {
        record E(String name, boolean placed) {}
        E orig = new E("factory event", false), copy = new E("placed copy", true);
        check("late: only the placed copy", TrimPlan.lateTargets(List.of(orig, copy), E::placed).equals(List.of(copy)), null);
        check("late: none placed, all", TrimPlan.lateTargets(List.of(orig), E::placed).equals(List.of(orig)), null);
        Trim.Gap g = new Trim.Gap(1105, 44100, "mp3-no-info-tag");
        double first = Trim.gapToApply(0, g);
        check("late: first application changes", TrimPlan.changes(0, first), first);
        check("late: second application, no change, no undo step", !TrimPlan.changes(first, first + Trim.gapToApply(first, g)), null);
        check("late: nothing planned", !TrimPlan.changes(0, Double.NaN), null);
    }

    /** Kicks on the given beat times (s) plus snares and hats, a bass underneath; like track() with any tempo map. */
    static float[][] trackAt(double[] beats, double delay, double len, long seed) {
        Random r = new Random(seed);
        float[] x = new float[(int) (len * SR)];
        int b0 = (int) Math.round((beats[0] + delay) * SR);
        for (int i = b0; i < x.length; i++) x[i] = (float) (0.08 * Math.sin(2 * Math.PI * 55 * (i - b0) / SR) * Math.min(1, (i - b0) / (0.2 * SR)));
        for (int b = 0; b + 1 < beats.length && beats[b + 1] < len - 1; b++) {
            double t = beats[b] + delay, half = (beats[b + 1] - beats[b]) / 2;
            kick(x, t);
            if (b % 2 == 1) burst(x, t, 0.4, 0.12, r);
            for (int h = 0; h < 2; h++) burst(x, t + h * half, 0.06, 0.02, r);
        }
        return new float[][] {x, x.clone()};
    }

    /** Beat times (s) from first on for a tempo of bpm(beat). */
    static double[] beats(java.util.function.DoubleUnaryOperator bpm, double first, int n) {
        double[] t = new double[n];
        t[0] = first;
        for (int b = 1; b < n; b++) t[b] = t[b - 1] + 60 / bpm.applyAsDouble(b - 0.5);
        return t;
    }

    /** Grid align only on a steady tempo: never across a tempo change, at most the first section. */
    static void tempoChanges() {
        // 10_ramp: 140 for 16 bars, ramp to 172 over 8, then 172; the import says 172 -> no grid at all
        double[] ramp = beats(b -> b < 64 ? 140 : b < 96 ? 140 + 32 * (b - 64) / 32 : 172, 0.1, 260);
        float[][] a = trackAt(ramp, 0.012, 85, 21);
        double spb = 60 / 172.0;
        GridAlign.Result g = GridAlign.analyse(GridAlign.kicks(a, SR), t -> t / spb, b -> b * spb, 0.1);
        check("ramp at 172: skipped, not steady", Double.isNaN(g.shift()) && g.log().contains("not steady"), g.log());
        // Tempo changes = Warp markers: the event's warp map is the tempo map itself (beat i at the file's beat i)
        java.util.function.DoubleUnaryOperator mapBeat = t -> {
            int i = 0;
            while (i + 2 < ramp.length && ramp[i + 1] <= t) i++;
            return i + (t - ramp[i]) / (ramp[i + 1] - ramp[i]);
        };
        java.util.function.DoubleUnaryOperator mapSec = b -> {
            int i = (int) Math.max(0, Math.min(ramp.length - 2, Math.floor(b)));
            return ramp[i] + (b - i) * (ramp[i + 1] - ramp[i]);
        };
        g = GridAlign.analyse(GridAlign.kicks(a, SR), mapBeat, mapSec, 0);
        check("ramp with warp markers: skipped, tempo map", Double.isNaN(g.shift()) && g.log().startsWith("skipped, the event has a tempo map"), g.log());
        // the same at 140 (the first section's tempo): aligned on the first section's kicks only
        double spb1 = 60 / 140.0;
        g = GridAlign.analyse(GridAlign.kicks(a, SR), t -> t / spb1, b -> b * spb1, 0.1);
        check("ramp at 140: first section only, trimmed 12 ms", g.log().startsWith("first section only") && near(g.shift(), 0.012, 0.0001), g.log());
        // a jump 170 -> 140 after 24 bars
        double[] jump = beats(b -> b < 96 ? 170 : 140, 0.1, 260);
        double spb2 = 60 / 170.0;
        g = GridAlign.analyse(GridAlign.kicks(trackAt(jump, 0.007, 85, 22), SR), t -> t / spb2, b -> b * spb2, 0.1);
        check("jump at 170: first section only, trimmed 7 ms", g.log().startsWith("first section only") && near(g.shift(), 0.007, 0.0001), g.log());
        // live playing: 100 BPM wandering +-2 %
        double[] drift = beats(b -> 100 * (1 + 0.02 * Math.sin(2 * Math.PI * b / 80)), 0.1, 200);
        g = GridAlign.analyse(GridAlign.kicks(trackAt(drift, 0.007, 85, 23), SR), t -> t * 100 / 60, b -> b * 60 / 100, 0.1);
        check("drifting tempo: skipped", Double.isNaN(g.shift()), g.log());
        // steady: the whole read, no section note
        double[] steady = beats(b -> 128, 0.1, 200);
        double spb3 = 60 / 128.0;
        g = GridAlign.analyse(GridAlign.kicks(trackAt(steady, 0.007, 85, 24), SR), t -> t / spb3, b -> b * spb3, 0.1);
        check("steady: aligned, no section note", !g.log().startsWith("first section") && near(g.shift(), 0.007, 0.0001), g.log());
    }

    /** fatyzzz-tempo's late first-section tempo: the grid step again (GapHooks.retempo), once, only on our events. */
    static void retempo() {
        // import at 172 (the ramp's main section): skipped; tempo then gives 140 (first section): 12 ms from the base
        double[] ramp = beats(b -> b < 64 ? 140 : b < 96 ? 140 + 32 * (b - 64) / 32 : 172, 0.1, 260);
        GridAlign.Kicks k = GridAlign.kicks(trackAt(ramp, 0.012, 85, 21), SR);
        double base = 0.1, spb = 60 / 172.0, spb1 = 60 / 140.0;
        GridAlign.Result at = GridAlign.analyse(k, t -> t / spb, b -> b * spb, base);
        check("retempo: import tempo skipped", Double.isNaN(at.shift()), at.log());
        GridAlign.Result now = GridAlign.analyse(k, t -> t / spb1, b -> b * spb1, base);
        check("retempo: first section aligns", near(TrimPlan.retempo(base, base, base, now.shift()), base + 0.012, 0.0001), now.log());
        // the import aligned +5 ms at the wrong tempo: replaced, not added to; no grid now: back to the base
        check("retempo: replaces the import's shift", near(TrimPlan.retempo(base + 0.005, base + 0.005, base, now.shift()), base + 0.012, 0.0001), null);
        check("retempo: no grid now, shift goes out", TrimPlan.retempo(base + 0.005, base + 0.005, base, Double.NaN) == base, null);
        check("retempo: nothing to change", Double.isNaN(TrimPlan.retempo(base, base, base, Double.NaN)), null);
        check("retempo: moved since the import, left", Double.isNaN(TrimPlan.retempo(base + 0.05, base, base, 0.012)), null);
        // once per event, only remembered events, copies through their origin
        TrimPlan.Rerun<Object, String> r = new TrimPlan.Rerun<>();
        Object origin = new Object(), copy = new Object(), other = new Object();
        r.remember(origin, "ours");
        check("retempo: an old event is never touched", r.claim(other, other) == null, null);
        check("retempo: the placed copy, via its origin", "ours".equals(r.claim(copy, origin)), null);
        check("retempo: at most once", r.claim(copy, origin) == null, null);
        check("retempo: the unplaced source too", "ours".equals(r.claim(origin, origin)) && r.claim(origin, origin) == null, null);
        Object old = new Object();
        r.remember(old, "old");
        for (int i = 0; i < 70; i++) r.remember(new Object(), "x");
        check("retempo: old imports forgotten", r.claim(old, old) == null, null);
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
        File d = java.nio.file.Files.createTempDirectory("trimtest").toFile(); // not "stems...": that names a stems folder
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
        for (File f : st) own.add(Trim.importStart(f, true, true, 80).samples());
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
            Trim.Gap r = Batch.start(f, set).get(10, java.util.concurrent.TimeUnit.SECONDS).gap();
            check("prepared stem " + f.getName(), r.samples() == 1105 && r.kind().startsWith("stems group of 4"), r);
        }
        for (int i = 0; i < 6; i++) {
            Trim.Gap r = Batch.start(songs.get(i), set).get(10, java.util.concurrent.TimeUnit.SECONDS).gap();
            Trim.Gap want = Trim.importStart(songs.get(i), true, true, 80);
            check("prepared song " + i, r.samples() == want.samples() && !r.kind().startsWith("stems"), r);
        }
        // one budget per burst of inserts, not per file
        long first = Batch.waitLeft();
        Thread.sleep(200);
        check("burst budget", first > 100 && first <= Batch.BUDGET_MS && Batch.waitLeft() == 0, first);
    }

    /** f inside dir (made), written from x. */
    static File in(File dir, String name, float[] x) throws Exception {
        dir.mkdirs();
        File f = new File(dir, name);
        writeWav(f, x);
        return f;
    }

    /**
     * A construction kit: a drum stem 2 ms late on the 120 BPM grid and parts that enter after silence (2 bars, 300 ms).
     * Stems keep their silence, alone or together, and all move by the one grid shift of the drums; a lone file with
     * the same 300 ms is trimmed as before.
     */
    static void kitStems() throws Exception {
        File root = java.nio.file.Files.createTempDirectory("trimtest").toFile(), kit = new File(root, "Song 120 BPM/Stems");
        int len = 30 * SR;
        float[] drums = java.util.Arrays.copyOf(track(120, 0.002, 0, false, 30, 3)[0], len);
        float[] pad = new float[len], late = new float[len];
        for (int i = 4 * SR; i < len; i++) pad[i] = (float) (0.3 * Math.sin(2 * Math.PI * 330 * i / SR)); // enters at bar 3
        for (int i = (int) (0.3 * SR); i < len; i++) late[i] = (float) (0.3 * Math.sin(2 * Math.PI * 220 * i / SR));
        List<File> st = List.of(in(kit, "Drums.wav", drums), in(kit, "Pad.wav", pad), in(kit, "Lead.wav", late));
        File lone = in(new File(root, "elsewhere"), "Lead.wav", late);
        check("kit: stems found, lone file not", Batch.stem(st.get(1)) && !Batch.stem(lone), null);
        check("kit: one group", Batch.groups(new ArrayList<>(st)).size() == 1, null);
        Batch.Settings set = new Batch.Settings(true, true, true, 80);
        Batch.prepare(st, set);
        Batch.Start one = null;
        for (File f : st) {
            Batch.Start r = Batch.start(f, set).get(30, java.util.concurrent.TimeUnit.SECONDS);
            check("kit: " + f.getName() + " keeps its silence", r.gap().samples() == 0 && r.gap().kind().contains("silence not trimmed"), r.gap());
            check("kit: " + f.getName() + " shares the group's grid", r.group() != null && (one == null || r.group() == one.group()), null);
            one = r;
        }
        double spb = 0.5;
        GridAlign.Result g = GridAlign.analyse(one.kicks(), t -> t / spb, b -> b * spb, 0);
        check("kit: group shift is the drums' 2 ms", near(g.shift(), 0.002, 0.0001), g.log());
        // the pad dropped alone: still a stem, same shift from the drum stem next to it
        Batch.Settings alone = new Batch.Settings(true, true, true, 81);
        Batch.Start p = Batch.start(st.get(1), alone).get(30, java.util.concurrent.TimeUnit.SECONDS);
        GridAlign.Result gp = GridAlign.analyse(p.kicks(), t -> t / spb, b -> b * spb, 0);
        check("kit: pad alone keeps 2 bars of silence, same shift", p.gap().samples() == 0 && gp.shift() == g.shift(), gp.log());
        Trim.Gap lg = Batch.start(lone, alone).get(30, java.util.concurrent.TimeUnit.SECONDS).gap();
        check("kit: a lone file is still trimmed", lg.samples() > 0.29 * SR && !lg.kind().startsWith("stems"), lg);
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
