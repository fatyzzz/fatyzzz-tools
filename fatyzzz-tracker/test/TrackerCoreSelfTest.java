import io.github.fatyzzz.tracker.core.*;
import io.github.fatyzzz.tracker.core.Change.*;
import java.util.*;

public class TrackerCoreSelfTest {
  static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
  static void eq(Object exp, Object act, String what) { check(Objects.equals(exp, act), what + ": expected " + exp + " got " + act); }
  static void near(double exp, double act, String what) { check(Math.abs(exp - act) < 1e-9, what + ": expected " + exp + " got " + act); }

  static final double RB = 0.25;
  static final int ROWS = 16;
  static Pattern pat(List<TNote> notes) { return Pattern.build(notes, RB, ROWS); }
  static List<Integer> ids(List<TNote> notes) { return notes.stream().map(TNote::id).toList(); }
  static int key(Pattern p, int row, int col) { return p.cell(row, col).key(); }

  /** Extras of the notes returned by the last apply(). */
  static Map<Integer, TNoteX> XS = new HashMap<>();

  static List<TNote> apply(List<TNote> notes, List<Change> changes) { return apply(notes, Map.of(), changes); }

  /** What the glue does: apply changes in order; ids stay stable, added notes get fresh ids. */
  static List<TNote> apply(List<TNote> notes, Map<Integer, TNoteX> extras, List<Change> changes) {
    Map<Integer, TNote> m = new LinkedHashMap<>();
    Map<Integer, TNoteX> x = new HashMap<>(extras);
    for (TNote n : notes) m.put(n.id(), n);
    int next = notes.stream().mapToInt(TNote::id).max().orElse(-1) + 1;
    boolean clean = overlap(notes) == null;
    for (Change c : changes) {
      switch (c) {
        case Add a -> { m.put(next, new TNote(next, a.channel(), a.key(), a.start(), a.duration(), a.velocity())); x.remove(next); next++; }
        case AddX a -> { m.put(next, new TNote(next, a.channel(), a.key(), a.start(), a.duration(), a.velocity())); x.put(next, a.x()); next++; }
        case Remove r -> check(m.remove(r.noteId()) != null, "remove unknown " + r);
        case SetEnd s -> { TNote n = known(m, s.noteId(), s); m.put(n.id(), new TNote(n.id(), n.channel(), n.key(), n.start(), s.end() - n.start(), n.velocity())); }
        case SetKey s -> { TNote n = known(m, s.noteId(), s); m.put(n.id(), new TNote(n.id(), n.channel(), s.key(), n.start(), n.duration(), n.velocity())); }
        case SetVelocity s -> { TNote n = known(m, s.noteId(), s); m.put(n.id(), new TNote(n.id(), n.channel(), n.key(), n.start(), n.duration(), s.velocity())); }
        case Move v -> { TNote n = known(m, v.noteId(), v); m.put(n.id(), new TNote(n.id(), n.channel(), n.key(), v.start(), n.duration(), n.velocity())); }
        case SetPan s -> { TNoteX o = ex(m, x, s.noteId()); x.put(s.noteId(), new TNoteX(s.pan(), o.timbre(), o.pressure(), o.chance(), o.mute())); }
        case SetTimbre s -> { TNoteX o = ex(m, x, s.noteId()); x.put(s.noteId(), new TNoteX(o.pan(), s.timbre(), o.pressure(), o.chance(), o.mute())); }
        case SetPressure s -> { TNoteX o = ex(m, x, s.noteId()); x.put(s.noteId(), new TNoteX(o.pan(), o.timbre(), s.pressure(), o.chance(), o.mute())); }
        case SetChance s -> { TNoteX o = ex(m, x, s.noteId()); x.put(s.noteId(), new TNoteX(o.pan(), o.timbre(), o.pressure(), s.chance(), o.mute())); }
        case SetMute s -> { TNoteX o = ex(m, x, s.noteId()); x.put(s.noteId(), new TNoteX(o.pan(), o.timbre(), o.pressure(), o.chance(), s.mute())); }
      }
      if (clean) check(overlap(m.values()) == null, "two notes of one key sound together: " + overlap(m.values()) + " after " + c + " of " + changes);
    }
    for (TNote n : m.values()) check(n.duration() >= 0, "negative duration " + n);
    XS = x;
    return new ArrayList<>(m.values());
  }
  /** Two notes of one key+channel that sound together, or null. Bitwig would cut or delete one of them, so no edit
   *  may produce this, not even between two changes of a list. */
  static String overlap(Collection<TNote> notes) {
    for (TNote a : notes) for (TNote b : notes)
      if (a.id() < b.id() && a.key() == b.key() && a.channel() == b.channel() && a.start() < b.end() - 1e-9 && b.start() < a.end() - 1e-9) return a + " / " + b;
    return null;
  }
  static TNote known(Map<Integer, TNote> m, int id, Change c) { check(m.containsKey(id), "change of a note that is gone: " + c); return m.get(id); }
  static TNoteX ex(Map<Integer, TNote> m, Map<Integer, TNoteX> x, int id) { check(m.containsKey(id), "extra on unknown note " + id); return x.getOrDefault(id, TNoteX.DEFAULT); }

  static void sameGrid(Pattern a, Pattern b, String what) {
    eq(a.rows(), b.rows(), what + " rows"); eq(a.columns(), b.columns(), what + " columns");
    for (int r = 0; r < a.rows(); r++) for (int c = 0; c < a.columns(); c++) eq(a.cell(r, c), b.cell(r, c), what + " " + r + "/" + c);
  }
  static void throwsIae(Runnable r, String what) {
    try { r.run(); } catch (IllegalArgumentException e) { return; }
    throw new AssertionError(what + ": expected IllegalArgumentException");
  }
  static byte[] bytes(int... v) { byte[] b = new byte[v.length]; for (int i = 0; i < v.length; i++) b[i] = (byte) v[i]; return b; }
  static FxCommand fx(String s) { return FxCommand.parse(s); }

