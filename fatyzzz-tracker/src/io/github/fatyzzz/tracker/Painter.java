package io.github.fatyzzz.tracker;

import bitwig.obf.drf;
import bitwig.obf.dwF;
import bitwig.obf.ehb;
import com.bitwig.graphics.iiG; // a font ready to draw with
import io.github.fatyzzz.tracker.core.Cell;
import io.github.fatyzzz.tracker.core.FxCommand;
import io.github.fatyzzz.tracker.core.Keymap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.IntConsumer;

/**
 * Paints the pattern editor in Bitwig's visual language and remembers where things are for the mouse. UI thread.
 * Zones from the top: toolbar (painted look-alikes of Bitwig's toggles, segmented groups and number fields), track
 * headers, the grid, a hint bar. Every size is a multiple of `u` (1 px of the design at the current zoom) and every
 * colour is opaque (blends are mixed here), so it looks the same on any backend.
 */
final class Painter {
  /** A clickable area recorded while painting. `step` takes wheel and drag steps (+1 = up); `menu` = a click opens the options menu. */
  record Hot(double x, double y, double w, double h, Runnable click, IntConsumer step, String tip, boolean menu) {
    boolean has(double px, double py) { return px >= x && px < x + w && py >= y && py < y + h; }
  }

  static final boolean MAC = System.getProperty("os.name", "").startsWith("Mac");
  static volatile boolean decimalRows = Options.STORE.getBoolean("decimal_rows", false);

  static void setDecimalRows(boolean v) { decimalRows = v; Options.STORE.putBoolean("decimal_rows", v); }

  double cw, rowH = 16, u = 1; // character cell width, row height, design pixel (set on every paint)
  double hoverX = -1, hoverY = -1; // pointer, widget-local
  double gridTop, gridBottom; // the rows' area, widget-local
  int visible = 1; // rows that fit
  boolean holdTop; // a mouse drag is selecting: the view does not re-centre under the pointer
  final List<Hot> hots = new ArrayList<>();
  private final List<double[]> laneX = new ArrayList<>(); // per lane on screen: x of its first shown column, lane index, that column
  private final Map<Lane.View, Integer> firstCol = new WeakHashMap<>(); // per track view: note columns scrolled off to the left
  private int cur, hiddenLeft, hiddenRight; // cursor lane (clamped), lanes off screen on each side
  private int rowDigits = 2, helpFirst;
  private double limit = Double.MAX_VALUE; // toolbar controls that would end past this are not drawn (they are in the menu)

  private com.bitwig.graphics.ijY g;
  private Theme t;
  private iiG mono, ui, small;
  private boolean monoOk = true;
  private double em, fH, px; // current font's ascent and height; one design pixel, at least one device pixel
  private double tbH, ctlH, ctlY, barH, nameH, labH, hintH;

  double rowNumW() { return cw * Math.max(4, rowDigits + 1); }

  Hot hotAt(double x, double y) {
    for (Hot h : hots) if (h.has(x, y)) return h;
    return null;
  }

  /** Runs the clickable under a point; true if there was one. */
  boolean click(double x, double y) {
    Hot h = hotAt(x, y);
    if (h == null) return false;
    if (h.click() != null) h.click().run();
    return true;
  }

  /** {lane, row, col, sub} under a point in the grid, or null outside it. Row is clamped. */
  int[] cell(State s, double x, double y) {
    if (cw <= 0 || y < gridTop || y >= gridBottom || laneX.isEmpty()) return null;
    int r = Math.max(0, Math.min(s.rows() - 1, s.top + (int) ((y - gridTop) / rowH)));
    for (int j = laneX.size() - 1; j >= 0; j--) {
      int i = (int) laneX.get(j)[1];
      if (x < laneX.get(j)[0] || i >= s.lanes.size()) continue;
      Lane l = s.lanes.get(i);
      int fc = (int) laneX.get(j)[2];
      double rel = (x - laneX.get(j)[0]) / cw;
      int c = l.colAt(fc * l.colChars() + (int) Math.max(0, rel));
      int ch = (int) (rel + fc * l.colChars() - l.colX(c));
      int sub = l.isFx(c) ? Math.max(0, ch) : l.subAt(ch);
      return new int[] {i, r, c, Math.min(sub, l.lastSub(c))};
    }
    return new int[] {(int) laneX.get(0)[1], r, (int) laneX.get(0)[2], 0};
  }

  /** The lane whose header (name, column labels) is under a point, or -1. */
  int headerLane(double x, double y) {
    if (y < tbH || y >= gridTop || laneX.isEmpty()) return -1;
    for (int j = laneX.size() - 1; j > 0; j--) if (x >= laneX.get(j)[0] - cw) return (int) laneX.get(j)[1];
    return (int) laneX.get(0)[1];
  }

  /** After the cursor lane changed by mouse: keeps column and digit inside that lane. */
  static void clampCursor(State s) {
    s.col = Math.max(0, Math.min(s.col, s.L().allCols() - 1));
    s.sub = Math.max(0, Math.min(s.sub, s.L().lastSub(s.col)));
  }

  /** Shows or hides a value column on a track (Vel always stays). */
  static void toggleField(State s, Lane l, Lane.Field f) {
    if (f == Lane.Field.VEL) return;
    if (!l.view.shown.remove(f)) l.view.shown.add(f);
    s.sub = Math.min(s.sub, s.L().lastSub(s.col));
    s.reload();
  }

  // ---------------- fonts ----------------

  private final Map<String, iiG> fonts = new HashMap<>();
  private final Map<iiG, Double> ems = new HashMap<>(); // font size in pixels
  private int fontFails;
  private double fontScreen; // the screen scale the cached fonts were made for

  /**
   * Bitwig's default UI font, or (wantMono) a fixed-width one, at `scale` times the default UI size: a font style
   * (ehb) turned into a scaled font by the window's font cache. Monospace = the theme's grid-field or console style
   * if it really draws fixed-width, else Bitwig's CPMono file. Without any, the UI font is used and the grid centres
   * each glyph in its cell. Null (the current font stays) on failure.
   */
  private iiG font(dwF w, boolean wantMono, double scale) {
    if (fontFails >= 5) return null; // a passing error (a window not ready yet) gets a few more tries
    String id = (wantMono ? "mono-" : "ui-") + Math.round(scale * 100);
    try {
      double screen = w.Lna();
      if (screen != fontScreen) { fonts.clear(); ems.clear(); fontScreen = screen; } // another display scale
      iiG f = fonts.get(id);
      if (f != null) return f;
      ehb def = drf.EO().aip().jao().cCV();
      float size = (float) (def.SQL() * scale);
      if (wantMono) {
        // "Console" is Bitwig's one monospace font style
        try { f = fixedWidth(w.kI_().beI(ehb.beI("fatyzzz-tracker-" + id + "-Console", w.jl_().scr().beI("Console").Bqk(), size), w)); } catch (Throwable e) { /* no such style in this theme */ }
        if (f == null) f = fixedWidth(shippedMono(w, size));
        monoOk = f != null;
        if (!monoOk) Glue.log("no monospace font found: the UI font is drawn in fixed cells");
      }
      if (f == null) f = w.kI_().beI(ehb.beI("fatyzzz-tracker-" + id, def.Bqk(), size), w);
      fonts.put(id, f);
      ems.put(f, size * screen);
      return f;
    } catch (Throwable e) {
      fontFails++;
      Glue.log("font: " + e + (fontFails >= 5 ? " (giving up: Bitwig's default font)" : ""));
      return null;
    }
  }

