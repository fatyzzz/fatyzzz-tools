package io.github.fatyzzz.tracker.core;

import io.github.fatyzzz.tracker.core.Change.*;
import java.util.*;

/** Pure edit functions; pattern length in beats = p.rows()*p.rowBeats(). Changes are meant to be applied in list order. */
public final class Edits {
  private Edits() {}

  private static boolean bad(Pattern p, int row, int col) { return row < 0 || row >= p.rows() || col < 0; }
  private static double eps(Pattern p) { return Pattern.EPS * p.rowBeats(); }

  private static Set<Integer> ids(List<TNote> notes) {
    Set<Integer> out = new HashSet<>();
    for (TNote n : notes) out.add(n.id());
    return out;
  }

  /** A change list that also keeps the notes as its changes leave them. Row edits and pastes on a long clip ask for
   *  those notes once per moved note; replaying the whole list each time took a second on 4000 notes. */
  @SuppressWarnings("serial") // never serialized
  static final class Work extends ArrayList<Change> {
    private final Map<Integer, TNote> m = new LinkedHashMap<>();
    private int seen; // changes already in m
    Work(Pattern p) { for (TNote n : p.notesInRows(0, p.rows())) m.put(n.id(), n); }
    Map<Integer, TNote> notes() {
      for (; seen < size(); seen++) step(m, seen, get(seen));
      return m;
    }
    /** fit shortens an Add that is already in the list. */
    @Override public Change set(int i, Change c) { if (i < seen) step(m, i, c); return super.set(i, c); }
  }

  /** Applies the change at index i of a list to m. A note added there gets the id -1 - i. */
  private static void step(Map<Integer, TNote> m, int i, Change c) {
    switch (c) {
      case Add a -> m.put(-1 - i, new TNote(-1 - i, a.channel(), a.key(), a.start(), a.duration(), a.velocity()));
      case AddX a -> m.put(-1 - i, new TNote(-1 - i, a.channel(), a.key(), a.start(), a.duration(), a.velocity()));
      case Remove r -> m.remove(r.noteId());
      case Move v -> m.computeIfPresent(v.noteId(), (id, n) -> new TNote(id, n.channel(), n.key(), v.start(), n.duration(), n.velocity()));
      case SetEnd e -> m.computeIfPresent(e.noteId(), (id, n) -> new TNote(id, n.channel(), n.key(), n.start(), e.end() - n.start(), n.velocity()));
      case SetKey k -> m.computeIfPresent(k.noteId(), (id, n) -> new TNote(id, n.channel(), k.key(), n.start(), n.duration(), n.velocity()));
      default -> { }
    }
  }

  /** The notes of p as they are once out is applied (by id). Do not add to or remove from out's notes while looping. */
  static Map<Integer, TNote> after(Pattern p, List<Change> out) {
    if (out instanceof Work w) return w.notes();
    Map<Integer, TNote> m = new LinkedHashMap<>();
    for (TNote n : p.notesInRows(0, p.rows())) m.put(n.id(), n);
    for (int i = 0; i < out.size(); i++) step(m, i, out.get(i));
    return m;
  }

  /** end, stopped at the next start of the same key+channel in any column. skip = ids that move along. */
  static double stop(Pattern p, int channel, int key, double start, double end, Set<Integer> skip, List<Change> out) {
    for (TNote o : after(p, out).values())
      if (o.key() == key && o.channel() == channel && !skip.contains(o.id()) && o.start() > start + eps(p)) end = Math.min(end, o.start());
    return end;
  }

