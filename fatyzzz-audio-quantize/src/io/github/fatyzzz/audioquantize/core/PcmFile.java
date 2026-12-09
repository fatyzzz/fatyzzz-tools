package io.github.fatyzzz.audioquantize.core;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * A small WAV/AIFF reader in place of javax.sound (Bitwig 6.2's Java runtime has no java.desktop module).
 * RIFF/RF64 WAVE: PCM 8 (unsigned)/16/24/32-bit, IEEE float 32/64, WAVE_FORMAT_EXTENSIBLE with a PCM or float
 * subformat. AIFF: PCM 8/16/24/32-bit; AIFF-C: NONE, twos, sowt, fl32/FL32, fl64/FL64. Integer samples scale like
 * javax.sound's float conversion (positive over 2^(n-1) - 1, negative over 2^(n-1)). Anything else: IOException.
 * The same file sits in slice/, audio-quantize/, tempo/, transients/ and trim/ (separate jars); keep the copies identical.
 */
public final class PcmFile implements Closeable {
    private final RandomAccessFile raf;
    private int channels, bytes; // bytes per sample
    private float sampleRate;
    private long frames, left;
    private boolean isFloat, unsigned, samplesBE;
    private byte[] buf = new byte[0];

    /** Opens f and reads its header; the samples follow with read(). Throws IOException for anything it can't read. */
    public static PcmFile open(File f) throws IOException {
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try {
            return new PcmFile(r);
        } catch (IOException | RuntimeException e) {
            r.close();
            throw e instanceof IOException io ? io : new IOException("bad header: " + e);
        }
    }

    public int channels() {
        return channels;
    }

    public float sampleRate() {
        return sampleRate;
    }

    /** Frames in the file: the header's count, cut to the bytes actually there. */
    public long frames() {
        return frames;
    }

    /** Reads up to max interleaved frames into out; returns how many, 0 at the end. */
    public int read(float[] out, int max) throws IOException {
        int n = (int) Math.min(max, left), fb = bytes * channels;
        if (n <= 0) return 0;
        if (buf.length < n * fb) buf = new byte[n * fb];
        raf.readFully(buf, 0, n * fb);
        left -= n;
        for (int i = 0; i < n * channels; i++) out[i] = sample(i * bytes);
        return n;
    }

    @Override
    public void close() throws IOException {
        raf.close();
    }

    private float sample(int o) {
        long v = num(buf, o, bytes, samplesBE);
        if (isFloat) return bytes == 4 ? Float.intBitsToFloat((int) v) : (float) Double.longBitsToDouble(v);
        long half = 1L << (8 * bytes - 1), s = unsigned ? v - half : (v ^ half) - half;
        return s > 0 ? s / (float) (half - 1) : s / (float) half;
    }

    private PcmFile(RandomAccessFile raf) throws IOException {
        this.raf = raf;
        byte[] h = new byte[12];
        raf.readFully(h);
        String id = str(h, 0), form = str(h, 8);
        boolean aiff = id.equals("FORM") && (form.equals("AIFF") || form.equals("AIFC"));
        if (!aiff && !((id.equals("RIFF") || id.equals("RF64")) && form.equals("WAVE"))) throw new IOException("not WAV/AIFF");
        long size = raf.length(), dataAt = -1, dataLen = 0, ds64 = -1, declared = -1;
        int tag = 0, bits = 0, align = 0;
        String comp = "NONE";
        for (long pos = 12; pos + 8 <= size; ) {
            raf.seek(pos);
            byte[] c = new byte[8];
            raf.readFully(c);
            String cid = str(c, 0);
            long len = num(c, 4, 4, aiff), body = pos + 8;
            byte[] b = new byte[(int) Math.min(len, 40)];
            if (cid.equals("ds64") || cid.equals("fmt ") || cid.equals("COMM")) raf.readFully(b);
            switch (cid) {
                case "ds64" -> ds64 = num(b, 8, 8, false); // RF64: the data size that doesn't fit 32 bits
                case "fmt " -> {
                    tag = (int) num(b, 0, 2, false);
                    channels = (int) num(b, 2, 2, false);
                    sampleRate = num(b, 4, 4, false);
                    align = (int) num(b, 12, 2, false);
                    bits = (int) num(b, 14, 2, false);
                    if (tag == 0xFFFE && len >= 26) tag = (int) num(b, 24, 2, false); // extensible: the subformat GUID's tag
                }
                case "data" -> {
                    dataAt = body;
                    dataLen = len == 0xFFFFFFFFL && ds64 >= 0 ? ds64 : len;
                }
                case "COMM" -> {
                    channels = (int) num(b, 0, 2, true);
                    declared = num(b, 2, 4, true);
                    bits = (int) num(b, 6, 2, true);
                    int e = (int) num(b, 8, 2, true) & 0x7fff; // 80-bit extended: 15-bit exponent, 64-bit mantissa
                    sampleRate = (float) Math.scalb((double) (num(b, 10, 8, true) >>> 11), e - 16383 - 52);
                    if (form.equals("AIFC") && len >= 22) comp = str(b, 18);
                }
                case "SSND" -> {
                    byte[] s = new byte[4];
                    raf.readFully(s);
                    dataAt = body + 8 + num(s, 0, 4, true);
                    dataLen = len - 8 - num(s, 0, 4, true);
                }
                default -> { }
            }
            pos = body + len + (len & 1);
        }
        bytes = (bits + 7) / 8;
        if (aiff) {
            samplesBE = !comp.equals("sowt");
            isFloat = comp.equalsIgnoreCase("fl32") || comp.equalsIgnoreCase("fl64");
            if (isFloat) bytes = comp.endsWith("32") ? 4 : 8;
            else if (!comp.equals("NONE") && !comp.equals("twos") && !comp.equals("sowt")) throw new IOException("AIFF-C " + comp);
        } else {
            isFloat = tag == 3;
            unsigned = tag == 1 && bytes == 1;
            if (tag != 1 && tag != 3 || align != bytes * channels) throw new IOException("WAV format " + tag + ", " + bits + " bit");
        }
        if (isFloat ? bytes != 4 && bytes != 8 : bytes < 1 || bytes > 4) throw new IOException(bits + " bit");
        if (channels < 1 || !(sampleRate > 0) || dataAt < 0) throw new IOException("no format or no data");
        long fb = (long) bytes * channels, have = Math.min(dataLen, size - dataAt) / fb;
        frames = left = Math.max(0, declared >= 0 ? Math.min(declared, have) : have);
        raf.seek(dataAt);
    }

    /** n bytes at o as an unsigned number, big- or little-endian. */
    private static long num(byte[] b, int o, int n, boolean be) {
        long v = 0;
        for (int k = 0; k < n; k++) v = v << 8 | (b[o + (be ? k : n - 1 - k)] & 0xff);
        return v;
    }

    private static String str(byte[] b, int o) {
        return new String(b, o, 4, StandardCharsets.ISO_8859_1);
    }
}