  /** The font if its glyphs are all one width, else null. */
  private iiG fixedWidth(iiG f) {
    if (f == null) return null;
    g.beI(f);
    return Math.abs(tw("iiiiiiii") - tw("WWWWWWWW")) < 0.01 ? f : null;
  }

  private static com.bitwig.graphics.B3U monoFile;
  private static boolean monoFileTried;

  /**
   * CPMono read straight from Bitwig's own fonts folder: theme mods may swap Bitwig's monospace files for a
   * proportional font (Minimal Dark draws them in Lato italic), and they do that by file name inside Bitwig's loader.
   */
  private static iiG shippedMono(dwF w, float size) {
    try {
      var renderer = w.kI_().MgQ().sCA();
      if (!monoFileTried) {
        monoFileTried = true;
        java.io.File exe = new java.io.File(ProcessHandle.current().info().command().orElse(""));
        String found = null;
        // macOS: Contents/MacOS/.. /Resources; the other two are guesses for Windows / Linux
        for (String rel : new String[] {"../Resources/fonts", "../resources/fonts", "resources/fonts"}) {
          java.io.File file = new java.io.File(new java.io.File(exe.getParentFile(), rel), "CPMono_v07_Plain.otf");
          if (!file.isFile()) continue;
          try (java.io.InputStream in = new java.io.FileInputStream(file)) { monoFile = renderer.beI("fatyzzz-tracker-mono", in); }
          found = file.getPath();
          break;
        }
        Glue.log(found != null ? "monospace font file: " + found : "no CPMono file next to " + exe);
      }
      return monoFile == null ? null : renderer.beI(monoFile, w.Lna() * size, w.kI_().beI(w.ZeX()));
    } catch (Throwable e) {
      Glue.log("monospace font file: " + e);
      return null;
    }
  }

  private void use(iiG f) {
    if (f != null) g.beI(f);
    var fe = g.PJ3();
    fH = fe.sCA();
    em = ems.getOrDefault(f, fH * 0.8);
  }

  // ---------------- drawing helpers ----------------

  private double tw(String s) { return g.beI(s).BBg(); }

  /** Edges are rounded, not sizes, so neighbours never leave a gap. */
  private void rect(double x, double y, double w, double h, int c) {
    double x0 = Math.round(x), y0 = Math.round(y), x1 = Math.round(x + w), y1 = Math.round(y + h);
    if (x1 > x0 && y1 > y0) g.beI(x0, y0, x1 - x0, y1 - y0, Theme.c(c));
  }

  private void frame(double x, double y, double w, double h, int c) {
    rect(x, y, w, px, c);
    rect(x, y + h - px, w, px, c);
    rect(x, y, px, h, c);
    rect(x + w - px, y, px, h, c);
  }

  private void round(double x, double y, double w, double h, double r, int c) {
    double x0 = Math.round(x), y0 = Math.round(y);
    g.Gef(Theme.c(c));
    g.MgQ(x0, y0, Math.round(x + w) - x0, Math.round(y + h) - y0, r);
  }

  /** Text with its capitals centred in [y, y+h] (capitals are about 0.72 of the font size in Bitwig's fonts). */
  private void text(double x, double y, double h, String s, int c) { g.beI(Math.round(x), Math.round(y + h / 2 + 0.36 * em), s, Theme.c(c)); }

  private boolean hover(double x, double y, double w, double h) { return hoverX >= x && hoverX < x + w && hoverY >= y && hoverY < y + h; }

  private int lit(int c, double x, double y, double w, double h) { return hover(x, y, w, h) ? Theme.mix(c, t.band, 0.09) : c; }

  /** Cut to maxW with "..." where it was cut (three plain dots: the UI font's ellipsis glyph is not trusted). */
  private String fit(String s, double maxW) {
    if (s.length() <= 1 || tw(s) <= maxW) return s;
    while (s.length() > 1 && tw(s + "...") > maxW) s = s.substring(0, s.length() - 1);
    return s + "...";
  }

  /** A toolbar control of width w fits at x; once one does not, none after it is drawn either. */
  private boolean fits(double x, double w) {
    if (x + w <= limit) return true;
    limit = Double.NEGATIVE_INFINITY;
    return false;
  }

  // ---------------- controls (Bitwig's inspector faces) ----------------

  private double toggleW(String label, boolean dot) { return tw(label) + 16 * u + (dot ? 10 * u : 0); }

  /** A pill toggle; `onCol` fills it while on, the text is dark or white for contrast. Returns the x after it. */
  private double toggle(double x, String label, boolean on, int onCol, boolean dot, Runnable click, String tip) {
    double w = toggleW(label, dot);
    if (!fits(x, w)) return x;
    int fill = lit(on ? onCol : t.toggle, x, ctlY, w, ctlH);
    round(x, ctlY, w, ctlH, 3 * u, fill);
    if (!on) rect(x + 3 * u, ctlY, w - 6 * u, px, Theme.mix(fill, t.band, 0.07));
    int tc = on ? Theme.ink(onCol) : t.toggleText;
    double tx = x + 8 * u;
    if (dot) { // filled while on, a ring while off: the state reads without telling colours apart
      double d = 6 * u, dy = ctlY + (ctlH - d) / 2;
      round(tx, dy, d, d, d / 2, tc);
      if (!on) round(tx + px, dy + px, d - 2 * px, d - 2 * px, d / 2 - px, fill);
      tx += 10 * u;
    }
    text(tx, ctlY, ctlH, label, tc);
    hots.add(new Hot(x, 0, w, tbH, click, null, tip, false));
    return x + w;
  }

  private double segW(String[] labels, double pad) {
    double w = (labels.length - 1) * px;
    for (String l : labels) w += tw(l) + 2 * pad;
    return w;
  }

  /** A segmented group: one face per label, 1 px seams, only the outer corners rounded. Off faces use `t.toggle`. */
  private double seg(double x, double y, double h, double pad, String[] labels, int[] fills, Runnable[] clicks, String[] tips, double hotY, double hotH) {
    if (!fits(x, segW(labels, pad))) return x;
    double r = Math.min(3 * u, h / 3);
    round(x, y, segW(labels, pad), h, r, t.seam);
    double cx = x;
    for (int i = 0; i < labels.length; i++) {
      double w = tw(labels[i]) + 2 * pad;
      int fill = lit(fills[i], cx, hotY, w, hotH);
      boolean first = i == 0, last = i == labels.length - 1;
      if (first || last) round(cx, y, w, h, r, fill);
      if (!first) rect(cx, y, w / 2, h, fill);
      if (!last) rect(cx + w / 2, y, w - w / 2, h, fill);
      if (fills[i] == t.toggle) rect(cx + (first ? r : 0), y, w - (first ? r : 0) - (last ? r : 0), px, Theme.mix(fill, t.band, 0.07));
      text(cx + pad, y, h, labels[i], fills[i] == t.toggle ? t.toggleText : Theme.ink(fills[i]));
      hots.add(new Hot(cx, hotY, w + px, hotH, clicks[i], null, tips[i], false));
      cx += w + px;
    }
    return cx - px;
  }

