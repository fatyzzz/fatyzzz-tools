package io.github.fatyzzz.tracker;

import bitwig.obf.dMt; // a popup menu
import bitwig.obf.dtt; // what a mouse press returns (a drag, or none)
import bitwig.obf.dwF; // a widget
import bitwig.obf.dty; // a wheel handler
import bitwig.obf.eqs; // key down
import bitwig.obf.eqt; // key up
import bitwig.obf.eqw; // modifier keys
import bitwig.obf.eqx; // mouse button
import bml.pianoroll.PianoRoll;
import io.github.fatyzzz.tracker.core.Audition;
import io.github.fatyzzz.tracker.core.Edits;
import io.github.fatyzzz.tracker.core.Keymap;
import io.github.fatyzzz.tracker.core.Scale;
import com.bitwig.base.geom.ijY;
import com.bitwig.base.geom.mLC; // an orientation
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/** The tracker panel widget: forwards Bitwig's paint, mouse and key callbacks. Runs on Bitwig's UI thread. */
final class TrackerGrid extends dwF {
  static final Set<TrackerGrid> LIVE = Collections.newSetFromMap(new WeakHashMap<>());
  private static boolean listening;
  // one ticker for all panels; it holds no panel, so a panel nobody closed can still be collected
  private static volatile Thread ticker;
  private static volatile boolean tickQueued;

  final State s = new State(this::repaint);
  private final Painter painter = new Painter();
  private volatile boolean dirty = true, reloadQueued;
  private boolean wasFocused;
  private int tick, themeSeen = -1;
  private long focusUntil, hoverAt;
  private Press drag; // the press whose pointer selects rows (and scrolls at the grid's edges)

  TrackerGrid() {
    LIVE.add(this);
    if (!listening) {
      listening = true;
      PianoRoll.onChange(() -> { for (TrackerGrid g : List.copyOf(LIVE)) Glue.guard("clip change", g::clipChanged); });
    }
    if (ticker == null) {
      Thread t = new Thread(TrackerGrid::tickLoop, "fatyzzz-tracker-ticker");
      t.setDaemon(true);
      ticker = t;
      t.start();
    }
  }

  /** Settings changed: every open panel paints again (any thread). */
  static void repaintAll() { Glue.ui(() -> { for (TrackerGrid g : List.copyOf(LIVE)) g.repaint(); }); }

  // ---------------- widget ----------------

  @Override public ijY mL_() { return ijY.beI(); }
  @Override public ijY iH_() { return new ijY(600, 300); }
  @Override public ijY nj_() { return ijY.Gef(); }
  @Override public dwF neH() { return this; }

  @Override
  public void iy_() { // disposed
    Glue.guard("close", () -> { LIVE.remove(this); s.play.dispose(); Clips.launcherBeat(null); });
    super.iy_();
  }

  /** True while key presses come to this widget (the window's key target is this one). */
  boolean focused() {
    try { var win = jg_(); return win != null && win.Sc3() == this; } catch (Throwable t) { return false; }
  }

  /**
   * Bitwig asks this for the action a press here would start, also while the pointer only hovers (many calls per
   * second), so nothing happens here: the returned action does its work when the press really starts.
   */
  @Override
  public dtt beI(eqx button, double x, double y, eqw mods, int clicks) {
    Painter.Hot before = painter.hotAt(painter.hoverX, painter.hoverY), now = painter.hotAt(x, y);
    painter.hoverX = x;
    painter.hoverY = y;
    hoverAt = System.nanoTime();
    if (before != now) repaint(); // hover highlight and the hint bar follow the pointer
    return new Press(x, y, button);
  }

  /** Right-click (and the toolbar's "..." button): Bitwig's own popup menu with the rarer options. */
  @Override public boolean ja_() { return true; } // this widget has a context menu
  @Override public boolean jb_() { return false; } // and it holds only our items, not the parents'

  @Override
  public void beI(dMt menu, double x, double y, eqw mods) {
    super.beI(menu, x, y, mods);
    try { fillMenu(menu); Glue.debug("menu built at " + Math.round(x) + "," + Math.round(y)); } catch (Throwable t) { Glue.log("menu: " + t); }
  }

  private void item(dMt m, String label, boolean on, Runnable r) {
    Runnable run = () -> Glue.guard("menu: " + label, () -> { r.run(); repaint(); });
    m.beI(on ? label + "   \u2713" : label, run);
  }

