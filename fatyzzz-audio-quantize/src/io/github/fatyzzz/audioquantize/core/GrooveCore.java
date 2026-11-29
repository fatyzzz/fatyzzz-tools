package io.github.fatyzzz.audioquantize.core;

import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Onset;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Groove from onsets, written as the plain-XML Ableton .agr that global-groove reads (and writes itself). */
public final class GrooveCore {
    private GrooveCore() {}

    /** Ableton's Base choices by the .agr Grid value: 1/4, 1/8, 1/8T, 1/16, 1/16T, 1/32 (beats). */
    public static final double[] BASES = {1.0, 0.5, 1.0 / 3, 0.25, 1.0 / 6, 0.125};
    static final double BAR = 4, MAX_LENGTH = 64, MERGE = 0.004; // shortcut: 4/4 bars assumed, read the time signature if needed

    /** times: beats from the loop start, sorted, inside [0, length); velocities 1..127. */
    public record Groove(String name, double length, int base, double[] times, int[] velocities) {}

    /** The Base nearest to the editor's grid step (by ratio). 1/16 when the step is unknown. */
    public static int base(double step) {
        if (!(step > 0) || !Double.isFinite(step)) return 3;
        int best = 0;
        for (int i = 1; i < BASES.length; i++) {
            if (Math.abs(Math.log(step / BASES[i])) < Math.abs(Math.log(step / BASES[best]))) best = i;
        }
        return best;
    }

    /**
     * The Base the hits themselves suggest (no editor grid). Triplet when the hits sit closer (in beats) to the 1/16T
     * grid than to the 1/32 one (ties straight); then the median gap between hits (beats, so the tempo is already in)
     * picks the nearest size: 1/8, 1/16, 1/32 or 1/8T, 1/16T. 1/16 with fewer than two hits.
     */
    public static int baseFromHits(double[] beats) {
        double[] b = beats.clone();
        java.util.Arrays.sort(b);
        List<Double> gaps = new ArrayList<>();
        for (int i = 1; i < b.length; i++) if (b[i] - b[i - 1] >= 1.0 / 16) gaps.add(b[i] - b[i - 1]); // flams out
        if (gaps.isEmpty()) return 3;
        gaps.sort(null);
        double median = gaps.get(gaps.size() / 2);
        int[] sizes = gridError(b, BASES[4]) < gridError(b, BASES[5]) ? new int[] {2, 4} : new int[] {1, 3, 5};
        int best = sizes[0];
        for (int i : sizes) if (Math.abs(Math.log(median / BASES[i])) < Math.abs(Math.log(median / BASES[best]))) best = i;
        return best;
    }

    /** Mean distance in beats of the hits to the nearest multiple of step. */
    static double gridError(double[] beats, double step) {
        double sum = 0;
        for (double t : beats) sum += Math.abs(t - Math.rint(t / step) * step);
        return sum / beats.length;
    }

    /**
     * Hits at beat - origin (origin: the bar the selection starts in); the loop is the whole bars up to the last hit,
     * at most 64 beats; hits past it are dropped. Hits closer than 0.004 beat merge (the stronger stays), as on load.
     * Velocity: strength relative to the strongest kept hit.
     */
    public static Groove build(String name, List<Onset> hits, double origin, int base) {
        double last = -1;
        for (Onset o : hits) if (Double.isFinite(o.beat())) last = Math.max(last, o.beat() - origin);
        if (last < 0) throw new IllegalArgumentException("no onsets");
        double length = Math.min(MAX_LENGTH, Math.floor(last / BAR) * BAR + BAR);
        List<Onset> in = new ArrayList<>();
        for (Onset o : hits) {
            double t = o.beat() - origin;
            if (t >= 0 && t < length) in.add(new Onset(t, o.strength()));
        }
        in.sort(Comparator.comparingDouble(Onset::beat));
        List<Onset> keep = new ArrayList<>();
        for (Onset o : in) {
            Onset prev = keep.isEmpty() ? null : keep.get(keep.size() - 1);
            if (prev != null && o.beat() - prev.beat() < MERGE) {
                if (o.strength() > prev.strength()) keep.set(keep.size() - 1, o);
                continue;
            }
            keep.add(o);
        }
        double max = 0;
        for (Onset o : keep) max = Math.max(max, o.strength());
        double[] times = new double[keep.size()];
        int[] vel = new int[keep.size()];
        for (int i = 0; i < keep.size(); i++) {
            times[i] = Math.round(keep.get(i).beat() * 1e4) / 1e4; // what the file holds
            vel[i] = max > 0 ? (int) Math.max(1, Math.min(127, Math.round(127 * keep.get(i).strength() / max))) : 100;
        }
        return new Groove(name, length, Math.max(0, Math.min(BASES.length - 1, base)), times, vel);
    }

    /** "name.agr", name reduced to letters, digits, space, _ . - (Audio when empty). */
    public static String fileName(String name) {
        String n = (name == null ? "" : name).replaceAll("[^A-Za-z0-9 _.-]", " ").replaceAll("\\s+", " ").trim();
        n = n.replaceAll("^\\.+", "").trim();
        if (n.length() > 60) n = n.substring(0, 60).trim();
        if (n.isEmpty()) n = "Audio";
        return n + ".agr";
    }