  private double numW(String label, String value) { return tw(label) + 4 * u + Math.max(26 * u, value.length() * cw + 10 * u); }

  /** A grey label and a dark field with the value in the accent colour; wheel, drag or a click on the field's left / right half change it. */
  private double num(double x, String label, String value, IntConsumer step, String tip) {
    double w = numW(label, value), lw = tw(label) + 4 * u, fw = w - lw;
    if (!fits(x, w)) return x;
    text(x, ctlY, ctlH, label, t.textDim);
    round(x + lw, ctlY, fw, ctlH, 2 * u, lit(t.field, x, 0, w, tbH));
    use(mono);
    text(x + w - 5 * u - value.length() * cw, ctlY, ctlH, value, t.accent);
    use(ui);
    String full = tip + ". Click the field's left half to lower, right half to raise (or wheel / drag)";
    double mid = x + lw + fw / 2;
    hots.add(new Hot(x, 0, mid - x, tbH, () -> step.accept(-1), step, full, false));
    hots.add(new Hot(mid, 0, x + w - mid, tbH, () -> step.accept(1), step, full, false));
    return x + w;
  }

  private double divider(double x) {
    if (!fits(x, 14 * u + px)) return x;
    rect(x + 7 * u, ctlY + 2 * u, px, ctlH - 4 * u, Theme.mix(t.toolbar, t.band, 0.12));
    return x + 14 * u + px;
  }

  // ---------------- cells ----------------

  private static final String[] HEX2 = new String[256];
  static { for (int i = 0; i < 256; i++) HEX2[i] = String.format("%02X", i); }
  private String[] rowNames = new String[0];
  private int namesDigits;
  private boolean namesDecimal;

  /** Row number text, made once per row (not per frame). */
  private String rowName(int r) {
    if (namesDigits != rowDigits || namesDecimal != decimalRows) { rowNames = new String[0]; namesDigits = rowDigits; namesDecimal = decimalRows; }
    if (r >= rowNames.length) rowNames = Arrays.copyOf(rowNames, Math.max(r + 1, rowNames.length * 2 + 64));
    String n = rowNames[r];
    if (n == null) rowNames[r] = n = String.format("%0" + rowDigits + (decimalRows ? "d" : "X"), r);
    return n;
  }

  private int fieldColour(Lane.Field f) {
    return switch (f) { case VEL -> t.vel; case DLY -> t.dly; case PAN -> t.pan; case TMB -> t.tmb; case PRS -> t.prs; case CHC -> t.chc; case CH -> t.ch; default -> t.fx; };
  }

  /** Draws `s` one character per cell from x; a '.' is an empty cell, drawn as a small centred dot. */
  private void cells(double x, double y, String s, int col, int dotCol) {
    double d = Math.max(2, Math.round(1.5 * u));
    int run = -1;
    for (int i = 0; i <= s.length(); i++) {
      boolean ch = i < s.length() && s.charAt(i) != '.' && s.charAt(i) != ' ';
      if (ch && monoOk) { if (run < 0) run = i; continue; }
      if (run >= 0) { text(x + run * cw, y, rowH, s.substring(run, i), col); run = -1; }
      if (i == s.length()) break;
      if (ch) { String one = s.substring(i, i + 1); text(x + i * cw + (cw - tw(one)) / 2, y, rowH, one, col); } // a proportional font: centre each glyph
      else if (s.charAt(i) == '.') rect(x + i * cw + (cw - d) / 2, y + (rowH - d) / 2, d, d, dotCol);
    }
  }

  private static String noteText(Cell cell) { return cell.key() >= 0 || cell.key() == Cell.KEY_OFF ? Keymap.name(cell.key()) : "..."; }

  private static String fieldText(Lane l, Lane.Field f, int r, int c, boolean on) {
    int v = on ? l.value(f, r, c) : -1;
    return v < 0 ? ".." : HEX2[v & 255];
  }

  /** Rows of a lane that Bitwig plays: up to the clip's end, or its loop end when that comes first. */
  private static int playableRows(Lane l) {
    double end = Glue.length(l.clip), loop = Glue.loopEnd(l.clip);
    if (loop > 0 && loop < end) end = loop;
    return end > 0 ? (int) Math.ceil(end / l.pat.rowBeats() - 1e-9) : l.pat.rows();
  }

  // ---------------- paint ----------------

  /** Each zone paints in its own try, toolbar first: one failing part leaves the others (and their hots) working. */
  void paint(com.bitwig.graphics.ijY g, dwF widget, State s, double w, double h, boolean focused) {
    this.g = g;
    t = Theme.current(widget);
    hots.clear();
    laneX.clear();
    limit = Double.MAX_VALUE;
    if (!zone("layout", () -> layout(widget, s, w, h))) return;
    zone("toolbar", () -> toolbar(s, w));
    zone("grid", () -> grid(s, w, focused));
    zone("headers", () -> headers(s, w));
    if (s.help) zone("key list", () -> help(s, w));
    if (hintH > 0) zone("hint bar", () -> hints(s, w, focused));
  }

  private boolean zone(String name, Runnable r) {
    try {
      r.run();
      return true;
    } catch (Throwable e) {
      Glue.log("paint " + name + ": " + e);
      return false;
    }
  }

  private void layout(dwF widget, State s, double w, double h) {
    double z = Options.zoom * 1.25; // 1x is 1.25 times Bitwig's UI font size: the plain size is too small to read notes
    mono = font(widget, true, z);
    ui = font(widget, false, z * 0.92);
    small = font(widget, false, z * 0.76);
    use(mono);
    rowH = Math.ceil(fH) + 2;
    cw = tw("0000000000") / 10.0;
    u = rowH / 16.0;
    px = Math.max(1, Math.round(u));
    tbH = Math.round(28 * u);
    ctlH = Math.round(18 * u);
    ctlY = Math.round((tbH - ctlH) / 2);
    barH = Math.round(3 * u);
    nameH = Math.round(17 * u);
    labH = Math.round(14 * u);
    hintH = Math.round(22 * u);
    gridTop = tbH + barH + nameH + labH;
    if (h - hintH < gridTop + rowH) hintH = 0; // a short panel: the rows get the room, the hint bar goes
    gridBottom = Math.max(gridTop + rowH, h - hintH);
    rect(0, 0, w, h, t.bg);
    int rows = s.rows();
    rowDigits = decimalRows ? (rows > 1000 ? 4 : rows > 100 ? 3 : 2) : rows > 4096 ? 4 : rows > 256 ? 3 : 2;

    // lanes on screen: scroll sideways so the cursor's lane is visible
    cur = Math.max(0, Math.min(s.lane, s.lanes.size() - 1));
    double gx = rowNumW() + cw;
    // and inside the cursor's lane, so the cursor column fits even when that lane is the only one on screen
    Lane cl = s.lanes.get(cur);
    int room = (int) ((w - gx - cw) / cw), cc = Math.min(s.col, cl.allCols() - 1), nc = cl.colChars();
    int lo = Math.min(cl.columns() - 1, Math.max(0, (cl.colX(cc) + cl.colChars(cc) - room + nc - 1) / nc)); // the cursor column's right edge fits
    int hi = cl.isFx(cc) ? cl.columns() - 1 : cc, most = Math.max(lo, (laneChars(cl) - room + nc - 1) / nc); // and no blank room on the right
    if (!holdTop) firstCol.put(cl.view, Math.max(lo, Math.min(Math.min(hi, most), firstCol(cl)))); // a drag keeps columns under the pointer
    int first = Math.max(0, Math.min(s.firstLane, cur));
    while (first < cur) {
      double need = gx;
      for (int i = first; i <= cur; i++) need += laneW(s.lanes.get(i));
      if (need <= w) break;
      first++;
    }
    s.firstLane = first;
    int lastFull = first - 1;
    for (int i = first; i < s.lanes.size() && gx < w; i++) {
      laneX.add(new double[] {gx, i, firstCol(s.lanes.get(i))});
      gx += laneW(s.lanes.get(i));
      if (gx <= w + cw) lastFull = i;
    }
    hiddenLeft = first;
    hiddenRight = s.lanes.size() - 1 - Math.max(lastFull, first);

    // rows
    visible = Math.max(1, (int) ((gridBottom - gridTop) / rowH));
    if (holdTop) { /* a drag selects: keep top so the pointer keeps meaning the same row */ }
    else if (s.follow && s.playRow >= 0) s.top = s.playRow - visible / 3; // the playhead stays a third from the top
    else if (Options.center) s.top = s.row - visible / 2;
    else {
      if (s.row < s.top) s.top = s.row;
      if (s.row >= s.top + visible) s.top = s.row - visible + 1;
    }
    s.top = Math.max(0, Math.min(s.top, Math.max(0, rows - visible))); // never a blank band above or below the pattern
  }

