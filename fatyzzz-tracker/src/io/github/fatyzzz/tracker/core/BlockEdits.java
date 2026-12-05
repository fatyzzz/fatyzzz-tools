package io.github.fatyzzz.tracker.core;

import io.github.fatyzzz.tracker.core.Change.*;
import java.util.*;

/** Edits on a Selection. Changes are meant to be applied in list order. */
public final class BlockEdits {
  private BlockEdits() {}

  public enum PasteMode { OVERWRITE, MIX }
  public record Cut(Block block, List<Change> changes) {}

  static final double DEFAULT_VELOCITY = 100 / 127.0;

  /** Notes starting in the block, row-major; sub >= 0 keeps only columns whose selected part includes that sub-column. */
  static List<TNote> notes(Pattern p, Selection s, int sub) {
    List<TNote> out = new ArrayList<>();
    s = s.clip(p);
    for (int r = s.r0(); r <= s.r1(); r++)
      for (int c = s.c0(); c <= s.c1(); c++)
        if (sub < 0 || s.has(c, sub)) out.addAll(p.notesAt(r, c));
    return out;
  }

  /** Columns with the note sub-column selected: notes are removed, an OFF whose note survives is removed too (the
   *  note is extended), and the note that the first removed one had cut off plays on (Edits.clear). Other columns:
   *  only the selected sub-columns are reset to their defaults. */
  public static List<Change> delete(Pattern p, Selection s) {
    List<Change> out = new Edits.Work(p);
    s = s.clip(p);
    for (int c = s.c0(); c <= s.c1(); c++) {
      if (s.has(c, Selection.SUB_NOTE)) {
        Set<Integer> gone = new HashSet<>();
        for (TNote n : p.notesInRows(s.r0(), s.rows(), c)) if (gone.add(n.id())) out.add(new Remove(n.id()));
        for (int r = s.r0(); r <= s.r1(); r++) {
          Cell cell = p.cell(r, c);
          if (cell.key() == Cell.KEY_OFF && !gone.contains(cell.noteId())) Edits.extend(p, p.byId(cell.noteId()), p.nextNoteStart(s.r1(), c), out);
        }
        Edits.resume(p, s.r0(), s.r1(), c, out);
        continue;
      }
      for (TNote n : p.notesInRows(s.r0(), s.rows(), c)) {
        int r = Pattern.rowOf(n.start(), p.rowBeats());
        TNoteX x = p.extra(n.id());
        if (s.has(c, Selection.SUB_VEL) && Math.abs(n.velocity() - DEFAULT_VELOCITY) > 1e-9) out.add(new SetVelocity(n.id(), DEFAULT_VELOCITY));
        if (s.has(c, Selection.SUB_DELAY) && n == p.note(r, c) && p.cell(r, c).delay() != 0) Edits.setDelay(p, r, c, 0, out);
        if (s.has(c, Selection.SUB_PAN) && x.pan() != 0) out.add(new SetPan(n.id(), 0));
        if (s.has(c, Selection.SUB_TIMBRE) && x.timbre() != 0) out.add(new SetTimbre(n.id(), 0));
        if (s.has(c, Selection.SUB_PRESSURE) && x.pressure() != 0) out.add(new SetPressure(n.id(), 0));
        if (s.has(c, Selection.SUB_CHANCE) && x.chance() != 1) out.add(new SetChance(n.id(), 1));
        if (s.has(c, Selection.SUB_MUTE) && x.mute()) out.add(new SetMute(n.id(), false));
      }
    }
    return out;
  }

  /** Octave = +-12. Notes whose result is outside 0..127, or would overlap another note of that key and channel, stay put. */
  public static List<Change> transpose(Pattern p, Selection s, int semis) {
    return rekey(p, notes(p, s, Selection.SUB_NOTE), semis > 0, k -> k + semis);
  }

