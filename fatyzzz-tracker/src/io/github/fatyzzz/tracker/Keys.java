package io.github.fatyzzz.tracker;

import bitwig.obf.OnD;
import bitwig.obf.eqr; // key event (down or up)
import io.github.fatyzzz.tracker.core.Audition;
import io.github.fatyzzz.tracker.core.Block;
import io.github.fatyzzz.tracker.core.BlockEdits;
import io.github.fatyzzz.tracker.core.Cell;
import io.github.fatyzzz.tracker.core.Edits;
import io.github.fatyzzz.tracker.core.Fx;
import io.github.fatyzzz.tracker.core.FxCommand;
import io.github.fatyzzz.tracker.core.Keymap;
import io.github.fatyzzz.tracker.core.Pattern;
import io.github.fatyzzz.tracker.core.Change;
import io.github.fatyzzz.tracker.core.Placed;
import io.github.fatyzzz.tracker.core.Scale;
import java.util.ArrayList;
import java.util.List;
import io.github.fatyzzz.tracker.core.Selection;

/** Key handling while the panel has keyboard focus. UI thread. */
final class Keys {
  private Keys() {}

  // Bitwig modifier bits (eqw.ymo()): 1 Shift, 2 Ctrl, 4 Cmd, 8 Option
  static final int SHIFT = 1, CTRL = 2, CMD = 4, ALT = 8;

  private static Block clipboard;

  /** A note being recorded, by the key that typed it: its key-up sets the end. */
  private record Rec(Object clip, int row, int col) {}
  private static final java.util.Map<String, Rec> recorded = new java.util.HashMap<>();

  static final boolean MAC = System.getProperty("os.name", "").toLowerCase().contains("mac");
  /** Modifier names as the keyboard prints them: Cmd/Option on macOS, Ctrl/Alt elsewhere. */
  static final String CMD_NAME = MAC ? "Cmd" : "Ctrl", ALT_NAME = MAC ? "Option" : "Alt";

  /** Bitwig's name of the key at its US-layout position: note keys follow the physical layout, as in Renoise. */
  static String name(eqr e) {
    var k = e.scr() != null ? e.scr() : e.BBg();
    return normal(k == null ? "" : String.valueOf(k.sCA));
  }

  /** A key name as the tracker uses it: lower case, punctuation as the character (Bitwig's names and remap lines). */
  static String normal(String key) {
    String n = key.trim().toLowerCase();
    return switch (n) {
      case "comma" -> ","; case "period" -> "."; case "semi_colon", "semicolon" -> ";"; case "slash" -> "/";
      case "left_bracket" -> "["; case "right_bracket" -> "]"; case "equal", "equals" -> "="; case "minus" -> "-";
      case "keypad_slash", "keypad_divide" -> "keypad_divide"; case "keypad_asterisk", "keypad_multiply", "keypad_star" -> "keypad_multiply";
      default -> n;
    };
  }

  /** A key the tracker does something with (remap targets must be one). */
  static boolean known(String key) {
    if (key.length() == 1 || key.matches("keypad_[0-9]")) return true;
    for (Bind b : BINDS) if (b.has(key)) return true;
    return false;
  }

  // ---------------- key map: one table drives both the keys and the `?` help overlay ----------------

  interface Act { void run(State s, String key, boolean shift); }

  /** `keys`: space-separated key names; `mods`: the modifiers it needs (ANY = Shift does not matter); `once`: a toggle
   *  or a one-shot that auto-repeat must not run again. */
  record Bind(String group, String keys, int mods, String label, boolean once, Act act) {
    boolean has(String k) { return (" " + keys + " ").contains(" " + k + " "); }
  }

  static final int ANY = 16;
  static final List<Bind> BINDS = new ArrayList<>();
  private static boolean repeating; // the key being handled is an auto-repeat

  private static void bind(String group, String keys, int mods, String label, Act act) { BINDS.add(new Bind(group, keys, mods, label, false, act)); }

  private static void once(String group, String keys, int mods, String label, Act act) { BINDS.add(new Bind(group, keys, mods, label, true, act)); }

  private static int rows(State s) { return s.L().pat.rows(); }

  private static void nextLength(State s) {
    var v = Audition.Length.values();
    s.length = v[(s.length.ordinal() + 1) % v.length];
    if (s.length == Audition.Length.FIXED_ROWS) s.length = v[(s.length.ordinal() + 1) % v.length];
  }

