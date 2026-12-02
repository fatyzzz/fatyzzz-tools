package io.github.fatyzzz.audioquantize;

import bitwig.obf.DyF; // an audio event (clip editor item); vws() its audio regions
import bitwig.obf.GRp; // a menu's selection
import bitwig.obf.Pws;
import bitwig.obf.TKQ; // a selected audio event item; BZt() its event
import bitwig.obf.T; // the editor selection Bitwig's own actions use; VNw() its grid source
import bitwig.obf.YLc; // the selection model behind a menu; gm_() its Pws (as Tjg.Bqk does)
import bitwig.obf.Cnf; // the clip editor's selection when it is not a ZSE (seen on right-click there); bJ_() its items
import bitwig.obf.ZSE; // a selection list; bJ_() its items
import bitwig.obf.bYA;
import bitwig.obf.bju; // a menu's selection view; unz() its GRp
import bitwig.obf.eOj; // an arranger clip; qVz() its content
import com.bitwig.flt.document.core.master.fRJ; // an event's sample ref; tWW() its file
import bitwig.obf.gZu;
import bitwig.obf.klW;
import bitwig.obf.poA; // an audio region (event)
import bml.actions.ActionProvider;
import bml.actions.Actions;
import bml.actions.Menu;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Onset;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Params;
import io.github.fatyzzz.audioquantize.core.AudioQuantCore.Timebase;
import io.github.fatyzzz.audioquantize.core.GrooveCore;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Right-click on audio clips or audio events > Extract Groove from Audio (top level, no submenu). Also in the
 * Commander, where there is no selection to act on. onRun runs on Bitwig's
 * UI thread (action-menu-composition-framework README, "declare, onRun and visibleWhen run on Bitwig's UI thread"),
 * so the edits are made right there, no asyncExec needed.
 */
public final class AudioActions implements ActionProvider {
    /** Clips, audio events on the track timeline (mGe, YRW) and in the clip detail editor (uVS, CCT): the four Tjg kinds. */
    private static final Menu[] AUDIO_MENUS = {
        Menu.selection("arranger_clip"), Menu.selection("arranger_audio_note"), Menu.selection("arranger_clip_audio_note"),
        Menu.selection("launcher_clip"), Menu.selection("launcher_audio_note"), Menu.selection("launcher_clip_audio_note"),
    };
    private static final bml.api.Bml.Mod LOG = bml.api.Bml.mod(Options.MOD_ID);

    @Override
    public void declare(Actions a) {
        a.category("fatyzzz_audio_quantize", AudioQuantizer.TITLE);
        a.action("fatyzzz_audio_quantize_groove", "fatyzzz Extract Groove from Audio").menuLabel("Extract Groove from Audio")
                .in(AUDIO_MENUS).category("fatyzzz_audio_quantize").onRun(ctx -> guarded("groove", () -> groove(ctx.selection())));
    }