  /** First note column shown of a lane (0..columns-1). */
  private int firstCol(Lane l) { return Math.max(0, Math.min(firstCol.getOrDefault(l.view, 0), l.columns() - 1)); }

  /** Width of a lane's shown columns plus the gap before the next lane. */
  private double laneW(Lane l) { return (shownChars(l, firstCol(l)) + 1) * cw; }

  /** Characters a lane takes: its note columns, then its Fx columns. */
  private static int laneChars(Lane l) { return l.columns() * l.colChars() + l.fxCols() * (Lane.FX_CHARS + 1); }

  /** Characters of a lane from its first shown note column on. */
  private static int shownChars(Lane l, int fc) { return laneChars(l) - fc * l.colChars(); }

  private void grid(State s, double w, boolean focused) {
    int rows = s.rows(), n = laneX.size();
    boolean hasSel = s.anchorRow >= 0;
    int selR0 = Math.min(s.anchorRow, s.row), selR1 = Math.max(s.anchorRow, s.row), selC0 = Math.min(s.anchorCol, s.col), selC1 = Math.max(s.anchorCol, s.col);
    Lane[] ls = new Lane[n];
    boolean[] off = new boolean[n];
    int[] ends = new int[n];
    List<List<Lane.Field>> fss = new ArrayList<>(n);
    for (int j = 0; j < n; j++) {
      Lane l = ls[j] = s.lanes.get((int) laneX.get(j)[1]);
      off[j] = l.track != null && Glue.trackMuted(l.track);
      fss.add(l.fields());
      ends[j] = l.prClip == null ? 0 : playableRows(l);
    }
    int cc = focused ? t.accent : t.unfocused; // the cursor
    int barRows = Math.max(1, s.barRows());
    double dd = Math.max(2, Math.round(2 * u));
    for (int i = 0; i <= visible; i++) {
      int r = s.top + i;
      double y = gridTop + i * rowH;
      if (y >= gridBottom) break;
      if (r >= rows) { rect(0, y, w, gridBottom - y, t.outside); break; }
      boolean isBar = r % barRows == 0, isBeat = r % s.lpb == 0, playing = r == s.playRow;
      int rowCol = isBar ? t.bar : isBeat ? t.beat : t.bg;
      if (playing) rowCol = Theme.mix(rowCol, t.band, 0.16);
      if (rowCol != t.bg) rect(0, y, w, rowH, rowCol);
      if (s.loopFrom >= 0 && r >= s.loopFrom && r <= s.loopTo) { // the Free loop: a tinted gutter with a line at each end
        rect(3 * u, y, rowNumW() - 3 * u, rowH, Theme.mix(rowCol, t.free, 0.2));
        if (r == s.loopFrom) rect(3 * u, y, rowNumW() - 3 * u, px, t.free);
        if (r == s.loopTo) rect(3 * u, y + rowH - px, rowNumW() - 3 * u, px, t.free);
      }
      if (playing) rect(0, y, 3 * u, rowH, s.free ? t.free : t.playMark);
      String num = rowName(r);
      cells(rowNumW() - cw * 0.5 - num.length() * cw, y, num, playing || isBar ? t.rowNumBar : isBeat ? t.rowNumBeat : t.rowNum, 0);
      int dot = isBeat ? t.emptyBeat : t.empty;
      for (int j = 0; j < n; j++) {
        int li = (int) laneX.get(j)[1];
        Lane l = ls[j];
        List<Lane.Field> fs = fss.get(j);
        int fc = (int) laneX.get(j)[2];
        double lx = laneX.get(j)[0], lw = shownChars(l, fc) * cw;
        boolean cursorRow = li == cur && r == s.row;
        if (l.prClip == null) { // no note clip here (none, or audio): dimmed, no cells, the cursor still shows
          rect(lx - cw + px, y, lw + cw - px, rowH, t.outside);
          if (cursorRow) frame(lx - px, y, 3 * cw + 2 * px, rowH, cc);
          continue;
        }
        boolean past = r >= ends[j]; // past the clip end or loop end: Bitwig never plays it
        int base = past ? Theme.mix(rowCol, t.outside, 0.7) : rowCol;
        if (cursorRow && !playing) base = Theme.mix(base, t.cursorRow, t.cursorRowMix);
        if (base != rowCol) rect(lx - cw + px, y, lw + cw - px, rowH, base);
        for (int c = fc; c < l.columns(); c++) {
          double cx = lx + (c - fc) * l.colChars() * cw;
          if (cx >= w) break;
          if (li == cur && hasSel && r >= selR0 && r <= selR1 && c >= selC0 && c <= selC1) {
            double x0 = c == Math.max(selC0, fc) ? cx - px : cx - cw + px, x1 = cx + (l.colChars() - 1) * cw + px;
            rect(x0, y, x1 - x0, rowH, Theme.mix(base, t.accent, 0.18));
          }
          Cell cell = l.pat.cell(r, c);
          boolean on = cell.key() >= 0, muted = past || off[j] || on && l.pat.extra(cell.noteId()).mute();
          cells(cx, y, noteText(cell), muted ? t.mutedText : cell.key() == Cell.KEY_OFF ? t.off : t.note, dot);
          if (on && l.pat.notesAt(r, c).size() > 1) rect(cx + 3 * cw + (cw - dd) / 2, y + 2 * u, dd, dd, muted ? t.mutedText : t.note); // more notes than the cell shows
          if (l.endsOffGrid(r, c)) rect(cx - cw * 0.8, y + rowH / 2, cw * 0.6, px, Theme.mix(base, t.off, 0.7)); // a note ends inside this row
          for (int fi = 0; fi < fs.size(); fi++) {
            Lane.Field f = fs.get(fi);
            double fx = cx + l.fieldChar(fi) * cw;
            cells(fx, y, fieldText(l, f, r, c, on), muted ? t.mutedText : fieldColour(f), dot);
            if (on && (f == Lane.Field.PAN || f == Lane.Field.TMB || f == Lane.Field.PRS) && l.curve(f, r, c))
              cells(fx + f.digits() * cw, y, "~", muted ? t.mutedText : fieldColour(f), dot); // the value is the first point of a curve
          }
          if (cursorRow && c == s.col) { // one digit (or the note) wide
            int nw = s.sub == 0 ? 3 : 1;
            double sx = cx + l.subChar(s.sub) * cw - px, sw = nw * cw + 2 * px;
            if (s.edit) {
              rect(sx, y, sw, rowH, cc);
              String under = noteText(cell);
              if (s.sub > 0) { int[] at = l.locate(s.sub); under = fieldText(l, fs.get(at[0]), r, c, on).substring(at[1], at[1] + 1); }
              cells(sx + px, y, under, Theme.ink(cc), Theme.ink(cc));
            } else frame(sx, y, sw, rowH, cc);
          }
        }
        for (int k = 0; k < l.fxCols(); k++) { // the track's Fx columns: the text the notes follow
          int c = l.columns() + k;
          double cx = lx + (l.colX(c) - fc * l.colChars()) * cw;
          if (cx >= w) break;
          if (li == cur && hasSel && r >= selR0 && r <= selR1 && c >= selC0 && c <= selC1)
            rect(c == Math.max(selC0, fc) ? cx - px : cx - cw + px, y, (c == Math.max(selC0, fc) ? 0 : cw - 2 * px) + Lane.FX_CHARS * cw + 2 * px, rowH, Theme.mix(base, t.accent, 0.18));
          String txt = l.fxText(r, k);
          FxCommand cmd = FxCommand.parse(txt);
          boolean textOnly = cmd != null && cmd.kind() != FxCommand.Kind.NATIVE; // Bitwig does not play it in Sync
          cells(cx, y, txt, past || off[j] ? t.mutedText : textOnly ? Theme.mix(base, t.fx, 0.5) : t.fx, dot);
          if (cursorRow && c == s.col) {
            double sx = cx + s.sub * cw - px, sw = cw + 2 * px;
            if (s.edit) {
              rect(sx, y, sw, rowH, cc);
              cells(sx + px, y, txt.substring(s.sub, s.sub + 1), Theme.ink(cc), Theme.ink(cc));
            } else frame(sx, y, sw, rowH, cc);
          }
        }
      }
    }
    // selection border, track stripes and rules
    for (int j = 0; j < n; j++) {
      int li = (int) laneX.get(j)[1];
      Lane l = ls[j];
      double lx = laneX.get(j)[0];
      int fc = (int) laneX.get(j)[2];
      if (li == cur && hasSel && selC1 >= fc) {
        double x0 = lx + (l.colX(Math.max(selC0, fc)) - fc * l.colChars()) * cw - px, x1 = lx + (l.colX(Math.min(selC1, l.allCols() - 1)) + l.colChars(Math.min(selC1, l.allCols() - 1)) - 1 - fc * l.colChars()) * cw + px;
        double y0 = Math.max(gridTop, gridTop + (selR0 - s.top) * rowH), y1 = Math.min(gridBottom, gridTop + (selR1 + 1 - s.top) * rowH);
        int bc = Theme.mix(t.bg, t.accent, 0.6);
        if (y1 > y0) {
          if (selR0 >= s.top) rect(x0, y0, x1 - x0, px, bc);
          rect(x0, y1 - px, x1 - x0, px, bc);
          rect(x0, y0, px, y1 - y0, bc);
          rect(x1 - px, y0, px, y1 - y0, bc);
        }
      }
      int tc = Glue.trackColour(l.track);
      if (tc >= 0) {
        int sc = Theme.mix(t.bg, tc, 0.4);
        if (Math.abs(Theme.lum(sc) - Theme.lum(t.bg)) < 16) sc = Theme.mix(t.bg, t.text, 0.25); // a near-black track colour would vanish
        rect(lx - cw + px, gridTop, 2 * u, gridBottom - gridTop, sc);
      }
      if (j > 0) rect(lx - cw, gridTop, px, gridBottom - gridTop, t.line);
      if (l.clip == null && l.track != null && s.lanes.size() > 1) { // an all-tracks lane without a clip: make one here
        use(ui);
        boolean room = tw("New clip") + 16 * u <= shownChars(l, fc) * cw;
        final int laneIndex = li;
        button(lx, gridTop + 4 * u, room ? "New clip" : "+", () -> { s.lane = laneIndex; s.anchorRow = -1; clampCursor(s); s.newClip(); },
            "Make a new note clip on " + l.name + " here");
      }
    }
    if (s.clip == null) {
      double y = emptyText(w, "Click a note clip in the arranger or the launcher to edit it here.",
          "No clip yet? Click New clip, or double-click an empty spot on an instrument track.",
          "Then click this panel and press Z X C V B N M: your keyboard is a piano. Enter plays the row.");
      button(Math.max(8 * u, (w - tw("New clip") - 16 * u) / 2), y + 4 * u, "New clip", s::newClip, "Make a new note clip on the selected track, at the playhead");
    } else if (s.lanes.size() == 1 && s.L().prClip == null) emptyText(w, "This is an audio clip. The tracker edits note clips: click a clip on an instrument track.");
  }