  static void transpose(State s, int d, boolean octave) {
    Pattern pat = s.L().pat;
    Selection t = s.target(), cells = Selection.cells(t.r0(), t.c0(), t.r1(), t.c1()); // pitch lives in the note sub-column
    if (s.scale != null && !octave) s.apply(Edits.transposeInScale(pat, cells, s.scale, d), "transpose in scale");
    else s.apply(BlockEdits.transpose(pat, cells, octave ? d * 12 : d), "transpose");
  }

  /** Backspace: clears what the cursor (or the selection) covers; on a value only that value. */
  static void clear(State s) {
    Lane l = s.L();
    Selection sel = s.selection();
    if (sel != null) { s.apply(BlockEdits.delete(l.pat, sel), "clear selection"); return; }
    if (l.field(s.sub) == Lane.Field.FX) { s.status = "an Fx command is applied once: " + CMD_NAME + "+Z undoes it"; return; }
    if (l.field(s.sub) == Lane.Field.CH) { setField(s, l, Lane.Field.CH, 1, "clear ch"); return; }
    if (s.sub > 0) { // the value under the cursor goes back to its default, the note stays
      int sub = l.selSub(s.sub);
      s.apply(BlockEdits.delete(l.pat, new Selection(s.row, s.col, sub, s.row, s.col, sub)), "clear " + l.field(s.sub).label.toLowerCase());
      return;
    }
    if (s.L().pat.cell(s.row, s.col).key() == Cell.KEY_EMPTY) { s.status = "nothing to clear here"; return; }
    s.apply(Edits.clear(l.pat, s.row, s.col), "clear");
    if (s.edit) advance(s);
  }

  static void deleteRow(State s, int col) {
    s.apply(Edits.deleteRow(s.L().pat, s.row, col), "delete row");
    if (s.status.isEmpty()) s.status = "row removed" + (col < 0 ? " in all columns" : "") + " (" + CMD_NAME + "+Z undoes)";
  }

  // copy / cut / paste: the keys and the right-click menu run these

  static void copy(State s) {
    clipboard = BlockEdits.copy(s.L().pat, s.target());
    s.status = "copied " + clipboard.rows() + (clipboard.rows() == 1 ? " row" : " rows") + " x " + clipboard.cols() + (clipboard.cols() == 1 ? " column" : " columns");
  }

  static void cut(State s) {
    var cut = BlockEdits.cut(s.L().pat, s.target());
    clipboard = cut.block();
    s.apply(cut.changes(), "cut");
    s.anchorRow = -1;
  }

  static void paste(State s, boolean mix) {
    if (clipboard == null) { s.status = "clipboard is empty"; return; }
    s.apply(BlockEdits.paste(s.L().pat, s.row, s.col, clipboard, mix ? BlockEdits.PasteMode.MIX : BlockEdits.PasteMode.OVERWRITE), "paste");
  }

  static void insertRow(State s, int col) {
    List<Change> ch = Edits.insertRow(s.L().pat, s.row, col);
    long lost = ch.stream().filter(c -> c instanceof Change.Remove).count(); // insertRow removes only notes pushed off
    s.apply(ch, "insert row");
    if (s.status.isEmpty() && lost > 0) s.status = lost + (lost == 1 ? " note" : " notes") + " pushed off the end";
  }

  /** The key a pressed key acts as: remap lines change plain keys only, so a remapped C leaves Cmd+C alone. */
  static String remap(String key, int mods) { return (mods & (CMD | CTRL | ALT)) != 0 ? key : Options.remap(key); }

  /** The `?` key list; opening it reads the remap lines again. */
  static void toggleHelp(State s) {
    s.help = !s.help;
    if (s.help) Options.reloadRemaps();
  }

  /** Bitwig's transport from row r of the bound clip (Sync mode). */
  private static void playFrom(State s, int r) {
    OnD t = Glue.transport(s.clip);
    double b = s.rowTimeline(r);
    if (t == null) { s.status = "no project transport"; return; }
    if (Double.isNaN(b)) { s.status = "playing from a row needs an arranger clip"; return; }
    if (t.QDQ()) t.ec_();
    t.byf(b);
    t.Gtm();
  }

  /** F8. While something plays, the other side takes over at the row that was playing. */
  private static void syncFree(State s) {
    OnD t = Glue.transport(s.clip);
    int r = s.playRow;
    if (s.free) {
      boolean was = s.play.isPlayingFree();
      if (was) s.play.toggleFreePlay(); // stops the clock
      s.free = false;
      if (was && r >= 0) playFrom(s, r);
      return;
    }
    s.free = true;
    if (t == null || !t.QDQ() || r < 0) return;
    t.ec_();
    s.row = r;
    // the transport reports "stopped" a moment later; until then the clock refuses to start
    Glue.ui(() -> Glue.guard("free play", () -> { if (!s.play.isPlayingFree()) s.play.toggleFreePlay(); s.repaint(); }));
  }

