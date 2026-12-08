package io.github.fatyzzz.tempo;

import bitwig.obf.tSF;
import bitwig.obf.aqP;
import bitwig.obf.Xtb;
import bitwig.obf.WIx;
import bitwig.obf.BJo; // the clip editor's selection when it is not a ZSE (seen on right-click there); bJ_() its items
import bitwig.obf.HGh;
import bitwig.obf.aID;
import bitwig.obf.jIm;
import bml.actions.ActionProvider;
import bml.actions.Actions;
import bml.actions.Menu;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Right-click on audio events or their clips on a track timeline > Set Project Tempo from Track (Project.fromTrack). */
public final class TempoActions implements ActionProvider {
    // the arranger only: the project tempo follows the arranger timeline (a launcher clip has none)
    // "arranger_clip": right-click on the clip itself (a dropped song is one clip around one event)
    private static final Menu[] EVENT_MENUS = {Menu.selection("arranger_clip"), Menu.selection("arranger_audio_note"),
            Menu.selection("arranger_clip_audio_note")};

    @Override
    public void declare(Actions a) {
        a.category("fatyzzz_tempo", "fatyzzz Tempo");
        a.action("fatyzzz_tempo_project", "fatyzzz Set Project Tempo from Track").menuLabel("Set Project Tempo from Track")
                .in(EVENT_MENUS).category("fatyzzz_tempo").onRun(ctx -> Project.fromTrack(regions(ctx.selection())));
    }

    /** The audio regions of the selected audio events (as fatyzzz Trim's). */
    private static List<jIm> regions(Object source) {
        Set<jIm> out = new LinkedHashSet<>();
        List<?> items = null;
        try { // an editor view's selection, or the Inspector's (as fatyzzz Transients)
            if (source instanceof aID view) items = view.yIz() != null && view.yIz().fQe() instanceof HGh list ? list.bR_() : view.yIz().fQe() instanceof BJo cnf ? cnf.bR_() : null;
            // 6.2: UIe() became xbZ(), returning the concrete zL
            else if (source instanceof aqP panel && panel.xbZ() != null) items = panel.xbZ().bR_();
        } catch (RuntimeException ignored) {
            // no selection
        }
        if (items != null) for (Object it : items) {
            Object item = it instanceof Xtb clip ? clip.HSk() : it; // a selected clip: its audio events
            if (item instanceof tSF event) event.SVx().forEach(o -> { if (o instanceof jIm r) out.add(r); });
            else if (item instanceof jIm r) out.add(r);
            else if (item instanceof WIx t && t.dws() instanceof jIm r) out.add(r);
        }
        if (out.isEmpty()) Hooks.MOD.log("tempo: Set Project Tempo from Track: no audio events in the selection "
                + (source == null ? "(none: Commander or shortcut)" : source.getClass().getName()));
        return new ArrayList<>(out);
    }
}
