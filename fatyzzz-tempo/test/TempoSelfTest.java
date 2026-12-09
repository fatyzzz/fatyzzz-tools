package io.github.fatyzzz.tempo.core;

import io.github.fatyzzz.transients.core.Detector;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Synthetic loops through the transients detector and Tempo.choose. Prints TEMPO_OK. */
public class TempoSelfTest {
    static final int SR = 44100;
    static int fails;
    static File dir;

    public static void main(String[] a) throws IOException {
        dir = Files.createTempDirectory("tempo-test").toFile();
        dir.deleteOnExit();
        names();
        acid();
        for (double bpm : new double[] {137, 128, 174, 90.5}) {
            int beats = 16;
            float[] loop = drums(bpm, beats, SR, 0, 0, 0);
            expect("exact " + bpm, run(bpm + "/a/loop.wav", loop, SR), bpm, 0.01);
            expect("tail 40ms " + bpm, run(bpm + "/b/loop.wav", pad(loop, 0, (int) (0.040 * SR)), SR), bpm, 0.01);
            expect("mp3 priming " + bpm, run(bpm + "/c/loop.mp3", pad(loop, 1105, 1000), SR), bpm, 0.01);
            float[] l48 = drums(bpm, beats, 48000, 0, 0, 0);
            expect("48k tail " + bpm, run(bpm + "/d/loop.wav", pad(l48, 0, (int) (0.040 * 48000)), 48000), bpm, 0.01);
            expect("30 s excerpt mid-bar " + bpm, run(bpm + "/e/x.wav", drums(bpm, 30 * bpm / 60, SR, 0.37, 0, 0), SR), bpm, 0.01);
            double est = estimateOnly(drums(bpm, 32, SR, 0, 0.002, 0));
            check("jitter 2 ms " + bpm + " -> " + est, Math.abs(est - bpm) < 0.05);
        }
        // bug shape: 16 beats of 137 plus 40.1 ms is what Bitwig turns into 136.22
        check("bitwig grid", Math.abs(60 * 16 / (16 * 60 / 137.0 + 0.0401) - 136.22) < 0.01);
        expect("hats only 128", run("f/hats.wav", drums(128, 16, SR, 0, 0, 2), SR), 128, 0.01);
        expect("174 not 87", run("g/dnb.wav", drums(174, 32, SR, 0, 0, 0), SR), 174, 0.01);
        stems();
        Tempo.Result pad = run("h/pad.wav", sinePad((int) (SR * 7.77)), SR);
        check("pad falls back: " + pad, pad.bpm() < 0);
        // no onset tempo, but exactly 16 beats of a whole BPM: a loop (sample-pack pads, risers, sparse stems)
        expect("pad of exactly 4 bars at 120", run("h2/pad.wav", sinePad(SR * 8), SR), 120, 0.001);
        float[] two = new float[(int) Math.round(8 * 60 / 128.0 * SR)];
        hit(two, SR, 0, 0, 0.9);
        hit(two, SR, 4 * 60 / 128.0, 0, 0.9);
        expect("two hits, exactly 8 beats of 128", run("h3/two.wav", two, SR), 128, 0.001);
        // corpus: a loose onset tempo the file isn't a whole number of beats of was wrong half the time: Bitwig decides
        float[] loose = new float[(int) (7.3 * SR)];
        Random lr = new Random(3);
        for (int i = 0; i < 14; i++) hit(loose, SR, lr.nextDouble() * 7.2, i % 3, 0.3 + 0.6 * lr.nextDouble());
        Tempo.Result lo = run("h4/loose.wav", loose, SR);
        check("random hits off the length abstain: " + lo, lo.bpm() < 0);
        Tempo.Result tight = run("h5/tight.wav", drums(128, 15.5, SR, 0, 0, 0), SR);
        check("tight off the length kept: " + tight, tight.bpm() == 128);
        // corpus: soft synth lines read 5:4 / 4:3 off their onsets; the tempogram's long multiples keep the beat
        float[] soft = new float[(int) Math.round(16 * 60 / 112.0 * SR)];
        int[] notes = {0, 3, 7, 3, 10, 7, 3, 0};
        for (int i = 0; i < 32; i++) {
            int at = (int) Math.round(i * 30 / 112.0 * SR), len = (int) (30 / 112.0 * SR);
            double f = 220 * Math.pow(2, notes[i % 8] / 12.0);
            for (int j = 0; j < len && at + j < soft.length; j++)
                soft[at + j] += (float) (0.3 * Math.min(1, j / (0.04 * SR)) * Math.exp(-j / (0.15 * SR)) * Math.sin(2 * Math.PI * f * j / SR));
        }
        double tg = Tempogram.best(Tempogram.novelty(soft, SR), 70, 180, 140, 1);
        check("soft synth 8ths 112 -> " + tg, Math.abs(tg - 112) <= 0.6);
        // corpus: a 2-beat fill read 121.5 for 120; tempogram + onset refinement is exact on short files too
        float[] fill = drums(120, 4, SR, 0, 0, 0);
        List<Detector.Onset> fo = Detector.detect(new float[][] {fill}, SR, new Detector.Params());
        double[] ftT = new double[fo.size()], ftS = new double[fo.size()];
        for (int i = 0; i < ftT.length; i++) { ftT[i] = fo.get(i).time(); ftS[i] = fo.get(i).strength(); }
        double ft = Tempo.refine(ftT, ftS, Tempogram.best(Tempogram.novelty(fill, SR), 70, 180, 140, 1), new Tempo.Params());
        check("1-bar fill 120 -> " + ft, Math.abs(ft - 120) < 0.3);
        // corpus: 70/140 and 90/180 loops whose length fits both octaves are labelled in [88, 176); 172 DnB stays
        double[] g = new double[16], w = new double[16];
        for (int i = 0; i < 16; i++) { g[i] = i * 60 / 70.0; w[i] = 1; }
        check("loop 70 folds to 140", Tempo.foldLoop(70, 16 * 60 / 70.0, g, w) == 140);
        for (int i = 0; i < 16; i++) g[i] = i * 60 / 90.0;
        check("loop 180 folds to 90", Tempo.foldLoop(180, 16 * 60 / 90.0, g, w) == 90);
        for (int i = 0; i < 16; i++) g[i] = i * 60 / 172.0;
        check("loop 172 stays", Tempo.foldLoop(172, 16 * 60 / 172.0, g, w) == 172);
        // a song over LOOP_MAX_S: the import path analyses its middle window, same tempo as the whole
        float[] song = drums(124, 400, SR, 0, 0.002, 0);
        Tempo.Result sw = Tempo.detect(null, "song.wav", song, SR, new Tempo.Params());
        check("song window 124 -> " + sw, Math.abs(sw.bpm() - 124) < 0.3);
        // long files: excerpts spread over the file minus intro/outro, the loudest kept in time order (a breakdown is skipped)
        double[] c = Excerpts.candidates(240);
        check("excerpts skip intro and outro", c.length == Excerpts.CANDIDATES && c[0] == 240 * Excerpts.EDGE
                && c[c.length - 1] + Excerpts.LEN_S <= 240 * (1 - Excerpts.EDGE) + 1e-9 && c[1] > c[0]);
        check("excerpts of a short song stay inside it", Excerpts.candidates(30)[0] >= 0 && Excerpts.candidates(30)[4] + Excerpts.LEN_S <= 30);
        check("excerpts pick the loud ones, in time order", Arrays.equals(Excerpts.pick(new double[] {0.3, 0.05, 0.4, 0.35, 0.1}), new int[] {0, 2, 3}));
        // ours after the import: only onto a still stretched event whose warp is what the import gave it, only when different
        double[] warp = {1, 0, 0.48, 7.7};
        check("late: unchanged event gets ours", Tempo.lateApply(warp, warp.clone(), 101, 101.003));
        check("late: same as Bitwig's, no change", !Tempo.lateApply(warp, warp.clone(), 101, 101.0002));
        check("late: user changed the tempo", !Tempo.lateApply(warp, new double[] {1, 0, 0.5, 8}, 101, 101.003));
        check("late: user turned stretch off", !Tempo.lateApply(warp, new double[] {0, 0, 0.48, 7.7}, 101, 101.003));
        check("late: imported unstretched", !Tempo.lateApply(new double[] {0, 0, 0.48, 7.7}, new double[] {0, 0, 0.48, 7.7}, 101, 101.003));
        check("late: no tempo of ours", !Tempo.lateApply(warp, warp.clone(), -1, 101.003));
        // a late map: only the placed copy of an event gets it, never its unplaced source too; none placed: all
        Object src = "source", copy = "copy";
        check("map late: only the placed copy", TempoMap.lateTargets(List.of(src, copy), e -> e == copy).equals(List.of(copy)));
        check("map late: none placed, all", TempoMap.lateTargets(List.of(src), e -> false).equals(List.of(src)));
        TempoMapTest.run();
        ProjectTempoTest.run();
        check("PcmFile vs javax.sound " + pcmVsJavax(), pcmVsJavax() == null);
        if (fails > 0) { System.out.println("TEMPO_FAILED " + fails); System.exit(1); }
        double[] none = {};
        check("name 140 on a 16-beat 110 loop is wrong", Tempo.nameWrong(140, 110, "loop length", 8.7386, none, none));
        check("name kept: octave", !Tempo.nameWrong(140, 70, "loop length", 13.714, none, none));
        check("name kept: near tempo", !Tempo.nameWrong(102, 100, "loop length", 9.6, none, none));
        check("name kept: 5:4", !Tempo.nameWrong(140, 112, "loop length", 8.571, none, none));
        check("name kept: whole bars at the name's tempo", !Tempo.nameWrong(140, 110, "loop length", 6.857, none, none));
        check("name kept: audio tempo not from the length", !Tempo.nameWrong(140, 110, "onsets", 8.7386, none, none));
        System.out.println("TEMPO_OK");
    }

