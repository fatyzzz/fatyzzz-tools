package io.github.fatyzzz.tracker;

import bitwig.obf.dLH; // a checkbox menu item
import bitwig.obf.dMd; // any menu item
import bitwig.obf.dSM; // a key shortcut
import bitwig.obf.dMt; // a popup menu
import bitwig.obf.dtt; // what a mouse press returns (a drag, or none)
import bitwig.obf.dwF; // a widget
import bitwig.obf.dty; // a wheel handler
import bitwig.obf.eqp; // a key
import bitwig.obf.eqs; // key down
import bitwig.obf.eqt; // key up
import bitwig.obf.eqv; // the keys by name
import bitwig.obf.eqw; // modifier keys
import bitwig.obf.eqx; // mouse button
import bml.pianoroll.PianoRoll;
import io.github.fatyzzz.tracker.core.Audition;
import io.github.fatyzzz.tracker.core.Keymap;
import io.github.fatyzzz.tracker.core.Scale;
import io.github.fatyzzz.tracker.core.Selection;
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

  /** Right-click and the toolbar's "..." button: Bitwig's own popup menu. Which one depends on where the click landed. */
  @Override public boolean ja_() { return true; } // this widget has a context menu
  @Override public boolean jb_() { return false; } // and it holds only our items, not the parents'

  @Override
  public void beI(dMt menu, double x, double y, eqw mods) {
    super.beI(menu, x, y, mods);
    try {
      Painter.Hot h = painter.hotAt(x, y);
      int[] hit = h != null && h.menu() ? null : painter.cell(s, x, y);
      int head = painter.headerLane(x, y);
      if (hit != null) cellMenu(menu, hit);
      else if (head >= 0 && head < s.lanes.size()) headerMenu(menu, head);
      else settingsMenu(menu);
      repaint();
      Glue.debug("menu built at " + Math.round(x) + "," + Math.round(y) + ": " + (hit != null ? "cell" : head >= 0 ? "header" : "settings"));
    } catch (Throwable t) { Glue.log("menu: " + t); }
  }

  private Runnable guarded(String label, Runnable r) { return () -> Glue.guard("menu: " + label, () -> { r.run(); repaint(); }); }

  /**
   * Shows an item's shortcut in the menu's right-hand column, as Bitwig's own items do. `spec` is "cmd+alt+o" with
   * Bitwig's key names; a key Bitwig does not know is written after the label instead.
   */
  private static void key(dMd it, String spec) {
    if (spec == null) return;
    String[] p = spec.split("\\+");
    int mods = 0;
    for (int i = 0; i < p.length - 1; i++)
      mods |= switch (p[i]) { case "shift" -> Keys.SHIFT; case "alt" -> Keys.ALT; default -> Painter.MAC ? Keys.CMD : Keys.CTRL; };
    eqp k = eqv.beI(p[p.length - 1]);
    if (k != null) it.beI(dSM.beI(false, eqw.Gef(mods), k, false, null));
    else it.Bqk(spec);
  }

  private void item(dMt m, String label, String key, Runnable r) { key(m.beI(label, guarded(label, r)), key); }

  /** A checkbox item. The menu is built anew for every opening, so the tick is set once here. */
  private void check(dMt m, String label, String key, boolean on, Runnable r) {
    dLH it = dLH.beI(label);
    it.Gef(on);
    it.beI(guarded(label, r));
    key(it, key);
    m.Anf(it);
  }

  /** Menu 1, on a grid cell: editing only. A click outside the selection first moves the cursor there. */
  private void cellMenu(dMt m, int[] hit) {
    Selection sel = s.selection();
    if (hit[0] != s.lane || sel == null || hit[1] < sel.r0() || hit[1] > sel.r1() || hit[2] < sel.c0() || hit[2] > sel.c1()) {
      s.lane = hit[0];
      s.anchorRow = -1;
      s.row = hit[1];
      s.col = hit[2];
      s.sub = hit[3];
    }
    item(m, "Cut", "cmd+x", () -> Keys.cut(s));
    item(m, "Copy", "cmd+c", () -> Keys.copy(s));
    item(m, "Paste", "cmd+v", () -> Keys.paste(s, false));
    item(m, "Delete", "backspace", () -> Keys.clear(s));
    m.fpX(); // a separator before the next item
    dMt tr = m.sCA("Transpose");
    item(tr, "+1 semitone", "cmd+up", () -> Keys.transpose(s, 1, false));
    item(tr, "-1 semitone", "cmd+down", () -> Keys.transpose(s, -1, false));
    item(tr, "+12 semitones", "cmd+shift+up", () -> Keys.transpose(s, 1, true));
    item(tr, "-12 semitones", "cmd+shift+down", () -> Keys.transpose(s, -1, true));
    m.fpX();
    item(m, "Insert row", "alt+backspace", () -> Keys.insertRow(s, s.col));
    item(m, "Insert row, all columns", "cmd+alt+backspace", () -> Keys.insertRow(s, -1));
    item(m, "Delete row", "shift+backspace", () -> Keys.deleteRow(s, s.col));
    m.fpX();
    check(m, "Loop selected rows", "cmd+alt+o", s.loopFrom >= 0, s::loopFromSelection);
  }

  /** Menu 2, on a track header: that lane's columns and clips. */
  private void headerMenu(dMt m, int lane) {
    if (lane != s.lane) { s.lane = lane; s.anchorRow = -1; Painter.clampCursor(s); }
    Lane l = s.L();
    dMt cols = m.sCA("Columns");
    for (Lane.Field f : Lane.Field.values())
      if (f != Lane.Field.VEL && f != Lane.Field.FX) check(cols, f.label, null, l.view.shown.contains(f), () -> Painter.toggleField(s, l, f));
    if (l.track != null) {
      check(m, "Mute track", null, Glue.trackMuted(l.track), () -> Glue.toggleTrack(l.track, false));
      check(m, "Solo track", null, Glue.trackSolo(l.track), () -> Glue.toggleTrack(l.track, true));
    }
    if (l.prClip != null) {
      item(m, "Add Fx column", "Cmd+Alt+=", () -> Keys.fxColumns(s, lane, 1));
      if (l.fxCols() > 1) item(m, "Remove last Fx column", "Cmd+Alt+-", () -> Keys.fxColumns(s, lane, -1));
    }
    m.fpX();
    item(m, "New clip", "cmd+alt+b", s::newClip);
    item(m, "Clone clip", "cmd+alt+k", s::cloneClip);
  }

  /** Menu 3, the "..." button and everywhere else: settings only. */
  private void settingsMenu(dMt m) {
    dMt view = m.sCA("View");
    check(view, "All tracks", "f11", s.multi, () -> { s.multi = !s.multi; s.reload(); });
    check(view, "Keep cursor row centred", null, Options.center, () -> Options.setCenter(!Options.center));
    check(view, "Row numbers in decimal", null, Painter.decimalRows, () -> Painter.setDecimalRows(!Painter.decimalRows));
    view.fpX();
    dMt size = view.sCA("Text size");
    for (String z : Options.ZOOMS) check(size, z, null, Options.fmt(Options.zoom).equals(z), () -> Options.setZoom(Double.parseDouble(z)));
    dMt th = view.sCA("Theme");
    for (int i = 0; i < Theme.NAMES.length; i++) { final int v = i; check(th, Theme.NAMES[i], null, Options.palette == i, () -> Options.setPalette(v)); }

    dMt in = m.sCA("Input");
    check(in, "Jump to next note", "f5", s.nextNote, () -> s.nextNote = !s.nextNote);
    check(in, "Cut ringing notes", "f9", s.choke, () -> s.choke = !s.choke);
    in.fpX();
    dMt len = in.sCA("Audition length"); // F10 steps through these
    for (Audition.Length v : Audition.Length.values())
      if (v != Audition.Length.FIXED_ROWS) check(len, lengthName(v), null, s.length == v, () -> s.length = v);

    dMt sc = m.sCA("Scale"); // Shift+key types the scale's chord
    check(sc, "Off", null, s.scale == null, () -> s.scale = null);
    for (Scale.Mode md : Scale.Mode.values())
      check(sc, nice(md.name()), null, s.scale != null && s.scale.mode() == md, () -> s.scale = new Scale(s.scale == null ? 0 : s.scale.root(), md));
    sc.fpX();
    for (int i = 0; i < 12; i++) {
      final int r = i;
      check(sc, Keymap.name(60 + i).substring(0, 2).replace("-", ""), null, s.scale != null && s.scale.root() == i,
          () -> s.scale = new Scale(r, s.scale == null ? Scale.Mode.MAJOR : s.scale.mode()));
    }
    m.fpX();
    check(m, "Chain play", "cmd+alt+p", s.chainPlay, () -> Keys.toggleChain(s));
    check(m, "Key list", "shift+slash", s.help, () -> Keys.toggleHelp(s));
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
      if (button == eqx.sCA) { gNZ(px, py, mods); kwH(); return; } // right button: the menu for this place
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
            if (s.lanes.size() < 2) { s.col = Math.max(0, Math.min(s.L().allCols() - 1, s.col + n)); s.sub = Math.min(s.sub, s.L().lastSub(s.col)); } // the view follows the cursor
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
      Glue.debug("key " + k + " mods=" + mods + " used=" + used + " row " + r0 + "->" + s.row + " col " + c0 + "->" + s.col + (s.status.isEmpty() ? "" : " status: " + s.status));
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
