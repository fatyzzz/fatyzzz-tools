package io.github.fatyzzz.transients;

import bitwig.obf.tSF;
import bitwig.obf.JJe;
import bitwig.obf.BJo; // the clip editor's selection when it is not a ZSE (seen on right-click there); bJ_() its items
import bitwig.obf.HGh;
import bitwig.obf.aqP; // 6.2: aMo.UIe() is aqP.xbZ(), returning zL (implements GL1)
import bitwig.obf.Wq;
import bitwig.obf.Xh;
import bitwig.obf.Xi;
import bitwig.obf.aID;
import bitwig.obf.cKm;
import bitwig.obf.Xtb;
import bitwig.obf.jIm;
import bitwig.obf.qUs;
import bml.api.Bml;
import bml.notifications.Notifications;
import com.bitwig.flt.document.core.iface.tvR;
import com.bitwig.flt.document.core.master.dLi;
import com.bitwig.ramona.core.Crr;
import io.github.fatyzzz.transients.core.AudioDecoder;
import io.github.fatyzzz.transients.core.Detector;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Finds the audio events of a selection, runs the detector on their files off the UI thread, and writes the result
 * into each event's onset list the way Bitwig's own "Replace Onsets" does, all in one undo step.
 */
final class Transients {
    private Transients() {}

    static final String TITLE = "fatyzzz Transients";
    static final Bml.Mod MOD = Bml.mod("fatyzzz-transients");

    /** Decoding and detection for the menu, the Inspector and automatic detection: two daemon threads, never more. */
    static final ScheduledThreadPoolExecutor POOL = new ScheduledThreadPoolExecutor(2, r -> {
        Thread t = new Thread(r, "fatyzzz-transients");
        t.setDaemon(true);
        return t;
    });
    private static ScheduledFuture<?> pendingPreview;
    private static volatile String status = "";
    /** Bumped by every preview and clearStatus; a preview that finishes late only writes its status if still current. */
    private static int gen;

    // ---- selection ------------------------------------------------------------------------------------------

    /**
     * The selected items of a menu's selection (a view) or of the Inspector's Audio Event panel (aMo, the events it
     * shows: those of the inspected clips, or the events selected in the detail editor); null from a shortcut or the
     * Commander. Asked when the user acts, so it is the selection the panel shows then.
     */
    static List<?> selectionOf(Object source) {
        try {
            if (source instanceof aID view) return view.yIz() != null && view.yIz().fQe() instanceof HGh list ? list.bR_() : view.yIz().fQe() instanceof BJo cnf ? cnf.bR_() : null;
            if (source instanceof aqP panel) return panel.xbZ() == null ? null : panel.xbZ().bR_();
        } catch (RuntimeException ignored) {
            // treated as no selection
        }
        return null;
    }

    /** The audio regions (poA) of the selected audio events, or of all audio events in the selected clips. */
    static List<jIm> regions(Object source) {
        Set<jIm> out = new LinkedHashSet<>();
        List<?> items = selectionOf(source);
        if (items != null) for (Object item : items) {
            Object inner = item instanceof Xtb clip ? clip.HSk() : item;
            if (inner instanceof tSF event) event.SVx().forEach(o -> { if (o instanceof jIm r) out.add(r); });
            else if (inner instanceof jIm r) out.add(r);
        }
        if (out.isEmpty() && source != null) MOD.log("no audio events found: source " + source.getClass().getName()
                + ", selection " + (source instanceof aqP p && p.xbZ() != null ? p.xbZ().getClass().getName() : "-")
                + ", items " + (items == null ? "null" : items.stream().map(i -> i == null ? "null" : i.getClass().getName()).distinct().toList()));
        return new ArrayList<>(out);
    }

    private static File fileOf(jIm r) {
        dLi f = r.PPc();
        return f == null ? null : f.Ni2();
    }

    // ---- detect and write -----------------------------------------------------------------------------------

    /** From an action or the Detect button: right away, written in one undo step. Never cancelled by a preview. */
    static void detect(Object source) {
        List<jIm> rs = regions(source);
        if (rs.isEmpty()) {
            Notifications.toast(TITLE + (source == null
                    ? ": from a shortcut or the Commander there's no clip to act on; use the clip's right-click menu or the Inspector's Detect button"
                    : ": select audio clips or audio events first"));
            return;
        }
        Map<jIm, File> files = files(rs);
        Map<File, dLi> samples = samples(files);
        Detector.Params p = Options.params();
        POOL.execute(() -> run(files, samples, p));
    }

    /**
     * From a parameter change in the Inspector: debounced, counts what Detect would write and shows it in the block's
     * status row. Writes nothing to the document, so there's no undo step.
     */
    static void preview(Object panel, Runnable refresh) {
        Map<jIm, File> files = files(regions(panel));
        Map<File, dLi> samples = samples(files);
        Detector.Params p = Options.params();
        synchronized (Transients.class) {
            if (pendingPreview != null) pendingPreview.cancel(false);
            int myGen = ++gen;
            if (files.isEmpty()) { status = ""; return; }
            status = "analysing...";
            pendingPreview = POOL.schedule(() -> {
                Result r = analyse(files, samples, p);
                boolean live = Options.live() && r.failed.isEmpty();
                String s = r.failed.isEmpty() ? r.onsets() + " onsets on " + files.size() + " event" + (files.size() == 1 ? "" : "s")
                        + (live ? ", written" : ", Detect writes them") : "couldn't analyse " + String.join(", ", r.failed);
                synchronized (Transients.class) {
                    if (myGen != gen) return; // selection changed or a newer preview started
                    status = s;
                }
                cKm.lRd().asyncExec(() -> {
                    if (live) {
                        synchronized (Transients.class) { if (myGen != gen) return; } // a newer change wins
                        try {
                            write(files, r.byFile());
                        } catch (RuntimeException e) {
                            MOD.log("live write failed", e);
                        }
                    }
                    refresh.run();
                });
            }, 250, TimeUnit.MILLISECONDS);
        }
        refresh.run();
    }