    static void stems() {
        double bpm = 137, beat = 60 / bpm;
        int len = (int) Math.round(16 * beat * SR);
        // a stem whose first bar is silent keeps the full length's tempo
        float[] lead = fit(cat(new float[(int) Math.round(4 * beat * SR)], drums(bpm, 12, SR, 0, 0, 0)), len);
        expect("stem, 1 bar of silence", run("s1/bass.wav", lead, SR), bpm, 0.01);
        // pickup: a 16th fill one beat before the loop's 16 beats
        float[] fill = new float[(int) Math.round(beat * SR)];
        for (int i = 0; i < 4; i++) hit(fill, SR, i * beat / 4, 1, 0.5);
        expect("pickup loop", run("s2/pickup.wav", cat(fill, drums(bpm, 16, SR, 0, 0, 0)), SR), bpm, 0.01);
        // four stems of one length, different silence; the last one only hits each downbeat from bar 3
        float[] whole = new float[len];
        for (int b = 8; b < 16; b += 4) hit(whole, SR, b * beat, 0, 0.9);
        float[][] st = {drums(bpm, 16, SR, 0, 0, 0), lead, fit(cat(new float[(int) Math.round(8 * beat * SR)], drums(bpm, 8, SR, 0, 0, 2)), len), whole};
        double first = run("s3/a.wav", st[0], SR).bpm();
        for (int i = 1; i < st.length; i++) {
            Tempo.Result r = run("s3/" + (char) ('a' + i) + ".wav", st[i], SR);
            check("stem " + i + " same tempo: " + r, r.bpm() == first);
        }
        check("stems at 137: " + first, first == bpm);
    }

