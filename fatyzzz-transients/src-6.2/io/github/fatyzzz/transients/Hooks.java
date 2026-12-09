package io.github.fatyzzz.transients;

import bitwig.obf.arr; // an Inspector panel, with Bitwig's block builder
import bitwig.obf.Wq;
import bitwig.obf.Xv;
import bitwig.obf.cKm;
import bitwig.obf.cOY; // a widget
import bitwig.obf.kGZ; // 6.2: the analysis scheduler's progress/cancel token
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
    @Hook(id = "hide-block-for-notes", target = arr.class, method = "dHm(LMlr;Ljava/util/function/Consumer;LcOY;)LcOY;",
            at = At.WRAP_RETURN)
    public static cOY blockBuilt(@Return cOY block) {
        try {
            cOY hidden = TransientBlock.HIDDEN.get();
            if (hidden != null && block != null && block.Lap().contains(hidden)) {
                TransientBlock.HIDDEN.remove();
                block.w_(false);
            }
        } catch (Throwable t) {
            TransientBlock.HIDDEN.remove(); // the block stays hidden, its frame shown
        }
        return block;
    }

    // 6.2: the transform call moved out of Wq.emA(File) into the per-sample analysis scheduler's worker, Wq.dHm(Wp, kGZ),
    // and takes a progress/cancel token (kGZ), passed on to the stock call.
    @Hook(target = Wq.class, method = "dHm(LWp;LkGZ;)Ljava/util/concurrent/CompletableFuture;", at = At.REPLACE_CALL,
            callOwner = Xv.class, call = "dHm(LWq;Ljava/io/File;Ljava/util/Map;LkGZ;)Ljava/util/concurrent/CompletableFuture;",
            occurrence = 1, id = "onset-analysis")
    public static CompletableFuture<?> onsetAnalysis(Xv transform, Wq sample, File file, Map<?, ?> options, kGZ token) {
        try {
            if (!Options.takeover() || transform != Wq.dHm || file == null) return transform.dHm(sample, file, options, token);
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
            }, Transients.POOL).whenComplete((r, e) -> cKm.lRd().asyncExec(() -> {
                if (e == null) { out.complete(r); return; }
                try { // stock analysis, started on the UI thread like Bitwig does; its future completes there too
                    ((CompletableFuture<?>) transform.dHm(sample, file, options, token)).whenComplete((r2, e2) -> {
                        if (e2 == null) out.complete(r2); else out.completeExceptionally(e2);
                    });
                } catch (Throwable t) {
                    out.completeExceptionally(t);
                }
            }));
            return out;
        } catch (Throwable t) {
            return transform.dHm(sample, file, options, token);
        }
    }
}