  /** A button face like the toolbar's off toggles, anywhere; its click area is the face. */
  private void button(double x, double y, String label, Runnable click, String tip) {
    double bw = toggleW(label, false);
    int fill = lit(t.toggle, x, y, bw, ctlH);
    round(x, y, bw, ctlH, 3 * u, fill);
    text(x + 8 * u, y, ctlH, label, t.toggleText);
    hots.add(new Hot(x, y, bw, ctlH, click, null, tip, false));
  }

  /** Centred lines over the grid for a panel with nothing to edit; returns the y below the last one. */
  private double emptyText(double w, String... lines) {
    use(ui);
    double lh = Math.round(fH * 1.6), y = Math.max(gridTop + 8 * u, (gridTop + gridBottom) / 2 - lines.length * lh / 2);
    for (String line : lines) {
      String s = fit(line, w - 16 * u);
      text(Math.max(8 * u, (w - tw(s)) / 2), y, lh, s, t.text);
      y += lh;
    }
    return y;
  }

  // ---------------- track headers ----------------

  private void headers(State s, double w) {
    limit = Double.MAX_VALUE;
    double top = tbH;
    rect(0, top, w, gridTop - top, t.header);
    for (int j = 0; j < laneX.size(); j++) {
      double[] lane = laneX.get(j);
      int li = (int) lane[1];
      Lane l = s.lanes.get(li);
      int fc = (int) lane[2];
      double lx = lane[0], rx = lx - cw + (j == 0 ? 0 : px), rw = shownChars(l, fc) * cw + cw, y = top;
      if (j == 0) { rx = 0; rw += lx - cw; }
      if (j > 0) rect(lx - cw, top, px, gridTop - top, t.line);
      if (li == cur && s.lanes.size() > 1) rect(rx, y, rw, gridTop - y, t.headerSel);
      int tc = Glue.trackColour(l.track), bc = tc >= 0 ? tc : t.label;
      double bw = rw - (j == 0 ? 0 : px);
      rect(rx, y, bw, barH, bc);
      if (Math.abs(Theme.lum(bc) - Theme.lum(t.header)) < 24) frame(rx, y, bw, barH, Theme.mix(t.header, t.text, 0.35)); // a near-black track colour
      y += barH;
      double end = lx + shownChars(l, fc) * cw - cw, hx = lx; // the name row, filled from the left so the start is on screen
      final int laneIndex = li;
      // note columns scrolled off this track: a count on each side, a click moves the cursor there; the left one sits
      // in the row-number gutter for the first lane on screen, else at the start of the name row (not over M/S)
      String keys = s.lanes.size() > 1 ? "  (Left / Right)" : "  (Left / Right / horizontal scroll)";
      Runnable toLeft = () -> { s.lane = laneIndex; s.col = fc - 1; s.anchorRow = -1; clampCursor(s); };
      String leftTip = fc + " more note column" + (fc > 1 ? "s" : "") + " of " + l.name + " to the left" + keys;
      use(small);
      if (fc > 0 && j > 0) {
        String lab = "< " + fc;
        edgeMark(hx, y, tw(lab) + 8 * u, nameH, lab, li == cur && s.lanes.size() > 1 ? t.headerSel : t.header, toLeft, leftTip);
        hx += tw(lab) + 10 * u;
      }
      if (l.track != null) { // Bitwig's own track mute and solo: the whole track, as in the mixer
        double sh = Math.round(12 * u), pad = 3 * u, sw = tw("M") + tw("S") + 4 * pad + px;
        seg(hx, y + Math.round((nameH - sh) / 2), sh, pad, new String[] {"M", "S"},
            new int[] {Glue.trackMuted(l.track) ? t.mute : t.toggle, Glue.trackSolo(l.track) ? t.solo : t.toggle},
            new Runnable[] {() -> Glue.toggleTrack(l.track, false), () -> Glue.toggleTrack(l.track, true)},
            new String[] {"Mute " + l.name + " (Bitwig's track mute)", "Solo " + l.name + " (Bitwig's track solo)"}, y, nameH);
        hx += sw + 5 * u;
      }
      if (l.prClip != null) { // Fx columns of this track: - and + at the right end of the name row
        double sh = Math.round(12 * u), pad = 3 * u, sw = tw("-") + tw("+") + 4 * pad + px, bx = Math.min(rx + rw, w) - sw - 3 * u;
        if (bx > lx + 4 * cw) seg(bx, y + Math.round((nameH - sh) / 2), sh, pad, new String[] {"-", "+"}, new int[] {t.toggle, t.toggle},
            new Runnable[] {() -> Keys.fxColumns(s, laneIndex, -1), () -> Keys.fxColumns(s, laneIndex, 1)},
            new String[] {"Remove the last Fx column of " + l.name + " (Cmd+Alt+-)", "Add an Fx column to " + l.name + " (Cmd+Alt+=)"}, y, nameH);
        if (bx > lx + 4 * cw) end = bx - 3 * u;
      }
      use(ui);
      String nm = fit(l.name, Math.max(cw, end - hx));
      text(hx, y, nameH, nm, li == cur ? t.text : t.toggleText);
      double nx = hx + tw(nm) + 5 * u;
      String cn = l.clip == null ? "no clip" : Glue.clipName(l.clip) + (l.prClip == null ? " (audio)" : "");
      if (nx + 8 * u + tw("xx") < end && !cn.isEmpty()) {
        rect(nx, y + nameH / 2 - u, 2 * u, 2 * u, t.label);
        text(nx + 7 * u, y, nameH, fit(cn, end - nx - 7 * u), t.textDim);
      }
      hots.add(new Hot(rx, top, rw, barH + nameH, () -> { s.lane = laneIndex; s.anchorRow = -1; clampCursor(s); if (l.track != null) Glue.selectTrack(l.track); }, null,
          l.track == null ? null : l.name + (l.clip == null ? ": no clip at this position" : " / " + cn) + "  (click selects the track)", false));
      y += nameH;
      use(small);
      List<Lane.Field> fs = l.fields();
      int shown = 0;
      for (int c = fc; c < l.columns(); c++) {
        double cx = lx + (c - fc) * l.colChars() * cw;
        if (cx + (l.colChars() - 1) * cw <= w) shown++;
        final int col = c;
        double sh = Math.round(12 * u), sy = y + Math.round((labH - sh) / 2 - u);
        text(cx, sy, sh, "NOTE", t.label);
        for (int fi = 0; fi < fs.size(); fi++) {
          String lab = fs.get(fi).label.toUpperCase();
          text(cx + l.fieldChar(fi) * cw + (fs.get(fi).digits() * cw - tw(lab)) / 2, sy, sh, lab, t.label);
        }
      }
      double fy = y + Math.round((labH - Math.round(12 * u)) / 2 - u), fxX = lx + (l.colX(l.columns()) - fc * l.colChars()) * cw;
      for (int k = 0; k < l.fxCols(); k++) text(fxX + k * (Lane.FX_CHARS + 1) * cw, fy, Math.round(12 * u), "FX" + (l.fxCols() > 1 ? " " + (k + 1) : ""), t.label);
      if (fc > 0 && j == 0) {
        String lab = "< " + fc;
        edgeMark(0, y, Math.min(Math.max(tw(lab) + 8 * u, rowNumW()), lx - cw), labH, lab, t.header, toLeft, leftTip);
      }
      int right = l.columns() - fc - shown, firstHidden = fc + shown;
      if (right > 0) { // over the label row's right end: the column there is cut off anyway
        String lab = right + " >";
        double mw = tw(lab) + 8 * u, mx = Math.min(rx + rw, w) - mw;
        edgeMark(mx, y, mw, labH, lab, li == cur && s.lanes.size() > 1 ? t.headerSel : t.header, () -> { s.lane = laneIndex; s.col = firstHidden; s.anchorRow = -1; clampCursor(s); },
            right + " more note column" + (right > 1 ? "s" : "") + " of " + l.name + " to the right" + keys);
      }
    }
    // tracks off screen: a count on each side, a click steps to the next one
    use(small);
    double my = top + barH;
    if (hiddenLeft > 0) {
      String lab = "< " + hiddenLeft;
      int prev = hiddenLeft - 1;
      edgeMark(0, my, Math.max(tw(lab) + 8 * u, rowNumW()), nameH, lab, t.header, () -> { s.lane = prev; s.anchorRow = -1; clampCursor(s); },
          hiddenLeft + " more track" + (hiddenLeft > 1 ? "s" : "") + " to the left  (Tab / horizontal scroll)");
    }
    if (hiddenRight > 0) {
      String lab = hiddenRight + " >";
      double mw = tw(lab) + 8 * u;
      int next = s.lanes.size() - hiddenRight;
      edgeMark(w - mw, my, mw, nameH, lab, t.header, () -> { s.lane = next; s.anchorRow = -1; clampCursor(s); },
          hiddenRight + " more track" + (hiddenRight > 1 ? "s" : "") + " to the right  (Tab / horizontal scroll)");
    }
    rect(0, gridTop - px, w, px, t.line);
    if (s.edit) { // writing into the clip: a record-red frame, so it does not depend on telling red from orange
      int rc = t.record;
      rect(0, gridTop - px, w, px, rc);
      rect(0, gridBottom - px, w, px, rc);
      rect(0, gridTop, px, gridBottom - gridTop, rc);
      rect(w - px, gridTop, px, gridBottom - gridTop, rc);
    }
  }