    static void names() {
        String[][] strong = {{"Loop_137bpm.wav", "137"}, {"drums 137 BPM.wav", "137"}, {"bpm137_fill.wav", "137"},
                {"Kit 128.5bpm.aif", "128.5"}, {"174_BPM_break.flac", "174"}, {"Take 2.wav", "-1"}, {"44k_24bit_loop.wav", "-1"}};
        for (String[] c : strong) check("name " + c[0], Meta.strongName(c[0]) == Double.parseDouble(c[1]));
        check("weak kit_137_Am", Meta.weakName("kit_137_Am.wav", 136.4) == 137);
        check("weak half", Meta.weakName("break_87_x.wav", 174.2) == 87);
        check("weak far", Meta.weakName("kit_137_Am.wav", 120) == -1);
        check("weak rate", Meta.weakName("44k_24bit_96.wav", 44.2) == -1);
        check("weak bit", Meta.weakName("loop 24bit.wav", 120) == -1);

        // folder names, nearest first; a tempo range isn't a hint; the file's own name wins
        Tempo.Params p = new Tempo.Params();
        File kit = new File("/x/Kits 140 BPM/1. Song 150 BPM [F]/Stems");
        check("folder hint", Tempo.meta(new File(kit, "Bass 1(intro).wav"), "Bass 1(intro).wav", 25.6, p).bpm() == 150);
        check("folder hint source", Tempo.meta(new File(kit, "Drums.wav"), "Drums.wav", 25.6, p).source().equals("name"));
        check("file name over folder", Tempo.meta(new File(kit, "fx 128bpm.wav"), "fx 128bpm.wav", 0, p).bpm() == 128);
        check("range folder no hint", Tempo.meta(new File("/x/120-130 BPM/Loops/a.wav"), "a.wav", 0, p) == null);
        check("folders 3 up", Tempo.meta(new File("/x/150 BPM/a/b/c/d.wav"), "d.wav", 0, p) == null);
        p.useName = false;
        check("folder hint off with names", Tempo.meta(new File(kit, "Drums.wav"), "Drums.wav", 0, p) == null);
        check("weak folder number", Meta.weakName("Song_150_F", 149.9) == 150);

        // a group Bitwig mixes and analyses as one: the tempo most members carry
        p.useName = true;
        Tempo.Result g = Tempo.groupMeta(List.of(new File("/x/a/Lead 140bpm.wav"), new File("/x/a/Pad 150bpm.wav"),
                new File("/x/a/Bass 150 BPM.wav"), new File("/x/a/Vox.wav")), 0, p);
        check("group majority: " + g, g != null && g.bpm() == 150);
        check("group tie: first", Tempo.groupMeta(List.of(new File("/x/a/b 140bpm.wav"), new File("/x/a/c 150bpm.wav")), 0, p).bpm() == 140);
        check("group via folder", Tempo.groupMeta(List.of(new File(kit, "Screech.wav"), new File(kit, "Tonal Bass F Lead.wav")), 0, p).bpm() == 150);
        check("group no hint", Tempo.groupMeta(List.of(new File("/x/a/Vox.wav"), new File("/x/a/Pad.wav")), 0, p) == null);
    }