  /** SetKey for sel through f (monotonic, moving all keys the same direction). Processed from the leading edge (top
   *  note first when going up) so a note never lands on one not yet moved. A result outside 0..127, or on a key that
   *  another note of the channel holds anywhere inside this note's length (Bitwig would cut or delete that note), is
   *  skipped and the note stays put. */
  static List<Change> rekey(Pattern p, List<TNote> sel, boolean up, java.util.function.IntUnaryOperator f) {
    Set<Integer> moving = new HashSet<>();
    for (TNote n : sel) moving.add(n.id());
    List<TNote> placed = new ArrayList<>(); // notes at their final key
    for (TNote n : p.notesInRows(0, p.rows())) if (!moving.contains(n.id())) placed.add(n);
    List<TNote> order = new ArrayList<>(sel);
    order.sort(up ? Comparator.comparingInt(TNote::key).reversed() : Comparator.comparingInt(TNote::key));
    double eps = 1e-9; // any real overlap counts: Bitwig does not round to delay steps
    List<Change> out = new ArrayList<>();
    for (TNote n : order) {
      int key = f.applyAsInt(n.key());
      boolean ok = key >= 0 && key <= 127;
      for (TNote o : placed) ok &= o.key() != key || o.channel() != n.channel() || o.end() <= n.start() + eps || o.start() >= n.end() - eps;
      if (ok && key != n.key()) out.add(new SetKey(n.id(), key));
      placed.add(ok ? new TNote(n.id(), n.channel(), key, n.start(), n.duration(), n.velocity()) : n);
    }
    return out;
  }

  /** Per column: linear by row between the first and the last note of the block; needs at least 3 notes. */
  public static List<Change> interpolateVelocity(Pattern p, Selection s) {
    List<Change> out = new ArrayList<>();
    s = s.clip(p);
    for (int c = s.c0(); c <= s.c1(); c++) {
      List<TNote> col = p.notesInRows(s.r0(), s.rows(), c);
      if (col.size() < 3) continue;
      TNote a = col.get(0), b = col.get(col.size() - 1);
      int ra = Pattern.rowOf(a.start(), p.rowBeats()), rb = Pattern.rowOf(b.start(), p.rowBeats());
      if (ra == rb) continue; // one cell with sub-row notes
      for (TNote n : col.subList(1, col.size() - 1)) {
        double t = (Pattern.rowOf(n.start(), p.rowBeats()) - ra) / (double) (rb - ra);
        out.add(new SetVelocity(n.id(), a.velocity() + (b.velocity() - a.velocity()) * t));
      }
    }
    return out;
  }

  /** Whole cells of rows r0..r1 x columns c0..c1 (sub-columns ignored), with every note of a cell that holds sub-row
   *  notes. */
  public static Block copy(Pattern p, Selection s) {
    s = s.clip(p);
    List<Cell> cells = new ArrayList<>();
    List<Double> dur = new ArrayList<>();
    List<Integer> chan = new ArrayList<>();
    List<TNoteX> xs = new ArrayList<>();
    List<List<Block.Sub>> subs = new ArrayList<>();
    double rb = p.rowBeats();
    for (int r = s.r0(); r <= s.r1(); r++)
      for (int c = s.c0(); c <= s.c1(); c++) {
        TNote n = p.note(r, c);
        cells.add(p.cell(r, c));
        dur.add(n == null ? 0.0 : n.duration() / rb);
        chan.add(n == null ? 0 : n.channel());
        xs.add(n == null ? TNoteX.DEFAULT : p.extra(n.id()));
        List<Block.Sub> more = new ArrayList<>();
        List<TNote> cell = p.notesAt(r, c);
        for (TNote m : cell.subList(Math.min(1, cell.size()), cell.size()))
          more.add(new Block.Sub(m.channel(), m.key(), (m.start() - p.rowStart(r)) / rb, m.duration() / rb, m.velocity(), p.extra(m.id())));
        subs.add(List.copyOf(more));
      }
    return new Block(s.rows(), s.cols(), List.copyOf(cells), List.copyOf(dur), List.copyOf(chan), List.copyOf(xs), List.copyOf(subs));
  }

