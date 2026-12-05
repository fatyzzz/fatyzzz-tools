package io.github.fatyzzz.tracker;

import bml.panels.PanelProvider;
import bml.panels.Panels;

/** Declares the Tracker view to panel-management-framework. */
public final class TrackerPanels implements PanelProvider {
  @Override
  public void declare(Panels panels) {
    panels.view("tracker", "Tracker")
        .icon("tracker_icon")
        .scaleSetting(false) // the toolbar's Aa field is the one size control
        .content(context -> new TrackerGrid());
  }
}