  /** Bitwig holds one note per key+channel at a time and cuts or deletes whatever a new one overlaps. So room is made
   *  first: a same-key note still sounding at start is ended there (removed when it starts there too), and the returned
   *  end stops at the next same-key start. Notes are taken as out leaves them; a note that out itself adds is
   *  shortened in out, and when it starts right here there is no room: start is returned. */
  static double fit(Pattern p, int channel, int key, double start, double end, Set<Integer> skip, List<Change> out) {
    for (TNote o : after(p, out).values()) {
      if (o.key() != key || o.channel() != channel || skip.contains(o.id()) || o.start() > start + eps(p)) continue;
      boolean here = o.start() > start - eps(p);
      if (!here && o.end() <= start + 1e-9) continue;
      if (o.id() >= 0) out.add(here ? new Remove(o.id()) : new SetEnd(o.id(), start));
      else if (here) return start;
      else if (out.get(-1 - o.id()) instanceof AddX a) out.set(-1 - o.id(), new AddX(a.channel(), a.key(), a.start(), start - a.start(), a.velocity(), a.x()));
      else out.set(-1 - o.id(), new Add(o.channel(), o.key(), o.start(), start - o.start(), o.velocity()));
    }
    return stop(p, channel, key, start, end, skip, out);
  }

  /** Lengthens n up to end, but not into the next note of its key (as out leaves the notes). */
  static void extend(Pattern p, TNote n, double end, List<Change> out) {
    int id = n.id();
    n = after(p, out).get(id);
    if (n == null) return; // an earlier change of this edit removed it
    end = stop(p, n.channel(), n.key(), n.start(), end, Set.of(id), out);
    if (end > n.end() + eps(p)) out.add(new SetEnd(id, end));
  }

  /** Move to [start, end) that never overlaps on the way: shortened before the move, lengthened after it. */
  private static void move(Pattern p, TNote n, double start, double end, List<Change> out) {
    double dur = end > start ? end - start : Math.min(n.duration(), p.rowBeats() / 256); // never longer than fit allowed
    if (dur < n.duration() - 1e-9) out.add(new SetEnd(n.id(), n.start() + dur)); // exact: a hair of overlap is still an overlap
    out.add(new Move(n.id(), start));
    if (dur > n.duration() + 1e-9) out.add(new SetEnd(n.id(), start + dur));
  }

  /** Empty or OFF cell: adds a note, cuts the previous note in the column at this row; the new note lasts until the
   *  next note/OFF in the column, the next note of its key in any column, or the clip end. A cell that holds a note
   *  only changes pitch: channel, start, end, velocity and extras stay (its sub-row notes merge back into it). */
  public static List<Change> enterNote(Pattern p, int row, int col, int key, double velocity, int channel) {
    if (bad(p, row, col) || key < 0 || key > 127) return List.of();
    List<Change> out = new Work(p);
    List<TNote> cell = p.notesAt(row, col);
    if (!cell.isEmpty()) {
      TNote old = cell.get(0);
      if (old.key() == key && cell.size() == 1) return out;
      for (TNote s : cell.subList(1, cell.size())) out.add(new Remove(s.id()));
      double end = fit(p, old.channel(), key, old.start(), cell.get(cell.size() - 1).end(), ids(cell), out);
      if (end < old.end() - 1e-9) out.add(new SetEnd(old.id(), end)); // shorter before the key changes, longer after
      if (key != old.key()) out.add(new SetKey(old.id(), key));
      if (end > old.end() + eps(p)) out.add(new SetEnd(old.id(), end));
      return out;
    }
    cut(p, row, col, out);
    int next = p.nextNoteRow(row, col);
    double start = p.rowStart(row), end = next < 0 ? p.nextNoteStart(row, col) : p.note(next, col) != null ? p.note(next, col).start() : p.rowStart(next);
    end = fit(p, channel, key, start, end, new HashSet<>(), out);
    out.add(new Add(channel, key, start, end - start, Math.max(0, Math.min(1, velocity))));
    return out;
  }

  /** Cuts the sounding note in col at row start; a note starting in the cell is replaced (removed). */
  public static List<Change> noteOff(Pattern p, int row, int col) {
    List<Change> out = new ArrayList<>();
    if (!bad(p, row, col)) cut(p, row, col, out);
    return out;
  }

  private static void cut(Pattern p, int row, int col, List<Change> out) {
    TNote prev = p.sounding(row, col);
    for (TNote old : p.notesAt(row, col)) out.add(new Remove(old.id()));
    if (prev != null) out.add(new SetEnd(prev.id(), p.rowStart(row)));
  }