  static {
    String nav = "Navigate", ed = "Edit", play = "Play", view = "View and settings";
    bind(nav, "up", ANY, "Row up (Shift selects)", (s, k, sh) -> { s.select(sh); s.row = Math.max(0, s.row - 1); });
    bind(nav, "down", ANY, "Row down (Shift selects)", (s, k, sh) -> { s.select(sh); s.row = Math.min(rows(s) - 1, s.row + 1); });
    bind(nav, "left", ANY, "Previous digit, column or track", (s, k, sh) -> {
      Lane l = s.L();
      s.select(sh);
      if (sh) s.col = Math.max(0, s.col - 1);
      else if (s.sub > 0) s.sub--;
      else if (s.col > 0) { s.col--; s.sub = l.lastSub(); }
      else if (s.lanes.size() > 1 && s.lane > 0) { s.lane--; s.col = s.L().columns() - 1; s.sub = s.L().lastSub(); }
    });
    bind(nav, "right", ANY, "Next digit, column or track", (s, k, sh) -> {
      Lane l = s.L();
      s.select(sh);
      if (sh) s.col = Math.min(l.columns() - 1, s.col + 1);
      else if (s.sub < l.lastSub()) s.sub++;
      else if (s.col < l.columns() - 1) { s.col++; s.sub = 0; }
      else if (s.lane < s.lanes.size() - 1) { s.lane++; s.col = 0; s.sub = 0; }
    });
    // at the first/last row a fresh press (not auto-repeat) goes on into the neighbour clip
    bind(nav, "page_up", ANY, "Up one bar (at the top: previous clip)", (s, k, sh) -> {
      s.select(sh);
      if (s.row == 0 && !sh && !repeating && s.chain(-1)) return;
      s.row = Math.max(0, s.row - s.barRows());
    });
    bind(nav, "page_down", ANY, "Down one bar (at the end: next clip)", (s, k, sh) -> {
      s.select(sh);
      if (s.row == rows(s) - 1 && !sh && !repeating && s.chain(1)) return;
      s.row = Math.min(rows(s) - 1, s.row + s.barRows());
    });
    bind(nav, "home", ANY, "First row", (s, k, sh) -> { s.select(sh); s.row = 0; });
    bind(nav, "end", ANY, "Last row", (s, k, sh) -> { s.select(sh); s.row = rows(s) - 1; });
    bind(nav, "tab", ANY, "Next track or column (Shift: previous)", (s, k, sh) -> {
      if (s.lanes.size() > 1) { // the selection belongs to its lane
        s.anchorRow = -1;
        s.lane = Math.floorMod(s.lane + (sh ? -1 : 1), s.lanes.size());
        s.col = Math.min(s.col, s.L().columns() - 1);
      } else s.col = sh ? Math.max(0, s.col - 1) : Math.min(s.L().columns() - 1, s.col + 1);
      s.sub = Math.min(s.sub, s.L().lastSub());
    });
    bind(nav, "left", ALT, "Previous track", (s, k, sh) -> s.switchTrack(-1));
    bind(nav, "right", ALT, "Next track", (s, k, sh) -> s.switchTrack(1));

    once(ed, "escape", 0, "Edit mode on / off", (s, k, sh) -> { s.edit = !s.edit; s.status = s.edit ? "" : State.EDIT_OFF; });
    bind(ed, "backspace delete", 0, "Clear the note, the value under the cursor or the selection", (s, k, sh) -> clear(s));
    bind(ed, "backspace delete", SHIFT, "Remove the row in this column (rows below move up)", (s, k, sh) -> deleteRow(s, s.col));
    bind(ed, "backspace delete", CMD | SHIFT, "Remove the row in all columns", (s, k, sh) -> deleteRow(s, -1));
    bind(ed, "backspace delete", ALT, "Insert a row in this column", (s, k, sh) -> insertRow(s, s.col));
    bind(ed, "insert help", 0, "Insert a row in this column", (s, k, sh) -> insertRow(s, s.col));
    bind(ed, "backspace delete insert help", CMD | ALT, "Insert a row in all columns", (s, k, sh) -> insertRow(s, -1));
    bind(ed, "insert help", CMD, "Insert a row in all columns", (s, k, sh) -> insertRow(s, -1));
    bind(ed, "grave caps_lock a 1", 0, "End the note above (OFF)", (s, k, sh) -> {
      List<Change> ch = Edits.noteOff(s.L().pat, s.row, s.col);
      if (ch.isEmpty()) { s.status = "no note sounds here to end"; return; }
      s.apply(ch, "note off");
      if (s.edit) advance(s);
    });
    bind(ed, "0 1 2 3 4 5 6 7 8 9", ALT, "Edit step 0-9", (s, k, sh) -> s.step = k.charAt(0) - '0');
    bind(ed, "c", CMD, "Copy", (s, k, sh) -> copy(s));
    bind(ed, "x", CMD, "Cut", (s, k, sh) -> cut(s));
    bind(ed, "v", CMD | ANY, "Paste (Shift: mix with what is there)", (s, k, sh) -> paste(s, sh));
    bind(ed, "a", CMD, "Select the whole pattern", (s, k, sh) -> { s.anchorRow = 0; s.anchorCol = 0; s.anchorSub = 0; s.row = rows(s) - 1; s.col = s.L().columns() - 1; s.sub = 0; });
    bind(ed, "l", CMD, "Interpolate velocities (first to last note of the selection)", (s, k, sh) -> {
      List<Change> ch = BlockEdits.interpolateVelocity(s.L().pat, s.target());
      if (ch.isEmpty()) s.status = "interpolate needs 3 or more notes in a selected column";
      else s.apply(ch, "interpolate");
    });
    bind(ed, "f1 down", CMD | ANY, "Transpose down (Shift: an octave)", (s, k, sh) -> transpose(s, -1, sh));
    bind(ed, "f2 up", CMD | ANY, "Transpose up (Shift: an octave)", (s, k, sh) -> transpose(s, 1, sh));
    once(ed, "m", CMD, "Mute / unmute the note", (s, k, sh) -> {
      Pattern pat = s.L().pat;
      int id = pat.cell(s.row, s.col).noteId();
      if (id < 0 || pat.cell(s.row, s.col).key() < 0) { s.status = "no note here"; return; }
      s.apply(Edits.setMute(pat, s.row, s.col, pat.extra(id).mute() ? 0 : 1), "mute note");
    });
    once(ed, "b", CMD | ALT, "New empty pattern (empty track lane, or after this clip)", (s, k, sh) -> s.newClip());
    once(ed, "k", CMD | ALT, "Clone the pattern into a new clip after it", (s, k, sh) -> s.cloneClip());
    once(ed, "e", CMD, "Export the pattern as a MIDI file", (s, k, sh) -> s.status = Midi.export(s.L()));
    once(ed, "i", CMD, "Import a MIDI file", (s, k, sh) -> Midi.importInto(s));

    bind(play, "enter keypad_enter", 0, "Hear the row, then move down", (s, k, sh) -> s.play.stepAudition(Player.Step.ROW));
    bind(play, "enter keypad_enter", SHIFT, "Hear the row on all tracks", (s, k, sh) -> s.play.stepAudition(Player.Step.ALL_TRACKS));
    bind(play, "enter keypad_enter", ALT, "Hear this column only", (s, k, sh) -> s.play.stepAudition(Player.Step.COLUMN));
    once(play, "enter keypad_enter", CMD, "Play from the cursor to the end", (s, k, sh) -> s.play.playToEnd());
    once(play, "space", 0, "Play / stop (Sync: Bitwig, Free: the tracker's clock)", (s, k, sh) -> {
      if (s.free) { s.play.toggleFreePlay(); return; }
      OnD t = Glue.transport(s.clip);
      if (t == null) s.status = "no project transport";
      else if (t.QDQ()) t.ec_();
      else t.Gtm();
    });
    once(play, "space", SHIFT, "Play from the cursor row", (s, k, sh) -> {
      if (!s.free) { playFrom(s, s.row); return; }
      if (s.play.isPlayingFree()) s.play.toggleFreePlay();
      s.play.toggleFreePlay(); // the clock starts at the cursor row
    });
    // every F-key function also has a key without Fn (a MacBook's top row is media keys)
    Act follow = (s, k, sh) -> s.follow = !s.follow, mode = (s, k, sh) -> syncFree(s), rec = (s, k, sh) -> s.recording = !s.recording;
    Act choke = (s, k, sh) -> s.choke = !s.choke, len = (s, k, sh) -> nextLength(s), panic = (s, k, sh) -> Player.panic();
    once(play, "f6", 0, "Follow the playhead", follow);
    once(play, "f", CMD | ALT, "Follow the playhead", follow);
    once(play, "f8", 0, "Sync (plays with Bitwig) / Free (the tracker's own clock)", mode);
    once(play, "s", CMD | ALT, "Sync (plays with Bitwig) / Free (the tracker's own clock)", mode);
    once(play, "f7", 0, "Free play / stop (Space too, in Free mode)", (s, k, sh) -> { if (s.free) s.play.toggleFreePlay(); else s.status = "Play here needs Free mode (F8)"; });
    once(play, "f7", SHIFT, "Record typed notes while Free plays", rec);
    once(play, "r", CMD | ALT, "Record typed notes while Free plays", rec);
    once(play, "p", CMD | ALT, "Chain play: Free play runs on through the touching clips", (s, k, sh) -> toggleChain(s));
    once(play, "o", CMD | ALT, "Free play loops the selected rows (again: whole pattern)", (s, k, sh) -> s.loopFromSelection());
    once(play, "f9", 0, "New row cuts / keeps sounding notes", choke);
    once(play, "c", CMD | ALT, "New row cuts / keeps sounding notes", choke);
    once(play, "f10", 0, "How long Enter plays a note", len);
    once(play, "l", CMD | ALT, "How long Enter plays a note", len);
    bind(play, "f12", 0, "Panic: all notes off", panic);
    bind(play, ".", CMD, "Panic: all notes off", panic);

    Act octDown = (s, k, sh) -> s.octave = Math.max(0, s.octave - 1), octUp = (s, k, sh) -> s.octave = Math.min(9, s.octave + 1);
    Act fewer = (s, k, sh) -> s.setLpb(s.lpb - 1), more = (s, k, sh) -> s.setLpb(s.lpb + 1), next = (s, k, sh) -> s.nextNote = !s.nextNote;
    bind(view, "f1 keypad_divide", 0, "Octave down", octDown);
    bind(view, "down", ALT, "Octave down", octDown);
    bind(view, "f2 keypad_multiply", 0, "Octave up", octUp);
    bind(view, "up", ALT, "Octave up", octUp);
    bind(view, "[", ALT, "MIDI channel of typed notes down", (s, k, sh) -> { s.channel = Math.max(0, s.channel - 1); s.status = "typed notes: channel " + (s.channel + 1); });
    bind(view, "]", ALT, "MIDI channel of typed notes up", (s, k, sh) -> { s.channel = Math.min(15, s.channel + 1); s.status = "typed notes: channel " + (s.channel + 1); });
    bind(view, "f3", 0, "Fewer lines per beat (kept per clip)", fewer);
    bind(view, "down", CMD | ALT, "Fewer lines per beat (kept per clip)", fewer);
    bind(view, "f4", 0, "More lines per beat (kept per clip)", more);
    bind(view, "up", CMD | ALT, "More lines per beat (kept per clip)", more);
    once(view, "f5", 0, "After typing, jump to the next note in the column", next);
    once(view, "n", CMD | ALT, "After typing, jump to the next note in the column", next);
    once(view, "f11", 0, "All tracks side by side", (s, k, sh) -> tracksView(s));
    once(view, "t", CMD, "All tracks side by side", (s, k, sh) -> tracksView(s));
    bind(view, "=", CMD, "Bigger", (s, k, sh) -> zoom(s, Options.zoom + Options.ZOOM_STEP));
    bind(view, "-", CMD, "Smaller", (s, k, sh) -> zoom(s, Options.zoom - Options.ZOOM_STEP));
    bind(view, "0", CMD, "Default size", (s, k, sh) -> zoom(s, Options.ZOOM_DEFAULT));
    once(view, "/", SHIFT, "This key list", (s, k, sh) -> toggleHelp(s));
    once(view, "/", CMD, "This key list", (s, k, sh) -> toggleHelp(s));
  }

