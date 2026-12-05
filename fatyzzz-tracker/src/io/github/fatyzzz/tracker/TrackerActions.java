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
        onGrid(a, "fatyzzz_tracker_chain_play", "Chain Play On / Off", Keys::toggleChain);
        onGrid(a, "fatyzzz_tracker_new_pattern", "New Pattern", State::newClip);
        onGrid(a, "fatyzzz_tracker_clone_pattern", "Clone Pattern", State::cloneClip);
        onGrid(a, "fatyzzz_tracker_loop_selection", "Loop Selected Rows", State::loopFromSelection);
    }

    /** An action on the focused tracker panel's state; the panel repaints after it. */
    private static void onGrid(Actions a, String id, String label, java.util.function.Consumer<State> run) {
        a.action(id, label).category("fatyzzz_tracker")
                .bindOn(TrackerGrid.class).onRun(ctx -> { if (ctx.widget() instanceof TrackerGrid g) Glue.guard(label.toLowerCase(), () -> { run.accept(g.s); g.repaint(); }); });
    }
}