  /** Deletes the notes of the cell. The note they had cut off plays on: to the removed note's OFF if it shows one, else
   *  to the next note in the column or the clip end. On an OFF cell: removes the OFF the same way. */
  public static List<Change> clear(Pattern p, int row, int col) {
    Cell c = p.cell(row, col);
    List<Change> out = new Work(p);
    if (c.key() == Cell.KEY_OFF) extend(p, p.byId(c.noteId()), p.nextNoteStart(row, col), out);
    if (c.key() < 0) return out;
    for (TNote n : p.notesAt(row, col)) out.add(new Remove(n.id()));
    resume(p, row, row, col, out);
    return out;
  }

  /** After the notes of col in rows r0..r1 are removed (Removes already in out): the note that the first of them had
   *  cut off is extended, so no OFF stays behind. */
  static void resume(Pattern p, int r0, int r1, int col, List<Change> out) {
    List<TNote> gone = p.notesInRows(r0, r1 - r0 + 1, col);
    TNote prev = gone.isEmpty() ? null : p.before(Pattern.rowOf(gone.get(0).start(), p.rowBeats()), col);
    if (prev == null || prev.end() < p.rowStart(Pattern.rowOf(gone.get(0).start(), p.rowBeats())) - eps(p) || prev.end() > gone.get(0).start() + eps(p)) return;
    TNote last = gone.get(gone.size() - 1);
    boolean off = p.hasOff(last) && Math.round(last.end() / p.rowBeats()) > r1;
    extend(p, prev, off ? last.end() : p.nextNoteStart(r1, col), out);
  }

  private static List<Change> each(Pattern p, int row, int col, java.util.function.Function<TNote, Change> f) {
    List<Change> out = new ArrayList<>();
    for (TNote n : p.notesAt(row, col)) out.add(f.apply(n));
    return out;
  }

  /** Every note of the cell (a retriggered cell has several). */
  public static List<Change> setVelocity(Pattern p, int row, int col, int vel0to127) {
    return each(p, row, col, n -> new SetVelocity(n.id(), Pattern.clamp(vel0to127, 0, 127) / 127.0));
  }

  /** Moves the note start inside its row; the note end stays put. A note that would end before its new start keeps
   *  its duration but stops at the next note in the column (min 1/256 row). */
  public static List<Change> setDelay(Pattern p, int row, int col, int delay0to255) { return setDelay(p, row, col, delay0to255, new Work(p)); }

  /** Appends to out, which may hold earlier changes of the same edit (Fx D on a whole row). */
  static List<Change> setDelay(Pattern p, int row, int col, int delay0to255, List<Change> out) {
    List<TNote> cell = p.notesAt(row, col);
    TNote n = cell.isEmpty() ? null : after(p, out).get(cell.get(0).id());
    if (n == null) return out; // no note, or an earlier delay of this edit took its place
    double start = p.rowStart(row) + Pattern.clamp(delay0to255, 0, 255) / 256.0 * p.rowBeats(), min = p.rowBeats() / 256;
    if (Math.abs(start - n.start()) < eps(p)) return out;
    double next = cell.size() > 1 ? cell.get(1).start() : p.nextNoteStart(row, col);
    double end = n.end() > start + eps(p) ? n.end() : Math.max(start + min, Math.min(start + n.duration(), next));
    move(p, n, start, fit(p, n.channel(), n.key(), start, end, new HashSet<>(Set.of(n.id())), out), out);
    return out;
  }

  /** Ends stop at the clip end; a note that sits past it only has to stay in the grid. */
  private static double cap(Pattern p, double start) { return start < p.end() - eps(p) ? p.end() : p.length(); }