  private static void tracksView(State s) {
    s.multi = !s.multi;
    s.reload();
  }

  /** Chain play on / off (the key and the Bitwig action). */
  static void toggleChain(State s) {
    s.chainPlay = !s.chainPlay;
    int n = s.chainPos()[1];
    s.status = !s.chainPlay ? "chain play off" : n > 1 ? "chain play: Free play runs through " + n + " touching clips" : "chain play on, but no clip touches this one";
  }

  /** Key-up: a note recorded by this key ends at the clock beat now, then the sound it holds stops. */
  static void up(State s, String key) {
    Rec r = recorded.remove(key);
    double b = r == null ? Double.NaN : s.play.recBeat();
    Lane l = s.L();
    if (!Double.isNaN(b) && l.clip == r.clip()) {
      List<Change> ch = Edits.recordEnd(l.pat, r.row(), r.col(), b, true);
      if (!ch.isEmpty()) s.apply(ch, "record length");
    }
    s.play.release(key);
  }

  private static void zoom(State s, double z) { Options.setZoom(z); s.status = "zoom " + Options.fmt(Options.zoom); }

  /** The bind for a key with exactly these modifiers (an ANY bind also takes Shift). */
  private static Bind find(String k, boolean shift, boolean alt, boolean cmd) {
    int want = (shift ? SHIFT : 0) | (alt ? ALT : 0) | (cmd ? CMD : 0);
    for (Bind b : BINDS) {
      int m = b.mods() & ~ANY;
      if (b.has(k) && (m == want || (b.mods() & ANY) != 0 && m == (want & ~SHIFT))) return b;
    }
    return null;
  }

