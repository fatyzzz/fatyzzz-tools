package io.github.fatyzzz.tracker;

import bitwig.obf.ISb;
import bml.pianoroll.Clip;
import bml.pianoroll.Edit;
import bml.pianoroll.Note;
import bml.pianoroll.PianoRoll;
import io.github.fatyzzz.tracker.core.Audition;
import io.github.fatyzzz.tracker.core.Change;
import io.github.fatyzzz.tracker.core.ColumnHints;
import io.github.fatyzzz.tracker.core.Edits;
import io.github.fatyzzz.tracker.core.TNoteX;
import io.github.fatyzzz.tracker.core.Pattern;
import io.github.fatyzzz.tracker.core.Selection;
import io.github.fatyzzz.tracker.core.TNote;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** One track in the pattern editor: its clip at the pattern's time as a Pattern, plus the clip's view state. UI thread. */
final class Lane {
  /** Per-clip view state, kept by the mod (Bitwig cannot store it) in the settings store; losing it never changes what plays. */
  static final class View {
    final Set<Integer> muted = new HashSet<>(), solo = new HashSet<>();
    final java.util.EnumSet<Field> shown = java.util.EnumSet.of(Field.VEL, Field.DLY);
    final ColumnHints hints = new ColumnHints();
    int lpb; // 0 = the default from Options
    double builtRowBeats;
    String id, saved = ""; // settings key (null = not stored) and the last stored text
  }

  /** Two-hex-digit sub-columns after the note; VEL is always shown. CH is the MIDI channel, shown 01-10 (Renoise's
   *  instrument place). */
  enum Field {
    CH("Ch"), VEL("Vel"), DLY("Dly"), PAN("Pan"), TMB("Tmb"), PRS("Prs"), CHC("Chc"), FX("Fx");
    final String label;
    Field(String label) { this.label = label; }
    /** Characters it takes: two hex digits, or Renoise's "0Lxx" (0, letter, two hex digits) for FX. */
    int digits() { return this == FX ? 4 : 2; }
  }

  private static final Map<Object, View> VIEWS = new WeakHashMap<>();
  private static final Map<Object, Map<Double, View>> OFFSET_VIEWS = new WeakHashMap<>(); // session only, never stored

  final Object track; // PiT, or null when the lane only knows its clip
  final Object clip; // null = the track has no clip at this time
  final boolean arranger;
  final View view;
  final double offset; // content beat of row 0: a clip on another track that starts before the bound clip
  final ColumnHints hints;
  Clip prClip;
  List<Note> notes = List.of();
  Pattern pat = Pattern.build(List.of(), 0.25, 16);
  String name;

  boolean[][] offGrid = new boolean[0][0]; // [row][col]: a note of the column ends inside the row, not on its edge
  int clipRows; // rows inside the clip (or its loop end); rows below play nothing
  private int[] curveBits = new int[0]; // per note: Glue.CURVE_* of its expressions

  Lane(Object track, Object clip, boolean arranger) { this(track, clip, arranger, 0); }

  // shortcut: a covering clip is shown from `offset` on without its loop, notes starting before the bound clip are
  // not shown; its layout is kept for the session only (stored layouts are in the clip's own beats)
  Lane(Object track, Object clip, boolean arranger, double offset) {
    this.track = track;
    this.clip = clip;
    this.arranger = arranger;
    this.offset = clip == null || !(offset > 1e-9) ? 0 : offset;
    view = this.offset == 0 ? view(clip != null ? clip : track != null ? track : this, clip, arranger)
        : OFFSET_VIEWS.computeIfAbsent(clip, k -> new java.util.HashMap<>()).computeIfAbsent(this.offset, o -> new View());
    hints = view.hints;
    name = track != null ? Glue.name(track) : clip != null ? Glue.trackName(clip) : "-";
  }

  /** The view state of a clip (key), loaded from the settings the first time it is seen this session. */
  static View view(Object key, Object clip, boolean arranger) {
    return VIEWS.computeIfAbsent(key, k -> load(clip == null ? null : clipId(clip, arranger)));
  }