  public static void main(String[] a) {
    // row 0: chord E4 (2 rows) + C4 (1 row); row 1: C5 delayed, short; row 2: G4 (2 rows)
    List<TNote> notes = List.of(
        new TNote(0, 0, 64, 0, 0.5, 1.0),
        new TNote(1, 0, 60, 0, 0.25, 100 / 127.0),
        new TNote(2, 0, 67, 0.5, 0.5, 0.5),
        new TNote(3, 0, 72, 0.26, 0.1, 1.0));
    Pattern p = pat(notes);

    // --- Pattern: polyphony to columns, OFF, delay, lookups
    eq(16, p.rows(), "rows"); eq(3, p.columns(), "2 used columns + 1 spare"); near(0.25, p.rowBeats(), "rowBeats"); near(0.75, p.rowStart(3), "rowStart");
    eq(new Cell(60, 100, 0, 1), p.cell(0, 0), "chord: lowest key in col 0");
    eq(new Cell(64, 127, 0, 0), p.cell(0, 1), "chord: next key in col 1");
    eq(Cell.EMPTY, p.cell(0, 2), "spare column empty");
    eq(new Cell(72, 127, 10, 3), p.cell(1, 0), "col 0 reused after C4 ended; delay 0.04/0.25*256 = 10.24 -> 0A");
    eq(new Cell(67, 64, 0, 2), p.cell(2, 0), "velocity 0.5 -> 64");
    eq(new Cell(Cell.KEY_OFF, -1, -1, 0), p.cell(2, 1), "OFF where E4 ends");
    eq(Cell.KEY_OFF, key(p, 4, 0), "OFF where G4 ends");
    eq(Cell.EMPTY, p.cell(1, 1), "no OFF while sounding");
    eq(Cell.EMPTY, p.cell(99, 0), "out of range row"); eq(Cell.EMPTY, p.cell(0, 99), "out of range col"); eq(Cell.EMPTY, p.cell(-1, -1), "negative");
    eq(List.of(1, 0), ids(p.notesInRows(0, 1)), "notesInRows");
    eq(List.of(1, 0, 3, 2), ids(p.notesInRows(0, 99)), "notesInRows all");
    eq(List.of(0), ids(p.notesInRows(0, 1, 1)), "notesInRows col");
    eq(List.of(), ids(p.notesInRows(3, 5)), "notesInRows none");
    eq(1, p.column(0), "column"); eq(0, p.column(3), "column"); eq(-1, p.column(99), "column unknown");
    eq(1, p.nextNoteRow(0, 0), "next note"); eq(4, p.nextNoteRow(2, 0), "next is OFF"); eq(-1, p.nextNoteRow(4, 0), "no next"); eq(0, p.nextNoteRow(-1, 1), "next from before start"); eq(2, p.nextNoteRow(0, 1), "next OFF in col 1");
    // delay rounding / row boundaries / notes outside the grid
    Pattern d = pat(List.of(new TNote(0, 0, 60, 0.125, 0.1, 1), new TNote(1, 0, 60, 0.4993, 0.1, 1), new TNote(2, 0, 60, 0.7499999999, 0.25, 1),
        new TNote(3, 0, 60, 3.75, 0.25, 1), new TNote(4, 0, 60, 4.0, 1, 1), new TNote(5, 0, 60, -1, 1, 1)));
    eq(0x80, d.cell(0, 0).delay(), "half row = 80");
    eq(0xFF, d.cell(1, 0).delay(), "0.7 delay step before the line is still FF on its own row");
    eq(new Cell(60, 127, 0, 2), d.cell(3, 0), "float noise snaps to row 3, delay 00");
    eq(Cell.EMPTY, d.cell(2, 0), "nothing on row 2");
    eq(60, key(d, 15, 0), "last row"); eq(-1, d.column(4), "note past end ignored"); eq(-1, d.column(5), "note before start ignored");
    eq(Cell.KEY_OFF, key(d, 4, 0), "OFF on boundary despite float noise");
    // overlap forces a second column; same key twice on a row; empty pattern
    Pattern o = pat(List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 48, 0.5, 0.25, 1), new TNote(2, 0, 60, 0, 1, 1)));
    eq(0, o.column(0), "overlap col"); eq(1, o.column(2), "duplicate key col"); eq(2, o.column(1), "overlap third col"); eq(4, o.columns(), "3 + spare");
    Pattern e = pat(List.of());
    eq(2, e.columns(), "empty: min 1 + spare"); eq(-1, e.nextNoteRow(0, 0), "empty next");
    eq(0, Pattern.build(List.of(), RB, 0).rows(), "zero rows");

    // --- enterNote
    eq(List.of(new SetEnd(2, 0.75), new Add(3, 62, 0.75, 0.25, 0.8)), Edits.enterNote(p, 3, 0, 62, 0.8, 3), "cuts previous, lasts until OFF");
    eq(List.of(new SetKey(2, 62)), Edits.enterNote(p, 2, 0, 62, 7, 3), "note cell: only the pitch changes, channel/length/velocity stay");
    eq(List.of(), Edits.enterNote(p, 2, 0, 67, 1, 0), "same pitch again: nothing");
    eq(List.of(new Add(0, 62, 1.25, 2.75, 1.0)), Edits.enterNote(p, 5, 0, 62, 7, 0), "velocity clamped");
    eq(List.of(new SetEnd(0, 0.25), new Add(0, 62, 0.25, 0.25, 0.5)), Edits.enterNote(p, 1, 1, 62, 0.5, 0), "cut chord note, last until its old OFF");
    eq(List.of(new Add(0, 62, 1.25, 2.75, 0.5)), Edits.enterNote(p, 5, 0, 62, 0.5, 0), "lasts until pattern end");
    eq(List.of(new Add(0, 62, 0, 0.26, 0.5)), Edits.enterNote(pat(List.of(notes.get(3))), 0, 0, 62, 0.5, 0), "lasts until next (delayed) note start");
    eq(List.of(new Add(0, 62, 0.25, 3.75, 0.5)), Edits.enterNote(p, 1, 2, 62, 0.5, 0), "spare column");
    eq(List.of(), Edits.enterNote(p, 16, 0, 62, 0.5, 0), "row out of range"); eq(List.of(), Edits.enterNote(p, 0, 0, 128, 0.5, 0), "key out of range");
    Pattern en = pat(apply(notes, Edits.enterNote(p, 3, 0, 62, 0.8, 3)));
    eq(67, key(en, 2, 0), "entered: prev kept"); eq(62, key(en, 3, 0), "entered: new note"); eq(Cell.KEY_OFF, key(en, 4, 0), "entered: OFF kept"); eq(3, en.columns(), "entered: no extra column");

    // --- noteOff / clear / velocity / delay
    eq(List.of(new SetEnd(2, 0.75)), Edits.noteOff(p, 3, 0), "noteOff cuts sounding note");
    eq(Cell.KEY_OFF, key(pat(apply(notes, Edits.noteOff(p, 3, 0))), 3, 0), "noteOff shows OFF");
    eq(List.of(), Edits.noteOff(p, 6, 0), "noteOff: nothing sounding");
    eq(List.of(), Edits.noteOff(p, 4, 0), "noteOff on existing OFF");
    eq(List.of(new Remove(3)), Edits.noteOff(p, 1, 0), "noteOff on a note cell replaces it (previous already ended)");
    eq(List.of(new Remove(2)), Edits.clear(p, 2, 0), "clear note");
    eq(List.of(), Edits.clear(p, 3, 0), "clear empty");
    eq(List.of(new SetEnd(0, 4.0)), Edits.clear(p, 2, 1), "clear OFF extends note to pattern end");
    eq(List.of(new SetEnd(1, 0.5)), Edits.clear(pat(List.of(notes.get(1), notes.get(2))), 1, 0), "clear OFF extends note to next note");
    eq(List.of(new SetVelocity(1, 64 / 127.0)), Edits.setVelocity(p, 0, 0, 0x40), "setVelocity");
    eq(List.of(new SetVelocity(1, 1.0)), Edits.setVelocity(p, 0, 0, 999), "setVelocity clamp");
    eq(List.of(), Edits.setVelocity(p, 4, 0, 5), "setVelocity on OFF");
    eq(List.of(new SetEnd(0, 0.375), new Move(0, 0.125)), Edits.setDelay(p, 0, 1, 0x80), "setDelay keeps end: shortened, then moved, so it never overlaps on the way");
    eq(List.of(new Move(3, 0.25), new SetEnd(3, 0.36)), Edits.setDelay(p, 1, 0, 0), "setDelay 00");
    Pattern dl = pat(apply(notes, Edits.setDelay(p, 0, 1, 0xFF)));
    eq(new Cell(64, 127, 0xFF, 0), dl.cell(0, 1), "delay FF stays on row"); eq(Cell.KEY_OFF, key(dl, 2, 1), "delay: OFF unmoved");

    // --- insertRow / deleteRow
    eq(List.of(new Move(2, 0.75), new Move(3, 0.51), new SetEnd(1, 0.5), new SetEnd(0, 0.75)), Edits.insertRow(p, 1, -1), "insertRow");
    Pattern in = pat(apply(notes, Edits.insertRow(p, 1, -1)));
    eq(60, key(in, 0, 0), "ins: row 0 stays"); eq(Cell.EMPTY, in.cell(1, 0), "ins: blank row, C4 plays on to the C5 as before"); eq(72, key(in, 2, 0), "ins: shifted");
    eq(10, in.cell(2, 0).delay(), "ins: delay kept"); eq(67, key(in, 3, 0), "ins: shifted"); eq(Cell.KEY_OFF, key(in, 3, 1), "ins: held note stretched"); eq(Cell.KEY_OFF, key(in, 5, 0), "ins: OFF shifted");
    List<TNote> tail = List.of(new TNote(0, 0, 60, 3.5, 0.5, 1), new TNote(1, 0, 62, 3.75, 0.25, 1), new TNote(2, 0, 64, 0, 4, 1));
    eq(List.of(new Remove(1), new SetEnd(0, 3.75), new Move(0, 3.75), new SetEnd(2, 3.75), new Move(2, 0.25)), Edits.insertRow(pat(tail), 0, -1), "insertRow: last row removed, ends clamped");
    eq(List.of(), Edits.insertRow(p, 16, -1), "insertRow out of range");
    eq(List.of(new Remove(3), new SetEnd(0, 0.25), new Move(2, 0.25)), Edits.deleteRow(p, 1, -1), "deleteRow");
    Pattern de = pat(apply(notes, Edits.deleteRow(p, 1, -1)));
    eq(67, key(de, 1, 0), "del: shifted up"); eq(Cell.KEY_OFF, key(de, 1, 1), "del: held note shrunk"); eq(Cell.KEY_OFF, key(de, 3, 0), "del: OFF shifted"); eq(-1, de.column(3), "del: row note gone");
    eq(List.of(new Remove(1), new Remove(0), new Move(3, 0.26 - 0.25), new Move(2, 0.25)), Edits.deleteRow(p, 0, -1), "deleteRow 0");
    Pattern rt = pat(apply(apply(notes, Edits.insertRow(p, 1, -1)), Edits.deleteRow(in, 1, -1)));
    for (int r = 0; r < ROWS; r++) for (int c = 0; c < 3; c++) eq(p.cell(r, c), rt.cell(r, c), "insert+delete round trip " + r + "/" + c);

    // --- transpose
    eq(List.of(new SetKey(3, 73), new SetKey(2, 68), new SetKey(0, 65), new SetKey(1, 61)), BlockEdits.transpose(p, Selection.cells(0, 0, 15, 2), 1), "transpose all, top note first");
    eq(List.of(new SetKey(0, 52)), BlockEdits.transpose(p, Selection.cells(15, 1, 0, 1), -12), "transpose one column, reversed corners");
    eq(List.of(), BlockEdits.transpose(p, Selection.cells(0, 0, 1, 0), 100), "transpose past 127 skipped");
    eq(List.of(), BlockEdits.transpose(p, Selection.cells(0, 0, 0, 1), -100), "transpose below 0 skipped");
    eq(List.of(), BlockEdits.transpose(pat(List.of(new TNote(0, 0, 127, 0, 1, 1))), Selection.cells(0, 0, 0, 0), 5), "already at limit");

    // --- copy / paste
    Block cb = BlockEdits.copy(p, Selection.cells(0, 0, 1, 1));
    Pattern pa = pat(apply(notes, BlockEdits.paste(p, 8, 0, cb, BlockEdits.PasteMode.OVERWRITE).changes()));
    eq(60, key(pa, 8, 0), "paste note"); eq(64, key(pa, 8, 1), "paste chord"); eq(100, pa.cell(8, 0).velocity(), "paste velocity");
    eq(72, key(pa, 9, 0), "paste row 2"); eq(10, pa.cell(9, 0).delay(), "paste keeps delay"); eq(Cell.KEY_OFF, key(pa, 10, 1), "paste keeps duration");
    eq(60, key(pa, 0, 0), "paste leaves source"); eq(3, pa.columns(), "paste columns");
    List<Change> over = BlockEdits.paste(p, 1, 0, cb, BlockEdits.PasteMode.OVERWRITE).changes(); // replaces C5 (row 1) and G4 (row 2), cuts E4 sounding in col 1
    eq(6, over.size(), "overwrite paste: 2 removes, 3 notes, 1 cut");
    eq(List.of(new Remove(3), new Remove(2), new Add(0, 60, 0.25, 0.25, 100 / 127.0)), over.subList(0, 3), "paste removes notes in area, then column 0");
    Add c5 = (Add) over.get(3);
    eq(72, c5.key(), "pasted C5"); near(0.5 + 10 / 256.0 * RB, c5.start(), "pasted C5 keeps its delay"); near(0.1, c5.duration(), "pasted C5 keeps its length");
    eq(List.of(new SetEnd(0, 0.25), new Add(0, 64, 0.25, 0.5, 1.0)), over.subList(4, 6), "paste cuts note sounding into area");
    Pattern ov = pat(apply(notes, over));
    eq(60, key(ov, 0, 0), "over: row 0 kept"); eq(60, key(ov, 1, 0), "over: pasted"); eq(64, key(ov, 1, 1), "over: pasted chord"); eq(72, key(ov, 2, 0), "over: pasted row 2");

    // --- Keymap
    eq(0, Keymap.semitone('z'), "z"); eq(1, Keymap.semitone('s'), "s"); eq(11, Keymap.semitone('m'), "m"); eq(12, Keymap.semitone(','), ","); eq(16, Keymap.semitone('/'), "/");
    eq(12, Keymap.semitone('q'), "q"); eq(13, Keymap.semitone('2'), "2"); eq(24, Keymap.semitone('i'), "i"); eq(31, Keymap.semitone(']'), "]");
    eq(-1, Keymap.semitone('a'), "a"); eq(-1, Keymap.semitone('Z'), "upper case");
    eq(3, Keymap.DEFAULT_OCTAVE, "default octave"); eq(60, Keymap.key('z', 3), "z@3 = middle C, as Bitwig counts"); eq(72, Keymap.key('q', 3), "q@3"); eq(0, Keymap.key('z', -2), "z@-2"); eq(127, Keymap.key('b', 8), "b@8");
    eq(-1, Keymap.key('h', 8), ">127"); eq(-1, Keymap.key('a', 3), "not a note"); eq(-1, Keymap.key('z', -3), "<0");
    eq("C-3", Keymap.name(60), "name: Bitwig calls MIDI 60 C3"); eq("C#3", Keymap.name(61), "name"); eq("B-2", Keymap.name(59), "name"); eq("G-8", Keymap.name(127), "name"); eq("C-0", Keymap.name(24), "name");
    eq("c-2", Keymap.name(0), "octave -2 in lower case"); eq("c#1", Keymap.name(13), "octave -1"); eq("b-1", Keymap.name(23), "octave -1 top");
    Set<String> names = new HashSet<>();
    for (int k = 0; k < 128; k++) { eq(3, Keymap.name(k).length(), "3 characters"); check(names.add(Keymap.name(k)), "name is unique: " + Keymap.name(k)); }
    for (char k : "zsxdcvgbhnjmq2w3er5t6y7ui9o0p".toCharArray()) eq(Keymap.semitone(k) + 60, Keymap.key(k, Keymap.DEFAULT_OCTAVE), "default octave keeps the played pitch");
    eq("OFF", Keymap.name(Cell.KEY_OFF), "name"); eq("---", Keymap.name(Cell.KEY_EMPTY), "name");
    eq("7F", Keymap.hex2(127), "hex"); eq("0A", Keymap.hex2(10), "hex"); eq("00", Keymap.hex2(0), "hex"); eq("FF", Keymap.hex2(255), "hex"); eq("..", Keymap.hex2(-1), "hex");

    // --- Audition
    eq(List.of(1, 0), ids(Audition.plan(p, 0, 1, -1)), "plan all columns"); eq(List.of(0), ids(Audition.plan(p, 0, 1, 1)), "plan one column");
    eq(List.of(3, 2), ids(Audition.plan(p, 1, 2, -1)), "plan two rows"); eq(List.of(), ids(Audition.plan(p, 3, 1, -1)), "plan empty row");
    eq(0, Audition.advance(p, 15, 1, true), "wrap"); eq(15, Audition.advance(p, 15, 1, false), "clamp"); eq(2, Audition.advance(p, 14, 4, true), "wrap step 4");
    eq(15, Audition.advance(p, 0, -1, true), "wrap back"); eq(0, Audition.advance(p, 0, -1, false), "clamp back"); eq(5, Audition.advance(p, 4, 1, false), "plain");
    eq(4, Audition.advance(p, 4, 0, true), "step 0"); eq(3, Audition.advance(p, 3, 32, true), "wrap twice");

    // --- FreeClock
    FreeClock fc = new FreeClock(120, 4);
    eq(125_000_000L, fc.rowNanos(), "rowNanos"); eq(1_000L + 8 * 125_000_000L, fc.deadline(1_000, 8), "deadline"); eq(77L, fc.deadline(77, 0), "row 0");
    FreeClock odd = new FreeClock(130, 4); // row = 115384615.38 ns: summing rounded rows would be 5 ns short after 13
    eq(115_384_615L, odd.rowNanos(), "rounded rowNanos"); eq(1_500_000_000L, odd.deadline(0, 13), "no drift"); eq(1_500_000_000_000L, odd.deadline(0, 13_000), "no drift long run");
    for (long r = 1; r < 100_000; r++) check(odd.deadline(0, r) > odd.deadline(0, r - 1), "monotonic");

    v2(notes, p);
    fixes();
    audit(notes, p);
    wave2();
    fuzz();
    System.out.println("TRACKER_CORE_OK");
  }

  // ===== review fixes (regressions)
  static void fixes() {
    // 1. delayed start past the end of a short note: end at the next note, not start + old duration
    List<TNote> sd = List.of(new TNote(0, 0, 60, 0, 0.025, 1), new TNote(1, 0, 62, 0.25, 0.25, 1));
    Pattern ps = pat(sd);
    double ds = 255 / 256.0 * RB;
    eq(List.of(new SetEnd(0, RB / 256), new Move(0, ds)), Edits.setDelay(ps, 0, 0, 255), "setDelay short note stops at next note: shortened, then moved");
    eq(new TNote(0, 0, 60, ds, RB / 256, 1), apply(sd, Edits.setDelay(ps, 0, 0, 255)).get(0), "ends where the next note starts");
    eq(Edits.setDelay(ps, 0, 0, 235), Fx.apply(ps, 0, 0, fx("0Q0B"), 12).changes(), "0Q0B = 11/12 of a row, in the delay column's 256ths");
    eq(0, pat(apply(sd, Edits.setDelay(ps, 0, 0, 255))).column(1), "next note stays in column 0");
    eq(List.of(new Move(0, 0.125)), Edits.setDelay(ps, 0, 0, 0x80), "short note keeps duration when it fits");
    eq(List.of(new SetEnd(0, RB / 256), new Move(0, ds)), Edits.setDelay(pat(List.of(new TNote(0, 0, 60, 0, 0.2495, 1), sd.get(1))), 0, 0, 255), "min length when the old end is just past the start");
    eq(List.of(new Move(1, 0.25)), Edits.deleteRow(pat(List.of(new TNote(0, 0, 60, 0, 0.25, 1), new TNote(1, 0, 64, 0.5, 0.25, 1))), 1, -1), "OFF row deleted, next note right below: no no-op SetEnd");
    // 2/3. insertRow/deleteRow on the OFF's own row
    List<TNote> one = List.of(new TNote(0, 0, 60, 0, 0.5, 1));
    Pattern p1 = pat(one);
    eq(List.of(new SetEnd(0, 0.75)), Edits.insertRow(p1, 2, -1), "insertRow moves the OFF down");
    Pattern i1 = pat(apply(one, Edits.insertRow(p1, 2, -1)));
    eq(Cell.KEY_EMPTY, key(i1, 2, 0), "inserted row blank"); eq(Cell.KEY_OFF, key(i1, 3, 0), "OFF moved");
    eq(List.of(new SetEnd(0, 4.0)), Edits.deleteRow(p1, 2, -1), "deleteRow of the OFF row: sounds to the end");
    List<TNote> two = List.of(new TNote(0, 0, 60, 0, 0.5, 1), new TNote(1, 0, 62, 1.0, 0.25, 1));
    eq(List.of(new Move(1, 0.75), new SetEnd(0, 0.75)), Edits.deleteRow(pat(two), 2, -1), "deleteRow of the OFF row: until the next note");
    Pattern d2 = pat(apply(two, Edits.deleteRow(pat(two), 2, -1)));
    eq(Cell.KEY_EMPTY, key(d2, 2, 0), "no OFF left"); eq(62, key(d2, 3, 0), "next note shifted up");
    // 4. transpose never merges notes
    List<TNote> hi = List.of(new TNote(0, 0, 120, 0, 1, 1), new TNote(1, 0, 124, 0, 1, 1));
    Pattern ph = pat(hi);
    eq(List.of(), BlockEdits.transpose(ph, Selection.all(ph), 12), "block transpose out of range skipped");
    eq(List.of(), BlockEdits.transpose(ph, Selection.cells(0, 0, 0, 1), 12), "transpose out of range skipped");
    eq(List.of(new SetKey(0, 127)), BlockEdits.transpose(ph, Selection.cells(0, 0, 0, 1), 7), "in range moves, out of range stays");
    List<TNote> ch = List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 62, 0, 1, 1));
    Pattern pc = pat(ch);
    eq(List.of(), BlockEdits.transpose(pc, Selection.cells(0, 0, 0, 0), 2), "no landing on an unselected note");
    eq(List.of(new SetKey(1, 64), new SetKey(0, 62)), BlockEdits.transpose(pc, Selection.cells(0, 0, 0, 1), 2), "chord up: top note first");
    eq(List.of(new SetKey(0, 58), new SetKey(1, 60)), BlockEdits.transpose(pc, Selection.all(pc), -2), "chord down: bottom note first");
    // 5. scale transpose never merges notes
    Scale cmaj = new Scale(0, Scale.Mode.MAJOR);
    List<TNote> sh = List.of(new TNote(0, 0, 124, 0, 1, 1), new TNote(1, 0, 127, 0, 1, 1));
    eq(List.of(), Edits.transposeInScale(pat(sh), Selection.all(pat(sh)), cmaj, 2), "scale transpose: no duplicate 127");
    List<TNote> sn = List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 61, 0, 1, 1));
    eq(List.of(new SetKey(1, 62)), Edits.transposeInScale(pat(sn), Selection.all(pat(sn)), cmaj, 1), "two notes snapping to one key: one moves");
    // 7. nested same-key notes export as on/off/on/off
    List<TNote> nest = Smf.read(Smf.write(List.of(new TNote(0, 0, 60, 0, 4, 1), new TNote(1, 0, 60, 1, 1, 1)), 120));
    eq(2, nest.size(), "nested notes");
    near(0, nest.get(0).start(), "outer start"); near(1, nest.get(0).duration(), "outer ended by the inner note-on");
    near(1, nest.get(1).start(), "inner start"); near(1, nest.get(1).duration(), "inner keeps its length");
    eq(2L, Smf.read(Smf.write(List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 1, 60, 0.5, 1, 1)), 120)).stream().filter(n -> n.duration() > 0.9).count(), "other channel untouched");
  }

  // ===== wave 2: recordEnd (W3), setChannel (W8), copy/paste of sub-row notes (T069)
  static void wave2() {
    // --- recordEnd: C4 recorded on row 2, written until the clip end
    List<TNote> rec = List.of(new TNote(0, 0, 60, 0.5, 3.5, 1));
    Pattern pr = pat(rec);
    eq(List.of(new SetEnd(0, 1.25)), Edits.recordEnd(pr, 2, 0, 1.3, true), "recordEnd quantised to the nearest row");
    eq(List.of(new SetEnd(0, 1.3)), Edits.recordEnd(pr, 2, 0, 1.3, false), "recordEnd raw");
    eq(List.of(new SetEnd(0, 0.75)), Edits.recordEnd(pr, 2, 0, 0.55, true), "quick tap: one row");
    eq(List.of(new SetEnd(0, 0.75)), Edits.recordEnd(pr, 2, 0, 0.55, false), "quick tap raw: one row");
    eq(List.of(), Edits.recordEnd(pr, 2, 0, 9, true), "end past the pattern: clip end, already there");
    List<TNote> shortRec = List.of(new TNote(0, 0, 60, 0.5, 0.25, 1));
    eq(List.of(new SetEnd(0, 4.0)), Edits.recordEnd(pat(shortRec), 2, 0, 9, true), "end past the pattern stops at the clip end");
    eq(List.of(new SetEnd(0, 4.0)), Edits.recordEnd(pat(shortRec), 2, 0, 0.1, true), "end before the start: looped while held, plays to the clip end");
    eq(List.of(new SetEnd(0, 4.0)), Edits.recordEnd(pat(shortRec), 2, 0, 0.5 - RB, true), "a row before the start: looped");
    eq(List.of(), Edits.recordEnd(pat(shortRec), 2, 0, 0.49, true), "a hair before the start is jitter: one row, already so");
    Pattern clipped = Pattern.build(shortRec, RB, ROWS, null, null, 2.6);
    eq(List.of(new SetEnd(0, 2.6)), Edits.recordEnd(clipped, 2, 0, 3.9, false), "short clip: its end, not the grid end");
    eq(List.of(), Edits.recordEnd(pr, 3, 0, 2, true), "no note starts in the cell");
    eq(List.of(), Edits.recordEnd(pr, 2, 0, Double.NaN, true), "no clock beat");
    eq(List.of(), Edits.recordEnd(pr, -1, 0, 2, true), "row out of range"); eq(List.of(), Edits.recordEnd(pr, 16, 0, 2, true), "row past the end");
    // a same-key note in another column stops the end, so Bitwig never cuts it
    ColumnHints hk = new ColumnHints(); hk.put(60, 2.0, 0, 1);
    List<TNote> sk = List.of(new TNote(0, 0, 60, 0.5, 0.25, 1), new TNote(1, 0, 60, 2.0, 0.25, 1));
    Pattern psk = Pattern.build(sk, RB, ROWS, hk);
    eq(1, psk.column(1), "same-key note in column 1");
    List<Change> rk = Edits.recordEnd(psk, 2, 0, 3.0, true);
    eq(List.of(new SetEnd(0, 2.0)), rk, "end stops at the same-key note"); apply(sk, rk);
    eq(List.of(new SetEnd(1, 3.6)), Edits.recordEnd(psk, 8, 1, 3.6, false), "an earlier note of the key does not stop it");
    // the next note in the column stops it too
    List<TNote> nc = List.of(new TNote(0, 0, 60, 0.5, 0.25, 1), new TNote(1, 0, 64, 1.5, 0.25, 1));
    eq(List.of(new SetEnd(0, 1.5)), Edits.recordEnd(pat(nc), 2, 0, 3.0, true), "next note in the column");
    eq(List.of(new SetEnd(0, 1.5)), Edits.recordEnd(pat(nc), 2, 0, 0.2, true), "looped: to the next note in the column");
    // a cell with a sub-row note: the first note never runs into it
    ColumnHints hs = new ColumnHints(); hs.put(60, 0.0, 0, 0); hs.put(60, 0.1, 0, 0);
    List<TNote> sub = List.of(new TNote(0, 0, 60, 0, 0.05, 1), new TNote(1, 0, 60, 0.1, 0.05, 1));
    Pattern psub = Pattern.build(sub, RB, ROWS, hs);
    eq(List.of(0, 1), ids(psub.notesAt(0, 0)), "retrigger cell");
    eq(List.of(new SetEnd(0, 0.1)), Edits.recordEnd(psub, 0, 0, 2, true), "stops at the cell's next note"); apply(sub, Edits.recordEnd(psub, 0, 0, 2, true));

    // --- setChannel: pan and chance survive
    TNoteX X = new TNoteX(0.5, 0, 0, 0.25, false);
    List<TNote> cn = List.of(new TNote(0, 0, 60, 0, 1, 0.5));
    Pattern pc = Pattern.build(cn, RB, ROWS, null, Map.of(0, X));
    List<Change> c3 = Edits.setChannel(pc, 0, 0, 3);
    eq(List.of(new Remove(0), new AddX(3, 60, 0, 1, 0.5, X)), c3, "setChannel keeps key, start, length, velocity, extras");
    List<TNote> moved = apply(cn, Map.of(0, X), c3);
    eq(3, moved.get(0).channel(), "channel set"); eq(X, XS.get(moved.get(0).id()), "extras on the re-added note");
    eq(List.of(new Remove(0), new Add(5, 60, 0, 1, 0.5)), Edits.setChannel(pat(cn), 0, 0, 5), "no extras: plain Add");
    eq(List.of(new Remove(0), new AddX(15, 60, 0, 1, 0.5, X)), Edits.setChannel(pc, 0, 0, 20), "above 15 clamps");
    eq(List.of(), Edits.setChannel(pc, 0, 0, -4), "below 0 clamps to 0: same channel, nothing to do");
    eq(List.of(), Edits.setChannel(pc, 0, 0, 0), "same channel");
    eq(List.of(), Edits.setChannel(pc, 1, 0, 3), "empty cell"); eq(List.of(), Edits.setChannel(pc, 99, 0, 3), "row out of range"); eq(List.of(), Edits.setChannel(pc, 0, -1, 3), "column out of range");
    // a note of that key on the target channel: cut where it sounds, the end stops at the next one
    List<TNote> later = List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 3, 60, 0.5, 1, 1));
    List<Change> cl = Edits.setChannel(pat(later), 0, 0, 3);
    eq(List.of(new Remove(0), new Add(3, 60, 0, 0.5, 1)), cl, "stops at the next same-key note of the new channel"); apply(later, cl);
    List<TNote> same = List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 3, 60, 0, 0.5, 1));
    List<Change> cs = Edits.setChannel(pat(same), 0, 0, 3);
    eq(List.of(new Remove(0), new Remove(1), new Add(3, 60, 0, 1, 1)), cs, "a same-key note starting there goes, as enterNote does"); apply(same, cs);
    List<TNote> before = List.of(new TNote(0, 3, 60, 0, 1, 1), new TNote(1, 0, 60, 0.5, 1, 1));
    List<Change> cb = Edits.setChannel(pat(before), 2, 1, 3);
    eq(List.of(new Remove(1), new SetEnd(0, 0.5), new Add(3, 60, 0.5, 1, 1)), cb, "a same-key note sounding there is cut"); apply(before, cb);
    List<Change> csub = Edits.setChannel(psub, 0, 0, 2);
    eq(List.of(new Remove(0), new Remove(1), new Add(2, 60, 0, 0.05, 1), new Add(2, 60, 0.1, 0.05, 1)), csub, "every note of a retrigger cell"); apply(sub, csub);
    // what the caller does to keep the column: one hint per re-added note (State.apply(Placed))
    ColumnHints hc = new ColumnHints(); hc.put(64, 0.5, 0, 1);
    List<TNote> hn = List.of(new TNote(0, 0, 64, 0.5, 0.25, 1));
    Pattern ph = Pattern.build(hn, RB, ROWS, hc);
    eq(1, ph.column(0), "hinted to column 1");
    List<Change> chh = Edits.setChannel(ph, 2, 1, 4);
    hc.track(ph, new Placed(chh, List.of(1)));
    eq(1, Pattern.build(apply(hn, chh), RB, ROWS, hc).column(1), "still column 1 after setChannel");
    hs.track(psub, new Placed(csub, List.of(0, 0)));
    eq(2, Pattern.build(apply(sub, csub), RB, ROWS, hs).notesAt(0, 0).size(), "retrigger cell stays one cell");

    // --- copy/paste keeps every note of a retrigger cell
    ColumnHints hb = new ColumnHints(); hb.put(60, 0.0, 0, 0); hb.put(60, 0.1, 0, 0);
    List<TNote> bn = List.of(new TNote(0, 0, 60, 0, 0.05, 1), new TNote(1, 0, 60, 0.1, 0.05, 0.5), new TNote(2, 0, 64, 0.5, 0.25, 1));
    Pattern pb = Pattern.build(bn, RB, ROWS, hb, Map.of(1, X));
    Block bk = BlockEdits.copy(pb, Selection.cells(0, 0, 2, 0));
    eq(3, bk.subs().size(), "subs parallel to cells");
    eq(1, bk.subs().get(0).size(), "the retrigger cell keeps its second note"); eq(List.of(), bk.subs().get(1), "empty cell: no subs"); eq(List.of(), bk.subs().get(2), "plain note: no subs");
    Block.Sub sb = bk.subs().get(0).get(0);
    eq(60, sb.key(), "sub key"); eq(0, sb.channel(), "sub channel"); near(0.4, sb.startInRows(), "sub start in rows"); near(0.2, sb.durationInRows(), "sub length in rows"); near(0.5, sb.velocity(), "sub velocity"); eq(X, sb.x(), "sub extras");
    Placed pp = BlockEdits.paste(pb, 4, 0, bk, BlockEdits.PasteMode.OVERWRITE);
    eq(List.of(0, 0, 0), pp.addColumns(), "one column entry per Add, all in the target column");
    hb.track(pb, pp);
    List<TNote> after = apply(bn, Map.of(1, X), pp.changes());
    Pattern pa = Pattern.build(after, RB, ROWS, hb, XS);
    List<TNote> cell = pa.notesAt(4, 0);
    eq(2, cell.size(), "pasted cell holds both notes"); near(1.0, cell.get(0).start(), "first"); near(1.1, cell.get(1).start(), "second"); near(0.05, cell.get(1).duration(), "second length");
    near(0.5, cell.get(1).velocity(), "second velocity"); eq(X, pa.extra(cell.get(1).id()), "second extras"); eq(64, key(pa, 6, 0), "the plain note too");
    List<TNote> mixed = apply(bn, Map.of(1, X), BlockEdits.paste(pb, 8, 0, bk, BlockEdits.PasteMode.MIX).changes());
    eq(6, mixed.size(), "MIX onto empty cells pastes all three cells' notes");
    // the clip end comes before the second note: only the first is pasted, nothing is cut for the skipped one
    Pattern tight = Pattern.build(List.of(), RB, 5, null, null, 1.08);
    List<Change> tc = BlockEdits.paste(tight, 4, 0, BlockEdits.copy(pb, Selection.cell(0, 0)), BlockEdits.PasteMode.OVERWRITE).changes();
    eq(1, tc.size(), "a sub past the clip end is left out"); near(1.0, ((Add) tc.get(0)).start(), "the first is pasted"); near(0.05, ((Add) tc.get(0)).duration(), "with its length");
    eq(List.of(0), BlockEdits.paste(tight, 4, 0, BlockEdits.copy(pb, Selection.cell(0, 0)), BlockEdits.PasteMode.OVERWRITE).addColumns(), "columns match the Adds");
    // a Block built without subs (the 6-argument form) pastes as before
    Block old = new Block(1, 1, List.of(new Cell(60, 127, 0, -1)), List.of(1.0), List.of(0), List.of(TNoteX.DEFAULT));
    eq(List.of(List.of()), old.subs(), "6-argument Block: no subs");
  }
  // ===== core v2 (core-contract-v2.md). notes/p = the base pattern of main(): col 0 = C4 r0, C5 r1 (delayed), G4 r2, OFF r4; col 1 = E4 r0, OFF r2.
  static void v2(List<TNote> notes, Pattern p) {
    final double V100 = 100 / 127.0;
    List<TNote> dNotes = List.of(new TNote(0, 0, 60, 0.125, 0.1, 1), new TNote(1, 0, 60, 0.4999, 0.1, 1), new TNote(2, 0, 60, 3.75, 0.25, 1));
    List<TNote> oNotes = List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 48, 0.5, 0.25, 1), new TNote(2, 0, 60, 0, 1, 1));
    List<TNote> lngNotes = List.of(new TNote(0, 0, 60, 0, 3, 1), new TNote(1, 0, 65, 3, 1, 1));
    Pattern lng = pat(lngNotes), zero = Pattern.build(List.of(), RB, 0);

    // --- 1. stable columns
    for (List<TNote> l : List.of(notes, dNotes, oNotes, lngNotes, List.<TNote>of())) {
      sameGrid(pat(l), Pattern.build(l, RB, ROWS, null), "null hints = v1");
      sameGrid(pat(l), Pattern.build(l, RB, ROWS, new ColumnHints(), null), "empty hints = v1");
    }
    ColumnHints h = new ColumnHints();
    Placed pl = Edits.enterNoteAt(p, 5, 2, 62, 0.5, 0);
    eq(Edits.enterNote(p, 5, 2, 62, 0.5, 0), pl.changes(), "enterNoteAt = enterNote"); eq(2, pl.column(), "placed column"); eq(List.of(2), pl.addColumns(), "addColumns");
    eq(2, Edits.enterNoteAt(p, 5, 99, 62, 0.5, 0).column(), "column clamped to the spare column");
    eq(new Placed(List.of(), List.of()), Edits.enterNoteAt(p, 16, 0, 62, 0.5, 0), "rejected"); eq(-1, Edits.enterNoteAt(p, 0, -1, 62, 0.5, 0).column(), "rejected column");
    eq(0, Edits.enterNoteAt(p, 3, 0, 62, 0.8, 3).column(), "column of a note that cuts another");
    h.track(p, pl);
    eq(2, h.get(62, 1.25, 0), "hint stored"); eq(-1, h.get(62, 1.25, 1), "channel is part of the identity"); eq(2, h.get(62, 1.25 + 4e-7, 0), "start rounded to 1e-6");
    List<TNote> st = apply(notes, pl.changes()); // new note has id 4
    eq(0, pat(st).column(4), "greedy would move the typed note to column 0");
    Pattern hp = Pattern.build(st, RB, ROWS, h);
    eq(2, hp.column(4), "typed note stays in its column"); eq(62, key(hp, 5, 2), "typed note cell"); eq(4, hp.columns(), "hinted column + spare");
    eq(Cell.EMPTY, hp.cell(5, 0), "column 0 left free"); eq(60, key(hp, 0, 0), "others unchanged");
    List<Change> ch = Edits.insertRow(hp, 1, -1);
    h.track(hp, ch, -1); st = apply(st, ch); hp = Pattern.build(st, RB, ROWS, h);
    eq(2, hp.column(4), "hint follows insertRow"); eq(62, key(hp, 6, 2), "moved cell");
    ch = BlockEdits.transpose(hp, Selection.cells(6, 2, 6, 2), 1);
    eq(List.of(new SetKey(4, 63)), ch, "transpose hinted");
    h.track(hp, ch, -1); st = apply(st, ch); hp = Pattern.build(st, RB, ROWS, h);
    eq(2, hp.column(4), "hint follows transpose"); eq(63, key(hp, 6, 2), "transposed cell"); eq(-1, h.get(62, 1.5, 0), "old identity dropped");
    ch = Edits.setDelay(hp, 6, 2, 0x40);
    h.track(hp, ch, -1); st = apply(st, ch); hp = Pattern.build(st, RB, ROWS, h);
    eq(2, hp.column(4), "hint follows setDelay"); eq(0x40, hp.cell(6, 2).delay(), "delayed cell");
    ch = Edits.deleteRow(hp, 0, -1);
    h.track(hp, ch, -1); st = apply(st, ch); hp = Pattern.build(st, RB, ROWS, h);
    eq(2, hp.column(4), "hint follows deleteRow"); eq(63, key(hp, 5, 2), "cell after deleteRow");
    ch = Edits.clear(hp, 5, 2);
    h.track(hp, ch, -1);
    eq(-1, h.get(63, 1.3125, 0), "Remove drops the hint");
    h.put(1, 1, 1, 1); h.prune(apply(st, ch)); eq(-1, h.get(1, 1, 1), "prune drops stale hints"); check(h.size() > 0, "prune keeps live hints");
    h.clear(); eq(0, h.size(), "clear");
    h.learn(p); eq(4, h.size(), "learn"); eq(1, h.get(64, 0, 0), "learned column"); eq(0, h.get(72, 0.26, 0), "learned column delayed note");
    sameGrid(p, Pattern.build(notes, RB, ROWS, h), "learned hints reproduce the layout");
    h.put(64, 0, 0, -1); eq(3, h.size(), "put col<0 removes"); h.remove(60, 0, 0); eq(2, h.size(), "remove");
    // fallbacks
    ColumnHints hb = new ColumnHints();
    hb.put(62, 0.25, 0, 0);
    eq(1, Pattern.build(List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 62, 0.25, 0.25, 1)), RB, ROWS, hb).column(1), "busy hinted column falls back to greedy");
    hb.clear(); hb.put(64, 0, 0, 0);
    Pattern hf = Pattern.build(List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 64, 0, 1, 1)), RB, ROWS, hb);
    eq(0, hf.column(1), "hinted note placed first on its row"); eq(1, hf.column(0), "unhinted note takes the next column");
    hb.clear(); hb.put(60, 0, 0, 100);
    eq(2, Pattern.build(List.of(new TNote(0, 0, 60, 0, 1, 1)), RB, ROWS, hb).columns(), "absurd hint ignored");
    hb.clear(); hb.put(60, 0, 0, 3);
    Pattern sparse = Pattern.build(List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 62, 0, 1, 1)), RB, ROWS, hb);
    eq(3, sparse.column(0), "sparse hint"); eq(0, sparse.column(1), "greedy fills the gap"); eq(5, sparse.columns(), "sparse columns"); eq(Cell.EMPTY, sparse.cell(0, 1), "gap empty");
    // two notes with the same key on adjacent rows: tracking must not depend on the order of the Moves
    hb.clear(); hb.put(60, 0, 0, 1); hb.put(60, 0.25, 0, 2);
    Pattern same = Pattern.build(List.of(new TNote(0, 0, 60, 0, 0.25, 1), new TNote(1, 0, 60, 0.25, 0.25, 1)), RB, ROWS, hb);
    eq(1, same.column(0), "same key a"); eq(2, same.column(1), "same key b");
    hb.track(same, Edits.insertRow(same, 0, -1), -1);
    eq(1, hb.get(60, 0.25, 0), "shifted a"); eq(2, hb.get(60, 0.5, 0), "shifted b"); eq(-1, hb.get(60, 0, 0), "old slot free");
    hb.track(same, List.of(new Add(0, 61, 2, 1, 1), new SetEnd(0, 1)), 3); eq(3, hb.get(61, 2, 0), "track Add with a column");
    hb.track(same, List.of(new Add(0, 65, 2, 1, 1)), -1); eq(-1, hb.get(65, 2, 0), "track Add without a column");
    eq(60, same.noteAt(0, 1).key(), "noteAt"); eq(null, same.noteAt(5, 5), "noteAt none");

    // --- 3. extra columns
    TNoteX X = new TNoteX(-1, 0.5, 0.25, 0.5, true);
    Map<Integer, TNoteX> xs = Map.of(0, X);
    Pattern px = Pattern.build(notes, RB, ROWS, null, xs);
    sameGrid(p, px, "extras do not change cells");
    eq(new CellX(0x00, 0xC0, 0x40, 0x80, 1), px.cellX(0, 1), "cellX"); eq(CellX.EMPTY, px.cellX(0, 0), "defaults show as empty"); eq(CellX.EMPTY, px.cellX(3, 0), "no note");
    eq(CellX.EMPTY, px.cellX(2, 1), "OFF has no extras"); eq(CellX.EMPTY, px.cellX(-1, 99), "cellX out of range");
    eq(X, px.extra(0), "extra"); eq(TNoteX.DEFAULT, px.extra(1), "extra default"); eq(TNoteX.DEFAULT, px.extra(99), "extra unknown"); eq(TNoteX.DEFAULT, p.extra(0), "v1 build has defaults");
    near(-1, TNoteX.bipolarFromHex(0), "bi 00"); near(-127 / 128.0, TNoteX.bipolarFromHex(1), "bi 01 is not 00"); near(0, TNoteX.bipolarFromHex(0x80), "bi 80"); near(1, TNoteX.bipolarFromHex(0xFF), "bi FF");
    near(-0.5, TNoteX.bipolarFromHex(0x40), "bi 40"); near(64 / 127.0, TNoteX.bipolarFromHex(0xC0), "bi C0"); near(1, TNoteX.bipolarFromHex(999), "bi clamp"); near(-1, TNoteX.bipolarFromHex(-5), "bi clamp low");
    eq(0xFF, TNoteX.hexFromBipolar(1), "hex bi 1"); eq(0x80, TNoteX.hexFromBipolar(0), "hex bi 0"); eq(0x00, TNoteX.hexFromBipolar(-1), "hex bi -1"); eq(0, TNoteX.hexFromBipolar(-9), "hex bi clamp");
    near(0, TNoteX.unitFromHex(0), "unit 00"); near(1, TNoteX.unitFromHex(0xFF), "unit FF"); near(1, TNoteX.unitFromHex(300), "unit clamp"); near(128 / 255.0, TNoteX.unitFromHex(0x80), "unit 80");
    eq(0xFF, TNoteX.hexFromUnit(1), "hex unit 1"); eq(0, TNoteX.hexFromUnit(0), "hex unit 0"); eq(0xFF, TNoteX.hexFromUnit(7), "hex unit clamp");
    for (int v = 0; v < 256; v++) { eq(v, TNoteX.hexFromUnit(TNoteX.unitFromHex(v)), "unit round trip"); eq(v, TNoteX.hexFromBipolar(TNoteX.bipolarFromHex(v)), "bipolar round trip " + v); }
    eq(List.of(new SetPan(1, 1.0)), Edits.setPan(p, 0, 0, 0xFF), "setPan"); eq(List.of(new SetPan(1, 0.0)), Edits.setPan(p, 0, 0, 0x80), "setPan center");
    eq(List.of(new SetTimbre(1, -1.0)), Edits.setTimbre(p, 0, 0, 0), "setTimbre"); eq(List.of(new SetPressure(1, 1.0)), Edits.setPressure(p, 0, 0, 0x1FF), "setPressure clamp");
    eq(List.of(new SetChance(1, 0.0)), Edits.setChance(p, 0, 0, 0), "setChance");
    eq(List.of(new SetMute(1, true)), Edits.setMute(p, 0, 0, 1), "setMute"); eq(List.of(new SetMute(1, false)), Edits.setMute(p, 0, 0, 0), "unmute");
    eq(List.of(), Edits.setPan(p, 3, 0, 1), "setPan empty"); eq(List.of(), Edits.setTimbre(p, 4, 0, 1), "setTimbre on OFF"); eq(List.of(), Edits.setPressure(p, 99, 0, 1), "setPressure out of range");
    eq(List.of(), Edits.setChance(p, 0, 2, 1), "setChance spare column"); eq(List.of(), Edits.setMute(p, -1, 0, 1), "setMute out of range");
    List<Change> xe = new ArrayList<>(Edits.setPan(p, 0, 0, 0xFF)); xe.addAll(Edits.setChance(p, 0, 0, 0x80)); xe.addAll(Edits.setMute(p, 0, 0, 1));
    Pattern pxe = Pattern.build(apply(notes, xe), RB, ROWS, null, XS);
    eq(new CellX(0xFF, -1, -1, 0x80, 1), pxe.cellX(0, 0), "extras after edits");

    // --- 2. selection
    eq(new Selection(1, 1, 6, 5, 3, 2), new Selection(5, 3, 2, 1, 1, 6), "corners normalized");
    Selection sn = new Selection(5, 3, 2, 1, 1, 6);
    eq(1, sn.r0(), "r0"); eq(5, sn.r1(), "r1"); eq(1, sn.c0(), "c0"); eq(6, sn.sub0(), "sub0 travels with its column"); eq(3, sn.c1(), "c1"); eq(2, sn.sub1(), "sub1");
    eq(5, sn.rows(), "sel rows"); eq(3, sn.cols(), "sel cols");
    Selection one = new Selection(0, 2, 5, 0, 2, 1);
    eq(1, one.sub0(), "same column: subs ordered"); eq(5, one.sub1(), "same column: subs ordered");
    eq(new Selection(0, 0, 0, 2, 0, 7), new Selection(-3, -1, -2, 2, 0, 99), "negatives and subs clamped");
    check(sn.has(1, 6) && sn.has(1, 7) && !sn.has(1, 5), "first column starts at sub0"); check(sn.has(2, 0) && sn.has(2, 7), "middle column is whole");
    check(sn.has(3, 0) && sn.has(3, 2) && !sn.has(3, 3), "last column ends at sub1"); check(!sn.has(0, 7) && !sn.has(4, 0), "outside columns");
    check(sn.contains(1, 2, 0) && sn.contains(5, 2, 0) && !sn.contains(0, 2, 0) && !sn.contains(6, 2, 0) && !sn.contains(2, 1, 0), "contains");
    eq(new Selection(2, 1, 0, 2, 1, 7), Selection.cell(2, 1), "cell"); eq(new Selection(1, 0, 0, 3, 2, 7), Selection.cells(3, 2, 1, 0), "cells reversed");
    eq(new Selection(0, 1, 0, 15, 1, 7), Selection.column(p, 1), "select column"); eq(new Selection(0, 0, 0, 15, 2, 7), Selection.all(p), "select all");
    eq(new Selection(0, 0, 0, 0, 1, 7), Selection.all(zero), "select all on a zero-row pattern");
    eq(new Selection(10, 1, 0, 15, 2, 7), Selection.cells(10, 1, 99, 9).clip(p), "clip"); eq(new Selection(0, 2, 0, 0, 2, 7), new Selection(0, 5, 3, 0, 6, 4).clip(p), "clip fully outside");
    eq(sn.clip(lng), new Selection(1, 1, 6, 5, 1, 7), "clip cut on the right ends with the last sub"); eq(Selection.cell(0, 0), Selection.cell(7, 0).clip(zero), "clip to zero rows");
    eq(new Selection(1, 0, 2, 3, 1, 1), Selection.span(new Cursor(3, 1, 1), new Cursor(1, 0, 2)), "span");
    Cursor cu = new Cursor(2, 1, 1), anchor = cu; // shift+down, shift+right x8: extend by keys
    cu = cu.move(p, 1, 0); eq(new Selection(2, 1, 1, 3, 1, 1), Selection.span(anchor, cu), "extend down");
    cu = cu.move(p, 0, 8); eq(new Cursor(3, 2, 1), cu, "8 subs = next column"); eq(new Selection(2, 1, 1, 3, 2, 1), Selection.span(anchor, cu), "extend right");
    cu = cu.move(p, -9, -99); eq(new Cursor(0, 0, 0), cu, "cursor clamps top left"); eq(new Selection(0, 0, 0, 2, 1, 1), Selection.span(anchor, cu), "extend back over the anchor");
    eq(new Cursor(1, 1, 0), new Cursor(0, 0, 7).move(p, 1, 1), "sub wraps into the next column"); eq(new Cursor(2, 0, 7), new Cursor(2, 1, 0).move(p, 0, -1), "sub wraps back");
    eq(new Cursor(15, 2, 7), new Cursor(15, 2, 7).move(p, 5, 5), "cursor clamps bottom right"); eq(new Cursor(0, 0, 0), new Cursor(0, 0, 0).move(zero, 1, 0), "cursor on zero rows");
    eq(new Cursor(2, 2, 3), new Cursor(2, 1, 3).moveColumn(p, 5), "moveColumn clamp"); eq(new Cursor(2, 0, 3), new Cursor(2, 1, 3).moveColumn(p, -5), "moveColumn clamp left");

    // --- 2. block edits
    eq(List.of(new Remove(1), new Remove(3), new Remove(2), new Remove(0)), BlockEdits.delete(p, Selection.all(p)), "delete all: OFFs of deleted notes need nothing");
    eq(List.of(), pat(apply(notes, BlockEdits.delete(p, Selection.all(p)))).notesInRows(0, 99), "delete all leaves nothing");
    eq(List.of(new SetEnd(0, 4.0)), BlockEdits.delete(p, Selection.cells(2, 1, 3, 1)), "delete OFF: note extended to the pattern end");
    eq(List.of(new Remove(2)), BlockEdits.delete(p, Selection.cells(2, 0, 4, 0)), "delete note + its OFF");
    eq(List.of(new SetEnd(0, 3.0)), BlockEdits.delete(pat(List.of(lngNotes.get(1), new TNote(0, 0, 60, 0, 1, 1))), Selection.cells(4, 0, 5, 0)), "delete OFF: note extended to the next note");
    eq(List.of(), BlockEdits.delete(p, Selection.cells(5, 0, 9, 2)), "delete empty block"); eq(List.of(), BlockEdits.delete(zero, Selection.all(zero)), "delete on zero rows");
    eq(List.of(new SetVelocity(3, V100), new Move(3, 0.25), new SetEnd(3, 0.36), new SetVelocity(2, V100)), BlockEdits.delete(p, new Selection(0, 0, 1, 2, 0, 2)), "delete vel+delay subs resets them, notes stay");
    eq(List.of(new SetPan(0, 0), new SetTimbre(0, 0), new SetPressure(0, 0), new SetChance(0, 1), new SetMute(0, false)), BlockEdits.delete(px, new Selection(0, 1, 3, 0, 1, 7)), "delete extra subs");
    eq(List.of(new SetPan(0, 0)), BlockEdits.delete(px, new Selection(0, 1, 3, 0, 1, 3)), "delete pan only"); eq(List.of(), BlockEdits.delete(p, new Selection(0, 1, 3, 0, 1, 7)), "extras already default");
    eq(List.of(new Remove(1), new Remove(0)), BlockEdits.delete(p, new Selection(0, 0, 0, 0, 1, 1)), "delete: last column covers subs 0..1, so its note goes");
    eq(List.of(new Remove(0)), BlockEdits.delete(p, new Selection(0, 0, 1, 0, 1, 1)), "delete: first column without the note sub keeps its note");
    eq(List.of(new SetKey(3, 84), new SetKey(2, 79), new SetKey(0, 76), new SetKey(1, 72)), BlockEdits.transpose(p, Selection.all(p), 12), "octave up, top note first");
    eq(List.of(new SetKey(0, 63)), BlockEdits.transpose(p, new Selection(0, 0, 1, 15, 1, 7), -1), "transpose skips columns without the note sub");
    eq(List.of(), BlockEdits.transpose(p, new Selection(0, 0, 1, 15, 0, 7), 1), "no note sub selected"); eq(List.of(), BlockEdits.transpose(p, Selection.cell(0, 0), -99), "transpose below 0 skipped");
    eq(List.of(new SetVelocity(3, V100 + (0.5 - V100) * 0.5)), BlockEdits.interpolateVelocity(p, Selection.all(p)), "interpolate: ends kept, middle linear by row");
    eq(List.of(), BlockEdits.interpolateVelocity(p, Selection.cells(0, 0, 1, 2)), "interpolate needs 3 notes");
    List<TNote> ramp = List.of(new TNote(0, 0, 60, 0, 0.25, 0), new TNote(1, 0, 60, 0.25, 0.25, 0.9), new TNote(2, 0, 60, 0.75, 0.25, 0.9), new TNote(3, 0, 60, 1, 0.25, 1));
    eq(List.of(new SetVelocity(1, 0.25), new SetVelocity(2, 0.75)), BlockEdits.interpolateVelocity(pat(ramp), Selection.all(pat(ramp))), "interpolate uses row distance");
    // copy / cut / paste
    Block bk = BlockEdits.copy(px, Selection.cells(1, 1, 0, 0));
    eq(2, bk.rows(), "block rows"); eq(2, bk.cols(), "block cols"); eq(List.of(p.cell(0, 0), p.cell(0, 1), p.cell(1, 0), Cell.EMPTY), bk.cells(), "block cells");
    near(1, bk.durationsInRows().get(0), "block dur"); near(2, bk.durationsInRows().get(1), "block dur"); near(0.4, bk.durationsInRows().get(2), "block dur"); near(0, bk.durationsInRows().get(3), "block dur");
    eq(List.of(TNoteX.DEFAULT, X, TNoteX.DEFAULT, TNoteX.DEFAULT), bk.extras(), "block extras"); eq(List.of(0, 0, 0, 0), bk.channels(), "block channels");
    eq(BlockEdits.copy(p, Selection.cells(0, 0, 1, 1)), BlockEdits.copy(p, new Selection(0, 0, 5, 1, 1, 2)), "copy ignores subs");
    Block pb = BlockEdits.copy(p, Selection.cells(0, 0, 1, 1));
    Placed ow = BlockEdits.paste(p, 1, 0, pb, BlockEdits.PasteMode.OVERWRITE);
    eq(List.of(0, 0, 1), ow.addColumns(), "paste columns: one per Add, in order");
    eq(new Placed(List.of(), List.of()), BlockEdits.paste(p, 0, 0, pb, BlockEdits.PasteMode.MIX), "mix onto occupied cells does nothing");
    Placed mx = BlockEdits.paste(p, 1, 0, pb, BlockEdits.PasteMode.MIX);
    eq(List.of(new SetEnd(0, 0.25), new Add(0, 64, 0.25, 0.5, 1.0)), mx.changes(), "mix: only the empty cell is filled, sounding note cut"); eq(List.of(1), mx.addColumns(), "mix columns");
    ColumnHints hm = new ColumnHints(); hm.learn(p); hm.track(p, mx); // without hints greedy would swap C5 and the pasted E4
    Pattern pm = Pattern.build(apply(notes, mx.changes()), RB, ROWS, hm);
    eq(72, key(pm, 1, 0), "mix keeps existing"); eq(67, key(pm, 2, 0), "mix keeps existing"); eq(64, key(pm, 1, 1), "mix pasted");
    Block two = BlockEdits.copy(p, Selection.cells(0, 1, 1, 1)); // E4 (2 rows long) + empty row
    eq(List.of(new SetEnd(0, 2.75), new Add(0, 64, 2.75, 0.25, 1.0)), BlockEdits.paste(lng, 11, 0, two, BlockEdits.PasteMode.MIX).changes(), "mix: trimmed at the next existing note");
    eq(List.of(new Remove(1), new SetEnd(0, 2.75), new Add(0, 64, 2.75, 0.5, 1.0)), BlockEdits.paste(lng, 11, 0, two, BlockEdits.PasteMode.OVERWRITE).changes(), "overwrite: area cleared first");
    eq(List.of(new SetEnd(0, 1.5)), BlockEdits.paste(lng, 6, 0, BlockEdits.copy(p, Selection.cell(4, 0)), BlockEdits.PasteMode.MIX).changes(), "mix: OFF cuts");
    eq(List.of(new SetEnd(1, 3.75), new Add(0, 64, 3.75, 0.25, 1.0)), BlockEdits.paste(lng, 15, 0, two, BlockEdits.PasteMode.OVERWRITE).changes(), "paste clipped at the pattern end");
    eq(new Placed(List.of(), List.of()), BlockEdits.paste(p, 16, 0, pb, BlockEdits.PasteMode.MIX), "paste out of range"); eq(List.of(), BlockEdits.paste(p, 0, -1, pb, BlockEdits.PasteMode.OVERWRITE).changes(), "paste negative col");
    // cut + paste keeps channel and extras, and the column through hints
    List<TNote> cn = List.of(new TNote(0, 5, 60, 0, 0.5, 1));
    TNoteX cx = new TNoteX(0.5, 0, 0, 1, false);
    Pattern pc = Pattern.build(cn, RB, ROWS, null, Map.of(0, cx));
    BlockEdits.Cut cut = BlockEdits.cut(pc, new Selection(0, 0, 3, 0, 0, 3));
    eq(List.of(new Remove(0)), cut.changes(), "cut removes whole cells"); eq(BlockEdits.copy(pc, Selection.cell(0, 0)), cut.block(), "cut block = copy");
    List<TNote> c2 = apply(cn, Map.of(0, cx), cut.changes());
    Pattern pc2 = pat(c2);
    Placed pp = BlockEdits.paste(pc2, 4, 1, cut.block(), BlockEdits.PasteMode.OVERWRITE);
    eq(List.of(new AddX(5, 60, 1.0, 0.5, 1.0, cx)), pp.changes(), "paste keeps channel + extras"); eq(1, pp.column(), "paste column");
    ColumnHints hc = new ColumnHints(); hc.track(pc2, pp);
    c2 = apply(c2, XS, pp.changes());
    Pattern pc3 = Pattern.build(c2, RB, ROWS, hc, XS);
    eq(60, key(pc3, 4, 1), "pasted where it was pasted"); eq(5, pc3.noteAt(4, 1).channel(), "pasted channel"); eq(0xC0, pc3.cellX(4, 1).pan(), "pasted pan"); eq(Cell.EMPTY, pc3.cell(0, 0), "cut source gone");

    // --- 4. FX commands
    eq(new FxCommand('Q', 0x40), fx("0Q40"), "parse"); eq(fx("0Q40"), fx("0q40"), "parse lower case"); eq(fx("0Q40"), fx(" Q40 "), "parse short: Renoise's leading 0 is optional");
    for (String bad : new String[] {null, "", "....", "0000", "0Z10", "0QG1", "0Q4", "00Q40", "1Q40", "Q"}) eq(null, fx(bad), "parse rejects " + bad);
    eq("0Q40", fx("q40").toString(), "toString"); eq("0R0F", new FxCommand('R', 15).toString(), "toString pads"); eq(fx("0AFF"), fx(fx("0AFF").toString()), "toString round trip");
    eq(3, fx("0R34").x(), "x"); eq(4, fx("0R34").y(), "y");
    eq("ACMPQRY", FxCommand.LETTERS, "letters");
    for (char fl : FxCommand.LETTERS.toCharArray()) { check(!FxCommand.usage(fl).isEmpty(), "usage of " + ch); eq(null, FxCommand.renoise(fl), fl + " is ours"); }
    for (char fl : "UDGIOSBEZVTNLWJX".toCharArray()) { check(FxCommand.renoise(fl) != null, "Renoise's " + fl + " is named"); eq(null, fx("0" + fl + "10"), fl + " cannot be written"); }
    eq("pitch slide down", FxCommand.renoise('D'), "Renoise D"); eq("vibrato", FxCommand.renoise('V'), "Renoise V"); eq(null, FxCommand.renoise('F'), "F is no command"); eq(null, FxCommand.renoise('0'), "0 is no command");
    eq(12, Fx.TICKS_PER_ROW, "ticks per row");
    eq(Edits.setDelay(p, 0, 1, 0x80), Fx.apply(p, 0, 1, fx("0Q06"), 12).changes(), "0Q06 = 6 ticks = delay column 80"); eq(Edits.setDelay(p, 0, 1, 0x80), Fx.apply(p, 0, 1, fx("0Q03"), 6).changes(), "6 ticks per row"); eq(List.of(), Fx.apply(p, 0, 1, fx("0Q0C"), 12).changes(), "a delay of a whole row is not a delay");
    eq(List.of(new SetVelocity(1, 64 / 127.0), new SetVelocity(0, 64 / 127.0)), Fx.apply(p, 0, -1, fx("0M80"), 12).changes(), "0Mxx on all columns: volume 80 = velocity 40");
    eq(List.of(new SetVelocity(0, 1.0)), Fx.apply(p, 0, 1, fx("0MFF"), 12).changes(), "0MFF = full"); eq(List.of(new SetVelocity(0, 0.0)), Fx.apply(p, 0, 1, fx("0M01"), 12).changes(), "0M01 rounds down");
    eq(List.of(new SetChance(0, TNoteX.unitFromHex(0x80))), Fx.apply(p, 0, 1, fx("0Y80"), 12).changes(), "0Yxx = the chance column"); eq(List.of(), Fx.apply(p, 0, 1, fx("0Y00"), 12).changes(), "0Y00"); eq(List.of(new SetPan(1, 1.0)), Fx.apply(p, 0, 0, fx("0PFF"), 12).changes(), "0Pxx");
    eq(List.of(), Fx.apply(p, 3, -1, fx("0M80"), 12).changes(), "fx on an empty row"); eq(List.of(), Fx.apply(p, 4, -1, fx("0C01"), 12).changes(), "fx on an OFF row"); eq(List.of(), Fx.apply(p, 16, -1, fx("0M80"), 12).changes(), "fx row out of range");
    eq(List.of(), Fx.apply(p, -1, -1, fx("0M80"), 12).changes(), "fx negative row"); eq(List.of(), Fx.apply(p, 0, -1, null, 12).changes(), "fx null command"); eq(List.of(), Fx.apply(p, 0, 2, fx("0M80"), 12).changes(), "fx spare column");
    List<Change> fc = Fx.apply(p, 0, 1, fx("0C06"), 12).changes();
    eq(1, fc.size(), "0Cxx one change"); eq(0, ((SetEnd) fc.get(0)).noteId(), "0Cxx note"); near(0.125, ((SetEnd) fc.get(0)).end(), "0C06 = half a row");
    near(0.25 / 12, ((SetEnd) Fx.apply(p, 0, 1, fx("0C01"), 12).changes().get(0)).end(), "0C01 = 1 tick"); eq(List.of(), Fx.apply(p, 0, 1, fx("0C00"), 12).changes(), "0C00 would be a zero-length note"); near(0.125, ((SetEnd) Fx.apply(p, 0, 1, fx("0C03"), 6).changes().get(0)).end(), "6 ticks per row");
    near(0.125, ((SetEnd) Fx.apply(p, 0, 1, fx("0C06"), 0).changes().get(0)).end(), "ticksPerRow < 1 = 12"); near(0.26 + 0.25 / 12, ((SetEnd) Fx.apply(p, 1, 0, fx("0C01"), 12).changes().get(0)).end(), "cut counts from the delayed start");
    eq(List.of(), Fx.apply(p, 0, 0, fx("0C0F"), 12).changes(), "cut never extends"); eq(List.of(), Fx.apply(p, 0, 1, fx("0C46"), 12).changes(), "Cxy with a volume x is not written"); eq(List.of(), Fx.apply(p, 0, 0, fx("0C0C"), 12).changes(), "cut at the current end: no change");
    // retrigger
    List<Change> rt = Fx.apply(p, 0, 1, fx("0R34"), 12).changes();
    eq(3, rt.size(), "0R34: SetEnd + 2 notes");
    List<TNote> r64 = apply(notes, rt).stream().filter(n -> n.key() == 64).sorted(Comparator.comparingDouble(TNote::start)).toList();
    eq(3, r64.size(), "3 notes in total"); near(0, r64.get(0).start(), "rt 0"); near(1 / 12.0, r64.get(0).end(), "rt 0 end"); near(1 / 12.0, r64.get(1).start(), "rt 1"); near(2 / 12.0, r64.get(1).end(), "rt 1 end");
    near(2 / 12.0, r64.get(2).start(), "rt 2"); near(0.5, r64.get(2).end(), "last retrigger keeps the original end"); near(1.0, r64.get(2).velocity(), "rt velocity");
    eq(2, Fx.apply(p, 0, 1, fx("0RF6"), 12).changes().size(), "retrigger stops at the row end"); eq(rt, Fx.apply(p, 0, 1, fx("0R04"), 12).changes(), "x is ignored"); eq(rt, Fx.apply(p, 0, 1, fx("0RF4"), 12).changes(), "x is ignored, also F"); eq(List.of(), Fx.apply(p, 0, 1, fx("0R40"), 12).changes(), "y=0");
    eq(List.of(), Fx.apply(p, 0, 1, fx("0R2C"), 12).changes(), "first retrigger would be on the next row");
    List<Change> rs = Fx.apply(p, 1, 0, fx("0R43"), 12).changes(); // C5 0.26..0.36, step 0.0625
    eq(2, rs.size(), "retrigger stops at the note end"); near(0.3225, ((SetEnd) rs.get(0)).end(), "rt short"); near(0.3225, ((Add) rs.get(1)).start(), "rt short copy"); near(0.0375, ((Add) rs.get(1)).duration(), "rt short len");
    eq(72, ((Add) rs.get(1)).key(), "rt key");
    check(Fx.apply(px, 0, 1, fx("0R26"), 12).changes().get(1) instanceof AddX ax && ax.x().equals(X) && ax.channel() == 0, "generated notes copy extras");
    // arpeggio
    List<Change> ar = Fx.apply(p, 0, 1, fx("0A37"), 12).changes();
    eq(4, ar.size(), "0A37: SetEnd + 2 steps + rest"); near(0.25 / 3, ((SetEnd) ar.get(0)).end(), "arp step 1");
    Add a1 = (Add) ar.get(1), a2 = (Add) ar.get(2), a3 = (Add) ar.get(3);
    eq(67, a1.key(), "arp +x"); near(0.25 / 3, a1.start(), "arp 2 start"); near(0.25 / 3, a1.duration(), "arp 2 len");
    eq(71, a2.key(), "arp +y"); near(0.5 / 3, a2.start(), "arp 3 start"); near(0.25 / 3, a2.duration(), "arp 3 len");
    eq(new Add(0, 64, 0.25, 0.25, 1.0), a3, "rest of the note continues at the original key");
    eq(3, Fx.apply(p, 0, 0, fx("0A0C"), 12).changes().size(), "note inside its row: no rest"); eq(List.of(), Fx.apply(p, 0, 1, fx("0A00"), 12).changes(), "0A00");
    eq(1, Fx.apply(pat(List.of(new TNote(0, 0, 125, 0, 0.25, 1))), 0, 0, fx("0A37"), 12).changes().size(), "arp steps above 127 are silent");
    eq(2, Fx.apply(pat(List.of(new TNote(0, 0, 125, 0, 0.25, 1))), 0, 0, fx("0A29"), 12).changes().size(), "arp: one step fits");
    pat(apply(notes, ar)); pat(apply(notes, rt)); // still buildable

    // --- 5/6/7. audition
    check(Arrays.equals(new boolean[] {false, true, false}, Audition.muteMask(3, Set.of(1), null)), "mute"); check(Arrays.equals(new boolean[] {false, true, true}, Audition.muteMask(3, Set.of(1), Set.of(0))), "solo wins");
    check(Arrays.equals(new boolean[] {true, false, true}, Audition.muteMask(3, Set.of(1), Set.of(1))), "solo of a muted column"); check(Arrays.equals(new boolean[2], Audition.muteMask(2, null, null)), "no sets");
    check(Arrays.equals(new boolean[] {false, true}, Audition.muteMask(2, Set.of(1, 7), Set.of())), "empty solo = none"); eq(0, Audition.muteMask(-1, null, null).length, "negative columns");
    eq(List.of(1, 0), ids(Audition.plan(p, 0, 1, -1, null)), "null mask"); eq(List.of(0), ids(Audition.plan(p, 0, 1, -1, new boolean[] {true})), "muted column; columns past the mask sound");
    eq(List.of(1), ids(Audition.plan(p, 0, 1, -1, Audition.muteMask(p.columns(), null, Set.of(0)))), "solo column"); eq(List.of(), ids(Audition.plan(p, 0, 2, 0, new boolean[] {true, false})), "muted + column filter");
    eq(List.of(1), ids(Audition.plan(px, 0, 1, -1, null)), "muted note skipped"); eq(List.of(1, 0), ids(Audition.plan(px, 0, 1, -1)), "v1 plan unchanged");
    TNote g4 = notes.get(2);
    near(0.5, Audition.length(p, g4, Audition.Length.NOTE, 9), "len NOTE"); near(0.25, Audition.length(p, g4, Audition.Length.ONE_ROW, 9), "len ONE_ROW");
    near(0.75, Audition.length(p, g4, Audition.Length.FIXED_ROWS, 3), "len FIXED"); near(0.25, Audition.length(p, g4, Audition.Length.FIXED_ROWS, 0), "len FIXED min 1 row");
    near(0.5, Audition.length(p, g4, Audition.Length.UNTIL_NEXT, 0), "until OFF"); near(0.26, Audition.length(p, notes.get(1), Audition.Length.UNTIL_NEXT, 0), "until next (delayed) note");
    near(1.0, Audition.length(lng, lngNotes.get(1), Audition.Length.UNTIL_NEXT, 0), "until pattern end"); near(3.0, Audition.length(lng, lngNotes.get(0), Audition.Length.UNTIL_NEXT, 0), "until next note");
    near(0.25 / 256, Audition.length(p, new TNote(9, 0, 60, 0, 0, 1), Audition.Length.NOTE, 0), "never zero"); near(0.3, Audition.length(p, new TNote(9, 0, 60, 0, 0.3, 1), Audition.Length.UNTIL_NEXT, 0), "note not in the pattern");
    List<Audition.RowPlan> plan = Audition.planToEnd(p, 1, null, Audition.Length.ONE_ROW, 0);
    eq(15, plan.size(), "plan to end rows"); eq(1, plan.get(0).row(), "first row"); near(0, plan.get(0).offsetBeats(), "first offset"); eq(15, plan.get(14).row(), "last row"); near(3.5, plan.get(14).offsetBeats(), "last offset");
    eq(1, plan.get(0).voices().size(), "row 1 voices");
    Audition.Voice v0 = plan.get(0).voices().get(0);
    eq(3, v0.note().id(), "voice note"); eq(0, v0.col(), "voice col"); near(0.01, v0.delayBeats(), "voice delay"); near(0.25, v0.lengthBeats(), "voice length");
    eq(List.of(2), plan.get(1).voices().stream().map(v -> v.note().id()).toList(), "row 2"); near(0.25, plan.get(1).offsetBeats(), "row 2 offset"); eq(List.of(), plan.get(2).voices(), "empty row");
    near(0.5, Audition.planToEnd(p, 0, null, Audition.Length.NOTE, 0).get(0).voices().get(1).lengthBeats(), "plan NOTE length");
    eq(1, Audition.planToEnd(p, 0, new boolean[] {true}, Audition.Length.UNTIL_NEXT, 0).get(0).voices().size(), "plan honours mutes");
    eq(16, Audition.planToEnd(p, -5, null, Audition.Length.ONE_ROW, 0).size(), "plan from before start"); eq(List.of(), Audition.planToEnd(p, 16, null, Audition.Length.ONE_ROW, 0), "plan past end"); eq(List.of(), Audition.planToEnd(zero, 0, null, Audition.Length.NOTE, 0), "plan zero rows");
    near(1.5, Audition.noteOffBeats(1, 2, 1.5, Audition.Release.CHOKE), "choke"); near(3, Audition.noteOffBeats(1, 2, 1.5, Audition.Release.RING), "ring"); near(3, Audition.noteOffBeats(1, 2, 9, Audition.Release.CHOKE), "choke after natural end");
    eq(1, Audition.advanceToNextNote(p, 0, 0), "next note"); eq(4, Audition.advanceToNextNote(p, 2, 0), "next is OFF"); eq(5, Audition.advanceToNextNote(p, 4, 0), "falls back to step");
    eq(0, Audition.advanceToNextNote(p, 15, 0), "fallback wraps"); eq(15, Audition.advanceToNextNote(p, 15, 0, 1, false), "fallback clamps"); eq(10, Audition.advanceToNextNote(p, 6, 0, 4, true), "fallback uses step");
    eq(2, Audition.advanceToNextNote(p, 0, 1, 4, true), "note wins over step"); eq(1, Audition.advanceToNextNote(p, 0, 99), "unknown column falls back"); eq(0, Audition.advanceToNextNote(zero, 0, 0), "zero rows");
    FreeClock fc120 = new FreeClock(120, 4);
    eq(500_000_000L, fc120.beatNanos(1), "beatNanos"); eq(fc120.rowNanos(), fc120.beatNanos(0.25), "row = quarter beat"); eq(0L, fc120.beatNanos(0), "beatNanos 0");

    // --- 9. harmony
    Scale cmaj = new Scale(0, Scale.Mode.MAJOR), amin = new Scale(9, Scale.Mode.MINOR);
    eq(7, cmaj.size(), "scale size"); eq(5, new Scale(0, Scale.Mode.MAJOR_PENTATONIC).size(), "pentatonic size");
    check(cmaj.contains(60) && !cmaj.contains(61) && cmaj.contains(0) && cmaj.contains(127), "contains"); eq(2, cmaj.degree(64), "degree"); eq(-1, cmaj.degree(61), "degree off scale"); eq(0, amin.degree(69), "degree of root");
    eq(2, new Scale(14, Scale.Mode.MINOR).root(), "root mod 12"); eq(11, new Scale(-1, Scale.Mode.MAJOR).root(), "negative root");
    check(new Scale(2, Scale.Mode.MINOR).contains(65) && !new Scale(2, Scale.Mode.MINOR).contains(66), "D minor");
    int[][] modes = {{0, 2, 4, 5, 7, 9, 11}, {0, 2, 3, 5, 7, 8, 10}, {0, 2, 3, 5, 7, 9, 10}, {0, 1, 3, 5, 7, 8, 10}, {0, 2, 4, 6, 7, 9, 11}, {0, 2, 4, 5, 7, 9, 10}, {0, 1, 3, 5, 6, 8, 10}, {0, 2, 3, 5, 7, 8, 11}, {0, 2, 4, 7, 9}, {0, 3, 5, 7, 10}};
    eq(10, Scale.Mode.values().length, "modes");
    for (Scale.Mode m : Scale.Mode.values()) check(Arrays.equals(modes[m.ordinal()], m.intervals()), "intervals " + m);
    Scale.Mode.MAJOR.intervals()[0] = 5; eq(0, Scale.Mode.MAJOR.intervals()[0], "intervals is a copy");
    eq(0, cmaj.keyOfStep(0), "step 0"); eq(60, cmaj.keyOfStep(35), "step 35"); eq(-1, cmaj.keyOfStep(-1), "negative step"); eq(35, cmaj.stepOf(60), "stepOf"); eq(35, cmaj.stepOf(61), "stepOf off scale = below");
    for (int k = 0; k < 128; k++) for (Scale.Mode m : Scale.Mode.values()) { Scale sc = new Scale(k, m); if (sc.contains(k + 3)) eq(k + 3, sc.keyOfStep(sc.stepOf(k + 3)), "step round trip"); }
    eq(62, cmaj.transpose(60, 1), "up"); eq(59, cmaj.transpose(60, -1), "down"); eq(72, cmaj.transpose(60, 7), "octave"); eq(67, cmaj.transpose(64, 2), "third"); eq(60, cmaj.transpose(60, 0), "0 steps");
    eq(62, cmaj.transpose(61, 1), "off scale up snaps"); eq(60, cmaj.transpose(61, -1), "off scale down snaps"); eq(64, cmaj.transpose(61, 2), "off scale up 2"); eq(61, cmaj.transpose(61, 0), "off scale 0 stays");
    eq(127, cmaj.transpose(127, 1), "above range: unchanged"); eq(0, cmaj.transpose(0, -1), "below range: unchanged"); eq(63, new Scale(0, Scale.Mode.MINOR_PENTATONIC).transpose(60, 1), "pentatonic step");
    check(Arrays.equals(new int[] {60, 64, 67}, cmaj.chord(0, 3, false)), "I"); check(Arrays.equals(new int[] {67, 71, 74, 77}, cmaj.chord(4, 3, true)), "V7"); check(Arrays.equals(new int[] {62, 65, 69}, cmaj.chord(1, 3, false)), "ii");
    check(Arrays.equals(new int[] {59, 62, 65}, cmaj.chord(-1, 3, false)), "negative degree"); check(Arrays.equals(new int[] {72, 76, 79}, cmaj.chord(7, 3, false)), "degree >= size");
    check(Arrays.equals(new int[] {69, 72, 76}, amin.chord(0, 3, false)), "A minor"); check(Arrays.equals(new int[] {69, 72, 76, 80}, new Scale(9, Scale.Mode.HARMONIC_MINOR).chord(0, 3, true)), "harmonic minor 7th");
    check(Arrays.equals(new int[] {69, 74, 79}, new Scale(9, Scale.Mode.MINOR_PENTATONIC).chord(0, 3, false)), "pentatonic chord"); check(Arrays.equals(new int[] {120, 124, 127}, cmaj.chord(0, 8, true)), "keys above 127 dropped");
    eq(0, cmaj.chord(0, -5, false).length, "keys below 0 dropped");
    eq(List.of(new SetKey(3, 74), new SetKey(2, 69), new SetKey(0, 65), new SetKey(1, 62)), Edits.transposeInScale(p, Selection.all(p), cmaj, 1), "transposeInScale");
    eq(List.of(new SetKey(0, 62)), Edits.transposeInScale(p, Selection.cell(0, 1), cmaj, -1), "transposeInScale down"); eq(List.of(), Edits.transposeInScale(p, new Selection(0, 0, 1, 15, 0, 7), cmaj, 1), "transposeInScale needs the note sub");
    eq(List.of(), Edits.transposeInScale(p, Selection.all(p), cmaj, 0), "transposeInScale 0"); eq(List.of(), Edits.transposeInScale(pat(List.of(new TNote(0, 0, 127, 0, 1, 1))), Selection.cell(0, 0), cmaj, 1), "transposeInScale at the limit");

    // --- 10. MIDI file
    byte[] smf = Smf.write(notes, 120);
    check(new String(smf, 0, 4).equals("MThd") && new String(smf, 14, 4).equals("MTrk"), "chunks"); eq(0, (int) smf[9], "format 0"); eq(1, (int) smf[11], "one track");
    eq(960, Smf.PPQ, "PPQ"); eq(960, (smf[12] & 0xFF) << 8 | smf[13] & 0xFF, "division"); eq(smf.length - 22, (smf[20] & 0xFF) << 8 | smf[21] & 0xFF, "track length");
    check(Arrays.equals(bytes(0, 0xFF, 0x58, 4, 4, 2, 24, 8), Arrays.copyOfRange(smf, 22, 30)), "4/4"); check(Arrays.equals(bytes(0, 0xFF, 0x51, 3, 0x07, 0xA1, 0x20), Arrays.copyOfRange(smf, 30, 37)), "tempo 500000"); check(Arrays.equals(bytes(0xFF, 0x2F, 0), Arrays.copyOfRange(smf, smf.length - 3, smf.length)), "end of track");
    List<TNote> back = Smf.read(smf);
    eq(List.of(60, 64, 72, 67), back.stream().map(TNote::key).toList(), "read order: start, key"); eq(List.of(0, 1, 2, 3), ids(back), "read ids");
    int[] src = {1, 0, 3, 2};
    for (int i = 0; i < 4; i++) {
      TNote n = notes.get(src[i]), b = back.get(i);
      check(Math.abs(n.start() - b.start()) < 1e-3 && Math.abs(n.duration() - b.duration()) < 2e-3, "timing round trip " + i);
      eq((int) Math.round(n.velocity() * 127), (int) Math.round(b.velocity() * 127), "velocity round trip " + i); eq(n.channel(), b.channel(), "channel round trip");
    }
    eq(3, Smf.read(Smf.write(px, 120)).size(), "pattern export skips muted notes"); eq(4, Smf.read(Smf.write(p, 120)).size(), "pattern export");
    byte[] pe = Smf.write(lng, 120); // last event before end of track: note off at 4 beats = pattern length, so delta 0
    eq(0, (int) pe[pe.length - 4], "end of track at the pattern length"); eq(List.of(), Smf.read(Smf.write(zero, 120)), "empty pattern"); eq(List.of(), Smf.read(Smf.write(List.of(), 0)), "no notes, bad bpm");
    byte[] gap = Smf.write(pat(List.of(new TNote(0, 0, 60, 0, 0.25, 1))), 120);
    check(Arrays.equals(bytes(0x9C, 0x10, 0xFF, 0x2F, 0), Arrays.copyOfRange(gap, gap.length - 5, gap.length)), "end of track delta = 3.75 beats = 3600 ticks");
    List<TNote> far = Smf.read(Smf.write(List.of(new TNote(0, 15, 127, 1, 20, 0.001), new TNote(1, 3, 0, 300.5, 1.0 / 960, 1)), 97.3));
    near(1, far.get(0).start(), "long delta"); near(20, far.get(0).duration(), "long note"); eq(15, far.get(0).channel(), "channel 15"); near(1 / 127.0, far.get(0).velocity(), "velocity never 0 on export");
    near(300.5, far.get(1).start(), "3-byte delta"); near(1.0 / 960, far.get(1).duration(), "one tick"); eq(0, far.get(1).key(), "key 0");
    eq(List.of(60, 60), Smf.read(Smf.write(List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 60, 1, 1, 1)), 120)).stream().map(TNote::key).toList(), "back-to-back same key: off before on");
    near(1, Smf.read(Smf.write(List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 60, 1, 1, 1)), 120)).get(0).duration(), "back-to-back duration");
    // hand-built: format 1, 480 PPQ, 2 tracks, running status, note-on velocity 0 as off, unknown chunk, sysex, hanging note
    byte[] hand = bytes('M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 1, 0, 2, 0x01, 0xE0,
        'M', 'T', 'r', 'k', 0, 0, 0, 19, 0, 0xFF, 0x51, 3, 7, 0xA1, 0x20, 0, 0x90, 0x3C, 0x64, 0x83, 0x60, 0x3C, 0, 0, 0xFF, 0x2F, 0,
        'X', 'X', 'X', 'X', 0, 0, 0, 2, 9, 9,
        'M', 'T', 'r', 'k', 0, 0, 0, 31, 0, 0xF0, 2, 0x7E, 0xF7, 0, 0xB1, 7, 100, 0, 0xC1, 5, 0x81, 0x70, 0x91, 0x40, 0x7F, 0x81, 0x70, 0x81, 0x40, 0, 0, 0x91, 0x43, 0x50, 0x83, 0x60, 0xFF, 0x2F, 0);
    List<TNote> hn = Smf.read(hand);
    eq(List.of(new TNote(0, 0, 60, 0, 1, 100 / 127.0)), hn, "first track with notes only; running status + velocity 0 off");
    eq(2, Smf.readFile(hand).tracksWithNotes(), "tracks with notes"); eq(1, Smf.readFile(hand).skippedTracks(), "skipped tracks, for the status line");
    byte[] tempoFirst = hand.clone(); tempoFirst[30] = (byte) 0xB0; // track 1 now holds controllers only, as a format 1 tempo track does
    eq(List.of(new TNote(0, 1, 64, 0.5, 0.5, 1), new TNote(1, 1, 67, 1, 1, 80 / 127.0)), Smf.read(tempoFirst), "note-less track skipped, other events skipped, hanging note ends with its track");
    eq(0, Smf.readFile(tempoFirst).skippedTracks(), "nothing skipped"); eq(0, Smf.readFile(Smf.write(List.of(), 120)).skippedTracks(), "no notes: nothing skipped");
    throwsIae(() -> Smf.read(Arrays.copyOf(hand, hand.length - 5)), "truncated track"); throwsIae(() -> Smf.read(Arrays.copyOf(hand, 10)), "truncated header"); throwsIae(() -> Smf.read(new byte[0]), "empty file");
    throwsIae(() -> Smf.read(Arrays.copyOf(hand, 14)), "no track"); throwsIae(() -> Smf.read("RIFFxxxxxxxxxxxxxxxxxxxx".getBytes()), "not a MIDI file");
    byte[] smpte = hand.clone(); smpte[12] = (byte) 0xE7; smpte[13] = 0x28; throwsIae(() -> Smf.read(smpte), "SMPTE division");
    byte[] fmt2 = hand.clone(); fmt2[9] = 2; throwsIae(() -> Smf.read(fmt2), "format 2");
    byte[] noStatus = hand.clone(); noStatus[23] = 0x10; throwsIae(() -> Smf.read(noStatus), "data byte without status");
    byte[] longMeta = hand.clone(); longMeta[25] = 0x7F; throwsIae(() -> Smf.read(longMeta), "meta longer than the file");
  }

  static byte[] cat(byte[]... parts) {
    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
    for (byte[] b : parts) o.writeBytes(b);
    return o.toByteArray();
  }

  /** Notes on every row, long notes with OFFs in a second column, half-row delays in a third. Ids are in file order
   *  (start, key), so a pattern read back from a MIDI file has the same ids. */
  static List<TNote> lpbNotes(int lpb, java.util.function.DoubleUnaryOperator pos) {
    double rb = 1.0 / lpb;
    List<double[]> raw = new ArrayList<>(); // key, start, duration
    for (int r = 0; r < 4 * lpb; r++) {
      raw.add(new double[] {48 + r % 12, r * rb, rb});
      if (r % 3 == 0) raw.add(new double[] {72, r * rb, 2 * rb});
      if (r % 5 == 2) raw.add(new double[] {84, (r + 0.5) * rb, rb / 2});
    }
    raw.sort(Comparator.<double[]>comparingDouble(n -> n[1]).thenComparingDouble(n -> n[0]));
    List<TNote> out = new ArrayList<>();
    for (double[] n : raw) { double a = pos.applyAsDouble(n[1]); out.add(new TNote(out.size(), 0, (int) n[0], a, pos.applyAsDouble(n[1] + n[2]) - a, 100 / 127.0)); }
    return out;
  }

  // ===== audit wave 1 (research/tracker/audit/SUMMARY.md). notes/p = the base pattern of main().
  static void audit(List<TNote> notes, Pattern p) {
    final double V100 = 100 / 127.0;
    final BlockEdits.PasteMode MIX = BlockEdits.PasteMode.MIX, OVER = BlockEdits.PasteMode.OVERWRITE;
    Scale cmaj = new Scale(0, Scale.Mode.MAJOR);

    // --- T004: Bitwig keeps one note per key+channel at a time; a new note makes room and stops at the next one
    List<TNote> kick = List.of(new TNote(0, 0, 36, 1.0, 0.25, 1)); // row 4, column 0
    Pattern pk = pat(kick);
    eq(List.of(new Add(0, 36, 0, 1.0, 1.0)), Edits.enterNote(pk, 0, 1, 36, 1, 0), "typed kick stops at the kick in another column");
    eq(List.of(new Add(1, 36, 0, 4.0, 1.0)), Edits.enterNote(pk, 0, 1, 36, 1, 1), "another channel is another voice");
    eq(List.of(new Add(0, 38, 0, 4.0, 1.0)), Edits.enterNote(pk, 0, 1, 38, 1, 0), "another key is not stopped");
    eq(List.of(new Remove(0), new Add(0, 36, 1.0, 3.0, 1.0)), Edits.enterNote(pk, 4, 1, 36, 1, 0), "same key on the same row: the old note goes first");
    List<TNote> held = List.of(new TNote(0, 0, 36, 0, 2, 1));
    Pattern ph = pat(held);
    eq(List.of(new SetEnd(0, 1.0), new Add(0, 36, 1.0, 3.0, 1.0)), Edits.enterNote(ph, 4, 1, 36, 1, 0), "same key still sounding in another column is ended first");
    eq(List.of(kick.get(0), new TNote(1, 0, 36, 0, 1.0, 1)), apply(kick, Edits.enterNote(pk, 0, 1, 36, 1, 0)), "the old kick is untouched");
    eq(List.of(new Add(0, 36, 0, 1.0, 1.0)), BlockEdits.paste(pk, 0, 1, BlockEdits.copy(ph, Selection.cell(0, 0)), MIX).changes(), "pasted 8-row note stops at the kick");
    eq(List.of(new Add(0, 36, 0, 1.0, 1.0)), BlockEdits.paste(pk, 0, 1, BlockEdits.copy(ph, Selection.cell(0, 0)), OVER).changes(), "overwrite paste too");
    List<TNote> arp = List.of(new TNote(0, 0, 64, 0, 0.25, 1), new TNote(1, 0, 67, 0.125, 0.25, 1)); // A37 on E4 would write a G4 into the G4
    List<TNote> arpd = apply(arp, Fx.apply(pat(arp), 0, 0, fx("0A37"), 12).changes());
    eq(arp.get(1), arpd.get(1), "arpeggio step leaves the note of its key alone");
    near(0.125, arpd.stream().filter(n -> n.key() == 67 && n.id() != 1).findFirst().get().end(), "and stops where that note starts");
    // typing over a note changes the pitch and nothing else (channel, delay, length, velocity)
    eq(List.of(new SetKey(3, 74)), Edits.enterNote(p, 1, 0, 74, 0.3, 5), "delayed note keeps delay, channel and velocity");
    eq(new Placed(List.of(new SetKey(3, 74)), List.of()), Edits.enterNoteAt(p, 1, 0, 74, 0.3, 5), "no Add: no add column");
    eq(List.of(new SetKey(1, 67)), Edits.enterNote(p, 0, 0, 67, 1, 0), "re-keyed to G4: ends before the G4 two rows down, nothing to cut");
    eq(List.of(new SetEnd(0, 0.5), new SetKey(0, 62)), Edits.enterNote(pat(List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 62, 0.5, 0.25, 1))), 0, 0, 62, 1, 0), "re-keyed onto a later note of that key: stops where it starts");
    eq(List.of(new SetEnd(1, 0.5), new SetKey(0, 62)), Edits.enterNote(pat(List.of(new TNote(0, 0, 60, 0.5, 1, 1), new TNote(1, 0, 62, 0, 1, 1))), 2, 1, 62, 1, 0), "re-keyed into a sounding note of that key: that one is ended first");

    // --- T005: a transposed note takes its whole length to the new pitch
    List<TNote> tl = List.of(new TNote(0, 0, 60, 0, 2, 1), new TNote(1, 0, 62, 1.0, 0.25, 1)); // id 1 sits in column 1, inside id 0
    Pattern ptl = pat(tl);
    eq(1, ptl.column(1), "short note in column 1");
    eq(List.of(), BlockEdits.transpose(ptl, Selection.cell(0, 0), 2), "long note stays: the target pitch plays inside its length");
    eq(List.of(new SetKey(0, 61)), BlockEdits.transpose(ptl, Selection.cell(0, 0), 1), "free pitch: moves");
    eq(List.of(new SetKey(1, 64), new SetKey(0, 62)), BlockEdits.transpose(ptl, Selection.all(ptl), 2), "both selected: both move");
    eq(List.of(), BlockEdits.transpose(ptl, Selection.cell(4, 1), -2), "short note may not land inside the long one");
    eq(List.of(), Edits.transposeInScale(ptl, Selection.cell(0, 0), cmaj, 1), "scale transpose: same rule");
    eq(List.of(new SetKey(0, 62)), BlockEdits.transpose(pat(List.of(new TNote(0, 0, 60, 0, 1, 1), new TNote(1, 0, 62, 1, 1, 1))), Selection.cell(0, 0), 2), "touching is not overlapping");

    // --- T065: row insert/delete in one column
    eq(List.of(new Move(2, 0.75), new Move(3, 0.51), new SetEnd(1, 0.5)), Edits.insertRow(p, 1, 0), "insert in column 0: its C4 still ends at the C5 row, E4 in column 1 keeps its length");
    eq(List.of(new SetEnd(0, 0.75)), Edits.insertRow(p, 1, 1), "insert in column 1: only its held note gets longer");
    eq(List.of(new Remove(3), new Move(2, 0.25)), Edits.deleteRow(p, 1, 0), "delete in column 0");
    eq(List.of(new SetEnd(0, 0.25)), Edits.deleteRow(p, 1, 1), "delete in column 1: only its held note gets shorter");
    eq(List.of(), Edits.insertRow(p, 1, 2), "spare column: nothing"); eq(List.of(), Edits.deleteRow(p, 1, 99), "no such column: nothing");
    ColumnHints h0 = new ColumnHints(); h0.learn(p);
    h0.track(p, Edits.insertRow(p, 1, 0), -1);
    Pattern ic = Pattern.build(apply(notes, Edits.insertRow(p, 1, 0)), RB, ROWS, h0);
    eq(Cell.EMPTY, ic.cell(1, 0), "column 0: blank row"); eq(72, key(ic, 2, 0), "column 0 shifted"); eq(67, key(ic, 3, 0), "column 0 shifted"); eq(Cell.KEY_OFF, key(ic, 2, 1), "column 1 as it was");

    // --- T066: deleting a note leaves no OFF behind
    List<TNote> ab = List.of(new TNote(0, 0, 60, 0, 0.5, 1), new TNote(1, 0, 62, 0.5, 0.5, 1));
    Pattern pab = pat(ab);
    eq(List.of(new Remove(1), new SetEnd(0, 1.0)), Edits.clear(pab, 2, 0), "the note it had cut plays on to the removed note's OFF");
    Pattern cl = pat(apply(ab, Edits.clear(pab, 2, 0)));
    eq(Cell.EMPTY, cl.cell(2, 0), "no OFF where the note was"); eq(Cell.KEY_OFF, key(cl, 4, 0), "its OFF now ends the first note");
    eq(List.of(new Remove(1), new SetEnd(0, 4.0)), Edits.clear(pat(List.of(ab.get(0), new TNote(1, 0, 62, 0.5, 3.5, 1))), 2, 0), "no OFF: plays on to the clip end");
    eq(List.of(new Remove(1), new SetEnd(0, 1.0)), Edits.clear(pat(List.of(ab.get(0), ab.get(1), new TNote(2, 0, 64, 1.0, 0.5, 1))), 2, 0), "plays on to the next note");
    eq(List.of(new Remove(1)), Edits.clear(pat(List.of(new TNote(0, 0, 60, 0, 0.25, 1), ab.get(1))), 2, 0), "a note that had its own OFF keeps it");
    eq(List.of(new Remove(1), new SetEnd(0, 1.0)), BlockEdits.delete(pab, Selection.cell(2, 0)), "block delete does the same");
    eq(List.of(new Remove(1), new SetEnd(0, 0.75)), Edits.clear(pat(List.of(ab.get(0), ab.get(1), new TNote(2, 0, 60, 0.75, 0.25, 1))), 2, 0), "but not into the next note of its key in another column");

    // --- T063: "until the end" is the clip end, not the grid end
    Pattern cp = Pattern.build(List.of(), RB, ROWS, null, null, 2.0);
    near(2.0, cp.clipBeats(), "clipBeats"); near(4.0, pat(List.of()).clipBeats(), "no clip length: the grid"); near(4.0, Pattern.build(List.of(), RB, ROWS, null, null, 99).clipBeats(), "longer than the grid: the grid");
    eq(List.of(new Add(0, 60, 0.5, 1.5, 1.0)), Edits.enterNote(cp, 2, 0, 60, 1, 0), "typed note ends at the clip end");
    eq(List.of(new Add(0, 60, 2.5, 0.25, 1.0)), Edits.enterNote(cp, 10, 0, 60, 1, 0), "typed past the clip end: one row, never a negative length");
    eq(List.of(new Add(0, 60, 3.75, 0.25, 1.0)), Edits.enterNote(pat(List.of()), 15, 0, 60, 1, 0), "last row");
    TNote over = new TNote(0, 0, 60, 0.5, 3.5, 1);
    Pattern cpo = Pattern.build(List.of(over), RB, ROWS, null, null, 2.0);
    eq(Cell.EMPTY, cpo.cell(8, 0), "a note that lasts to the clip end shows no OFF"); near(1.5, Audition.length(cpo, over, Audition.Length.UNTIL_NEXT, 0), "audition stops at the clip end");

    // --- T068: half a delay step of slack around a row line; MIDI round trip at any LPB
    Pattern snap = pat(List.of(new TNote(0, 0, 60, 0.4999, 0.5001, 1), new TNote(1, 0, 62, (5 + 255 / 256.0) * RB, 0.1, 1)));
    eq(new Cell(60, 127, 0, 0), snap.cell(2, 0), "0.1 delay step early is on the row, delay 00"); eq(new Cell(62, 127, 0xFF, 1), snap.cell(5, 0), "a typed FF stays FF on its own row");
    eq(Cell.KEY_OFF, key(snap, 4, 0), "end snaps the same way");
    Pattern f7 = Pattern.build(List.of(new TNote(0, 0, 60, (float) (3 / 7.0), (float) (2 / 7.0), 1), new TNote(1, 0, 62, 3 / 7.0 - 1e-7, 1 / 7.0, 1)), 1 / 7.0, 28);
    eq(new Cell(60, 127, 0, 0), f7.cell(3, 0), "LPB 7: float start on its row"); eq(new Cell(62, 127, 0, 1), f7.cell(3, 1), "LPB 7: start just under the line"); eq(Cell.KEY_OFF, key(f7, 5, 0), "LPB 7: float end is an OFF");
    for (int lpb : new int[] {3, 4, 5, 7, 9, 11, 12, 31}) {
      double rb = 1.0 / lpb;
      List<TNote> grid = lpbNotes(lpb, v -> v);
      Pattern g = Pattern.build(grid, rb, 4 * lpb);
      eq(4, g.columns(), "LPB " + lpb + " columns"); eq(72, key(g, 0, 1), "LPB " + lpb + " long note"); eq(Cell.KEY_OFF, key(g, 5, 1), "LPB " + lpb + " OFF"); eq(new Cell(84, 100, 0x80, g.cell(2, 1).noteId()), g.cell(2, 1), "LPB " + lpb + " half-row delay");
      for (int r = 0; r < g.rows(); r++) eq(new Cell(48 + r % 12, 100, 0, g.cell(r, 0).noteId()), g.cell(r, 0), "LPB " + lpb + " row " + r + ": one note per row, delay 00");
      sameGrid(g, Pattern.build(lpbNotes(lpb, v -> (double) (float) v), rb, 4 * lpb), "LPB " + lpb + " float positions");
      byte[] file = Smf.write(g, 120);
      eq(960 % lpb == 0 ? 960 : 960 * lpb, (file[12] & 0xFF) << 8 | file[13] & 0xFF, "LPB " + lpb + " ticks per beat: a row is a whole tick");
      sameGrid(g, Pattern.build(Smf.read(file), rb, 4 * lpb), "LPB " + lpb + " MIDI round trip");
      // every edit result is still on the grid
      Pattern typed = Pattern.build(apply(grid, Edits.insertRow(g, 1, -1)), rb, 4 * lpb);
      for (int r = 0; r < typed.rows(); r++) for (int c = 0; c < typed.columns(); c++) check(typed.cell(r, c).delay() <= 0 || typed.cell(r, c).delay() == 0x80, "LPB " + lpb + " insertRow keeps delays " + r + "/" + c);
      eq(g.cell(5, 0), typed.cell(6, 0), "LPB " + lpb + " row 5 moved to 6");
      Pattern del = Pattern.build(apply(apply(grid, Edits.insertRow(g, 1, 0)), Edits.deleteRow(Pattern.build(apply(grid, Edits.insertRow(g, 1, 0)), rb, 4 * lpb), 1, 0)), rb, 4 * lpb);
      for (int r = 0; r < 4 * lpb - 1; r++) eq(g.cell(r, 0), del.cell(r, 0), "LPB " + lpb + " insert + delete in column 0, row " + r);
      Add typedAdd = (Add) Edits.enterNote(Pattern.build(List.of(new TNote(0, 0, 61, 3 * rb, rb, 1)), rb, 4 * lpb), 1, 1, 61, 1, 0).get(0);
      near(rb, typedAdd.start(), "LPB " + lpb + " typed note on its row"); near(2 * rb, typedAdd.duration(), "LPB " + lpb + " typed note stops at the next of its key");
    }

    // --- T069: retrigger/arpeggio copies stay in the source cell
    ColumnHints hr = new ColumnHints(); hr.learn(p);
    Placed r34 = Fx.apply(p, 0, 1, fx("0R34"), 12);
    eq(List.of(1, 1), r34.addColumns(), "copies belong to the source column");
    hr.track(p, r34);
    List<TNote> rn = apply(notes, r34.changes()); // copies are ids 4 and 5
    Pattern pr = Pattern.build(rn, RB, ROWS, hr);
    eq(3, pr.columns(), "no new columns"); eq(List.of(0, 4, 5), ids(pr.notesAt(0, 1)), "3 notes in one cell"); eq(new Cell(64, 127, 0, 0), pr.cell(0, 1), "the cell shows the first");
    eq(new Cell(Cell.KEY_OFF, -1, -1, 5), pr.cell(2, 1), "OFF of the last copy, where the note ended"); eq(1, pr.column(5), "column of a copy"); eq(List.of(1, 0, 4, 5), ids(pr.notesInRows(0, 1)), "notesInRows has the copies");
    eq(List.of(), pr.notesAt(3, 0), "notesAt empty"); eq(List.of(), pr.notesAt(2, 1), "notesAt OFF"); eq(List.of(1), ids(pr.notesAt(0, 0)), "notesAt plain note"); eq(List.of(), pr.notesAt(-1, 9), "notesAt out of range");
    eq(5, pat(rn).columns(), "without hints (after a reload) they still spread over columns");
    eq(List.of(new Remove(0), new Remove(4), new Remove(5)), Edits.clear(pr, 0, 1), "clear removes the copies too");
    eq(List.of(new Remove(0), new Remove(4), new Remove(5)), Edits.deleteRow(pr, 0, 1), "deleteRow removes them");
    eq(List.of(new Remove(0), new Remove(4), new Remove(5)), BlockEdits.delete(pr, Selection.cell(0, 1)), "block delete removes them");
    eq(List.of(new SetKey(0, 65), new SetKey(4, 65), new SetKey(5, 65)), BlockEdits.transpose(pr, Selection.cell(0, 1), 1), "transposed together");
    eq(List.of(new SetVelocity(0, 64 / 127.0), new SetVelocity(4, 64 / 127.0), new SetVelocity(5, 64 / 127.0)), Edits.setVelocity(pr, 0, 1, 0x40), "velocity for all");
    eq(List.of(new SetPan(0, 1.0), new SetPan(4, 1.0), new SetPan(5, 1.0)), Edits.setPan(pr, 0, 1, 0xFF), "pan for all");
    eq(List.of(new Remove(4), new Remove(5), new SetKey(0, 65), new SetEnd(0, 0.5)), Edits.enterNote(pr, 0, 1, 65, 1, 0), "typing a note merges them back into one");
    eq(new Placed(List.of(), List.of()), Fx.apply(pr, 0, 1, fx("0R34"), 12), "retyping the command does not re-apply");
    List<Change> rmove = Edits.insertRow(pr, 0, 1);
    hr.track(pr, rmove, -1);
    Pattern pr2 = Pattern.build(apply(rn, rmove), RB, ROWS, hr);
    eq(List.of(0, 4, 5), ids(pr2.notesAt(1, 1)), "insertRow moves the whole cell"); eq(3, pr2.columns(), "still no new columns"); eq(Cell.KEY_OFF, key(pr2, 3, 1), "OFF moved");
    eq(List.of(0, 4, 5), ids(Audition.plan(pr, 0, 1, 1)), "audition plays all of them"); near(1 / 12.0, Audition.length(pr, rn.get(0), Audition.Length.UNTIL_NEXT, 0), "a copy sounds until the next copy");
    ColumnHints ha = new ColumnHints(); ha.learn(p);
    Placed a37 = Fx.apply(p, 0, 1, fx("0A37"), 12);
    eq(List.of(1, 1, 1), a37.addColumns(), "arpeggio steps and the rest belong to the source column");
    ha.track(p, a37);
    Pattern pa = Pattern.build(apply(notes, a37.changes()), RB, ROWS, ha);
    eq(3, pa.columns(), "arpeggio: no new columns"); eq(List.of(64, 67, 71), pa.notesAt(0, 1).stream().map(TNote::key).toList(), "arpeggio in one cell"); eq(64, key(pa, 1, 1), "rest of the note on the next row");

    // --- T070: delete row never leaves a sliver
    eq(List.of(new Remove(0)), Edits.deleteRow(pat(List.of(new TNote(0, 0, 60, 0.996, 0.25, 1))), 4, -1), "a note 0.004 beat early goes with its row");
    eq(List.of(new SetEnd(0, 1.0)), Edits.deleteRow(pat(List.of(new TNote(0, 0, 60, 0.875, 0.25, 1))), 4, -1), "half a row is a real note: shortened");
    eq(List.of(new SetEnd(0, 1.0)), Edits.deleteRow(pat(List.of(new TNote(0, 0, 60, 0.75, 0.5, 1))), 4, -1), "held note: shortened");

    // --- T134: every hex value of pan/timbre reads back
    eq(List.of(new SetPan(1, -1.0)), Edits.setPan(p, 0, 0, 0), "pan 00 = hard left"); eq(List.of(new SetPan(1, -127 / 128.0)), Edits.setPan(p, 0, 0, 1), "pan 01 is its own value");
    for (int v = 0; v < 256; v++) {
      Pattern x = Pattern.build(apply(notes, Edits.setPan(p, 0, 0, v)), RB, ROWS, null, XS);
      eq(v == 0x80 ? -1 : v, x.cellX(0, 0).pan(), "typed pan shows as typed (80 = centre = default)");
    }

    // --- T135: FX values that used to do something odd
    eq(null, fx("0Q\u0664\u0660"), "Arabic-Indic digits are not hex"); eq(null, fx("0Q\uFF14\uFF10"), "full-width digits are not hex"); eq(new FxCommand('Q', 0x4F), fx("0q4f"), "lower-case hex");
    eq(List.of(new SetPan(0, -1.0)), Fx.apply(p, 0, 1, fx("0P00"), 12).changes(), "0P00"); eq(List.of(new SetPan(0, -127 / 128.0)), Fx.apply(p, 0, 1, fx("0P01"), 12).changes(), "0P01 differs from 0P00");
    eq(List.of(new SetPan(0, 0.0)), Fx.apply(p, 0, 1, fx("0P80"), 12).changes(), "0P80 = centre");
    for (String s : new String[] {"0Q0C", "0QFF", "0C00", "0C46", "0Y00", "0R40", "0R00", "0A00"}) eq(new Placed(List.of(), List.of()), Fx.apply(p, 0, -1, fx(s), 12), s + " changes nothing");
    eq("0R34: 3 retriggers (x, the volume change, is not applied)", Fx.explain(fx("0R34"), r34), "explain retrigger"); eq("0R04: 3 retriggers", Fx.explain(fx("0R04"), r34), "explain retrigger, no x"); eq("0A37: arpeggio +3 +7", Fx.explain(fx("0A37"), a37), "explain arpeggio");
    eq("0Q0C: delay is 00-0B ticks (12 ticks = one row)", Fx.explain(fx("0Q0C"), Fx.apply(p, 0, 1, fx("0Q0C"), 12)), "explain a delay past the row"); eq("0M80: velocity 40 (volume / 2)", Fx.explain(fx("0M80"), Fx.apply(p, 0, 1, fx("0M80"), 12)), "explain volume");
    eq("0Y80: chance 80", Fx.explain(fx("0Y80"), Fx.apply(p, 0, 1, fx("0Y80"), 12)), "explain chance"); eq("0C46: only C0y (cut after y ticks) can be written: a Bitwig note cannot drop to volume 4", Fx.explain(fx("0C46"), Fx.apply(p, 0, 1, fx("0C46"), 12)), "explain Cxy");
    eq("0C00: cut needs 1-F ticks: C01-C0F", Fx.explain(fx("0C00"), Fx.apply(p, 0, 1, fx("0C00"), 12)), "explain C00"); eq("0C06: cut after 6 ticks", Fx.explain(fx("0C06"), Fx.apply(p, 0, 1, fx("0C06"), 12)), "explain cut");
    eq("0R40: retrigger is Rxy: a note every y ticks (1-B)", Fx.explain(fx("0R40"), Fx.apply(p, 0, 1, fx("0R40"), 12)), "explain R40");
    eq("0R2C: no room for a retrigger in this row", Fx.explain(fx("0R2C"), Fx.apply(p, 0, 1, fx("0R2C"), 12)), "explain R with no room");
    eq("0A00: arpeggio is Axy: +x and +y semitones", Fx.explain(fx("0A00"), Fx.apply(p, 0, 1, fx("0A00"), 12)), "explain A00");
    eq("0Q06: nothing to change on this row", Fx.explain(fx("0Q06"), Fx.apply(p, 3, -1, fx("0Q06"), 12)), "explain on an empty row"); eq("0Q06: delay 6 ticks", Fx.explain(fx("0Q06"), Fx.apply(p, 0, 1, fx("0Q06"), 12)), "explain delay");
    eq("0PC0: pan C0 (00 left, 80 centre, FF right)", Fx.explain(fx("0PC0"), Fx.apply(p, 0, 1, fx("0PC0"), 12)), "explain pan");

    // --- T136: a note that lasted to the clip end still does after a row is deleted
    List<TNote> te = List.of(new TNote(0, 0, 60, 2.0, 2.0, 1));
    eq(List.of(new Move(0, 1.75), new SetEnd(0, 4.0)), Edits.deleteRow(pat(te), 0, -1), "moved up and kept until the end");
    Pattern pe = pat(apply(te, Edits.deleteRow(pat(te), 0, -1)));
    eq(60, key(pe, 7, 0), "moved up"); for (int r = 8; r < ROWS; r++) eq(Cell.EMPTY, pe.cell(r, 0), "no OFF below, row " + r);
    eq(List.of(new Move(0, 1.75)), Edits.deleteRow(pat(List.of(new TNote(0, 0, 60, 2.0, 1.0, 1))), 0, -1), "a note with its own end just moves");

    // --- T138: gaps in the old self-test
    eq(List.of(new SetEnd(1, 0.125), new Move(1, 0.125), new SetEnd(0, 0.375), new Move(0, 0.125)), Fx.apply(p, 0, -1, fx("0Q06"), 12).changes(), "0Qxx on all columns");
    eq(List.of(new SetPan(1, 64 / 127.0), new SetPan(0, 64 / 127.0)), Fx.apply(p, 0, -1, fx("0PC0"), 12).changes(), "0Pxx on all columns");
    List<Change> a07 = Fx.apply(p, 0, 0, fx("0A07"), 12).changes(); // x = 0: the second step repeats the note
    eq(3, a07.size(), "0A07"); eq(new SetEnd(1, 0.25 / 3), a07.get(0), "0A07 first step"); eq(60, ((Add) a07.get(1)).key(), "0A07 +0"); eq(67, ((Add) a07.get(2)).key(), "0A07 +7");
    near(0.25 / 3, ((Add) a07.get(1)).start(), "0A07 +0 start"); near(V100, ((Add) a07.get(1)).velocity(), "0A07 velocity");
    Pattern lng = pat(List.of(new TNote(0, 0, 60, 0, 3, 1)));
    Placed rl = Fx.apply(lng, 0, 0, fx("0R44"), 12); // 12 rows long: retriggers stay inside row 0, the last one keeps the end
    eq(3, rl.changes().size(), "R44 on a long note: 3 notes fit in the row"); eq(new SetEnd(0, 1 / 12.0), rl.changes().get(0), "R44 first");
    Add last = (Add) rl.changes().get(2);
    near(2 / 12.0, last.start(), "R44 last start"); near(3.0, last.start() + last.duration(), "R44 last keeps the original end"); eq("0R44: 3 retriggers (x, the volume change, is not applied)", Fx.explain(fx("0R44"), rl), "explain counts what fitted");
    check(Arrays.equals(bytes(0, 0xFF, 0x51, 3, 0x06, 0x1A, 0x80), Arrays.copyOfRange(Smf.write(notes, 150), 30, 37)), "tempo 150 = 400000 us per beat");
    byte[] dbl = cat(bytes('M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 0, 0, 1, 0x01, 0xE0, 'M', 'T', 'r', 'k', 0, 0, 0, 23),
        bytes(0, 0x90, 0x3C, 0x64, 0x83, 0x60, 0x90, 0x3C, 0x50, 0x83, 0x60, 0x80, 0x3C, 0, 0x83, 0x60, 0x80, 0x3C, 0, 0, 0xFF, 0x2F, 0));
    eq(List.of(new TNote(0, 0, 60, 0, 2, 100 / 127.0), new TNote(1, 0, 60, 1, 2, 80 / 127.0)), Smf.read(dbl), "same key on twice: first off ends the first on");

    // --- T130 / T131: files other programs write
    byte[] plain = Smf.write(notes, 120);
    eq(Smf.read(plain), Smf.read(cat(plain, bytes(0, 0, 0))), "trailing pad bytes");
    eq(Smf.read(plain), Smf.read(cat(bytes('R', 'I', 'F', 'F', 0, 0, 0, 0, 'R', 'M', 'I', 'D', 'd', 'a', 't', 'a', plain.length, plain.length >> 8, 0, 0), plain, bytes(0))), "RIFF wrapper (.rmi)");
    eq(Smf.read(plain), Smf.read(cat(bytes('R', 'I', 'F', 'F', 0, 0, 0, 0, 'R', 'M', 'I', 'D', 'L', 'I', 'S', 'T', 3, 0, 0, 0, 1, 2, 3, 0, 'd', 'a', 't', 'a', plain.length, plain.length >> 8, 0, 0), plain)), "RIFF with another chunk first");
    throwsIae(() -> Smf.read(bytes('R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'A', 'V', 'E', 'f', 'm', 't', ' ', 2, 0, 0, 0, 1, 2)), "RIFF without MIDI data");
    byte[] meta = cat(bytes('M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 0, 0, 1, 0x01, 0xE0, 'M', 'T', 'r', 'k', 0, 0, 0, 17),
        bytes(0, 0x90, 0x3C, 0x64, 0x83, 0x60, 0xFF, 0x01, 0x01, 'x', 0, 0x3C, 0, 0, 0xFF, 0x2F, 0));
    eq(List.of(new TNote(0, 0, 60, 0, 1, 100 / 127.0)), Smf.read(meta), "running status goes on after a meta event");

    // --- T132 / T133: export
    Pattern clipped = Pattern.build(List.of(new TNote(0, 0, 60, 1.5, 2, 1), new TNote(1, 0, 62, 3.0, 0.5, 1)), RB, ROWS, null, null, 2.0);
    byte[] ce = Smf.write(clipped, 120);
    eq(List.of(new TNote(0, 0, 60, 1.5, 0.5, 1)), Smf.read(ce), "note cut at the clip end, note after it left out"); eq(0, (int) ce[ce.length - 4], "track ends at the clip end");
    byte[] named = Smf.write(p, 120, "Lead", 3, 8);
    check(Arrays.equals(bytes(0, 0xFF, 0x03, 4, 'L', 'e', 'a', 'd', 0, 0xFF, 0x58, 4, 3, 3, 24, 8, 0, 0xFF, 0x51, 3), Arrays.copyOfRange(named, 22, 42)), "track name, 3/8, then tempo");
    eq(Smf.read(Smf.write(p, 120)), Smf.read(named), "meta events do not change the notes");
    check(Arrays.equals(Smf.write(p, 120), Smf.write(p, 120, null, 4, 4)) && Arrays.equals(Smf.write(p, 120), Smf.write(p, 120, "", 4, 4)), "no name, 4/4 = the short form");
    eq(named.length - 22, (named[20] & 0xFF) << 8 | named[21] & 0xFF, "track length with a name");

    // --- T004/T005 again, found by a long fuzz: an overlap smaller than the row-snap slack is still an overlap
    double hair = RB / 1000;
    List<TNote> hn = List.of(new TNote(0, 0, 60, 0.25, RB / 3, 1), new TNote(1, 0, 61, 0.25 + RB / 3 - hair, 0.1, 1));
    Pattern phr = pat(hn);
    eq(List.of(0, 1), List.of(phr.column(0), phr.column(1)), "hair: two columns");
    eq(List.of(), BlockEdits.transpose(phr, Selection.cell(1, 0), 1), "transpose: a hair of overlap blocks too");
    eq(List.of(new SetEnd(0, hn.get(1).start()), new SetKey(0, 61)), Edits.enterNote(phr, 1, 0, 61, 1, 0), "re-key: shortened by the hair first");
    List<TNote> dh = List.of(new TNote(0, 0, 60, 0.5 - hair, hair, 1), new TNote(1, 0, 60, 0.5, RB, 1)); // id 0 snaps to row 2, column 0
    Pattern pdh = pat(dh);
    eq(List.of(0, 1), List.of(pdh.column(0), pdh.column(1)), "hair: columns");
    List<TNote> dhd = apply(dh, Edits.deleteRow(pdh, 0, 1));
    near(0.25, dhd.get(1).start(), "column 1 moved up"); near(0.5 - hair, dhd.get(1).end(), "and stops a hair early, where the same key starts in column 0");
    List<TNote> tiny = List.of(new TNote(0, 0, 60, 0.25, hair, 1));
    eq(List.of(new Move(0, 0.5)), Edits.insertRow(pat(tiny), 0, -1), "a moved note is never made longer than it was");
    // paste: column 0 gets a C4 that cuts the held C4 of column 1; the D4 pasted into column 1 must not lengthen it again
    ColumnHints hp = new ColumnHints();
    List<TNote> pl = List.of();
    for (int[] k : new int[][] {{0, 0, 64}, {0, 1, 60}}) {
      Pattern q = Pattern.build(pl, RB, ROWS, hp);
      Placed done = Edits.enterNoteAt(q, k[0], k[1], k[2], 1, 0);
      hp.track(q, done); pl = apply(pl, done.changes());
    }
    Pattern pp = Pattern.build(pl, RB, ROWS, hp);
    eq(60, key(pp, 0, 1), "paste: held C4 in column 1");
    Block two = new Block(2, 2, List.of(new Cell(60, 127, 0, -1), Cell.EMPTY, Cell.EMPTY, new Cell(62, 127, 0, -1)), List.of(1.0, 0.0, 0.0, 1.0), List.of(0, 0, 0, 0),
        List.of(TNoteX.DEFAULT, TNoteX.DEFAULT, TNoteX.DEFAULT, TNoteX.DEFAULT));
    List<TNote> pasted = apply(pl, BlockEdits.paste(pp, 4, 0, two, MIX).changes()); // apply() fails on any overlap on the way
    near(1.0, pasted.stream().filter(n -> n.key() == 60 && n.start() < 0.5).findFirst().get().end(), "held C4 ends where the pasted C4 starts");
    // three pasted notes of one key: the first is shortened once, by the second, and not stretched again by the third
    List<Cell> c3 = new ArrayList<>(Collections.nCopies(9, Cell.EMPTY));
    c3.set(0, new Cell(60, 127, 0, -1)); c3.set(4, new Cell(60, 127, 0, -1)); c3.set(8, new Cell(60, 127, 0, -1));
    Block three = new Block(3, 3, c3, List.of(4.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), Collections.nCopies(9, 0), Collections.nCopies(9, TNoteX.DEFAULT));
    eq(List.of(new Add(0, 60, 0, 0.25, 1.0), new Add(0, 60, 0.25, 0.25, 1.0), new Add(0, 60, 0.5, 0.25, 1.0)), BlockEdits.paste(pat(List.of()), 0, 0, three, MIX).changes(), "paste: each stops at the next of its key");
    // delete row: a note held across the row to the clip end is left alone
    eq(List.of(), Edits.deleteRow(pat(List.of(new TNote(0, 0, 60, 0, 4, 1))), 5, -1), "held to the clip end: nothing to do");
    // delete row: the note moved up lands on a short note of its key that had ended on the row; that one goes and is not extended after
    double e = RB / 512;
    List<TNote> st = List.of(new TNote(0, 0, 64, 0, 0.5, 1), new TNote(1, 0, 60, 0.5 - 1.5 * e, 1.5 * e, 1), new TNote(2, 0, 60, 0.75 - 0.9 * e, RB, 1));
    eq(List.of(0, 1, 0), List.of(pat(st).column(0), pat(st).column(1), pat(st).column(2)), "short note alone in column 1");
    List<TNote> sd = apply(st, Edits.deleteRow(pat(st), 2, -1)); // apply() fails on a change of a removed note
    eq(List.of(0, 2), ids(sd), "the short note is gone"); near(0.5 - 0.9 * e, sd.get(1).start(), "the other moved up");
    // a pasted delayed note with no room before the clip end is left out, not written with zero length
    Pattern odd = Pattern.build(List.of(new TNote(0, 0, 60, 0.5 / 3, 0.1, 1)), 1 / 3.0, 12, null, null, 3.5); // LPB 3, Dly 80; row 10 ends at 3.5
    eq(List.of(), BlockEdits.paste(odd, 10, 0, BlockEdits.copy(odd, Selection.cell(0, 0)), MIX).changes(), "paste: no room before the clip end");
  }

  /** Random edits at several LPBs. apply() fails when two notes of one key+channel ever sound together (T004, T005). */
  static void fuzz() {
    String[] cmds = {"0R34", "0R26", "0A37", "0A01", "0A10", "0C03", "0Q04", "0Q0B", "0Q00", "0M80", "0Y40", "0P10"};
    for (int lpb : new int[] {4, 3, 7, 12}) {
      Random rnd = new Random(lpb);
      double rb = 1.0 / lpb, clip = lpb == 3 ? 3.5 : 4; // LPB 3: the clip ends inside the grid
      int rows = 4 * lpb;
      List<TNote> l = List.of();
      ColumnHints h = new ColumnHints();
      for (int i = 0; i < 1500; i++) {
        Pattern q = Pattern.build(l, rb, rows, h, null, clip);
        int r = rnd.nextInt(rows), c = rnd.nextInt(Math.min(q.columns(), 4)), key = 60 + rnd.nextInt(3), col = rnd.nextBoolean() ? c : -1;
        Selection sel = Selection.cells(r, c, r + rnd.nextInt(4), c + rnd.nextInt(2));
        Placed done = switch (rnd.nextInt(16)) {
          case 14 -> new Placed(Edits.recordEnd(q, r, c, rnd.nextDouble() * (clip + 1) - 0.5, rnd.nextBoolean()), List.of());
          case 15 -> { List<Change> ch = Edits.setChannel(q, r, c, rnd.nextInt(2)); yield new Placed(ch, Collections.nCopies((int) ch.stream().filter(x -> x instanceof Add || x instanceof AddX).count(), c)); }
          case 0, 1, 2, 3 -> Edits.enterNoteAt(q, r, c, key, 1, rnd.nextInt(8) == 0 ? 1 : 0);
          case 4 -> new Placed(Edits.clear(q, r, c), List.of());
          case 5 -> new Placed(Edits.noteOff(q, r, c), List.of());
          case 6 -> new Placed(Edits.insertRow(q, r, col), List.of());
          case 7 -> new Placed(Edits.deleteRow(q, r, col), List.of());
          case 8 -> new Placed(Edits.setDelay(q, r, c, rnd.nextInt(256)), List.of());
          case 9 -> new Placed(BlockEdits.transpose(q, sel, rnd.nextBoolean() ? 1 : -1), List.of());
          case 10 -> new Placed(BlockEdits.delete(q, sel), List.of());
          case 11 -> BlockEdits.paste(q, rnd.nextInt(rows), rnd.nextInt(3), BlockEdits.copy(q, sel), rnd.nextBoolean() ? BlockEdits.PasteMode.MIX : BlockEdits.PasteMode.OVERWRITE);
          default -> Fx.apply(q, r, col, fx(cmds[rnd.nextInt(cmds.length)]), 12);
        };
        String what = "fuzz LPB " + lpb + " step " + i;
        int adds = 0;
        for (Change ch : done.changes()) if (ch instanceof Add || ch instanceof AddX) adds++;
        eq(adds, done.addColumns().isEmpty() ? 0 : done.addColumns().size(), what + ": one column per added note");
        h.track(q, done);
        l = apply(l, done.changes());
        for (TNote n : l) check(n.duration() > 1e-9 && n.start() > -1e-9, what + ": zero-length or negative note " + n + " after " + done.changes());
        if (i % 16 == 0) h.prune(l);
      }
      check(l.size() > 5, "fuzz LPB " + lpb + " ends with notes");
    }
  }
}
