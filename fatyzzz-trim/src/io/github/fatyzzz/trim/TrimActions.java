package io.github.fatyzzz.trim;

import bml.actions.ActionProvider;
import bml.actions.Actions;
import bml.actions.Menu;

/**
 * Right-click on audio events (track timeline and clip detail editor, arranger and launcher) > Trim Silence at
 * Start / Trim Silence at End, top-level items, shown only with "Show silence trim actions" on. Also shortcut slots
 * and Commander entries.
 */
public final class TrimActions implements ActionProvider {
    private static final Menu[] EVENT_MENUS = {
        Menu.selection("arranger_audio_note"), Menu.selection("arranger_clip_audio_note"),
        Menu.selection("launcher_audio_note"), Menu.selection("launcher_clip_audio_note"),
    };

    @Override
    public void declare(Actions a) {
        a.category("fatyzzz_trim", Trimmer.TITLE);
        a.action("fatyzzz_trim_start", "fatyzzz Trim Silence at Start").menuLabel("Trim Silence at Start").in(EVENT_MENUS)
                .visibleWhen(ctx -> Options.showTrim)
                .category("fatyzzz_trim").onRun(ctx -> Trimmer.run(ctx.selection(), true));
        a.action("fatyzzz_trim_end", "fatyzzz Trim Silence at End").menuLabel("Trim Silence at End").in(EVENT_MENUS)
                .visibleWhen(ctx -> Options.showTrim)
                .category("fatyzzz_trim").onRun(ctx -> Trimmer.run(ctx.selection(), false));
    }
}
