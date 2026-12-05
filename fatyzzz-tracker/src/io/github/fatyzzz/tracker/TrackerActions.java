package io.github.fatyzzz.tracker;

import bml.actions.ActionProvider;
import bml.actions.Actions;

/** Remappable shortcut slots for the tracker's main keys; they reach the tracker only while it has focus. */
public final class TrackerActions implements ActionProvider {
    @Override
    public void declare(Actions a) {
        a.category("fatyzzz_tracker", "fatyzzz Tracker");
        a.action("fatyzzz_tracker_step_audition", "Step Audition").category("fatyzzz_tracker")
                .bindOn(TrackerGrid.class).onRun(ctx -> { if (ctx.widget() instanceof TrackerGrid g) Glue.guard("step audition", () -> g.stepAuditionAction(false)); });
        a.action("fatyzzz_tracker_step_audition_all", "Step Audition All Tracks").category("fatyzzz_tracker")
                .bindOn(TrackerGrid.class).onRun(ctx -> { if (ctx.widget() instanceof TrackerGrid g) Glue.guard("step audition all tracks", () -> g.stepAuditionAction(true)); });
        a.action("fatyzzz_tracker_panic", "Stop All Notes").category("fatyzzz_tracker")
                .onRun(ctx -> Glue.guard("stop all notes", Player::panic));
    }
}