  private static String pretty(String k) {
    return switch (k) {
      case "up" -> "Up"; case "down" -> "Down"; case "left" -> "Left"; case "right" -> "Right";
      case "page_up" -> "PgUp"; case "page_down" -> "PgDn"; case "home" -> "Home"; case "end" -> "End"; case "tab" -> "Tab";
      case "escape" -> "Esc"; case "insert" -> "Ins"; case "keypad_divide" -> "Num/"; case "keypad_multiply" -> "Num*";
      case "backspace" -> MAC ? "Delete" : "Backspace"; // a MacBook's delete key is Backspace
      case "delete" -> MAC ? "Fn+Delete" : "Del";
      case "grave" -> "`"; case "caps_lock" -> "CapsLock"; case "enter" -> "Enter"; case "space" -> "Space";
      case "keypad_enter", "help" -> null; // the same key under another name
      case "/" -> "?";
      default -> k.length() <= 3 ? k.toUpperCase() : k;
    };
  }

  /** Rows of the help overlay, {group, keys, action}, from the bind table with the user's key remaps applied. */
  static List<String[]> help() {
    java.util.Map<String, String> remap = Options.remaps(); // pressed key -> the key it acts as
    List<String[]> out = new ArrayList<>();
    for (Bind b : BINDS) {
      String[] ks = b.keys().split(" ");
      List<String> shown = new ArrayList<>();
      if (ks.length > 4) shown.add(pretty(ks[0]) + "-" + pretty(ks[ks.length - 1]));
      else
        for (String k : ks) {
          if (!remap.containsKey(k) && pretty(k) != null) shown.add(k.equals("/") && (b.mods() & CMD) != 0 ? "/" : pretty(k)); // a remapped key no longer does this
          for (var e : remap.entrySet()) if (e.getValue().equals(k)) shown.add(pretty(e.getKey()) == null ? e.getKey() : pretty(e.getKey()));
        }
      if (shown.isEmpty()) continue;
      int m = b.mods();
      String mod = ((m & CMD) != 0 ? CMD_NAME + "+" : "") + ((m & ALT) != 0 ? ALT_NAME + "+" : "") + ((m & SHIFT) != 0 && !b.keys().equals("/") ? "Shift+" : "");
      String keys = mod.isEmpty() ? String.join(" / ", shown) : mod + String.join(" / " + mod, shown);
      String[] prev = out.isEmpty() ? null : out.get(out.size() - 1);
      if (prev != null && prev[0].equals(b.group()) && prev[2].equals(b.label())) prev[1] += " / " + keys; // one row per action
      else out.add(new String[] {b.group(), keys, b.label()});
      if (b.keys().startsWith("grave")) {
        out.add(new String[] {b.group(), "Z X C V B N M, Q W E R T Y U", "Notes: two piano rows"});
        out.add(new String[] {b.group(), "Shift+note key", "Chord in the scale (no scale: the note goes in the next column)"});
        out.add(new String[] {b.group(), "0-9 A-F", "Two hex digits in Vel / Dly / Pan / ... (Vel 00-7F)"});
        out.add(new String[] {b.group(), String.join(" ", FxCommand.LETTERS.split("")), "Fx column, as in Renoise: letter, then two hex digits (0A37 or A37); runs once, on the row's note"});
      }
    }
    return out;
  }