    static void acid() throws IOException {
        double dur = 16 * 60 / 137.0;
        check("acid beats", Math.abs(Meta.acid(wav("beats.wav", 0, 16, 0f), dur) - 137) < 1e-9);
        check("acid tempo", Meta.acid(wav("tempo.wav", 0, 0, 137f), dur) == 137);
        check("acid one-shot", Meta.acid(wav("oneshot.wav", 1, 16, 137f), dur) == -1);
        check("no acid", Meta.acid(wav("plain.wav", -1, 0, 0f), dur) == -1);
        Tempo.Result r = Tempo.choose(wav("t.wav", 0, 0, 137f), "t.wav", drums(120, 8, SR, 0, 0, 0), SR, List.of(), new Tempo.Params());
        check("acid wins: " + r, r.bpm() == 137);
    }

    /** A tiny WAV with a "LIST" chunk, then an acid chunk (flags -1: none), then data. */
    static File wav(String name, int flags, int beats, float tempo) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(200).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(0).put("WAVE".getBytes());
        b.put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1).putInt(SR).putInt(2 * SR).putShort((short) 2).putShort((short) 16);
        b.put("LIST".getBytes()).putInt(3).put(new byte[] {1, 2, 3, 0});
        if (flags >= 0) b.put("acid".getBytes()).putInt(24).putInt(flags).putShort((short) 60).putShort((short) 0x8000).putFloat(0)
                .putInt(beats).putShort((short) 4).putShort((short) 4).putFloat(tempo);
        b.put("data".getBytes()).putInt(4).putInt(0);
        b.putInt(4, b.position() - 8);
        File f = new File(dir, name);
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(b.array(), 0, b.position()); }
        f.deleteOnExit();
        return f;
    }

    static Tempo.Result run(String path, float[] x, int sr) {
        List<Detector.Onset> on = Detector.detect(new float[][] {x}, sr, new Detector.Params());
        File f = new File(dir, path);
        return Tempo.choose(f, f.getName(), x, sr, on, new Tempo.Params());
    }

    static double estimateOnly(float[] x) {
        List<Detector.Onset> on = Detector.detect(new float[][] {x}, SR, new Detector.Params());
        double[] t = new double[on.size()], s = new double[on.size()];
        for (int i = 0; i < t.length; i++) { t[i] = on.get(i).time(); s[i] = on.get(i).strength(); }
        return Tempo.estimate(t, s, 70, 180);
    }

    /**
     * beats of a drum pattern (kick 1/3, snare 2/4, hats on 8ths, ghost 16ths at -12 dB), starting `phase` beats into the
     * bar; jitter: random timing error (s); mode 2: hats on 8ths only. The audio ends exactly after `beats` beats and has
     * a -100 dBFS noise floor (real files never decay to exact zeros).
     */
    static float[] drums(double bpm, double beats, int sr, double phase, double jitter, int mode) {
        double beat = 60 / bpm;
        float[] x = new float[(int) Math.round(beats * beat * sr)];
        Random r = new Random(7);
        for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * 1e-5); // about -100 dBFS noise floor
        for (int k = 0; k < Math.ceil(beats * 4) + 1; k++) {
            double pos = phase + k / 4.0, t = (k / 4.0) * beat + (jitter > 0 ? (r.nextDouble() * 2 - 1) * jitter : 0);
            int sixteenth = (int) Math.round(pos * 4) % 16;
            if (t < 0) continue;
            if (mode == 2) { if (sixteenth % 2 == 0) hit(x, sr, t, 2, 0.4); continue; }
            if (sixteenth == 0 || sixteenth == 8) hit(x, sr, t, 0, 0.9);
            if (sixteenth == 4 || sixteenth == 12) hit(x, sr, t, 1, 0.7);
            hit(x, sr, t, 2, sixteenth % 2 == 0 ? 0.3 : 0.075);
        }
        return x;
    }

    /** kind 0 kick, 1 snare, 2 hat. Cut at the end of x. */
    static void hit(float[] x, int sr, double at, int kind, double amp) {
        Random r = new Random(Math.round(at * 1000) * 31 + kind);
        int s = (int) Math.round(at * sr), len = (int) ((kind == 0 ? 0.3 : kind == 1 ? 0.15 : 0.05) * sr);
        double prev = 0;
        for (int i = 0; i < len && s + i < x.length; i++) {
            double t = i / (double) sr, att = Math.min(1, i / (0.0005 * sr)), v;
            if (kind == 0) v = Math.exp(-t / 0.08) * Math.sin(2 * Math.PI * 60 * t * (1 + 2 * Math.exp(-t / 0.01)));
            else if (kind == 1) v = Math.exp(-t / 0.04) * (0.6 * r.nextGaussian() * 0.5 + 0.4 * Math.sin(2 * Math.PI * 190 * t));
            else { double n = r.nextGaussian(); v = Math.exp(-t / 0.012) * (n - prev) * 0.5; prev = n; }
            x[s + i] += (float) (amp * att * v);
        }
    }

    static float[] sinePad(int n) {
        float[] x = new float[n];
        for (int i = 0; i < n; i++) x[i] = (float) (0.3 * Math.sin(2 * Math.PI * 220 * i / SR) * Math.min(1, i / (SR * 2.0)));
        return x;
    }

    static float[] pad(float[] x, int head, int tail) {
        float[] y = new float[head + x.length + tail];
        System.arraycopy(x, 0, y, head, x.length);
        return y;
    }

    static float[] cat(float[] a, float[] b) {
        float[] y = new float[a.length + b.length];
        System.arraycopy(a, 0, y, 0, a.length);
        System.arraycopy(b, 0, y, a.length, b.length);
        return y;
    }

    static float[] fit(float[] x, int n) {
        return java.util.Arrays.copyOf(x, n);
    }

    static void expect(String what, Tempo.Result r, double want, double tol) {
        check(what + ": " + r, Math.abs(r.bpm() - want) < tol);
    }

    static void check(String what, boolean ok) {
        if (!ok) fails++;
        System.out.println((ok ? "ok   " : "FAIL ") + what);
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
