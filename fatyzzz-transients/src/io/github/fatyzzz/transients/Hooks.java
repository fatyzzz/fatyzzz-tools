package io.github.fatyzzz.transients;

import bitwig.obf.aMZ; // an Inspector panel, with Bitwig's block builder
import bitwig.obf.anN;
import bitwig.obf.aoD;
import bitwig.obf.drf;
import bitwig.obf.dwF; // a widget
import bml.api.At;
import bml.api.Hook;
import bml.api.Return;
import io.github.fatyzzz.transients.core.AudioDecoder;
import io.github.fatyzzz.transients.core.Detector;
import java.io.File;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Takeover: Bitwig's onset analysis of a file, anN.Gef(File), gets its result from the onset transform
 * (aoD.beI(anN, File, Map), a CompletableFuture of aor that anN caches and hands to every onset feature). We return
 * our detector's aor instead, from samples read with Bitwig's own decoder (BitwigDecoder, WAV/AIFF reader and ffmpeg as fallback). Anything unexpected (switch off, another transform, decode or detect failure) runs
 * Bitwig's own call.
 *
 * <p>Also hides Bitwig's frame around the Transients block when TransientBlock hid the block for notes.
 */
public final class Hooks {
    private Hooks() {}

    // aMZ.beI wraps a block's group in a doV frame after filling it (and after onBlockBuilt listeners ran), so hiding
    // only the group would leave the frame's gap.
    @Hook(id = "hide-block-for-notes", target = aMZ.class, method = "beI(LJW;Ljava/util/function/Consumer;LdwF;)LdwF;",
            at = At.WRAP_RETURN)
    public static dwF blockBuilt(@Return dwF block) {
        try {
            dwF hidden = TransientBlock.HIDDEN.get();
            if (hidden != null && block != null && block.jm_().contains(hidden)) {
                TransientBlock.HIDDEN.remove();
                block.t_(false);
            }
        } catch (Throwable t) {
            TransientBlock.HIDDEN.remove(); // the block stays hidden, its frame shown
        }
        return block;
    }

    @Hook(target = anN.class, method = "Gef(Ljava/io/File;)Ljava/util/concurrent/CompletableFuture;", at = At.REPLACE_CALL,
            callOwner = aoD.class, call = "beI(LanN;Ljava/io/File;Ljava/util/Map;)Ljava/util/concurrent/CompletableFuture;",
            occurrence = 1, id = "onset-analysis")
    public static CompletableFuture<?> onsetAnalysis(aoD transform, anN sample, File file, Map<?, ?> options) {
        try {
            if (!Options.takeover() || transform != anN.beI || file == null) return transform.beI(sample, file, options);
            Detector.Params p = Options.params();
            // Bitwig's consumer (s3f) writes the onsets and opens its "Analyze Onsets" undo step on whatever thread completes
            // this future, and stock completes it on the UI thread. Completing it on our pool crashed Bitwig
            // ("beginChanges ... change was not completed at the end of the event"), so every completion goes through the UI thread.
            CompletableFuture<Object> out = new CompletableFuture<>();
            CompletableFuture.supplyAsync(() -> {
                try {
                    AudioDecoder.Audio a = AudioDecoder.decode(file, false, BitwigDecoder.of(sample)); // not cached: Bitwig keeps the onsets
                    return Transients.toAor(Detector.detect(a.channels(), a.sampleRate(), p));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, Transients.POOL).whenComplete((r, e) -> drf.EO().asyncExec(() -> {
                if (e == null) { out.complete(r); return; }
                try { // stock analysis, started on the UI thread like Bitwig does; its future completes there too
                    ((CompletableFuture<?>) transform.beI(sample, file, options)).whenComplete((r2, e2) -> {
                        if (e2 == null) out.complete(r2); else out.completeExceptionally(e2);
                    });
                } catch (Throwable t) {
                    out.completeExceptionally(t);
                }
            }));
            return out;
        } catch (Throwable t) {
            return transform.beI(sample, file, options);
        }
    }
}