  private static int hex(char c) { return "0123456789abcdef".indexOf(Character.toLowerCase(c)); } // Latin digits only

  /** True = the key was used (Bitwig's shortcuts never see it). */
  static boolean down(State s, String k, int mods, boolean repeat) {
    boolean shift = (mods & SHIFT) != 0, alt = (mods & ALT) != 0, cmd = (mods & (CMD | CTRL)) != 0;
    if (k.matches("keypad_[0-9]") && (alt || s.sub > 0)) k = k.substring(7); // keypad digits: edit step and hex digits
    if (!k.matches("shift|control|alt|option|command|meta|super|")) s.status = ""; // a key press reads a new message
    if (s.help) { // the list covers the grid: nothing behind it changes, only ? and Esc close it
      if (k.equals("escape") || k.equals("/") && (shift || cmd)) { if (!repeat) s.help = false; }
      return true;
    }
    repeating = repeat;
    Lane l = s.L();
    Lane.Field f = l.field(s.sub);
    // a half-typed value: the next digit in its cell finishes it, any other key enters it as it shows
    Lane.Pending p = f != null && !cmd && !alt && k.length() == 1 && l.locate(s.sub)[1] > 0 ? l.pendingAt(s.row, s.col, f) : null;
    boolean typing = f != null && !cmd && !alt && k.length() == 1 && (hex(k.charAt(0)) >= 0 || f == Lane.Field.FX && Character.isLetter(k.charAt(0)));
    Bind b = typing ? null : find(k, shift, alt, cmd);
    if (b == null && (cmd || alt || k.length() != 1)) { // everything else with Cmd/Ctrl/Option (undo, save...) stays Bitwig's
      if (!cmd && !alt && !k.matches("shift|control|alt|option|command|meta|super|")) Glue.debug("key " + k + " does nothing here");
      return false; // a half-typed value waits: Shift or a Bitwig shortcut does not end it
    }
    Lane.Pending open = Lane.pending;
    Lane.pending = null;
    if (open != null && p == null) commit(s, open);
    l = s.L();
    f = l.field(s.sub);
    if (b != null) {
      if (!(b.once() && repeat)) b.act().run(s, k, shift);
      return true;
    }
    char c = k.charAt(0);
    if (s.sub == 0) return note(s, k, c, shift, repeat);
    if (f == Lane.Field.FX) return fx(s, l, c, p);
    if (shift) return true;
    return value(s, l, f, c, p);
  }

