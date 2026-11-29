package io.github.fatyzzz.trim;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

/**
 * Reads the encoder delay a decoder leaves in the audio. Bitwig decodes MP3/AAC with ffmpeg's defaults, which skip
 * the delay only when the file says how long it is (LAME/Lavf/Lavc info tag in MP3, edit list or iTunSMPB in MP4).
 * Without that, the delay stays in what Bitwig plays.
 */
final class CodecGap {
    private CodecGap() {}

    /** LAME's 576-sample encoder delay plus the MP3 decoder's 529: what ffmpeg leaves without an info tag (measured). */
    static final int MP3_GAP = 576 + 529;
    /** AAC encoder delay of ffmpeg's and FAAC's encoders (measured for ffmpeg's), and of Apple's (in M4A Apple writes iTunSMPB). */
    static final int AAC_GAP = 1024, APPLE_AAC_GAP = 2112;

    /**
     * Whether a decoded ADTS AAC is Apple's: ffmpeg's decode of it starts with 1984 to 1990 exact zeros (Apple's
     * priming; 75% of Apple-made files in the corpus test, 1 in 587 of ffmpeg's, and that one only had dither up to 2112).
     */
    static boolean appleAac(float[][] ch) {
        int z = 0;
        while (z < ch[0].length && zero(ch, z)) z++;
        return z >= 1984 && z <= 1990 && z < ch[0].length;
    }

    private static boolean zero(float[][] ch, int i) {
        for (float[] c : ch) if (c[i] != 0) return false;
        return true;
    }

    private static final int[] AAC_RATES = {96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350};