    private static void guarded(String what, Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            LOG.log("Audio quantize action failed: " + what, t);
            AudioQuantizer.toast(what + " failed, see the log. Undo reverts any change");
        }
    }

    /** The menu's audio regions (value: the selection item when the menu held one), or null with a message. */
    private static Map<poA, TKQ> regions(Object source) {
        GRp g = source instanceof bju view ? view.unz() : null;
        Map<poA, TKQ> out = new LinkedHashMap<>();
        java.util.List<?> items = g == null ? null : g.ogS() instanceof ZSE list ? list.bJ_() : g.ogS() instanceof Cnf cnf ? cnf.bJ_() : null;
        if (items != null) {
            for (Object item : items) {
                Object inner = item instanceof eOj clip ? clip.qVz() : item;
                if (inner instanceof DyF event) event.vws().forEach(o -> { if (o instanceof poA r) out.put(r, null); });
                else if (inner instanceof poA r) out.put(r, null);
                else if (inner instanceof TKQ t && t.BZt() instanceof poA r) out.put(r, t);
            }
        }
        out.keySet().removeIf(r -> r.p1J() == null || r.p1J().Anf()); // reversed audio: seconds fall as beats rise
        if (out.isEmpty()) {
            AudioQuantizer.toast(source == null
                    ? "from a shortcut or the Commander there's no clip to act on; use the audio event's right-click menu"
                    : "select audio events (not reversed) first");
            return null;
        }
        return out;
    }

    private static Pws pws(Object source) {
        return source instanceof bju view && view.unz() instanceof YLc y ? y.gm_() : null;
    }

    private static bYA settings(poA a) {
        return ((gZu) a).QfO().PqZ().wtb();
    }

    /**
     * Strong onsets at lane beats, inside the event; same filters as the quantize (Bitwig's sensitivity, ours).
     * rawTempo: the tempo map for a RAW event (lane = editor timeline here), null for a warped one.
     */
    private static List<Onset> hits(poA a, Params p, Timebase rawTempo) {
        List<Onset> out = new ArrayList<>();
        for (Onset o : AudioQuantCore.strong(AudioQuantizer.onsets(a, a.ie(), rawTempo), p)) {
            if (o.beat() >= a.ie() && o.beat() < a.oiY()) out.add(o);
        }
        return out;
    }

    static void groove(Object source) {
        Map<poA, TKQ> rs = regions(source);
        if (rs == null) return;
        poA head = rs.keySet().iterator().next();
        bYA s = settings(head);
        Params p = AudioQuantizer.params(1, s);
        Timebase tempo = AudioQuantizer.tempo(pws(source), 0);
        List<Onset> all = new ArrayList<>();
        double first = Double.POSITIVE_INFINITY;
        int raw = 0;
        // shortcut: lane beats of all selected events are taken as one timeline (fine within one clip)
        for (poA a : rs.keySet()) {
            if (a.ZRB() && tempo == null) { raw++; continue; }
            all.addAll(hits(a, p, a.ZRB() ? tempo : null));
            first = Math.min(first, a.ie());
        }
        String rawNote = raw > 0 ? ", " + raw + " RAW events skipped: no editor tempo map from this menu" : "";
        if (all.isEmpty()) { AudioQuantizer.toast("no onsets above the sensitivity, no groove written" + rawNote); return; }
        double origin = Math.floor(first / 4) * 4; // shortcut: 4/4 bars from the lane start
        File audio = audioFile(head);
        String name = audio == null ? "Audio" : audio.getName().replaceFirst("\\.[^.]*$", "");
        double step = step(source, s);
        double[] beats = new double[all.size()];
        for (int i = 0; i < beats.length; i++) beats[i] = all.get(i).beat();
        GrooveCore.Groove g = GrooveCore.build(name, all, origin, step > 0 ? GrooveCore.base(step) : GrooveCore.baseFromHits(beats));
        String baseNote = step > 0 ? "" : " (from the audio)";
        Path dir = grooveFolder().resolve("Custom");
        try {
            // same audio file = same groove file, overwritten on re-extract
            String src = audio != null ? audio.getAbsolutePath() : name;
            Path f = GrooveCore.write(dir, GrooveCore.fileName(name), g, src);
            String info = ", " + g.times().length + " hits, " + (int) g.length() + " beats, base " + BASE_NAMES[g.base()]
                    + baseNote + rawNote;
            AudioQuantizer.toast(GlobalGroove.select(f)
                    ? "groove " + f.getFileName() + " selected in Global Groove" + info + ", saved to " + f.getParent()
                    : "groove saved to " + f + info + "; load it in Global Groove's Groove File tab");
        } catch (java.io.IOException e) {
            LOG.log("Couldn't write the groove", e);
            AudioQuantizer.toast("couldn't write the groove to " + dir + ": " + e.getMessage());
        }
    }

    /** Global Groove's own groove folder (its Ui.grooveFolder(), copied): Desktop/Grooves, else ~/Grooves. */
    static Path grooveFolder() {
        Path home = Path.of(System.getProperty("user.home"));
        Path desktop = home.resolve("Desktop");
        if (!Files.isDirectory(desktop) && System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            String od = System.getenv("OneDrive");
            if (od != null && Files.isDirectory(Path.of(od, "Desktop"))) desktop = Path.of(od, "Desktop");
        }
        return Files.isDirectory(desktop) ? desktop.resolve("Grooves") : home.resolve("Grooves");
    }

    private static final String[] BASE_NAMES = {"1/4", "1/8", "1/8T", "1/16", "1/16T", "1/32"};

    /** The editor's grid step (Bitwig's klW from the quantize settings, as Tjg.byf builds it), NaN if unknown. */
    private static double step(Object source, bYA s) {
        try {
            Pws pws = pws(source);
            if (!(pws instanceof T t)) return Double.NaN;
            klW k = t.VNw().beI((bitwig.obf.IwY) s);
            double z = k.MgQ(0);
            return (k.unz(k.unz(z)) - z) / 2; // two lines on = one swing period = 2 steps
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }

    private static File audioFile(poA a) {
        try {
            fRJ f = a.GKF();
            return f == null ? null : f.tWW();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