  /** A count of things off screen in the header's colours; it takes clicks before what it covers. Current font. */
  private void edgeMark(double x, double y, double mw, double h, String lab, int bg, Runnable click, String tip) {
    rect(x, y, mw, h, bg);
    text(x + 4 * u, y, h, lab, t.accent);
    hots.add(0, new Hot(x, y, mw, h, click, null, tip, false));
  }

  // ---------------- toolbar ----------------

  private static String fieldTip(Lane.Field f) {
    return switch (f) {
      case VEL -> "Velocity, how hard the note is hit: 00 to 7F in hex (7F = loudest, 40 = half). Always shown";
      case DLY -> "Delay: the note starts late inside its row, 00 to FF (80 = half a row). Click to show or hide";
      case PAN -> "Pan: 00 left, 80 centre, FF right. Click to show or hide";
      case TMB -> "Timbre (per-note brightness): 80 = neutral. Click to show or hide";
      case PRS -> "Pressure (per-note aftertouch): 00 to FF. Click to show or hide";
      case CHC -> "Chance that the note plays: FF = always, 80 = half the time. Click to show or hide";
      case CH -> "MIDI channel of the note: 00 to 0F (00 = channel 1). Click to show or hide";
      case FX -> "Command column, typed as in Renoise: A37 or 0A37 (letter, two hex digits); it stays in its row and the row's notes follow it. Letters: " + String.join(" ", FxCommand.LETTERS.split("")) + ". Click to show or hide";
    };
  }

