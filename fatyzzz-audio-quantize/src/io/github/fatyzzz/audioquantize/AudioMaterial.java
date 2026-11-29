package io.github.fatyzzz.audioquantize;

import bitwig.obf.anN; // a loaded sample: Bqk() disposed, dvk().Gef(File) the native decoder for the file it decodes
import bitwig.obf.poA;
import com.bitwig.flt.document.core.master.fRJ; // an event's sample ref: tWW() file, JTf() loaded sample
import com.bitwig.samplefile.Mlq;
import com.bitwig.samplefile.YEs; // native frame reader: MgQ() channels, BBg() rate, Gef() length known, sCA() frames, Gef(float[],int) read
import io.github.fatyzzz.audioquantize.core.Material;
import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Material.percussive on an event's audio file, decoded with Bitwig's native decoder (as fatyzzz-slice's SliceAudio)
 * and kept per file and playing range (a Boolean each). Null when there's no loaded sample to read or the file is over
 * 10 minutes. Only the part the event plays is scored (Material.part) when it's known and clearly shorter than the file.
 */
final class AudioMaterial {
    private AudioMaterial() {}

    private static final int MAX_FRAMES = 48000 * 60 * 10;
    private static final Map<String, Boolean> DONE = new ConcurrentHashMap<>();

    /** range: the file seconds the event plays, or null for the whole file. */
    static Boolean percussive(poA ev, double[] range) {
        fRJ ref = ev.GKF();
        File f = ref == null ? null : ref.tWW();
        anN sample = ref == null ? null : ref.JTf();
        if (f == null || !f.isFile() || sample == null || sample.Bqk()) return null;
        String key = f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified()
                + (range == null ? "" : String.format("|%.3f-%.3f", range[0], range[1]));
        Boolean p = DONE.get(key);
        if (p != null) return p;
        try {
            Mlq src = sample.dvk().Gef(f);
            if (!src.Gef().isFile()) return null;
            try (YEs r = src.beI()) {
                int ch = r.MgQ(), rate = r.BBg();
                long frames = r.Gef() ? r.sCA() : -1;
                if (ch < 1 || rate < 1 || frames > MAX_FRAMES) return null;
                float[] m = new float[(int) Math.max(1, frames < 0 ? 1 << 20 : frames)];
                float[] buf = new float[4096 * ch];
                int n = 0;
                for (int got; (got = r.Gef(buf, 4096)) > 0; ) {
                    if (n + got > m.length) {
                        if (m.length >= MAX_FRAMES) return null;
                        m = java.util.Arrays.copyOf(m, Math.min(MAX_FRAMES, Math.max(m.length * 2, n + got)));
                    }
                    for (int i = 0; i < got; i++) {
                        float s = 0;
                        for (int c = 0; c < ch; c++) s += buf[i * ch + c];
                        m[n++] = Float.isFinite(s) ? s / ch : 0;
                    }
                }
                if (n == 0) return null;
                float[] all = java.util.Arrays.copyOf(m, n), part = range == null ? all : Material.part(all, rate, range[0], range[1]);
                p = Material.percussive(part, rate);
                if (part != all) AudioQuantizer.LOG.log(String.format("Auto warp mode: scored %.2f..%.2f s of %.2f s", range[0], range[1], n / (double) rate));
            }
        } catch (Exception | LinkageError e) {
            AudioQuantizer.LOG.log("Auto warp mode: couldn't read " + f + ", onset rate used: " + e);
            return null;
        }
        DONE.put(key, p);
        return p;
    }
}
