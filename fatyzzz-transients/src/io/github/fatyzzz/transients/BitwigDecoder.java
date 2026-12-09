package io.github.fatyzzz.transients;

import bitwig.obf.anN;
import bml.api.Bml;
import com.bitwig.flt.document.core.master.fRJ;
import com.bitwig.samplefile.Mlq;
import com.bitwig.samplefile.YEs;
import io.github.fatyzzz.transients.core.AudioDecoder;
import java.io.File;

/**
 * Reads a file's samples the way Bitwig's own onset analysis gets them: the sample's decoder
 * mapping anN.dvk() picks the file actually decoded (the original WAV/FLAC, or the playback.wav Bitwig made with its
 * ffmpeg for every other format) and the native decoder (Wav or FLAC), and Mlq.beI() opens a fresh native frame
 * reader on it. Stock hands the same three values to BitwigVampHost; we read them in-process. Any failure returns
 * null, so AudioDecoder falls back to its WAV/AIFF reader/ffmpeg, with one log line.
 */
final class BitwigDecoder {
    private BitwigDecoder() {}

    private static final Bml.Mod MOD = Bml.mod("fatyzzz-transients");

    /** A Source for Bitwig's own analysis of this sample (the takeover hook), or null without one. */
    static AudioDecoder.Source of(anN sample) {
        return sample == null ? null : f -> read(null, sample, f);
    }

    /** A Source for an event's sample ref (menu, Inspector), or null without one. */
    static AudioDecoder.Source of(fRJ ref) {
        return ref == null ? null : f -> read(ref, ref.JTf(), f);
    }

    /** The sample is loaded and not disposed and, given a ref, the ref still points at this file and this sample. */
    private static boolean current(fRJ ref, anN sample, File file) {
        return sample != null && !sample.Bqk() && (ref == null || ref.JTf() == sample && file.equals(ref.tWW()));
    }

    private static AudioDecoder.Audio read(fRJ ref, anN sample, File file) {
        Mlq src = null;
        try {
            if (!current(ref, sample, file)) return null;
            src = sample.dvk().Gef(file);
            // playback.wav not made yet (fresh MP3/AAC/OGG/AIFF import): expected, no log; stock's ZRB() wait is untimed
            if (!src.Gef().isFile()) return null;
            try (YEs r = src.beI()) {
                if (r.Gef() && r.sCA() > AudioDecoder.MAX_FRAMES) return null; // like javaSound: ffmpeg halves the rate cleanly
                AudioDecoder.Audio a = AudioDecoder.fromFrames(r::Gef, r.MgQ(), r.BBg(), r.Gef() ? r.sCA() : -1);
                // the sample changed while we read: our own decoder reads the file itself, so nothing stale is cached
                return current(ref, sample, file) ? a : null;
            }
        } catch (Exception | LinkageError | AssertionError t) { // LinkageError: a Bitwig build without these names
            MOD.log("Bitwig's decoder couldn't read " + (src == null ? file : src.Gef()) + ", using WAV/AIFF reader/ffmpeg instead: " + t);
            return null;
        }
    }
}