  /** col < 0: every column, else only that one. Notes starting at >= row move down 1 row (past the end are removed);
   *  notes sounding across the row get longer. */
  public static List<Change> insertRow(Pattern p, int row, int col) {
    List<Change> out = new Work(p);
    if (row < 0 || row >= p.rows()) return out;
    double rb = p.rowBeats();
    List<TNote> below = p.notesInRows(row, p.rows() - row, col);
    below.sort(Comparator.comparingDouble(TNote::start));
    Set<Integer> waiting = ids(below); // not moved yet: they get out of the way themselves
    for (int i = below.size() - 1; i >= 0; i--) { // last first, so moved notes never land on unmoved ones
      TNote n = below.get(i);
      double start = n.start() + rb;
      if (Pattern.rowOf(n.start(), rb) + 1 >= p.rows()) { out.add(new Remove(n.id())); continue; }
      move(p, n, start, fit(p, n.channel(), n.key(), start, Math.min(n.end() + rb, cap(p, start)), waiting, out), out);
      waiting.remove(n.id());
    }
    for (TNote n : p.notesInRows(0, row, col))
      if (n.end() > p.rowStart(row) - eps(p)) extend(p, n, Math.min(n.end() + rb, cap(p, n.start())), out); // its OFF, shown or under a note, moves down too
    return out;
  }

  /** col < 0: every column, else only that one. Notes on row are removed, later notes move up 1 row; notes sounding
   *  across the row get shorter, and one that would keep under 1/16 row (it sat almost wholly in the removed row) goes
   *  too. A note that ended on the row (its OFF, or the note that cut it, is removed) plays on to the next note in its
   *  column or the clip end. A moved note that lasted until the clip end still does. */
  public static List<Change> deleteRow(Pattern p, int row, int col) {
    List<Change> out = new Work(p);
    if (row < 0 || row >= p.rows()) return out;
    double rb = p.rowBeats(), at = p.rowStart(row);
    List<TNote> below = p.notesInRows(row + 1, p.rows(), col);
    below.sort(Comparator.comparingDouble(TNote::start)); // first first, so moved notes never land on unmoved ones
    for (TNote n : p.notesInRows(row, 1, col)) out.add(new Remove(n.id()));
    Map<TNote, Double> on = new LinkedHashMap<>(); // notes that play on, and how far
    for (TNote n : p.notesInRows(0, row, col))
      if (n.end() > at + eps(p)) {
        double end = Math.max(at, n.end() - rb);
        if (Math.abs(n.end() - p.end()) < eps(p)) continue; // held to the clip end: still is
        out.add(end - n.start() >= rb / 16 ? new SetEnd(n.id(), end) : new Remove(n.id()));
      } else if (n.end() > at - eps(p)) { // ended on the row, by an OFF or by the note that goes: plays on (as clear does)
        int c = p.column(n.id());
        List<TNote> gone = p.notesAt(row, c);
        boolean off = !gone.isEmpty() && p.hasOff(gone.get(gone.size() - 1));
        on.put(n, off ? gone.get(gone.size() - 1).end() - rb : p.notesInRows(row + 1, p.rows(), c).isEmpty() ? p.end() : p.nextNoteStart(row, c) - rb);
      }
    Set<Integer> waiting = ids(below); // not moved yet: they get out of the way themselves
    for (TNote n : below) {
      double start = n.start() - rb, end = Math.abs(n.end() - p.end()) < eps(p) ? p.end() : n.end() - rb;
      move(p, n, start, fit(p, n.channel(), n.key(), start, end, waiting, out), out);
      waiting.remove(n.id());
    }
    on.forEach((n, end) -> extend(p, n, end, out)); // last: every other note is where it stays
    return out;
  }

  /** enterNote that also reports the column of an added note (for ColumnHints). col past the spare column is clamped
   *  to it. No Add (pitch change, rejected edit): addColumns is empty and column() is -1. */
  public static Placed enterNoteAt(Pattern p, int row, int col, int key, double velocity, int channel) {
    col = Math.min(col, p.columns() - 1);
    List<Change> ch = enterNote(p, row, col, key, velocity, channel);
    return new Placed(ch, ch.stream().anyMatch(c -> c instanceof Add) ? List.of(col) : List.of());
  }