  public static Cut cut(Pattern p, Selection s) {
    s = s.clip(p);
    return new Cut(copy(p, s), delete(p, Selection.cells(s.r0(), s.c0(), s.r1(), s.c1())));
  }

  /** OVERWRITE: notes starting in the target area are removed, pasted notes are trimmed at the next note below the
   *  area. MIX: nothing is removed, a block cell is pasted only onto an EMPTY cell and trimmed at the next existing
   *  note. In both modes a pasted note/OFF cuts a note sounding into its cell, and notes stop at the clip end and at
   *  the next note of their key in any column (Edits.fit). */
  public static Placed paste(Pattern p, int row, int col, Block b, PasteMode mode) {
    List<Change> out = new Edits.Work(p);
    List<Integer> cols = new ArrayList<>();
    if (row < 0 || row >= p.rows() || col < 0) return new Placed(out, cols);
    boolean mix = mode == PasteMode.MIX;
    int rows = Math.min(b.rows(), p.rows() - row);
    Set<Integer> touched = new HashSet<>();
    if (!mix)
      for (int r = 0; r < rows; r++)
        for (int c = 0; c < b.cols(); c++) {
          for (TNote n : p.notesAt(row + r, col + c)) if (touched.add(n.id())) out.add(new Remove(n.id()));
        }
    for (int c = 0; c < b.cols(); c++)
      for (int r = 0; r < rows; r++) {
        int i = r * b.cols() + c;
        Cell cell = b.cells().get(i);
        if (cell.key() == Cell.KEY_EMPTY || mix && p.cell(row + r, col + c).key() != Cell.KEY_EMPTY) continue;
        TNote s = p.sounding(row + r, col + c);
        // as out leaves it: an earlier pasted note of its key may have cut it already, never lengthen it again
        if (s != null) s = Edits.after(p, out).get(s.id());
        if (s != null && s.end() > p.rowStart(row + r) + 1e-9) out.add(new SetEnd(s.id(), p.rowStart(row + r)));
        if (cell.key() < 0) continue;
        double rb = p.rowBeats(), at = p.rowStart(row + r), limit = p.nextNoteStart(mix ? row + r : row + rows - 1, col + c);
        double vel = (cell.velocity() < 0 ? 100 : cell.velocity()) / 127.0;
        put(p, b.channels().get(i), cell.key(), at + Math.max(0, cell.delay()) / 256.0 * rb, b.durationsInRows().get(i) * rb, limit, vel, b.extras().get(i), col + c, out, cols);
        for (Block.Sub m : b.subs().get(i)) put(p, m.channel(), m.key(), at + m.startInRows() * rb, m.durationInRows() * rb, limit, m.velocity(), m.x(), col + c, out, cols);
      }
    return new Placed(out, cols);
  }

  /** One pasted note, stopped at limit and by Edits.fit; skipped when no room is left (the next note or the clip end
   *  comes before its start). */
  private static void put(Pattern p, int channel, int key, double start, double dur, double limit, double vel, TNoteX x, int col, List<Change> out, List<Integer> cols) {
    if (limit <= start + Pattern.EPS * p.rowBeats()) return; // before fit, which would already cut same-key notes
    double end = Edits.fit(p, channel, key, start, Math.min(limit, start + dur), new HashSet<>(), out);
    if (end <= start + Pattern.EPS * p.rowBeats()) return;
    out.add(add(channel, key, start, end - start, vel, x));
    cols.add(col);
  }

  /** Add, or AddX when the extras are not the defaults. */
  static Change add(int channel, int key, double start, double duration, double velocity, TNoteX x) {
    return x == null || x.equals(TNoteX.DEFAULT) ? new Add(channel, key, start, duration, velocity) : new AddX(channel, key, start, duration, velocity, x);
  }
}
