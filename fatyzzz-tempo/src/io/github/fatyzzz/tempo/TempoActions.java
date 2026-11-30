package io.github.fatyzzz.tempo;

import bitwig.obf.DyF;
import bitwig.obf.TKQ;
import bitwig.obf.ZSE;
import bitwig.obf.bju;
import bitwig.obf.poA;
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
    private static List<poA> regions(Object source) {
        Set<poA> out = new LinkedHashSet<>();
        List<?> items = source instanceof bju view && view.unz() != null && view.unz().ogS() instanceof ZSE list ? list.bJ_() : null;
        if (items != null) for (Object item : items) {
            if (item instanceof DyF event) event.vws().forEach(o -> { if (o instanceof poA r) out.add(r); });
            else if (item instanceof poA r) out.add(r);
            else if (item instanceof TKQ t && t.BZt() instanceof poA r) out.add(r);
        }
        if (out.isEmpty()) Hooks.MOD.log("tempo: Set Project Tempo from Track: no audio events in the selection "
                + (source == null ? "(none: Commander or shortcut)" : source.getClass().getName()));
        return new ArrayList<>(out);
    }
}