  private void fillMenu(dMt m) {
    String alt = Painter.MAC ? "Option" : "Alt", cmd = Painter.MAC ? "Cmd" : "Ctrl", bs = Painter.MAC ? "Delete" : "Backspace";
    m.Gef("Tracker");
    item(m, "Insert a row in this column  (" + alt + "+" + bs + ")", false, () -> s.apply(Edits.insertRow(s.L().pat, s.row, s.col), "insert row"));
    item(m, "Insert a row in all columns  (" + cmd + "+" + alt + "+" + bs + ")", false, () -> s.apply(Edits.insertRow(s.L().pat, s.row, -1), "insert row"));
    item(m, "New clip  (" + cmd + "+" + alt + "+B)", false, s::newClip);
    item(m, "Clone this clip  (" + cmd + "+" + alt + "+K)", false, s::cloneClip);
    item(m, "Loop the selected rows in Free play  (" + cmd + "+" + alt + "+O)", s.loopFrom >= 0, s::loopFromSelection);
    item(m, "Chain play: go on with the next touching clip  (" + cmd + "+" + alt + "+P)", s.chainPlay, () -> Keys.toggleChain(s));
    Lane cur = s.L();
    dMt cols = m.sCA("Columns on this track");
    for (Lane.Field f : Lane.Field.values())
      if (f != Lane.Field.VEL) item(cols, f.label, cur.view.shown.contains(f), () -> Painter.toggleField(s, cur, f));
    dMt size = m.sCA("Text size");
    for (String z : Options.ZOOMS) item(size, z, Options.fmt(Options.zoom).equals(z), () -> Options.setZoom(Double.parseDouble(z)));
    item(m, "After typing, jump to the next note in the column  (F5)", s.nextNote, () -> s.nextNote = !s.nextNote);
    item(m, "All tracks side by side  (F11)", s.multi, () -> { s.multi = !s.multi; s.reload(); });
    item(m, "A new row cuts the notes still sounding  (F9)", s.choke, () -> s.choke = !s.choke);
    item(m, "Keep the cursor row centred", Options.center, () -> Options.setCenter(!Options.center));
    item(m, "Row numbers in decimal", Painter.decimalRows, () -> Painter.setDecimalRows(!Painter.decimalRows));
    dMt len = m.sCA("How long Enter plays a note  (F10)");
    for (Audition.Length v : Audition.Length.values())
      if (v != Audition.Length.FIXED_ROWS) item(len, lengthName(v), s.length == v, () -> s.length = v);
    dMt sc = m.sCA("Scale (Shift+key = chord)");
    item(sc, "Off", s.scale == null, () -> s.scale = null);
    for (Scale.Mode md : Scale.Mode.values())
      item(sc, nice(md.name()), s.scale != null && s.scale.mode() == md, () -> s.scale = new Scale(s.scale == null ? 0 : s.scale.root(), md));
    dMt root = m.sCA("Scale root");
    for (int i = 0; i < 12; i++) {
      final int r = i;
      item(root, Keymap.name(60 + i).substring(0, 2).replace("-", ""), s.scale != null && s.scale.root() == i,
          () -> s.scale = new Scale(r, s.scale == null ? Scale.Mode.MAJOR : s.scale.mode()));
    }
    dMt th = m.sCA("Theme");
    for (int i = 0; i < Theme.NAMES.length; i++) { final int v = i; item(th, Theme.NAMES[i], Options.palette == i, () -> Options.setPalette(v)); }
    item(m, "Key list  (?)", s.help, () -> s.help = !s.help);
  }

  private static String lengthName(Audition.Length v) {
    return switch (v) { case NOTE -> "As written"; case ONE_ROW -> "One row"; case UNTIL_NEXT -> "Until the next note"; default -> nice(v.name()); };
  }

  private static String nice(String enumName) {
    String n = enumName.toLowerCase().replace('_', ' ');
    return Character.toUpperCase(n.charAt(0)) + n.substring(1);
  }

  /** A press: clicks a header item, or places the cursor (Shift extends the selection) and selects while dragging. */
  private final class Press extends dtt {
    private final double px, py;
    private final eqx button;
    private double ox = Double.NaN, oy, lastX, lastY;
    private boolean logged, started, dragged;
    private Painter.Hot dragHot; // a number field being dragged
    private int dragSteps;

    Press(double px, double py, eqx button) { this.px = px; this.py = py; this.button = button; }

    /** Tooltip for the point this press was made for (Bitwig asks while the pointer rests). */
    @Override
    public String beI(double x, double y, eqw mods) {
      Painter.Hot h = painter.hotAt(px, py);
      return h != null && h.tip() != null ? h.tip() : super.beI(x, y, mods);
    }

    @Override
    public void beI(bitwig.obf.dLf e) { // the button went down (the factory and the attach call also run on hover)
      super.beI(e);
      if (started) return;
      started = true;
      Glue.guard("press", this::down);
    }

