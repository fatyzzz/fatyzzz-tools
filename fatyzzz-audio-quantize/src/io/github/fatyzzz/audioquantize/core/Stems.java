package io.github.fatyzzz.audioquantize.core;

import java.io.File;
import java.util.regex.Pattern;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioSystem;

/**
 * Is a file a stem (one part of a separated or exported song)? Auto modes keep stems out of Slice/Beats+: a whole song
 * part cut at every onset falls apart, Elastique Pro stretches it cleanly. Same file in slice/ and audio-quantize/
 * (separate jars, Bitwig-free core); keep the two identical (AudioQuantSelfTest compares them).
 *
 * <p>A stem is: anything in a stem separation's output (Helper: Audio Analysis's stem cache, a Demucs/Spleeter folder),
 * or a file in a stems or construction-kit folder (up to three levels up, as fatyzzz-trim groups them; kit parts run
 * 8 bars and more, so no length floor), or a file of at least MIN_S seconds that isn't named a loop and has a stem name with a same-length sibling (or is
 * LOOP_MAX_S long), or is LOOP_MAX_S long with a same-length sibling. Siblings: WAV/AIFFs in the same folder with the
 * same sample rate and length within a sample, as stems of one song are (the grouping fatyzzz-trim uses).
 */
public final class Stems {
    private Stems() {}

    /** A stem runs a whole song part: longer than a short loop. */
    public static final double MIN_S = 30;
    /** 16 bars at 64 BPM: loop packs have same-length files below this (every loop of one tempo), so siblings alone don't count. */
    public static final double LOOP_MAX_S = 60;
    private static final int MAX_SIBLINGS_READ = 200;

    private static final Pattern SEPARATED = Pattern.compile(
            "(?i).*/(audio-analysis-runtime/runtime/cache/stems|separated|(ht|mdx_)?demucs\\w*|spleeter\\w*)/.*");
    private static final Pattern NAME = Pattern.compile(
            "(?i)(?<![a-z])(drums|vocals?|vox|bass|other|instrumental|accompaniment|acapella|stems?)(?![a-z])");
    private static final Pattern LOOP = Pattern.compile("(?i)(?<![a-z])loops?(?![a-z])");
    private static final Pattern FOLDER = Pattern.compile("(?i)(^|[^a-z])(stems?|construction[ _-]?kits?)([^a-z]|$)");

    /** Why the file at path is a stem, for the log; null when it isn't. seconds: its length (-1 unknown); siblings: same-length files beside it. */
    public static String reason(String path, double seconds, int siblings) {
        if (path == null) return null;
        String p = path.replace('\\', '/');
        if (SEPARATED.matcher(p).matches()) return "stem separation output";
        String[] dirs = p.split("/");
        for (int i = dirs.length - 2; i >= Math.max(0, dirs.length - 4); i--)
            if (FOLDER.matcher(dirs[i]).find()) return "in folder " + dirs[i];
        if (seconds < MIN_S) return null;
        String name = p.substring(p.lastIndexOf('/') + 1).replaceFirst("\\.[^.]*$", "");
        if (LOOP.matcher(name).find()) return null;
        boolean named = NAME.matcher(name).find(), longer = seconds >= LOOP_MAX_S;
        String len = String.format("%.0f s", seconds);
        if (named && (siblings > 0 || longer)) return "stem name, " + len + (siblings > 0 ? ", " + siblings + " same-length sibling(s)" : "");
        if (longer && siblings > 0) return len + ", " + siblings + " same-length sibling(s)";
        return null;
    }

    /** reason(path, seconds, siblings) with the length and siblings read from WAV/AIFF headers; null for a missing file. */
    public static String reason(File f) {
        if (f == null || !f.isFile()) return null;
        String path = f.getAbsolutePath();
        if (SEPARATED.matcher(path.replace('\\', '/')).matches()) return reason(path, -1, 0); // no reads needed
        long[] me = format(f);
        if (me[0] <= 0 || me[0] < MIN_S * me[1]) return reason(path, me[0] > 0 ? me[0] / (double) me[1] : -1, 0); // short or not WAV/AIFF: no folder scan
        int siblings = 0, read = 0;
        File[] all = f.getParentFile() == null ? null : f.getParentFile().listFiles();
        for (File o : all == null ? new File[0] : all) {
            if (o.equals(f) || !o.isFile() || !o.getName().toLowerCase().matches(".*\\.(wav|aiff?)")) continue;
            if (++read > MAX_SIBLINGS_READ) break;
            long[] b = format(o);
            if (b[1] == me[1] && Math.abs(b[0] - me[0]) <= 1) siblings++;
        }
        return reason(path, me[0] / (double) me[1], siblings);
    }

    /** Frames and sample rate from a WAV/AIFF header, {-1, 0} for anything else. */
    private static long[] format(File f) {
        try {
            AudioFileFormat a = AudioSystem.getAudioFileFormat(f);
            long rate = Math.round(a.getFormat().getSampleRate());
            return rate > 0 ? new long[] {a.getFrameLength(), rate} : new long[] {-1, 0};
        } catch (Exception | LinkageError e) {
            return new long[] {-1, 0};
        }
    }
}