    static String status() {
        return status;
    }

    /** The Inspector built the block anew (selection change): the last preview's text no longer applies. */
    static void clearStatus() {
        synchronized (Transients.class) {
            if (pendingPreview != null) pendingPreview.cancel(false);
            pendingPreview = null;
            gen++;
            status = "";
        }
    }

    /** UI thread: each file's sample ref, whose loaded sample (anN) BitwigDecoder reads; missing when not loaded or disposed. */
    private static Map<File, dLi> samples(Map<jIm, File> files) {
        Map<File, dLi> m = new HashMap<>();
        files.forEach((r, f) -> {
            try {
                dLi ref = r.PPc();
                Wq s = ref == null ? null : ref.Pwh();
                if (s != null && !s.qyC()) m.putIfAbsent(f, ref);
            } catch (RuntimeException | LinkageError ignored) {
                // no sample: our own decoder
            }
        });
        return m;
    }

    private static Map<jIm, File> files(List<jIm> rs) {
        Map<jIm, File> files = new LinkedHashMap<>();
        for (jIm r : rs) {
            File f = fileOf(r);
            if (f != null) files.put(r, f);
        }
        return files;
    }

    private record Result(Map<File, List<Detector.Onset>> byFile, List<String> failed, long ms) {
        int onsets() {
            int n = 0;
            for (List<Detector.Onset> l : byFile.values()) n += l.size();
            return n;
        }
    }

    /** Worker thread. Catches everything, out of memory included, so a failure becomes a message, not a dead task. */
    private static Result analyse(Map<jIm, File> files, Map<File, dLi> samples, Detector.Params p) {
        Map<File, List<Detector.Onset>> byFile = new HashMap<>();
        List<String> failed = new ArrayList<>();
        long t0 = System.nanoTime();
        for (File f : new LinkedHashSet<>(files.values())) {
            try {
                AudioDecoder.Audio a = AudioDecoder.decode(f, true, BitwigDecoder.of(samples.get(f)));
                byFile.put(f, Detector.detect(a.channels(), a.sampleRate(), p));
            } catch (OutOfMemoryError e) {
                failed.add(f.getName() + " (too long for the available memory)");
            } catch (Throwable e) {
                failed.add(f.getName() + " (" + e.getMessage() + ")");
            }
        }
        return new Result(byFile, failed, (System.nanoTime() - t0) / 1_000_000);
    }

    private static void run(Map<jIm, File> files, Map<File, dLi> samples, Detector.Params p) {
        Result r;
        try {
            r = analyse(files, samples, p);
        } catch (Throwable t) {
            cKm.lRd().asyncExec(() -> Notifications.toast(TITLE + ": detection failed: " + t));
            return;
        }
        cKm.lRd().asyncExec(() -> {
            int events = 0;
            List<String> failed = new ArrayList<>(r.failed());
            try {
                events = write(files, r.byFile());
            } catch (RuntimeException e) {
                failed.add("writing onsets: " + e);
            }
            if (!failed.isEmpty()) Notifications.toast(TITLE + ": couldn't analyse " + String.join(", ", failed));
            else Notifications.toast(TITLE + ": " + r.onsets() + " onsets on " + events + " event" + (events == 1 ? "" : "s") + ", " + r.ms() + " ms");
        });
    }

    /** UI thread. Mirrors Bitwig's protected Nr3 "Replace Onsets": begin, clear, set, end; nested so it's one undo step. */
    private static int write(Map<jIm, File> files, Map<File, List<Detector.Onset>> byFile) {
        List<JJe> open = new ArrayList<>();
        int n = 0;
        try {
            for (Map.Entry<jIm, File> e : files.entrySet()) {
                List<Detector.Onset> l = byFile.get(e.getValue());
                JJe content = l == null ? null : e.getKey().Yyd();
                if (content == null || content.pav() == null) continue; // deleted or undone since Detect started
                if (content.KYe(tvR.class) instanceof tvR doc) doc.fJ3();
                if (!content.dHm("Detect Transients", new Crr[0])) continue;
                open.add(content);
                qUs onsets = content.EeZ();
                onsets.nhA();
                onsets.dHm(toAor(l));
                n++;
            }
        } finally {
            for (int i = open.size() - 1; i >= 0; i--) open.get(i).ijj();
        }
        return n;
    }

    /** Bitwig's onset list: seconds from the file's start, strength 0..2, a 7-value classifier vector (unused). */
    static Xi toAor(List<Detector.Onset> l) {
        List<Xh> q = new ArrayList<>(l.size());
        for (Detector.Onset o : l) {
            if (!Double.isFinite(o.time()) || !Double.isFinite(o.strength())) continue;
            q.add(new Xh(Math.max(0, o.time()), Math.max(0, Math.min(2, o.strength())), new double[7]));
        }
        return new Xi(q);
    }
}