    private void down() {
      eqw mods = af();
      ju_(); // take keyboard focus
      focusUntil = System.nanoTime() + 300_000_000L; // Bitwig's click handling takes focus back; re-take it for a while
      boolean shift = mods != null && (mods.ymo() & Keys.SHIFT) != 0;
      painter.holdTop = false;
      drag = null;
      Painter.Hot h = painter.hotAt(px, py);
      if (button == eqx.sCA) { gNZ(px, py, mods); kwH(); return; } // right button: the options menu
      if (h != null) {
        Glue.debug("press " + Math.round(px) + "," + Math.round(py) + " button " + button + "/" + (button == null ? -1 : button.Bqk) + " -> " + (h.menu() ? "menu" : "control: " + h.tip()));
        if (h.menu()) { gNZ(px, py, mods); kwH(); repaint(); return; } // builds the menu through beI(dMt, ...) above and shows it; the press ends here, as Bitwig's own menu buttons do
        if (h.step() != null) dragHot = h; // a number field: a drag changes it, a plain click steps it on release
        else painter.click(px, py);
        repaint();
        return;
      }
      int[] hit = painter.cell(s, px, py);
      Glue.debug("press " + Math.round(px) + "," + Math.round(py) + " -> " + (hit == null ? "header" : "lane " + hit[0] + " row " + hit[1] + " col " + hit[2] + " sub " + hit[3]));
      if (hit != null) {
        if (hit[0] != s.lane) { s.anchorRow = -1; s.lane = hit[0]; }
        s.select(shift);
        s.row = hit[1];
        s.col = hit[2];
        s.sub = hit[3];
        lastX = px;
        lastY = py;
        drag = this;
        painter.holdTop = true; // rows under the pointer stay put while it drags
      }
      repaint();
    }

    @Override
    public void beI(bitwig.obf.dLg e) { // the button went up
      super.beI(e);
      Glue.guard("release", () -> {
        if (dragHot != null && !dragged) { painter.click(px, py); repaint(); }
        dragHot = null;
        if (drag == this) { drag = null; painter.holdTop = false; repaint(); }
      });
    }

    @Override
    public void beI(bitwig.obf.dLk e) {
      Glue.guard("drag", () -> {
        // event coordinates are not widget-local: move by the distance from the first drag event
        double ex = e.wLf(), ey = e.dvk();
        if (Double.isNaN(ox)) { ox = ex; oy = ey; }
        if (dragHot != null) { // a number field: one step per 8 design pixels, up = more
          int n = (int) ((oy - ey) / (8 * painter.u)) - dragSteps;
          if (n != 0) { dragged = true; dragSteps += n; dragHot.step().accept(n); repaint(); }
          return;
        }
        if (!logged) { logged = true; Glue.debug("drag " + ex + "," + ey + " af/kwH " + e.af() + "," + e.kwH() + " press " + px + "," + py); }
        if (drag != this) return;
        lastX = px + ex - ox;
        lastY = py + ey - oy;
        selectTo(lastX, lastY);
      });
    }

    /** Moves the selection end to the row under the pointer; beyond the grid's edge, to the edge row (the tick scrolls). */
    void selectTo(double x, double y) {
      int[] hit = painter.cell(s, x, Math.max(painter.gridTop, Math.min(painter.gridBottom - 1, y)));
      if (hit == null || hit[0] != s.lane) return;
      if (s.anchorRow < 0 && (hit[1] != s.row || hit[2] != s.col)) s.select(true);
      s.row = hit[1];
      s.col = hit[2];
      repaint();
    }

    /** One row per tick while the pointer is held above or below the grid. */
    void autoScroll() {
      int d = lastY < painter.gridTop ? -1 : lastY >= painter.gridBottom ? 1 : 0;
      if (d == 0) return;
      s.top = Math.max(0, Math.min(Math.max(0, s.rows() - painter.visible), s.top + d));
      selectTo(lastX, lastY);
    }
  }

  // ---------------- wheel: one row per line ----------------

  @Override public dty beI(double x, double y, mLC o, eqw m) { return wheel(o, x, y); }
  @Override public dty Gef(double x, double y, mLC o, eqw m) { return wheel(o, x, y); }

  private double wheelRest, wheelSide;