    /** The gap from the file's headers, Trim.Gap.NONE when there is none or the format isn't MP3/AAC. */
    static Trim.Gap header(File f) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            byte[] head = read(in, 0, 12);
            if (head.length >= 8 && ascii(head, 4, 4).equals("ftyp")) return mp4(in);
            long start = 0;
            if (head.length >= 10 && ascii(head, 0, 3).equals("ID3")) // ID3v2: syncsafe size after a 10-byte header
                start = 10 + ((head[6] & 0x7f) << 21 | (head[7] & 0x7f) << 14 | (head[8] & 0x7f) << 7 | head[9] & 0x7f)
                        + ((head[5] & 0x10) != 0 ? 10 : 0);
            return mpeg(read(in, start, 8192));
        }
    }

    /**
     * MP3 (first frame and its info tag) or ADTS AAC, from the bytes at the first frame. The frame must come first
     * (after zero padding): scanning further would find frame-like bytes inside WAV, AIFF, FLAC... and shift them.
     */
    // shortcut: an MP3 with junk between the ID3 tag and the first frame is left alone; scan with a check of the
    // next frame header if such files show up
    static Trim.Gap mpeg(byte[] b) {
        int i = 0;
        while (i < b.length && b[i] == 0) i++;
        if (i + 4 <= b.length && (b[i] & 0xff) == 0xff) {
            int b1 = b[i + 1] & 0xff, b2 = b[i + 2] & 0xff, b3 = b[i + 3] & 0xff;
            if ((b1 & 0xf6) == 0xf0) { // ADTS: sync, layer 0
                int sr = (b2 >> 2) & 0xf;
                return sr < AAC_RATES.length ? new Trim.Gap(AAC_GAP, AAC_RATES[sr], "aac-adts") : Trim.Gap.NONE;
            }
            int version = (b1 >> 3) & 3, layer = (b1 >> 1) & 3, rate = (b2 >> 2) & 3, bitrate = b2 >> 4;
            if ((b1 & 0xe0) != 0xe0 || version == 1 || layer != 1 || rate == 3 || bitrate == 0 || bitrate == 15) return Trim.Gap.NONE;
            int sr = new int[] {44100, 48000, 32000}[rate] >> (version == 3 ? 0 : version == 2 ? 1 : 2);
            boolean mono = (b3 >> 6) == 3;
            int tag = i + 4 + (version == 3 ? (mono ? 17 : 32) : (mono ? 9 : 17));
            if (tag + 4 <= b.length && (ascii(b, tag, 4).equals("Xing") || ascii(b, tag, 4).equals("Info"))) {
                int flags = b[tag + 7] & 0xff, v = tag + 8;
                if ((flags & 1) != 0) v += 4;
                if ((flags & 2) != 0) v += 4;
                if ((flags & 4) != 0) v += 100;
                if ((flags & 8) != 0) v += 4;
                String enc = v + 4 <= b.length ? ascii(b, v, 4) : "";
                // ffmpeg skips the delay (start_pad + 529) exactly for these encoder strings
                if (enc.equals("LAME") || enc.equals("Lavf") || enc.equals("Lavc")) return new Trim.Gap(0, sr, "mp3-gapless");
            }
            // shortcut: an MP3 without LAME's tag (VBRI, plain Xing or none) is assumed to have LAME's delay
            return new Trim.Gap(MP3_GAP, sr, "mp3-no-info-tag");
        }
        return Trim.Gap.NONE;
    }

    /** MP4/M4A: AAC (mp4a) whose edit list doesn't skip the priming and with no iTunSMPB. */
    private static Trim.Gap mp4(RandomAccessFile in) throws IOException {
        long pos = 0, len = in.length();
        while (pos + 8 <= len) {
            byte[] h = read(in, pos, 16);
            long size = u32(h, 0);
            String type = ascii(h, 4, 4);
            int hdr = 8;
            if (size == 1) { size = u32(h, 8) << 32 | u32(h, 12); hdr = 16; } else if (size == 0) size = len - pos;
            if (size < hdr) break;
            if (type.equals("moov")) {
                if (size > 64 << 20) return Trim.Gap.NONE;
                return moov(read(in, pos + hdr, (int) (size - hdr)));
            }
            pos += size;
        }
        return Trim.Gap.NONE;
    }

    // shortcut: finds mp4a, elst and iTunSMPB by their four-character codes in moov instead of walking the box tree;
    // a walk is needed if a file with several tracks shows up
    static Trim.Gap moov(byte[] m) {
        int a = find(m, "mp4a");
        if (a < 4 || a + 30 > m.length) return Trim.Gap.NONE; // not AAC (ALAC, ...): no priming
        int sr = (m[a + 28] & 0xff) << 8 | m[a + 29] & 0xff;
        if (find(m, "iTunSMPB") >= 0) return new Trim.Gap(0, sr, "aac-gapless");
        int e = find(m, "elst");
        if (e >= 0 && e + 5 <= m.length) { // u32 reads 0 past the end
            long mediaTime = m[e + 4] == 1 ? u32(m, e + 20) << 32 | u32(m, e + 24) : (int) u32(m, e + 16);
            if (mediaTime > 0) return new Trim.Gap(0, sr, "aac-gapless");
        }
        return new Trim.Gap(AAC_GAP, sr, "aac-mp4-no-edit-list");
    }

    /**
     * A gap baked into PCM (a WAV made from an MP3). First the frame grid ({@link #rawMp3Decode}): a raw decode of a
     * tagless MP3 whose first 1105 samples are at least 10 dB under the 2048 after them gives 1105, however soft the
     * start. A decode of Apple's AAC (see {@link #appleAac}) gives 2112. Else the music must start exactly at a known delay K: 1105 (ffmpeg's or Bitwig's decode of a tagless
     * MP3) or 576 (LAME's own decoder). At K the energy rises at least 15 dB (25 dB for 576) over 256 samples and
     * 6 dB over 16, the sharpest 16-sample rise from K−48 to K+128 is within 8 samples of K (576: 4), and the 256
     * samples from K are above −40 dB. Tuned on the sample-pack corpus (test/corpus): no trims on 3038 original
     * WAV/AIFFs, about 3 in 4 ffmpeg-made WAVs found, all exact. Delays longer than maxMs aren't tried. AAC's 1024
     * is left out: too close to 1105 to tell apart.
     */
    static int pcm(float[][] ch, int sr, double maxMs) {
        int len = ch[0].length;
        double[] c = new double[len + 1]; // prefix sums of the energy, scaled as a stereo sum
        for (int i = 0; i < len; i++) {
            double e = 0;
            for (float[] x : ch) if (Float.isFinite(x[i])) e += x[i] * (double) x[i];
            c[i + 1] = c[i] + e * 2 / ch.length;
        }
        if (APPLE_AAC_GAP <= maxMs * sr / 1000 && appleAac(ch)) return APPLE_AAC_GAP; // none of 3038 corpus originals starts with 1900 to 2200 zeros
        if (MP3_GAP <= maxMs * sr / 1000 && MP3_GAP + 2048 <= len && rawMp3Decode(ch, sr)
                && 10 * Math.log10((c[MP3_GAP] / MP3_GAP + 1e-20) / ((c[MP3_GAP + 2048] - c[MP3_GAP]) / 2048 + 1e-20)) <= -10)
            return MP3_GAP; // the part before the delay is quiet, so nobody cut the decode's start
        for (int[] k : new int[][] {{1105, 15, 8}, {576, 25, 4}}) {
            int K = k[0];
            if (K > maxMs * sr / 1000 || K + 256 > len) continue;
            if (rise(c, K, 256) < k[1] || rise(c, K, 16) < 6 || 10 * Math.log10((c[K + 256] - c[K]) / 256 + 1e-20) < -40) continue;
            int best = K - 48;
            for (int j = K - 48; j <= K + 128; j++) if (rise(c, j, 16) > rise(c, best, 16)) best = j;
            if (Math.abs(best - K) <= k[2]) return K;
        }
        return 0;
    }

    /**
     * Whether PCM samples are an MP3 decoded without skipping the delay (ffmpeg's or Bitwig's decode of a tagless MP3),
     * from the codec's frame grid: re-analysed with MP3's own filterbank (polyphase + 18-line MDCT) on the grid of a
     * raw decode, the bins the encoder quantized to zero come back near zero; on any other alignment they are smeared.
     * The share of bins over 30 dB under their subband's mean (subbands 4 to 21) at that alignment is compared with
     * 34 other alignments; z of at least 10 counts (original WAV/AIFFs in the corpus stay under 4). Needs 20000 samples.
     */
    static boolean rawMp3Decode(float[][] ch, int sr) {
        int len = Math.min(ch[0].length, (int) (1.2 * sr));
        if (len < 20000) return false;
        double[] x = new double[len];
        for (float[] c : ch) for (int i = 0; i < len; i++) if (Float.isFinite(c[i])) x[i] += c[i] / (double) ch.length;
        double[] score = new double[36];
        for (int qi = 0; qi < 2; qi++) {
            double[][] sub = subbands(x, qi == 0 ? 1 : 16);
            for (int g = 0; g < 18; g++) score[qi * 18 + g] = holes(sub, g);
        }
        // score[0] is phase 1 (the raw decode), score[19] phase 48 (LAME's decoder or a gapless decode): neither is a reference
        double[] ref = new double[34];
        for (int i = 0, j = 0; i < 36; i++) if (i != 0 && i != 19) ref[j++] = score[i];
        java.util.Arrays.sort(ref);
        double med = (ref[16] + ref[17]) / 2, mean = 0, var = 0;
        for (double r : ref) mean += r / 34;
        for (double r : ref) var += (r - mean) * (r - mean) / 34;
        return (score[0] - med) / Math.max(Math.sqrt(var), 2e-3) >= 10;
    }

    private static final double[] WINDOW = new double[512];
    private static final double[][] COS = new double[32][64], MDCT = new double[18][36];
    private static final double[] CS = new double[8], CA = new double[8];
    static {
        int[] enwindow = { // MPEG audio analysis window (ISO 11172-3 C[0..256] times 65536)
        0, -1, -1, -1, -1, -1, -1, -2, -2, -2, -2, -3, -3, -4, -4, -5, -5, -6, -7, -7, -8, -9, -10, -11, -13, -14, -16,
        -17, -19, -21, -24, -26, -29, -31, -35, -38, -41, -45, -49, -53, -58, -63, -68, -73, -79, -85, -91, -97, -104,
        -111, -117, -125, -132, -139, -147, -154, -161, -169, -176, -183, -190, -196, -202, -208, 213, 218, 222, 225,
        227, 228, 228, 227, 224, 221, 215, 208, 200, 189, 177, 163, 146, 127, 106, 83, 57, 29, -2, -36, -72, -111, -153,
        -197, -244, -294, -347, -401, -459, -519, -581, -645, -711, -779, -848, -919, -991, -1064, -1137, -1210, -1283,
        -1356, -1428, -1498, -1567, -1634, -1698, -1759, -1817, -1870, -1919, -1962, -2001, -2032, -2057, -2075, -2085,
        -2087, -2080, -2063, 2037, 2000, 1952, 1893, 1822, 1739, 1644, 1535, 1414, 1280, 1131, 970, 794, 605, 402, 185,
        -45, -288, -545, -814, -1095, -1388, -1692, -2006, -2330, -2663, -3004, -3351, -3705, -4063, -4425, -4788,
        -5153, -5517, -5879, -6237, -6589, -6935, -7271, -7597, -7910, -8209, -8491, -8755, -8998, -9219, -9416, -9585,
        -9727, -9838, -9916, -9959, -9966, -9935, -9863, -9750, -9592, -9389, -9139, -8840, -8492, -8092, -7640, -7134,
        6574, 5959, 5288, 4561, 3776, 2935, 2037, 1082, 70, -998, -2122, -3300, -4533, -5818, -7154, -8540, -9975,
        -11455, -12980, -14548, -16155, -17799, -19478, -21189, -22929, -24694, -26482, -28289, -30112, -31947, -33791,
        -35640, -37489, -39336, -41176, -43006, -44821, -46617, -48390, -50137, -51853, -53534, -55178, -56778, -58333,
        -59838, -61289, -62684, -64019, -65290, -66494, -67629, -68692, -69679, -70590, -71420, -72169, -72835, -73415,
        -73908, -74313, -74630, -74856, -74992, 75038
        };
        for (int i = 0; i <= 256; i++) {
            WINDOW[i] = enwindow[i] / 65536.0;
            if (i > 0) WINDOW[512 - i] = (i & 63) != 0 ? -WINDOW[i] : WINDOW[i];
        }
        for (int k = 0; k < 32; k++) for (int i = 0; i < 64; i++) COS[k][i] = Math.cos((2 * k + 1) * (i - 16) * Math.PI / 64);
        for (int k = 0; k < 18; k++) for (int i = 0; i < 36; i++)
            MDCT[k][i] = Math.cos(Math.PI / 72 * (2 * i + 1 + 18) * (2 * k + 1)) * Math.sin(Math.PI / 36 * (i + 0.5));
        double[] c = {-0.6, -0.535, -0.33, -0.185, -0.095, -0.041, -0.0142, -0.0037};
        for (int i = 0; i < 8; i++) { CS[i] = 1 / Math.sqrt(1 + c[i] * c[i]); CA[i] = c[i] * CS[i]; }
    }

    /** MPEG polyphase analysis of x from sample q: [time][32 subbands], odd samples of odd subbands negated. */
    private static double[][] subbands(double[] x, int q) {
        int n = (x.length - q - 512) / 32;
        double[][] s = new double[Math.max(0, n)][32];
        double[] y = new double[64];
        for (int t = 0; t < n; t++) {
            java.util.Arrays.fill(y, 0);
            int base = q + t * 32 + 511;
            for (int i = 0; i < 512; i++) y[i & 63] += x[base - i] * WINDOW[i];
            for (int k = 0; k < 32; k++) {
                double v = 0;
                for (int i = 0; i < 64; i++) v += COS[k][i] * y[i];
                s[t][k] = (t & 1) == 1 && (k & 1) == 1 ? -v : v;
            }
        }
        return s;
    }

    /** Share of near-zero hybrid bins with granules starting at subband sample g (see rawMp3Decode). */
    private static double holes(double[][] s, int g) {
        int frames = (s.length - g - 36) / 18;
        double[][] X = new double[32][18];
        long low = 0, all = 0;
        for (int f = 0; f < frames; f++) {
            int t0 = g + f * 18;
            double total = 0;
            for (int sb = 0; sb < 32; sb++) for (int k = 0; k < 18; k++) {
                double v = 0;
                for (int i = 0; i < 36; i++) v += MDCT[k][i] * s[t0 + i][sb];
                X[sb][k] = v;
            }
            for (int i = 0; i < 8; i++) for (int sb = 1; sb < 32; sb++) { // the encoder's alias reduction
                double bu = X[sb - 1][17 - i], bd = X[sb][i];
                X[sb - 1][17 - i] = bu * CS[i] + bd * CA[i];
                X[sb][i] = bd * CS[i] - bu * CA[i];
            }
            for (double[] r : X) for (double v : r) total += v * v;
            if (total / 576 <= 1e-10) continue;
            for (int sb = 4; sb < 22; sb++) {
                double e = 0;
                for (double v : X[sb]) e += v * v;
                e /= 18;
                for (double v : X[sb]) if (v * v < e * 1e-4) low++;
                all += 18;
            }
        }
        return all == 0 ? 0 : low / (double) all;
    }

    /** dB from the w samples before i to the w samples from i. */
    private static double rise(double[] c, int i, int w) {
        return 10 * Math.log10(((c[i + w] - c[i]) / w + 1e-20) / ((c[i] - c[i - w]) / w + 1e-20));
    }

    /** The first frames of a WAV/AIFF (javax.sound), or null for anything else. */
    static Head head(File f, int ms) {
        try (AudioInputStream src = AudioSystem.getAudioInputStream(f)) {
            AudioFormat in = src.getFormat();
            int ch = in.getChannels(), sr = Math.round(in.getSampleRate()), frames = sr * ms / 1000;
            AudioFormat fl = new AudioFormat(AudioFormat.Encoding.PCM_FLOAT, in.getSampleRate(), 32, ch, 4 * ch, in.getSampleRate(), false);
            try (AudioInputStream s = AudioSystem.getAudioInputStream(fl, src)) {
                byte[] buf = s.readNBytes(frames * 4 * ch);
                int n = buf.length / (4 * ch);
                float[][] out = new float[ch][n];
                java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < n; i++) for (int c = 0; c < ch; c++) out[c][i] = bb.getFloat();
                return n == 0 ? null : new Head(out, sr);
            }
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The first ms of a compressed file at its own rate sr, decoded by Bitwig's ffmpeg with its defaults (as Bitwig
     * plays it: the delay stays unless the file's info tag says how long it is), or null.
     */
    // blocking (tens of ms per file, more on a slow drive): imports call it from Batch's pool, never the UI thread
    static Head ffmpegHead(File f, int sr, int ms) {
        try {
            Process p = new ProcessBuilder(io.github.fatyzzz.transients.core.AudioDecoder.ffmpeg, "-v", "error", "-nostdin",
                    "-i", "file:" + f.getAbsolutePath(), "-vn", "-ac", "2", "-ar", String.valueOf(sr), "-t", String.valueOf(ms / 1000.0),
                    "-f", "f32le", "-").redirectError(ProcessBuilder.Redirect.DISCARD).start();
            Thread watchdog = new Thread(() -> { // a stalled volume must not hang the import
                try {
                    if (!p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly();
                } catch (InterruptedException e) {
                    p.destroyForcibly();
                }
            });
            watchdog.setDaemon(true);
            watchdog.start();
            byte[] buf;
            try (java.io.InputStream in = p.getInputStream()) {
                buf = in.readNBytes((int) (((long) sr * ms / 1000 + sr) * 8));
            } finally {
                p.destroy();
            }
            int n = buf.length / 8;
            if (n == 0) return null;
            float[][] out = new float[2][n];
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n; i++) for (int c = 0; c < 2; c++) out[c][i] = bb.getFloat();
            return new Head(out, sr);
        } catch (IOException e) {
            return null;
        }
    }

    record Head(float[][] ch, int sampleRate) {}

    private static byte[] read(RandomAccessFile in, long pos, int n) throws IOException {
        if (pos >= in.length()) return new byte[0];
        byte[] b = new byte[(int) Math.min(n, in.length() - pos)];
        in.seek(pos);
        in.readFully(b);
        return b;
    }

    private static String ascii(byte[] b, int off, int n) {
        return off + n <= b.length ? new String(b, off, n, StandardCharsets.ISO_8859_1) : "";
    }

    private static long u32(byte[] b, int off) {
        return off + 4 <= b.length ? ((b[off] & 0xffL) << 24 | (b[off + 1] & 0xff) << 16 | (b[off + 2] & 0xff) << 8 | b[off + 3] & 0xff) : 0;
    }

    private static int find(byte[] b, String s) {
        byte[] p = s.getBytes(StandardCharsets.ISO_8859_1);
        outer:
        for (int i = 0; i + p.length <= b.length; i++) {
            for (int j = 0; j < p.length; j++) if (b[i + j] != p[j]) continue outer;
            return i;
        }
        return -1;
    }
}
