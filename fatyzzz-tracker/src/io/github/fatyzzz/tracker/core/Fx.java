package io.github.fatyzzz.tracker.core;

import io.github.fatyzzz.tracker.core.Change.*;
import java.util.*;

/** FX commands. A Bitwig clip cannot store command text, so a command is expanded into note Changes right away and
 *  only acts on notes starting on its row. R and A create generated notes (real clip notes, not reversible); they are
 *  hinted into the source column, where Pattern keeps them in the source cell as sub-row notes. */
public final class Fx {
  private Fx() {}

  public static final int TICKS_PER_ROW = 12;

  /** colOrAll = -1: every cell with a note on the row. tick = rowBeats/ticksPerRow (ticksPerRow < 1 means 12).
   *  Values with no meaning change nothing: V above 7F, C00, R with x < 2 or y = 0, A00 (see explain). */
  public static Placed apply(Pattern p, int row, int colOrAll, FxCommand c, int ticksPerRow) {
    List<Change> out = new Edits.Work(p);
    List<Integer> cols = new ArrayList<>();
    if (c == null || row < 0 || row >= p.rows()) return new Placed(out, cols);
    double tick = p.rowBeats() / (ticksPerRow < 1 ? TICKS_PER_ROW : ticksPerRow), eps = Pattern.EPS * p.rowBeats();
    double rowEnd = p.rowStart(row + 1);
    for (int col = 0; col < p.columns(); col++) {
      List<TNote> cell = p.notesAt(row, col);
      if (cell.isEmpty() || colOrAll >= 0 && col != colOrAll) continue;
      TNote n = Edits.after(p, out).get(cell.get(0).id());
      if (n == null) continue; // an earlier column's step took its place
      TNoteX x = p.extra(n.id());
      int before = out.size();
      switch (c.letter()) {
        case 'D' -> Edits.setDelay(p, row, col, c.param(), out);
        case 'V' -> { if (c.param() <= 127) out.addAll(Edits.setVelocity(p, row, col, c.param())); }
        case 'P' -> out.addAll(Edits.setPan(p, row, col, c.param()));
        case 'C' -> {
          double end = Math.min(n.start() + c.param() * tick, n.end()); // a cut never extends the note
          if (c.param() > 0 && cell.size() == 1 && Math.abs(end - n.end()) > eps) out.add(new SetEnd(n.id(), end));
        }
        case 'R' -> { // x notes in total, y ticks apart, inside the row; the last one keeps the original end
          double step = c.y() * tick, stop = Math.min(rowEnd, n.end()) - eps;
          int copies = 0;
          while (step > 0 && copies + 1 < c.x() && n.start() + (copies + 1) * step < stop) copies++;
          if (copies == 0 || cell.size() > 1) break; // already expanded: typing a note there merges it back first
          out.add(new SetEnd(n.id(), n.start() + step));
          for (int i = 1; i <= copies; i++) {
            double start = n.start() + i * step;
            out.add(BlockEdits.add(n.channel(), n.key(), start, i == copies ? n.end() - start : step, n.velocity(), x));
          }
        }
        case 'A' -> { // the part inside the row becomes key, key+x, key+y; the rest continues at the original key
          double seg = (Math.min(rowEnd, n.end()) - n.start()) / 3;
          if (c.param() == 0 || seg <= eps || cell.size() > 1) break;
          out.add(new SetEnd(n.id(), n.start() + seg));
          for (int i = 1; i <= 2; i++) {
            int key = n.key() + (i == 1 ? c.x() : c.y());
            if (key > 127) continue;
            double start = n.start() + i * seg, end = Edits.fit(p, n.channel(), key, start, start + seg, new HashSet<>(Set.of(n.id())), out);
            if (end > start + eps) out.add(BlockEdits.add(n.channel(), key, start, end - start, n.velocity(), x)); // else: taken by another column's step
          }
          if (n.end() > rowEnd + eps) out.add(BlockEdits.add(n.channel(), n.key(), rowEnd, n.end() - rowEnd, n.velocity(), x));
        }
        default -> { }
      }
      for (Change ch : out.subList(before, out.size())) if (ch instanceof Add || ch instanceof AddX) cols.add(col);
    }
    return new Placed(out, cols);
  }

  /** Status-line text for a command that just ran: what it did, or why it did nothing. */
  public static String explain(FxCommand c, Placed done) {
    int n = done.changes().size(), made = done.addColumns().size();
    String what = switch (c.letter()) {
      case 'D' -> n > 0 ? "delay " + Keymap.hex2(c.param()) : null;
      case 'V' -> c.param() > 127 ? "velocity is 00-7F" : n > 0 ? "velocity " + Keymap.hex2(c.param()) : null;
      case 'P' -> n > 0 ? "pan " + Keymap.hex2(c.param()) + " (00 left, 80 centre, FF right)" : null;
      case 'C' -> c.param() == 0 ? "cut needs 01-FF ticks" : n > 0 ? "cut after " + c.param() + " ticks" : null;
      case 'R' -> c.x() < 2 || c.y() == 0 ? "retrigger is Rxy: x notes (2-F), y ticks apart (1-F)"
          : made > 0 ? (made + 1) + " retriggers" : n > 0 ? null : "no room for a retrigger in this row";
      case 'A' -> c.param() == 0 ? "arpeggio is Axy: +x and +y semitones" : made > 0 ? "arpeggio +" + c.x() + " +" + c.y() : null;
      default -> "unknown command";
    };
    return c + ": " + (what != null ? what : "nothing to change on this row");
  }
}