  // shortcut: a clip is known by track name + position (arranger beat or launcher slot) + clip name, without the
  // project; moving or renaming the clip starts a fresh view, use a stable clip id once Glue can read one
  private static String clipId(Object clip, boolean arranger) {
    try {
      String where = arranger ? "at " + Glue.timelineStart(clip) : "slot " + Glue.sceneIndex(clip);
      return Glue.trackName(clip) + " / " + where + " / " + Glue.clipName(clip);
    } catch (RuntimeException e) { return null; }
  }

  private static View load(String id) {
    View v = new View();
    v.id = id;
    if (id == null) return v;
    v.saved = Options.STORE.get("view." + id, "");
    for (String part : v.saved.split(";")) {
      int eq = part.indexOf('=');
      if (eq < 0) continue;
      String k = part.substring(0, eq), val = part.substring(eq + 1);
      try {
        switch (k) {
          case "lpb" -> v.lpb = Math.max(0, Math.min(32, Integer.parseInt(val)));
          case "show" -> { v.shown.clear(); for (String f : val.split(",")) if (!f.isEmpty()) v.shown.add(Field.valueOf(f)); }
          case "mute" -> { for (String c : val.split(",")) if (!c.isEmpty()) v.muted.add(Integer.parseInt(c)); }
          case "solo" -> { for (String c : val.split(",")) if (!c.isEmpty()) v.solo.add(Integer.parseInt(c)); }
          case "cols" -> {
            for (String h : val.split(",")) {
              String[] a = h.split(":");
              if (a.length == 4) v.hints.put(Integer.parseInt(a[0]), Double.parseDouble(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]));
            }
          }
          default -> { }
        }
      } catch (RuntimeException e) { Glue.log("view of " + id + ": bad " + k + " ignored"); }
    }
    v.shown.add(Field.VEL);
    return v;
  }

  // shortcut: one settings line per clip ever opened, with one entry per note; prune old clips if the file grows too big
  /** Stores this clip's view state when it changed: LPB, shown fields, mute/solo and the column of every note. */
  void save() {
    if (view.id == null || prClip == null || offset != 0) return;
    StringBuilder b = new StringBuilder("lpb=").append(view.lpb).append(";show=");
    for (Field f : view.shown) b.append(f.name()).append(',');
    b.append(";mute=");
    for (int c : view.muted) b.append(c).append(',');
    b.append(";solo=");
    for (int c : view.solo) b.append(c).append(',');
    b.append(";cols=");
    for (TNote n : pat.notesInRows(0, pat.rows())) {
      int c = hints.get(n.key(), n.start(), n.channel());
      if (c >= 0) b.append(n.key()).append(':').append(n.start()).append(':').append(n.channel()).append(':').append(c).append(',');
    }
    String str = b.toString();
    if (str.equals(view.saved)) return;
    view.saved = str;
    Options.STORE.put("view." + view.id, str);
  }

  /** Content length in beats the lane wants to show (0 without a clip). */
  double wantedBeats() {
    if (prClip == null) return 0;
    double end = Glue.length(clip);
    for (Note n : notes) end = Math.max(end, n.end());
    return Math.max(0, end - offset);
  }

  void readNotes() {
    prClip = clip == null ? null : Glue.pianoRollClip(clip);
    notes = prClip == null ? List.of() : prClip.notesBetween(-1e6, 1e6);
    if (offset > 0) notes = notes.stream().filter(n -> n.start() >= offset - 1e-9).toList();
  }

  void build(double rowBeats, int rows) {
    List<TNote> tn = new ArrayList<>();
    Map<Integer, TNoteX> extras = new java.util.HashMap<>();
    curveBits = new int[notes.size()];
    for (int i = 0; i < notes.size(); i++) {
      Note n = notes.get(i);
      tn.add(new TNote(i, n.channel(), n.key(), n.start() - offset, n.end() - n.start(), n.velocity()));
      TNoteX x = Glue.noteExtras(n.bitwigNote());
      if (x != null && !x.equals(TNoteX.DEFAULT)) extras.put(i, x);
      curveBits[i] = Glue.curves(n.bitwigNote());
    }
    // hints of deleted notes stay a while, so an undo of the delete puts the note back in its column
    if (hints.size() > 2 * tn.size() + 256) hints.prune(tn);
    pat = Pattern.build(tn, rowBeats, rows, hints, extras, clip == null ? 0 : Glue.length(clip) - offset); // notes end at the clip end, not the grid end
    // freeze the layout of notes without a column yet, so later edits do not reshuffle them; an LPB-only rebuild
    // learns nothing, or notes that share a row at the coarser LPB would stay spread over extra columns
    boolean lpbOnly = view.builtRowBeats != 0 && view.builtRowBeats != rowBeats;
    view.builtRowBeats = rowBeats;
    offGrid = new boolean[rows][pat.columns() + 1];
    for (TNote n : pat.notesInRows(0, rows)) {
      int c = pat.column(n.id());
      if (c < 0) continue;
      if (!lpbOnly && hints.get(n.key(), n.start(), n.channel()) < 0) hints.put(n.key(), n.start(), n.channel(), c);
      double e = n.end() / rowBeats;
      int r = (int) Math.floor(e + 1e-6);
      if (r < rows && Math.abs(e - Math.rint(e)) > 1e-6) offGrid[r][c] = true;
    }
    clipRows = prClip == null ? rows : Math.min(rows, (int) Math.ceil((Glue.length(clip) - offset) / rowBeats - 1e-9));
  }

  /** True when the Pan/Tmb/Prs value of the note at r,c is the first point of a drawn curve (typing flattens it). */
  boolean curve(Field f, int r, int c) {
    var cell = pat.cell(r, c);
    int id = cell.key() < 0 ? -1 : cell.noteId();
    if (id < 0 || id >= curveBits.length) return false;
    int bit = f == Field.PAN ? Glue.CURVE_PAN : f == Field.TMB ? Glue.CURVE_TIMBRE : f == Field.PRS ? Glue.CURVE_PRESSURE : 0;
    return (curveBits[id] & bit) != 0;
  }

  /** True when a note of column c ends inside row r (between two rows), so the painter can draw a short tail. */
  boolean endsOffGrid(int r, int c) { return r >= 0 && r < offGrid.length && c >= 0 && c < offGrid[r].length && offGrid[r][c]; }

  int columns() { return pat.columns() + 1; } // one spare column for a new note

  private final java.util.EnumSet<Field> fieldsOf = java.util.EnumSet.noneOf(Field.class);
  private List<Field> fieldsList = List.of();

  /** Shown fields in order; cached, the painter asks for them per cell. */
  List<Field> fields() {
    if (!fieldsOf.equals(view.shown)) { fieldsOf.clear(); fieldsOf.addAll(view.shown); fieldsList = List.copyOf(fieldsOf); }
    return fieldsList;
  }

  /** Sub-columns the cursor walks: 0 note, then one per character of each shown field. */
  int lastSub() { int n = 0; for (Field f : view.shown) n += f.digits(); return n; }

  /** Width of one note column in characters: "C-4 7F 00 80 ". */
  int colChars() { int n = 5; for (Field f : view.shown) n += f.digits() + 1; return n; }

  /** {field index, character in it} of a sub-column >= 1. */
  int[] locate(int sub) {
    List<Field> fs = fields();
    int first = 1;
    for (int i = 0; i < fs.size(); i++) {
      if (sub < first + fs.get(i).digits()) return new int[] {i, sub - first};
      first += fs.get(i).digits();
    }
    return new int[] {fs.size() - 1, fs.get(fs.size() - 1).digits() - 1};
  }

  /** Field under a sub-column (null for the note). */
  Field field(int sub) { return sub <= 0 ? null : fields().get(locate(sub)[0]); }

  /** Selection sub-column (Selection.SUB_*) of a cursor sub-column; FX has none and counts as the chance column. */
  int selSub(int sub) {
    Field f = field(sub);
    if (f == null) return Selection.SUB_NOTE;
    // shortcut: a selection has no channel sub-column, so one that starts or ends on Ch takes the whole notes; add
    // Selection.SUB_CHANNEL if copying channels alone is ever needed
    return switch (f) {
      case CH -> Selection.SUB_NOTE;
      case VEL -> Selection.SUB_VEL; case DLY -> Selection.SUB_DELAY; case PAN -> Selection.SUB_PAN;
      case TMB -> Selection.SUB_TIMBRE; case PRS -> Selection.SUB_PRESSURE; case CHC, FX -> Selection.SUB_CHANCE;
    };
  }

  /** Character offset of field i inside a note column. */
  int fieldChar(int fi) { int x = 4; List<Field> fs = fields(); for (int i = 0; i < fi; i++) x += fs.get(i).digits() + 1; return x; }

  /** Character offset of a sub-column inside a note column. */
  int subChar(int sub) { if (sub <= 0) return 0; int[] at = locate(sub); return fieldChar(at[0]) + at[1]; }

  /** Sub-column at a character offset inside a note column. */
  int subAt(int ch) {
    if (ch < 4) return 0;
    List<Field> fs = fields();
    for (int i = 0, first = 1; i < fs.size(); first += fs.get(i).digits(), i++)
      if (ch < fieldChar(i) + fs.get(i).digits() + 1) return first + Math.min(ch - fieldChar(i), fs.get(i).digits() - 1);
    return lastSub();
  }

  /** A value or Fx command being typed: shown in its cell and applied once, on its last digit. No Fx text is kept after
   *  that: a clip cannot store it, and kept text drifts from the notes on every insert, delete or paste. */
  record Pending(Object clip, int row, int col, Field field, String text) {}
  static Pending pending;

  Pending pendingAt(int r, int c, Field f) {
    Pending p = pending;
    return p != null && clip != null && p.clip() == clip && p.row() == r && p.col() == c && p.field() == f ? p : null;
  }

  String fxText(int r, int c) { Pending p = pendingAt(r, c, Field.FX); return p == null ? "...." : p.text(); }

  /** A field's hex value at a cell, -1 = empty. */
  int value(Field f, int r, int c) {
    var cell = pat.cell(r, c);
    if (cell.key() < 0) return -1;
    Pending p = f == Field.FX ? null : pendingAt(r, c, f);
    if (p != null) return Integer.parseInt(p.text(), 16);
    var x = pat.cellX(r, c);
    return switch (f) {
      case CH -> pat.notesAt(r, c).isEmpty() ? -1 : pat.notesAt(r, c).get(0).channel() + 1;
      case VEL -> cell.velocity();
      case DLY -> cell.delay() > 0 ? cell.delay() : -1;
      case PAN -> x.pan();
      case TMB -> x.timbre();
      case PRS -> x.pressure();
      case CHC -> x.chance();
      case FX -> -1;
    };
  }

  List<Change> set(Field f, int r, int c, int hex) {
    return switch (f) {
      case CH -> Edits.setChannel(pat, r, c, Math.max(1, Math.min(16, hex)) - 1);
      case VEL -> Edits.setVelocity(pat, r, c, Math.min(127, hex));
      case DLY -> Edits.setDelay(pat, r, c, hex);
      case PAN -> Edits.setPan(pat, r, c, hex);
      case TMB -> Edits.setTimbre(pat, r, c, hex);
      case PRS -> Edits.setPressure(pat, r, c, hex);
      case CHC -> Edits.setChance(pat, r, c, hex);
      case FX -> List.of();
    };
  }

  boolean[] mask() { return Audition.muteMask(columns(), view.muted, view.solo); }

  // shortcut: without a clip, audition goes to the track of the last clip that had a player, until Glue can give the
  // selected track's player
  private static ISb lastPlayer;

  ISb player() {
    if (clip == null) return lastPlayer;
    try { ISb p = Glue.player(clip); if (p != null) lastPlayer = p; return p; } catch (Throwable t) { Glue.log("player: " + t); return null; }
  }

  /** Arranger beat of a row (clip offset and loop applied); NaN for launcher clips. */
  double rowTimeline(int r) { return arranger ? Glue.toTimeline(clip, pat.rowStart(r) + offset) : Double.NaN; }

  /** Applies core changes to this lane's clip as one Bitwig undo step; addColumn = where added notes belong (-1 any). */
  String apply(List<Change> changes, List<Integer> addColumns, String label) {
    if (changes.isEmpty()) return "";
    if (prClip == null) return clip == null ? "nothing to write to: click a note clip first" : "audio clip: notes cannot be written here";
    List<Note> snap = notes;
    Clip c = prClip;
    List<Object[]> extra = new ArrayList<>(); // {bitwig note, change}: not in piano-roll-framework's Edit
    List<Object[]> added = new ArrayList<>(); // {new Note, its extras}: sent once the edit made the Bitwig note
    boolean noteEdits = false;
    try {
      Edit e = PianoRoll.edit("Tracker: " + label);
      for (Change ch : changes) {
        switch (ch) {
          case Change.SetPan x -> { extra.add(new Object[] {snap.get(x.noteId()).bitwigNote(), ch}); continue; }
          case Change.SetTimbre x -> { extra.add(new Object[] {snap.get(x.noteId()).bitwigNote(), ch}); continue; }
          case Change.SetPressure x -> { extra.add(new Object[] {snap.get(x.noteId()).bitwigNote(), ch}); continue; }
          case Change.SetChance x -> { extra.add(new Object[] {snap.get(x.noteId()).bitwigNote(), ch}); continue; }
          case Change.SetMute x -> { extra.add(new Object[] {snap.get(x.noteId()).bitwigNote(), ch}); continue; }
          default -> { }
        }
        noteEdits = true;
        switch (ch) {
          case Change.Add a -> e.add(c, a.channel(), a.key(), a.start() + offset, a.duration(), a.velocity(), null);
          case Change.AddX a -> added.add(new Object[] {e.add(c, a.channel(), a.key(), a.start() + offset, a.duration(), a.velocity(), null), a.x()});
          case Change.Remove r -> e.remove(snap.get(r.noteId()));
          case Change.SetEnd s -> e.setEnd(snap.get(s.noteId()), s.end() + offset);
          case Change.SetKey s -> e.setKey(snap.get(s.noteId()), s.key());
          case Change.SetVelocity s -> e.setVelocity(snap.get(s.noteId()), s.velocity());
          case Change.Move m -> e.move(snap.get(m.noteId()), m.start() + offset);
          default -> Glue.log("edit " + label + ": unsupported " + ch);
        }
      }
      // hints follow the edit before the clip reloads, so new notes land in the column they were typed in
      if (addColumns == null) hints.track(pat, changes, -1);
      else hints.track(pat, new io.github.fatyzzz.tracker.core.Placed(changes, addColumns));
      if (noteEdits) e.apply();
      for (Object[] a : added) addExtras(((Note) a[0]).bitwigNote(), (TNoteX) a[1], extra);
      // shortcut: extras are a second undo step after the note edit, until Glue can write them into the same step
      if (!extra.isEmpty()) Glue.setNoteExtras(extra, "Tracker: " + label);
      return "";
    } catch (RuntimeException ex) {
      Glue.log("edit " + label + " failed: " + ex);
      return label + ": " + ex.getMessage();
    }
  }

  /** Pan/timbre/pressure/chance/mute of a pasted or generated note, as extras changes on its new Bitwig note. */
  private static void addExtras(Object bitwigNote, TNoteX x, List<Object[]> out) {
    if (bitwigNote == null) { Glue.log("note extras: a new note has no Bitwig note yet, its pan/chance/... are lost"); return; }
    TNoteX d = TNoteX.DEFAULT;
    if (x.pan() != d.pan()) out.add(new Object[] {bitwigNote, new Change.SetPan(-1, x.pan())});
    if (x.timbre() != d.timbre()) out.add(new Object[] {bitwigNote, new Change.SetTimbre(-1, x.timbre())});
    if (x.pressure() != d.pressure()) out.add(new Object[] {bitwigNote, new Change.SetPressure(-1, x.pressure())});
    if (x.chance() != d.chance()) out.add(new Object[] {bitwigNote, new Change.SetChance(-1, x.chance())});
    if (x.mute() != d.mute()) out.add(new Object[] {bitwigNote, new Change.SetMute(-1, x.mute())});
  }
}
