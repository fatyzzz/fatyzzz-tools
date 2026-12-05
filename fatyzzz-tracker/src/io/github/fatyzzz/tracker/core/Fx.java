package io.github.fatyzzz.tracker.core;

import io.github.fatyzzz.tracker.core.Change.*;
import java.util.*;

/** FX commands, with Renoise's letters where a Bitwig note can express them (FxCommand.renoise names the rest).
 *  A Bitwig clip cannot store command text, so a command is expanded into note Changes right away and
 *  only acts on notes starting on its row. R and A create generated notes (real clip notes, not reversible); they are
 *  hinted into the source column, where Pattern keeps them in the source cell as sub-row notes. */
public final class Fx {
  private Fx() {}

  public static final int TICKS_PER_ROW = 12;

  /** colOrAll = -1: every cell with a note on the row. tick = rowBeats/ticksPerRow (ticksPerRow < 1 means 12).
   *  Values with no meaning change nothing: Q of a row or more, Cxy with x > 0, C00, Y00, R with y = 0, A00 (see explain). */
  public static Placed apply(Pattern p, int row, int colOrAll, FxCommand c, int ticksPerRow) {
    List<Change> out = new Edits.Work(p);
    List<Integer> cols = new ArrayList<>();
    if (c == null || row < 0 || row >= p.rows()) return new Placed(out, cols);
    int tpr = ticksPerRow < 1 ? TICKS_PER_ROW : ticksPerRow;
    double tick = p.rowBeats() / tpr, eps = Pattern.EPS * p.rowBeats();
    double rowEnd = p.rowStart(row + 1);
    for (int col = 0; col < p.columns(); col++) {
      List<TNote> cell = p.notesAt(row, col);
      if (cell.isEmpty() || colOrAll >= 0 && col != colOrAll) continue;
      TNote n = Edits.after(p, out).get(cell.get(0).id());
      if (n == null) continue; // an earlier column's step took its place
      TNoteX x = p.extra(n.id());
      int before = out.size();
      switch (c.letter()) {
        case 'Q' -> { if (c.param() < tpr) Edits.setDelay(p, row, col, (int) Math.round(c.param() * 256.0 / tpr), out); } // the Dly column's 1/256 of a row
        case 'M' -> out.addAll(Edits.setVelocity(p, row, col, c.param() / 2)); // Renoise volume 00-FF -> velocity 00-7F
        case 'P' -> out.addAll(Edits.setPan(p, row, col, c.param()));
        case 'Y' -> { if (c.param() > 0) out.addAll(Edits.setChance(p, row, col, c.param())); }
        case 'C' -> { // C0y only: a note cannot drop to volume x and go on
          double end = Math.min(n.start() + c.y() * tick, n.end()); // a cut never extends the note
          if (c.x() == 0 && c.y() > 0 && cell.size() == 1 && Math.abs(end - n.end()) > eps) out.add(new SetEnd(n.id(), end));
        }
        case 'R' -> { // a note every y ticks inside the row (x, Renoise's volume change, is ignored); the last one keeps the original end
          double step = c.y() * tick, stop = Math.min(rowEnd, n.end()) - eps;
          int copies = 0;
          while (step > 0 && n.start() + (copies + 1) * step < stop) copies++;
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
      case 'Q' -> c.param() >= TICKS_PER_ROW ? "delay is 00-0B ticks (" + TICKS_PER_ROW + " ticks = one row)" : n > 0 ? "delay " + c.param() + " ticks" : null;
      case 'M' -> n > 0 ? "velocity " + Keymap.hex2(c.param() / 2) + " (volume / 2)" : null;
      case 'P' -> n > 0 ? "pan " + Keymap.hex2(c.param()) + " (00 left, 80 centre, FF right)" : null;
      case 'Y' -> c.param() == 0 ? "chance is 01-FF (Renoise's Y00, mutually exclusive notes, cannot be written)" : n > 0 ? "chance " + Keymap.hex2(c.param()) : null;
      case 'C' -> c.x() != 0 ? "only C0y (cut after y ticks) can be written: a Bitwig note cannot drop to volume " + Integer.toHexString(c.x()).toUpperCase()
          : c.y() == 0 ? "cut needs 1-F ticks: C01-C0F" : n > 0 ? "cut after " + c.y() + " ticks" : null;
      case 'R' -> c.y() == 0 ? "retrigger is Rxy: a note every y ticks (1-B)"
          : made > 0 ? (made + 1) + " retriggers" + (c.x() % 8 != 0 ? " (x, the volume change, is not applied)" : "") : n > 0 ? null : "no room for a retrigger in this row";
      case 'A' -> c.param() == 0 ? "arpeggio is Axy: +x and +y semitones" : made > 0 ? "arpeggio +" + c.x() + " +" + c.y() : null;
      default -> "unknown command";
    };
    return c + ": " + (what != null ? what : "nothing to change on this row");
  }
}