    /**
     * Writes the groove, creating dir. A file of the same name from the same source (the audio file's path, kept in
     * the groove's Annotation) is overwritten; one from another source (or not ours) is kept and the name gets
     * " 2", " 3", ... before the extension.
     */
    public static Path write(Path dir, String fileName, Groove g, String source) throws IOException {
        Files.createDirectories(dir);
        int dot = fileName.lastIndexOf('.');
        String stem = dot > 0 ? fileName.substring(0, dot) : fileName, ext = dot > 0 ? fileName.substring(dot) : "";
        String xml = toAgr(g, source);
        for (int n = 1; ; n++) {
            Path f = dir.resolve(n == 1 ? fileName : stem + " " + n + ext);
            try {
                Files.writeString(f, xml, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return f;
            } catch (FileAlreadyExistsException e) {
                if (source.equals(sourceOf(f))) {
                    Files.writeString(f, xml, StandardCharsets.UTF_8);
                    return f;
                }
                if (n >= 999) throw e;
            }
        }
    }

    /** The source a groove file of ours was extracted from, null for other files. */
    static String sourceOf(Path f) {
        try {
            String s = Files.readString(f, StandardCharsets.UTF_8);
            int at = s.indexOf(SOURCE_TAG);
            if (at < 0) return null;
            int from = at + SOURCE_TAG.length(), to = s.indexOf('"', from);
            return to < 0 ? null : unesc(s.substring(from, to));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static final String SOURCE_TAG = "<Annotation Value=\"fatyzzz-source:";

    /** The XML global-groove's Groove.toAgr writes: notes on key 36, duration half a Base step, Timing 100 %. */
    public static String toAgr(Groove g, String source) {
        String name = esc(g.name()), len = num(g.length()), dur = num(BASES[g.base()] / 2);
        StringBuilder b = new StringBuilder();
        b.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<Ableton MajorVersion=\"5\" MinorVersion=\"11.0_432\" Creator=\"fatyzzz Audio Quantize\" Revision=\"\">\n")
                .append("\t<Groove>\n\t\t<LomId Value=\"0\" />\n\t\t<Name Value=\"").append(name).append("\" />\n")
                .append("\t\t<Clip>\n\t\t\t<Value>\n\t\t\t\t<MidiClip Id=\"0\" Time=\"0\">\n")
                .append("\t\t\t\t\t<LomId Value=\"0\" />\n\t\t\t\t\t<LomIdView Value=\"0\" />\n")
                .append("\t\t\t\t\t<CurrentStart Value=\"0\" />\n\t\t\t\t\t<CurrentEnd Value=\"").append(len).append("\" />\n")
                .append("\t\t\t\t\t<Loop>\n\t\t\t\t\t\t<LoopStart Value=\"0\" />\n\t\t\t\t\t\t<LoopEnd Value=\"").append(len).append("\" />\n")
                .append("\t\t\t\t\t\t<StartRelative Value=\"0\" />\n\t\t\t\t\t\t<LoopOn Value=\"true\" />\n")
                .append("\t\t\t\t\t\t<OutMarker Value=\"").append(len).append("\" />\n")
                .append("\t\t\t\t\t\t<HiddenLoopStart Value=\"0\" />\n\t\t\t\t\t\t<HiddenLoopEnd Value=\"").append(len).append("\" />\n")
                .append("\t\t\t\t\t</Loop>\n\t\t\t\t\t<Name Value=\"").append(name).append("\" />\n")
                .append("\t\t\t\t\t<Annotation Value=\"\" />\n\t\t\t\t\t<Color Value=\"24\" />\n")
                .append("\t\t\t\t\t<TimeSignature><TimeSignatures><RemoteableTimeSignature Id=\"0\">\n")
                .append("\t\t\t\t\t\t<Numerator Value=\"4\" /><Denominator Value=\"4\" /><Time Value=\"0\" />\n")
                .append("\t\t\t\t\t</RemoteableTimeSignature></TimeSignatures></TimeSignature>\n")
                .append("\t\t\t\t\t<Notes><KeyTracks><KeyTrack Id=\"1\"><Notes>\n");
        for (int i = 0; i < g.times().length; i++) {
            b.append("\t\t\t\t\t\t<MidiNoteEvent Time=\"").append(num(g.times()[i])).append("\" Duration=\"").append(dur)
                    .append("\" Velocity=\"").append(g.velocities()[i])
                    .append("\" VelocityDeviation=\"0\" OffVelocity=\"64\" Probability=\"1\" IsEnabled=\"true\" NoteId=\"")
                    .append(i + 1).append("\" />\n");
        }
        b.append("\t\t\t\t\t</Notes><MidiKey Value=\"36\" /></KeyTrack></KeyTracks></Notes>\n")
                .append("\t\t\t\t</MidiClip>\n\t\t\t</Value>\n\t\t</Clip>\n")
                .append("\t\t<Grid Value=\"").append(g.base()).append("\" />\n")
                .append("\t\t<QuantizationAmount Value=\"0\" />\n\t\t<TimingAmount Value=\"100\" />\n")
                .append("\t\t<RandomAmount Value=\"0\" />\n\t\t<VelocityAmount Value=\"0\" />\n")
                .append("\t\t").append(SOURCE_TAG).append(esc(source)).append("\" />\n\t</Groove>\n</Ableton>\n");
        return b.toString();
    }

    private static String num(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String unesc(String s) {
        return s.replace("&quot;", "\"").replace("&gt;", ">").replace("&lt;", "<").replace("&amp;", "&");
    }
}