  private void toolbar(State s, double w) {
    rect(0, 0, w, tbH, t.toolbar);
    rect(0, tbH - px, w, px, t.line);
    use(ui);
    Player p = s.play;
    Lane cur = s.L();
    double gap = 6 * u, div = 14 * u + px;
    double bpmNow = p.freeBpm() > 0 ? p.freeBpm() : Glue.tempo();
    String bpm = String.valueOf(Math.round(bpmNow));
    double barBeats = (double) Math.max(1, s.barRows()) / s.lpb, len = cur.prClip == null ? 0 : Glue.length(cur.clip);
    int bars = Math.max(1, (int) Math.ceil(len / barBeats - 1e-9));
    int[] chainAt = s.chainPos();
    String chainText = (chainAt[0] + 1) + "/" + chainAt[1];

    // what goes on the right, pinned to the edge: "..." and "?" always (everything else is in that menu too)
    String zoom = Options.fmt(Options.zoom);
    Lane.Field[] fields = java.util.Arrays.stream(Lane.Field.values()).filter(f -> f != Lane.Field.FX).toArray(Lane.Field[]::new); // Fx columns: + and - on the track header
    String[] labels = new String[fields.length], fieldTips = new String[fields.length];
    for (int i = 0; i < fields.length; i++) { labels[i] = fields[i].label; fieldTips[i] = fieldTip(fields[i]); }
    double colPad = 6 * u, mw = toggleW("...", false);
    double pinW = mw + gap + toggleW("?", false) + 8 * u, aaW = numW("Aa", zoom) + div, colsW = segW(labels, colPad) + div;
    double leftW = 8 * u + toggleW("EDIT", true) + div + numW("Oct", "0") + gap + numW("Step", "0") + gap + numW("LPB", String.valueOf(s.lpb)) + div
        + toggleW("Follow", false) + gap + segW(new String[] {"Sync", "Free"}, 8 * u)
        + (s.free ? 3 * gap + toggleW("Play", false) + toggleW("Rec", true) + numW("BPM", bpm) : 0) + 14 * u
        + (len > 0 ? div + numW("Bars", String.valueOf(bars)) : 0) + (chainAt[1] > 1 ? 2 * gap + numW("Clip", chainText) + toggleW("Chain", false) : 0);
    boolean showAa = leftW + aaW + pinW <= w, showCols = showAa && leftW + colsW + aaW + pinW <= w;
    double rx = w - pinW - (showAa ? aaW : 0) - (showCols ? colsW : 0);

    limit = rx - (showAa ? 14 * u : gap);
    double x = 8 * u;
    x = toggle(x, "EDIT", s.edit, t.record, true, () -> s.edit = !s.edit, "Write mode: keys write notes into the clip. Off: keys only play  (Esc)");
    x = divider(x);
    x = num(x, "Oct", String.valueOf(s.octave), d -> s.octave = Math.max(0, Math.min(9, s.octave + d)), "Octave of the note keys  (F1 / F2)") + gap;
    x = num(x, "Step", String.valueOf(s.step), d -> s.step = Math.max(0, Math.min(9, s.step + d)), "Rows the cursor jumps down after you type a note, 0 = stay  (" + (MAC ? "Option" : "Alt") + "+0-9)") + gap;
    x = num(x, "LPB", String.valueOf(s.lpb), d -> { s.lpb = Math.max(1, Math.min(32, s.lpb + d)); s.reload(); }, "Lines per beat: 4 = one row is a 16th note, 8 = a 32nd  (F3 / F4)");
    x = divider(x);
    x = toggle(x, "Follow", s.follow, t.accent, false, () -> s.follow = !s.follow, "The view scrolls with the playhead while Bitwig plays  (F6)") + gap;
    Runnable mode = () -> { if (p.isPlayingFree()) p.toggleFreePlay(); s.free = !s.free; };
    x = seg(x, ctlY, ctlH, 8 * u, new String[] {"Sync", "Free"}, new int[] {s.free ? t.toggle : t.accent, s.free ? t.free : t.toggle},
        new Runnable[] {() -> { if (s.free) mode.run(); }, () -> { if (!s.free) mode.run(); }},
        new String[] {"Sync: the pattern plays when Bitwig plays  (F8)", "Free: the tracker loops this pattern alone, Bitwig stays stopped; then Play or F7  (F8)"}, 0, tbH);
    if (s.free) {
      x = toggle(x + gap, "Play", p.isPlayingFree(), t.free, false, p::toggleFreePlay, "Play / stop this pattern in Free mode  (F7)");
      x = toggle(x + gap, "Rec", s.recording, t.record, true, () -> s.recording = !s.recording, "Record: notes typed while Free plays land on the playing row  (Shift+F7)");
      x = num(x + gap, "BPM", bpm, d -> p.setFreeBpm(Math.round(bpmNow) + d), "Tempo of Free play, starts at Bitwig's tempo");
    }

    // clip length and the chain of touching clips (counted in leftW: Aa and the column group give way first)
    if (len > 0) {
      x = num(divider(x), "Bars", String.valueOf(bars), d -> s.resizeClip(Math.max(1, bars + d)), "Length of this clip in bars");
    }
    if (chainAt[1] > 1) {
      x = num(x + gap, "Clip", chainText, s::chain, "This clip in the run of touching clips on its track  (PgUp / PgDn at the pattern's ends)");
      x = toggle(x + gap, "Chain", s.chainPlay, t.free, false, () -> Keys.toggleChain(s), "Chain play: Free play goes on with the next touching clip and wraps to the first");
    }

    // the clips of this track as a strip (the pattern chain), when there is room
    if (cur.arranger && cur.track != null && limit > 0) {
      List<Object> chain = Glue.arrangerClips(cur.track);
      if (chain.size() > 1) {
        String[] names = new String[chain.size()];
        int[] fills = new int[names.length];
        Runnable[] clicks = new Runnable[names.length];
        String[] tips = new String[names.length];
        for (int i = 0; i < names.length; i++) {
          final Object target = chain.get(i);
          String n = Glue.clipName(target);
          names[i] = n.isEmpty() ? String.valueOf(i + 1) : n.length() > 12 ? n.substring(0, 12) : n;
          fills[i] = target == cur.clip ? t.accent : t.toggle;
          clicks[i] = () -> { if (s.multi) { s.clip = target; s.reload(); } else s.bind(target, true); s.row = 0; };
          tips[i] = "Clip " + (i + 1) + " of this track: " + n + "  (PgUp / PgDn step past the pattern's ends)";
        }
        if (x + 14 * u + px + segW(names, 6 * u) <= limit) seg(divider(x), ctlY, ctlH, 6 * u, names, fills, clicks, tips, 0, tbH);
      }
    }

    limit = Double.MAX_VALUE;
    x = rx;
    if (showCols) {
      int[] fills = new int[fields.length];
      Runnable[] clicks = new Runnable[fields.length];
      for (int i = 0; i < fields.length; i++) {
        Lane.Field f = fields[i];
        fills[i] = cur.view.shown.contains(f) ? t.accent : t.toggle;
        clicks[i] = f == Lane.Field.VEL ? null : () -> toggleField(s, cur, f);
      }
      x = divider(seg(x, ctlY, ctlH, colPad, labels, fills, clicks, fieldTips, 0, tbH));
    }
    if (showAa) x = divider(num(x, "Aa", zoom, d -> { Options.setZoom(Options.zoom + d * Options.ZOOM_STEP); s.status = ""; }, "Size of the tracker  (Cmd+= / Cmd+- / Cmd+0)"));
    // the three dots are drawn: the UI font has no ellipsis glyph worth trusting
    round(x, ctlY, mw, ctlH, 3 * u, lit(t.toggle, x, 0, mw, tbH));
    for (int i = 0; i < 3; i++) rect(x + mw / 2 - 5 * u + i * 4 * u, ctlY + ctlH / 2 - u, 2 * u, 2 * u, t.toggleText);
    hots.add(new Hot(x, 0, mw, tbH, null, null, "More options: columns, size, insert row, scale, audition, theme  (also on right-click)", true));
    x += mw + gap;
    toggle(x, "?", s.help, t.accent, false, () -> s.help = !s.help, "All keys  (?)");
  }

