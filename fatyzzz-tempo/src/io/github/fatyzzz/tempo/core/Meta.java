package io.github.fatyzzz.tempo.core;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tempo written by the author: a WAV file's ACID chunk and the file name. No Bitwig types. */
public final class Meta {
    private Meta() {}

    /**
     * RIFF/WAVE "acid" chunk (24 bytes, little-endian): flags u32, root u16, u16, f32, beats u32, meter u16 u16, tempo f32.
     * Returns the tempo field when it's 20..300, else 60*beats/seconds, else -1. One-shots (flags bit 0) give -1.
     */
    public static double acid(File f, double seconds) {
        if (f == null || !f.isFile()) return -1;
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            byte[] h = new byte[12];
            if (in.read(h) != 12 || !tag(h, 0, "RIFF") || !tag(h, 8, "WAVE")) return -1;
            long end = Math.min(in.length(), 8 + (u32(h, 4) & 0xffffffffL));
            byte[] c = new byte[8];
            for (long at = 12; at + 8 <= end; ) {
                in.seek(at);
                if (in.read(c) != 8) return -1;
                long size = u32(c, 4) & 0xffffffffL;
                if (tag(c, 0, "acid") && size >= 24) {
                    byte[] a = new byte[24];
                    in.readFully(a);
                    if ((u32(a, 0) & 1) != 0) return -1;
                    double tempo = Float.intBitsToFloat(u32(a, 20));
                    long beats = u32(a, 12) & 0xffffffffL;
                    if (tempo >= 20 && tempo <= 300) return tempo;
                    double t = beats > 0 && seconds > 0 ? 60 * beats / seconds : -1;
                    return t >= 20 && t <= 300 ? t : -1;
                }
                at += 8 + size + (size & 1);
            }
        } catch (IOException e) {
            return -1;
        }
        return -1;
    }

    private static boolean tag(byte[] b, int o, String id) {
        for (int i = 0; i < 4; i++) if (b[o + i] != id.charAt(i)) return false;
        return true;
    }

    private static int u32(byte[] b, int o) {
        return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8 | (b[o + 2] & 0xff) << 16 | b[o + 3] << 24;
    }

    private static final Pattern STRONG = Pattern.compile(
            "(?<![\\d.,])(\\d{2,3}(?:[.,]\\d{1,2})?)\\s*[-_ ]?bpm|bpm\\s*[-_ ]?(\\d{2,3}(?:[.,]\\d{1,2})?)(?![\\d.,]*\\d)");
    // a bare 2-3 digit number between separators, not a rate or bit depth (44k, 24bit, 48khz)
    private static final Pattern WEAK = Pattern.compile("(?<![\\d.,a-z])(\\d{2,3})(?![\\d.,]|\\s*(?:k|bit))");

    /** "137bpm", "137 BPM", "128.5_bpm", "bpm137": that tempo (40..300), else -1. The last one wins. */
    public static double strongName(String name) {
        Matcher m = STRONG.matcher(stem(name));
        double t = -1;
        while (m.find()) {
            double v = Double.parseDouble((m.group(1) != null ? m.group(1) : m.group(2)).replace(',', '.'));
            if (v >= 40 && v <= 300) t = v;
        }
        return t;
    }

    /** How many parent folders a name hint is looked for in: a kit's "Song 150 BPM/Stems/Bass.wav" is two up. */
    static final int FOLDER_LEVELS = 3;
    private static final Pattern RANGE = Pattern.compile("\\d{2,3}\\s*(?:-|–|to)\\s*\\d{2,3}\\s*[-_ ]?bpm");

    /**
     * Names of the file's parent folders, nearest first, at most FOLDER_LEVELS. Folders named with a tempo range
     * ("120-130 BPM") are left out: their number isn't the file's tempo.
     */
    public static java.util.List<String> folders(File f) {
        java.util.List<String> out = new java.util.ArrayList<>();
        File d = f == null ? null : f.getAbsoluteFile().getParentFile();
        for (int i = 0; i < FOLDER_LEVELS && d != null && d.getParentFile() != null; i++, d = d.getParentFile()) {
            if (!RANGE.matcher(d.getName().toLowerCase(Locale.ROOT)).find()) out.add(d.getName());
        }
        return out;
    }

    /** A bare number in the name ("kit_137_Am") within 1.5 % of the audio estimate or its double/half, else -1. */
    public static double weakName(String name, double audio) {
        if (audio <= 0) return -1;
        Matcher m = WEAK.matcher(stem(name));
        while (m.find()) {
            double v = Integer.parseInt(m.group(1));
            if (v < 60 || v > 200) continue;
            for (double f : new double[] {1, 2, 0.5}) if (Math.abs(audio * f - v) <= 0.015 * v) return v;
        }
        return -1;
    }

    /** Lower-cased, without the extension. */
    private static String stem(String name) {
        if (name == null) return "";
        String s = name.toLowerCase(Locale.ROOT);
        int dot = s.lastIndexOf('.');
        return dot > 0 && s.substring(dot + 1).matches("[a-z0-9]{0,3}[a-z][a-z0-9]{0,3}") ? s.substring(0, dot) : s;
    }
}