  /** A note key on the note sub-column (every other printable key is swallowed, so Bitwig's one-letter shortcuts
   *  never fire while typing). */
  private static boolean note(State s, String k, char c, boolean shift, boolean repeat) {
    Lane l = s.L();
    Pattern pat = l.pat;
    int key = Keymap.key(c, s.octave);
    if (key < 0 || repeat) return true;
    recorded.remove(k); // a press that does not record leaves no length to set on its key-up
    if (shift && s.scale != null) { // chord of the scale: root, third, fifth from the cursor column on
      Scale sc = s.scale;
      int st = sc.stepOf(key);
      List<Change> ch = new ArrayList<>();
      List<Integer> cols = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
        int ck = sc.keyOfStep(st + 2 * i);
        if (ck < 0 || ck > 127) continue;
        s.play.hold(k, ck, s.velocity);
        Placed pl = Edits.enterNoteAt(pat, s.row, s.col + i, ck, s.velocity, s.channel);
        ch.addAll(pl.changes());
        cols.addAll(pl.addColumns());
      }
      if (s.edit) { s.apply(new Placed(ch, cols), "chord"); advance(s); }
      return true;
    }
    s.play.hold(k, key, s.velocity);
    if (!s.edit) return true; // edit mode off: audition only
    s.anchorRow = -1;
    if (shift) { // no scale: the note goes in the next column of the row, a chord typed note by note
      s.col = Math.min(s.col + 1, l.columns() - 1);
      s.apply(Edits.enterNoteAt(pat, s.row, s.col, key, s.velocity, s.channel), "note");
      return true;
    }
    int rec = s.play.recordRow(); // Free-mode recording: the note lands on the playing row
    if (rec < 0) {
      s.apply(Edits.enterNoteAt(pat, s.row, s.col, key, s.velocity, s.channel), "note");
      advance(s);
      return true;
    }
    int col = s.col; // a chord or a second take goes to the first free column, never over a recorded note
    while (col < l.columns() - 1 && pat.cell(rec, col).key() != Cell.KEY_EMPTY) col++;
    s.apply(Edits.enterNoteAt(pat, rec, col, key, s.velocity, s.channel), "record");
    if (s.status.isEmpty()) recorded.put(k, new Rec(l.clip, rec, col));
    Glue.debug("recorded key " + key + " at row " + rec + " col " + col);
    return true;
  }

  /** Fx, typed as in Renoise ("0A37", the 0 optional): the command runs once, on the last digit, and nothing of it is
   *  kept but its notes. */
  private static boolean fx(State s, Lane l, char c, Lane.Pending p) {
    int at = l.locate(s.sub)[1];
    char u = Character.toUpperCase(c);
    if (!s.edit) { s.status = State.EDIT_OFF; return true; }
    if (l.pat.cell(s.row, s.col).key() < 0) { s.status = "no note on this row: an Fx command changes the row's note, it is not stored"; return true; }
    if (p == null) { s.sub -= at; at = 0; } // nothing typed yet: the command starts at the cell's first place, wherever a click left the cursor
    Lane.pending = p; // a refused key leaves what is typed
    if (at == 0) { // Renoise's leading 0: typed or not, the letter goes in the second place
      Lane.pending = p = new Lane.Pending(l.clip, s.row, s.col, Lane.Field.FX, "0...");
      s.sub++;
      if (u == '0') return true;
      at = 1;
    }
    if (at == 1) {
      String letters = String.join(" ", FxCommand.LETTERS.split("")), other = FxCommand.renoise(u);
      if (FxCommand.LETTERS.indexOf(u) < 0) {
        s.status = other == null ? "Fx command letters: " + letters
            : "0" + u + "xx (Renoise: " + other + ") cannot be written into a Bitwig clip yet; works: " + letters;
        return true;
      }
      Lane.pending = new Lane.Pending(l.clip, s.row, s.col, Lane.Field.FX, "0" + u + "..");
      s.status = FxCommand.usage(u);
      s.sub++;
      return true;
    }
    if (hex(c) < 0) { s.status = "two hex digits (0-9, A-F) after the letter"; return true; }
    String t = p.text().substring(0, at) + u + p.text().substring(at + 1);
    if (at < 3) { Lane.pending = new Lane.Pending(l.clip, s.row, s.col, Lane.Field.FX, t); s.status = FxCommand.usage(t.charAt(1)); s.sub++; return true; }
    Lane.pending = null;
    s.sub -= 3;
    FxCommand fc = FxCommand.parse(t);
    if (fc == null) { s.status = t + ": not a command"; return true; }
    Placed done = Fx.apply(l.pat, s.row, s.col, fc, Fx.TICKS_PER_ROW);
    s.apply(done, "fx " + t);
    if (s.status.isEmpty()) s.status = Fx.explain(fc, done);
    Glue.debug("fx " + fc + " row " + s.row + " col " + s.col + ": " + s.status);
    advance(s);
    return true;
  }

  /** A hex digit in Vel/Dly/Pan/...: the first one is shown and waits, the second writes the value as one undo step. */
  private static boolean value(State s, Lane l, Lane.Field f, char c, Lane.Pending p) {
    int digit = hex(c);
    if (digit < 0) return true;
    if (l.pat.cell(s.row, s.col).key() < 0) { s.status = "no note on this row"; return true; }
    if (!s.edit) { s.status = State.EDIT_OFF; return true; }
    int old = l.value(f, s.row, s.col);
    if (old < 0) old = f == Lane.Field.PAN || f == Lane.Field.TMB ? 0x80 : f == Lane.Field.CHC ? 0xFF : 0; // the "unset" value
    if (l.locate(s.sub)[1] == 0) {
      if (f == Lane.Field.VEL && digit > 7) { s.status = "velocity is 00-7F"; return true; }
      if (f == Lane.Field.CH && digit > 1) { s.status = "channel is 01-10"; return true; }
      Lane.pending = new Lane.Pending(l.clip, s.row, s.col, f, Keymap.hex2(digit << 4 | old & 0xF));
      s.sub++;
      return true;
    }
    int high = (p != null ? Integer.parseInt(p.text(), 16) : old) & 0xF0;
    setField(s, l, f, high | digit, f.label.toLowerCase());
    s.sub--;
    advance(s);
    return true;
  }

  /** Writes a half-typed value as it shows (first digit + the old second one); a half-typed Fx command is dropped. */
  private static void commit(State s, Lane.Pending p) {
    Lane l = s.L();
    if (p.field() == Lane.Field.FX) { s.status = "Fx " + p.text() + " not finished: nothing done"; return; }
    if (l.clip == null || l.clip != p.clip()) return;
    s.apply(l.set(p.field(), p.row(), p.col(), Integer.parseInt(p.text(), 16)), p.field().label.toLowerCase());
  }

  /** Moves down after an entry: by the edit step, or to the next note in the column (F5); past the end wraps to the top. */
  private static void setField(State s, Lane l, Lane.Field f, int hex, String label) {
    List<Change> ch = l.set(f, s.row, s.col, hex);
    if (f != Lane.Field.CH) { s.apply(ch, label); return; }
    // a channel change removes and re-adds the cell's notes: pin them to their column, or they may jump to another
    int adds = (int) ch.stream().filter(c -> c instanceof Change.Add || c instanceof Change.AddX).count();
    s.apply(new Placed(ch, java.util.Collections.nCopies(adds, s.col)), label);
  }

  private static void advance(State s) {
    Pattern p = s.L().pat;
    s.row = s.nextNote ? Audition.advanceToNextNote(p, s.row, s.col, Math.max(1, s.step), true) : Audition.advance(p, s.row, s.step, true);
  }
}