  // ---------------- hint bar ----------------

  private void hints(State s, double w, boolean focused) {
    double y = gridBottom, hh = hintH;
    rect(0, y, w, hh, t.hint);
    rect(0, y, w, px, t.line);
    use(ui);
    Lane l = s.L();
    Hot hot = hotAt(hoverX, hoverY);
    String del = MAC ? "DELETE" : "BACKSPACE";
    String[] pairs;
    int lone = t.hintKey; // colour of a text without a key
    if (hot != null && hot.tip() != null) pairs = new String[] {"", hot.tip()};
    else if (!focused) { pairs = new String[] {"", "Click the panel: until then your keys go to Bitwig"}; lone = t.accent; }
    else if (s.help) pairs = new String[] {"ESC", "close the key list", "WHEEL", "more keys"};
    else if (l.prClip == null) pairs = new String[] {"?", "keys"};
    else if (!l.isFx(s.col) && s.sub == 0 && s.edit && l.notes.isEmpty())
      pairs = new String[] {"Z X C V B N M", "type your first note: the keys are a piano", "ENTER", "hear the row"};
    else if (!l.isFx(s.col) && s.sub == 0) pairs = s.edit
        ? new String[] {"Z X C V B N M", "notes (S D G H J = black keys, Q row = octave up)", "ENTER", "hear this row", "`", "end the note", del, "clear", "ESC", "stop writing", "?", "all keys"}
        : new String[] {"ESC", "write notes", "Z X C V B N M", "play", "ENTER", "hear this row", "SPACE", "Bitwig play", "?", "all keys"};
    else if (l.isFx(s.col)) pairs = new String[] {String.join(" ", FxCommand.LETTERS.split("")), "command letter as in Renoise (0A37 or A37: the 0 is optional); it stays in its row", "0-F", "two hex digits", "?", "all keys"};
    else pairs = new String[] {"0-F", "hex digit (0-9, A-F)", del, "clear", "ARROWS", "move", "?", "all keys"};
    String st = !s.status.isEmpty() ? s.status : s.clip == null || l.prClip == null ? s.title : "";
    if (st.isEmpty() && l.prClip != null && l.isFx(s.col)) { // resting on a stored command: say what it does and where it plays
      FxCommand here = l.fxAt(s.row, s.col - l.columns());
      if (here != null) st = io.github.fatyzzz.tracker.core.Fx.explain(here);
    }
    if (!st.isEmpty()) st = fit(st, Math.max(10, w * 0.6));
    double x = 8 * u, right = w - 8 * u - (st.isEmpty() ? 0 : tw(st) + 12 * u);
    for (int i = 0; i + 1 < pairs.length && x < right; i += 2) {
      if (!pairs[i].isEmpty()) { text(x, y, hh, pairs[i], t.hintKey); x += tw(pairs[i]) + 5 * u; }
      text(x, y, hh, fit(pairs[i + 1], Math.max(10, right - x)), pairs[i].isEmpty() ? lone : t.hintText);
      x += tw(pairs[i + 1]) + 16 * u;
    }
    if (!st.isEmpty()) text(Math.max(8 * u, w - 8 * u - tw(st)), y, hh, st, t.textDim);
  }

  // ---------------- key list ----------------

  /** Over the grid in a small font; columns flow to the right, the wheel scrolls them; a click anywhere closes it. */
  private void help(State s, double w) {
    double top = tbH, bottom = gridBottom;
    // first in the list: it takes the clicks before the header buttons and cells under it
    hots.add(0, new Hot(0, top, w, bottom - top, () -> s.help = false, d -> helpFirst = Math.max(0, helpFirst - d),
        "Click to close the key list (Esc); the wheel shows more", false));
    rect(0, top, w, bottom - top, Theme.mix(t.bg, t.field, 0.92));
    use(small);
    List<String[]> rows = Keys.help();
    double keyW = 0, labW = 0, lh = Math.round(fH + 3 * u);
    for (String[] r : rows) { keyW = Math.max(keyW, tw(r[1])); labW = Math.max(labW, tw(r[2])); }
    double colW = keyW + 12 * u + labW + 28 * u, y0 = top + 8 * u, y = y0;
    int col = 0;
    String group = "";
    for (String[] r : rows) {
      boolean head = !r[0].equals(group);
      if (y + lh * (head ? 3 : 1) > bottom - 6 * u && y > y0) { col++; y = y0; }
      double x = 16 * u + (col - helpFirst) * colW;
      boolean show = col >= helpFirst && x < w;
      if (head) {
        if (y > y0) y += lh / 2;
        group = r[0];
        if (show) text(x + keyW + 12 * u, y, lh, group.toUpperCase(), t.accent);
        y += lh;
      }
      if (show) {
        text(x + keyW - tw(r[1]), y, lh, r[1], t.text);
        text(x + keyW + 12 * u, y, lh, r[2], t.rowNumBeat);
      }
      y += lh;
    }
    helpFirst = Math.min(helpFirst, col);
  }
}