  private dty wheel(mLC o, double x, double y) {
    return new dty(this) {
      @Override
      public void beI(bitwig.obf.dLl e) {
        Glue.guard("wheel", () -> {
          double d = e.kwH() != 0 ? e.kwH() : e.y3f();
          Glue.debug("wheel " + o + " iFu=" + e.iFu() + " kwH=" + e.kwH() + " y3f=" + e.y3f() + " af=" + e.af() + " Hqm=" + e.Hqm());
          if (e.iFu() != null && e.iFu().beI()) { // horizontal: the next / previous track in the all-tracks view, else note column
            wheelSide += d;
            int n = (int) wheelSide;
            if (n == 0) return;
            wheelSide -= n;
            // + n: content follows the fingers like the rest of macOS (natural scrolling); - n felt reversed
            if (s.lanes.size() < 2) s.col = Math.max(0, Math.min(s.L().columns() - 1, s.col + n)); // the view follows the cursor
            else s.lane = Math.max(0, Math.min(s.lanes.size() - 1, s.lane + n));
            s.anchorRow = -1;
            Painter.clampCursor(s);
            repaint();
            return;
          }
          wheelRest += d / 3; // kwH counts lines, 3 per notch; a row per line felt too fast on a trackpad
          int n = (int) wheelRest;
          if (n == 0) return;
          wheelRest -= n;
          Painter.Hot h = painter.hotAt(x, y);
          if (h != null && h.step() != null) { h.step().accept(Integer.signum(n)); repaint(); return; } // over a number field: one step per notch
          if (h != null) return;
          s.row = Math.max(0, Math.min(s.rows() - 1, s.row + n)); // natural scrolling, see above
          repaint();
        });
      }
    };
  }

  /** Paints now; the tick paints only for changes it finds itself (hover, focus, theme), so nothing paints twice. */
  void repaint() { dirty = false; OCx(); }

  /** A clip changed somewhere in the project: this panel reloads at once while typed into, else once on its next visible tick. */
  private void clipChanged() {
    if (wasFocused) s.reload();
    else reloadQueued = true;
  }

  void stepAuditionAction(boolean allTracks) {
    Glue.guard("step audition", () -> { s.play.stepAudition(allTracks ? Player.Step.ALL_TRACKS : Player.Step.ROW); repaint(); });
  }

  // ---------------- ticking: binding, follow, repaint ----------------

  private static void tickLoop() {
    try {
      while (ticker == Thread.currentThread()) {
        Thread.sleep(33);
        if (tickQueued) continue;
        tickQueued = true;
        Glue.ui(TrackerGrid::tickAll);
      }
    } catch (InterruptedException ignored) {
    }
  }

  private static void tickAll() {
    tickQueued = false;
    if (LIVE.isEmpty()) { ticker = null; return; } // the last panel is gone: the thread ends, the next panel starts one
    for (TrackerGrid g : List.copyOf(LIVE)) Glue.guard("tick", g::onTick);
  }

  private void onTick() {
    s.play.tick(); // timed note-offs, also while the panel is hidden
    if (!TUb()) { // off screen: nothing to paint, and no key-up will come
      if (wasFocused) { wasFocused = false; s.play.releaseAll(); }
      return;
    }
    if (focusUntil != 0) { ju_(); if (System.nanoTime() > focusUntil) focusUntil = 0; }
    if (painter.hoverX >= 0 && System.nanoTime() - hoverAt > 3_000_000_000L) { painter.hoverX = painter.hoverY = -1; dirty = true; } // no pointer-left callback
    boolean f = focused();
    if (f != wasFocused) {
      wasFocused = f;
      dirty = true;
      if (!f) s.play.releaseAll(); // keys went elsewhere: their key-ups will not come here
    }
    if (reloadQueued) { reloadQueued = false; s.reload(); dirty = true; }
    if (tick++ % 6 == 0) {
      s.bindToDetailEditor();
      Theme.current(this);
      if (Theme.version != themeSeen) { themeSeen = Theme.version; dirty = true; }
    }
    if (!s.free && s.clip != null) s.play.followPlayhead(); // also with Follow off: the playhead row stays current, only scrolling stops
    if (drag != null) drag.autoScroll();
    if (dirty) { dirty = false; OCx(); }
  }

  // ---------------- keys ----------------

  @Override
  public boolean Gef(eqs e) {
    String k = "?";
    int r0 = s.row, c0 = s.col;
    try {
      int mods = e.byf() == null ? 0 : e.byf().ymo();
      k = Keys.remap(Keys.name(e), mods); // remaps never apply under Cmd/Ctrl/Alt, so Cmd+C stays copy
      boolean used = Keys.down(s, k, mods, e.iMb());
      Glue.debug("key " + k + " mods=" + mods + " used=" + used + " row " + r0 + "->" + s.row + " col " + c0 + "->" + s.col);
      return used;
    } catch (Throwable ex) { // also Errors: a name missing on another Bitwig build
      Glue.log("key " + k + ": " + ex);
      return true;
    } finally {
      repaint();
    }
  }

  @Override
  public boolean Gef(eqt e) {
    Glue.guard("key up", () -> Keys.up(s, Options.remap(Keys.name(e)))); // ends a recorded note; only the note held by this key stops
    return false;
  }

  // ---------------- painting ----------------

  @Override
  public void sCA(com.bitwig.graphics.ijY g) {
    super.sCA(g);
    g.ZRB();
    try { painter.paint(g, this, s, rtK(), cBV(), wasFocused); } catch (Throwable t) { Glue.log("paint: " + t); } finally { g.jTs(); }
  }
}