  /** Recording key-up: the note starting in the cell ends at endBeat, rounded to a row line when quantize, and lasts at
   *  least one row. An end over half a row before its start means the clock looped while the key was held: it plays to
   *  the clip end (less is clock jitter on a quick tap). The end stops at the clip end, the next note in the column (or
   *  of the cell) and the next note of its key in any column. */
  // shortcut: a hold longer than a whole pass, or a loop back to the note's own row, reads as a short end; pass a wrapped flag from the clock if that matters
  public static List<Change> recordEnd(Pattern p, int row, int col, double endBeat, boolean quantize) {
    List<TNote> cell = bad(p, row, col) || Double.isNaN(endBeat) ? List.of() : p.notesAt(row, col);
    if (cell.isEmpty()) return List.of();
    TNote n = cell.get(0);
    double rb = p.rowBeats(), end = endBeat < n.start() - rb / 2 ? p.end() : quantize ? Math.round(endBeat / rb) * rb : endBeat;
    end = Math.max(end, quantize ? p.rowStart(row + 1) : n.start() + rb);
    end = Math.min(end, cell.size() > 1 ? cell.get(1).start() : p.nextNoteStart(row, col));
    List<Change> out = new ArrayList<>();
    end = stop(p, n.channel(), n.key(), n.start(), end, Set.of(n.id()), out);
    if (Math.abs(end - n.end()) > 1e-9) out.add(new SetEnd(n.id(), end));
    return out;
  }

  /** Every note of the cell moves to channel (clamped to 0..15) as a remove plus a re-add that keeps key, start,
   *  velocity and extras. As for enterNote, a note of that key and channel sounding at its start is cut (removed when
   *  it starts there too) and the end stops at the next one. The re-added notes get new ids. */
  // shortcut: the re-add keeps only TNote and TNoteX fields (release velocity, gain, expression curves are lost), use a channel setter if one is found
  public static List<Change> setChannel(Pattern p, int row, int col, int channel) {
    int ch = Pattern.clamp(channel, 0, 15);
    List<TNote> cell = new ArrayList<>(bad(p, row, col) ? List.of() : p.notesAt(row, col));
    cell.removeIf(n -> n.channel() == ch);
    List<Change> out = new Work(p);
    for (TNote n : cell) out.add(new Remove(n.id()));
    for (TNote n : cell) {
      double end = fit(p, ch, n.key(), n.start(), n.end(), new HashSet<>(), out);
      out.add(BlockEdits.add(ch, n.key(), n.start(), end == n.end() ? n.duration() : end - n.start(), n.velocity(), p.extra(n.id()))); // exact length when uncut
    }
    return out;
  }

  public static List<Change> setPan(Pattern p, int row, int col, int hex) {
    return each(p, row, col, n -> new SetPan(n.id(), TNoteX.bipolarFromHex(hex)));
  }

  public static List<Change> setTimbre(Pattern p, int row, int col, int hex) {
    return each(p, row, col, n -> new SetTimbre(n.id(), TNoteX.bipolarFromHex(hex)));
  }

  public static List<Change> setPressure(Pattern p, int row, int col, int hex) {
    return each(p, row, col, n -> new SetPressure(n.id(), TNoteX.unitFromHex(hex)));
  }

  public static List<Change> setChance(Pattern p, int row, int col, int hex) {
    return each(p, row, col, n -> new SetChance(n.id(), TNoteX.unitFromHex(hex)));
  }

  public static List<Change> setMute(Pattern p, int row, int col, int hex) {
    return each(p, row, col, n -> new SetMute(n.id(), hex != 0));
  }

  /** Moves notes by scale steps (Scale.transpose); notes in block columns that include the note sub-column. */
  public static List<Change> transposeInScale(Pattern p, Selection s, Scale scale, int steps) {
    return BlockEdits.rekey(p, BlockEdits.notes(p, s, Selection.SUB_NOTE), steps > 0, k -> scale.transpose(k, steps));
  }
}
