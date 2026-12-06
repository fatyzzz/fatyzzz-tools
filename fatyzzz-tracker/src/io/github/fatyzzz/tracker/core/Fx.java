package io.github.fatyzzz.tracker.core;

import io.github.fatyzzz.tracker.core.Change.*;
import java.util.*;
import java.util.function.IntFunction;

/** What the Fx commands do. The command text is kept per row (FxStore) and is the source of truth; derive() turns it
 *  into Bitwig's own note properties so Bitwig plays it (always the same result for the same text, nothing piles up),
 *  voices() into plain notes for the tracker's player, which has note on/off only.
 *  M Q Y R and C0y act on the notes starting on their row; A U D V (pitch), I O T Cxy (volume) and N (pan) on every
 *  note sounding in their row, in all note columns of the track. */
public final class Fx {
  private Fx() {}

  public static final int TICKS_PER_ROW = 12;
  /** Velocity a note gets back when its M command is deleted (Bitwig's default). */
  public static final double NEUTRAL_VELOCITY = 100 / 127.0;
  private static final String PITCH = "AUDV", VOLUME = "IOTc", PANNING = "N";

  /** The reset letter (see derive) of a command that was deleted or typed over: its own letter, 'c' for a volume Cxy. */
  public static char resetLetter(FxCommand old) { return old.letter() == 'C' && old.x() != 0 ? 'c' : old.letter(); }

  /** Per-tick pitch, volume and pan of one note under the commands of the rows it sounds in. */
  private record Curves(double tick, double first, int ticks, double[] pitch, double[] gain, double[] pan, boolean[] step,
      boolean hasPitch, boolean hasGain, boolean hasPan) {
    /** Beats from the note start of tick j. */
    double time(int j) { return Math.max(0, first + j * tick); }
  }

  private static FxCommand last(List<FxCommand> cs, char letter) {
    FxCommand hit = null;
    for (FxCommand c : cs) if (c != null && c.letter() == letter) hit = c;
    return hit;
  }

  private static Curves curves(Pattern p, TNote n, double start, double duration, double basePan, IntFunction<List<FxCommand>> cmds) {
    double rb = p.rowBeats(), tick = rb / TICKS_PER_ROW;
    int row0 = Pattern.rowOf(n.start(), rb);
    double first = p.rowStart(row0) - start; // <= 0: the note may start late in its row
    int ticks = Math.max(1, (int) Math.ceil((duration - first) / tick - 1e-6));
    double[] pitch = new double[ticks], gain = new double[ticks], pan = new double[ticks];
    boolean[] step = new boolean[ticks];
    boolean hasPitch = false, hasGain = false, hasPan = false;
    double slide = 0, g = 1;
    for (int j = 0; j < ticks; j++) {
      int row = row0 + j / TICKS_PER_ROW, i = j % TICKS_PER_ROW;
      List<FxCommand> cs = row < p.rows() ? cmds.apply(row) : List.of();
      double arp = 0, vib = 0, trem = 1, auto = 0;
      for (FxCommand c : cs) {
        if (c == null) continue;
        double phase = 2 * Math.PI * j * c.x() / (2.0 * TICKS_PER_ROW); // speed x: x/2 cycles per row
        switch (c.letter()) {
          case 'A' -> { if (c.param() != 0) { arp = i % 3 == 1 ? c.x() : i % 3 == 2 ? c.y() : 0; step[j] = true; hasPitch = true; } }
          case 'U' -> { if (i > 0) slide += c.param() / 16.0; hasPitch = true; }
          case 'D' -> { if (i > 0) slide -= c.param() / 16.0; hasPitch = true; }
          case 'V' -> { vib = Math.sin(phase) * c.y() / 8.0; hasPitch = true; }
          case 'I' -> { if (j == 0 && g == 1) g = 0; else if (i > 0) g = Math.min(1, g + c.param() / 255.0); hasGain = true; } // a fade-in on the note's first row starts from silence
          case 'O' -> { if (i > 0) g = Math.max(0, g - c.param() / 255.0); hasGain = true; }
          case 'C' -> { if (c.x() != 0) { if (i >= c.y()) g = c.x() / 15.0; if (i == c.y()) step[j] = true; hasGain = true; } }
          case 'T' -> { trem = 1 - c.y() / 15.0 * (0.5 - 0.5 * Math.cos(phase)); hasGain = true; }
          case 'N' -> { auto = Math.sin(phase) * c.y() / 15.0; hasPan = true; }
          default -> { }
        }
      }
      if (j > 0 && step[j - 1] && arp == 0) step[j] = true; // back from the last arpeggio step at once
      pitch[j] = Math.max(-96, Math.min(96, slide + arp + vib));
      gain[j] = g * trem;
      pan[j] = Math.max(-1, Math.min(1, basePan + auto));
    }
    return new Curves(tick, first, ticks, pitch, gain, pan, step, hasPitch, hasGain, hasPan);
  }

  /** Lane points for a per-tick curve: a point where the value changes, a stepped tick as two points a hair apart. */
  private static SetLane lane(int id, int kind, Curves c, double[] v, double duration) {
    List<Double> ts = new ArrayList<>(), vs = new ArrayList<>();
    double hair = c.tick / 64;
    for (int j = 0; j < c.ticks; j++) {
      double t = c.time(j);
      if (t >= duration - 1e-9 && j > 0) break;
      boolean changed = j == 0 || Math.abs(v[j] - v[j - 1]) > 1e-9;
      boolean bend = !changed && j + 1 < c.ticks && !c.step[j + 1] && Math.abs(v[j + 1] - v[j]) > 1e-9; // the start of a ramp after a flat stretch
      if (!changed && !bend) continue;
      if (!ts.isEmpty() && t <= ts.get(ts.size() - 1) + 1e-9) { vs.set(vs.size() - 1, v[j]); continue; } // ticks before a late start
      if (changed && j > 0 && c.step[j] && t - hair > ts.get(ts.size() - 1)) { ts.add(t - hair); vs.add(v[j - 1]); }
      ts.add(t);
      vs.add(v[j]);
    }
    return new SetLane(id, kind, ts, vs);
  }

  /** Bitwig repeat count for Rxy on a note of this length: a slice every y ticks. */
  static int repeatCount(double duration, double tick, int y) {
    return y <= 0 ? 0 : Math.max(0, Math.min(127, (int) Math.round(duration / (y * tick)) - 1));
  }

  /** Rxy's x as Bitwig's velocity ramp to the last repeat: 1-7 down, 9-F up, 0 and 8 none. */
  static double repeatVelEnd(int x) { return x == 0 || x == 8 ? 0 : x < 8 ? -x / 8.0 : (x - 8) / 8.0; }

  /** Changes that make the notes of rows [from, to] match the command text: the notes starting there and the ones
   *  sounding there. cmds = the commands of a row. reset = letters whose command was just deleted or replaced on these
   *  rows: their property goes back to neutral (velocity 100, centre, no delay, playing to the next note of the column, chance FF, no repeat, lane
   *  cleared). Without a command and without a reset letter a property is left alone, so hand-made values stay.
   *  Running it twice gives nothing new, apart from lanes and repeats, which the glue compares with the note. */
  public static List<Change> derive(Pattern p, IntFunction<List<FxCommand>> cmds, int from, int to, String reset) {
    List<Change> out = new Edits.Work(p);
    if (reset == null) reset = "";
    double rb = p.rowBeats(), tick = rb / TICKS_PER_ROW, eps = Pattern.EPS * rb;
    Set<Integer> seen = new HashSet<>();
    for (int row = Math.max(0, from); row <= Math.min(to, p.rows() - 1); row++) {
      for (int col = 0; col < p.columns(); col++) {
        List<TNote> here = new ArrayList<>(p.notesAt(row, col));
        TNote held = p.sounding(row, col);
        if (held != null) here.add(held);
        for (TNote was : here) {
          if (!seen.add(was.id())) continue;
          TNote n = Edits.after(p, out).get(was.id());
          if (n == null) continue; // an earlier note's change took its place
          int r0 = Pattern.rowOf(n.start(), rb);
          List<FxCommand> cs = cmds.apply(r0);
          boolean edited = r0 >= from && r0 <= to, first = p.noteAt(r0, col) == was;
          TNoteX x = p.extra(n.id());
          double start = n.start(), end = n.end(), pan = x.pan();
          FxCommand m = last(cs, 'M'), pc = last(cs, 'P'), q = last(cs, 'Q'), y = last(cs, 'Y'), c = last(cs, 'C'), r = last(cs, 'R');
          double vel = m != null ? Math.min(127, m.param() / 2) / 127.0 : edited && reset.indexOf('M') >= 0 ? NEUTRAL_VELOCITY : n.velocity();
          if (Math.abs(vel - n.velocity()) > 1e-6) out.add(new SetVelocity(n.id(), vel));
          if (pc != null) pan = TNoteX.bipolarFromHex(pc.param()); else if (edited && reset.indexOf('P') >= 0) pan = 0;
          double chance = y != null && y.param() > 0 ? TNoteX.unitFromHex(y.param()) : edited && reset.indexOf('Y') >= 0 ? 1 : x.chance();
          if (Math.abs(chance - x.chance()) > 1e-6) out.add(new SetChance(n.id(), chance));
          int delay = q != null && q.param() < TICKS_PER_ROW ? (int) Math.round(q.param() * 256.0 / TICKS_PER_ROW) : q == null && edited && reset.indexOf('Q') >= 0 ? 0 : -1;
          if (first && delay >= 0 && delay != p.cell(r0, col).delay()) {
            Edits.setDelay(p, r0, col, delay, out);
            TNote moved = Edits.after(p, out).get(n.id()); // the delay may have shortened it to fit
            if (moved == null) continue;
            start = moved.start();
            end = moved.end();
          }
          double natural = Math.max(p.nextNoteStart(r0, col), start + tick / 4);
          double want = c != null && c.x() == 0 && c.y() > 0 ? Math.min(start + c.y() * tick, natural) : (c == null || c.x() != 0) && edited && reset.indexOf('C') >= 0 && first ? natural : end;
          if (want > end + eps / 16) want = Math.max(end, Edits.fit(p, n.channel(), n.key(), start, want, new HashSet<>(Set.of(n.id())), out)); // never into another note of its key
          if (Math.abs(want - end) > eps / 16) { out.add(new SetEnd(n.id(), want)); end = want; }
          if (r != null) out.add(new SetRepeat(n.id(), repeatCount(end - start, tick, r.y()), repeatVelEnd(r.x())));
          else if (edited && reset.indexOf('R') >= 0) out.add(new SetRepeat(n.id(), 0, 0));
          Curves k = curves(p, n, start, end - start, pan, cmds);
          if (k.hasPitch) out.add(lane(n.id(), LANE_TRANSPOSE, k, k.pitch, end - start));
          else if (any(reset, PITCH)) out.add(new SetLane(n.id(), LANE_TRANSPOSE, List.of(), List.of()));
          if (k.hasGain) out.add(lane(n.id(), LANE_GAIN, k, k.gain, end - start));
          else if (any(reset, VOLUME)) out.add(new SetLane(n.id(), LANE_GAIN, List.of(), List.of()));
          if (k.hasPan) out.add(lane(n.id(), LANE_PAN, k, k.pan, end - start));
          else if (Math.abs(pan - x.pan()) > 1e-6 || any(reset, PANNING)) out.add(new SetPan(n.id(), pan)); // one value: clears an auto-pan curve too
        }
      }
    }
    return out;
  }

  private static final int LANE_TRANSPOSE = Change.LANE_TRANSPOSE, LANE_GAIN = Change.LANE_GAIN, LANE_PAN = Change.LANE_PAN;

  private static boolean any(String reset, String letters) {
    for (int i = 0; i < reset.length(); i++) if (letters.indexOf(reset.charAt(i)) >= 0) return true;
    return false;
  }

  /** One plain note of the tracker's player; on and off in beats from the note's start. */
  public record Voice(int key, double velocity, double on, double off) {}

  /** A note as the tracker's player sounds it (it has note on / off only): a new note at every repeat slice (R) and
   *  wherever the pitch moves to another semitone (A, U, D), each at the volume of that moment (R's ramp, I, O, Cxy).
   *  Pan, vibrato and tremolo are not heard there. M, Q, Y and C0y are already in the note itself. */
  public static List<Voice> voices(Pattern p, TNote n, IntFunction<List<FxCommand>> cmds) {
    double rb = p.rowBeats(), tick = rb / TICKS_PER_ROW, dur = n.duration();
    FxCommand r = last(cmds.apply(Pattern.rowOf(n.start(), rb)), 'R');
    int slices = r == null ? 1 : repeatCount(dur, tick, r.y()) + 1;
    double velEnd = r == null ? 0 : repeatVelEnd(r.x());
    Curves k = curves(p, n, n.start(), dur, 0, cmds);
    TreeSet<Double> cuts = new TreeSet<>(List.of(0.0));
    for (int i = 1; i < slices; i++) cuts.add(dur * i / slices);
    for (int j = 1; j < k.ticks; j++)
      if (Math.round(k.pitch[j]) != Math.round(k.pitch[j - 1]) && k.time(j) > 1e-9 && k.time(j) < dur - 1e-9) cuts.add(k.time(j));
    List<Voice> out = new ArrayList<>();
    Double[] at = cuts.toArray(new Double[0]);
    for (int i = 0; i < at.length; i++) {
      double on = at[i], off = i + 1 < at.length ? at[i + 1] : dur;
      int j = Math.max(0, Math.min(k.ticks - 1, (int) Math.floor((on - k.first) / tick + 1e-6)));
      int key = n.key() + (int) Math.round(k.pitch[j]);
      double ramp = slices < 2 ? 0 : velEnd * Math.floor(on / dur * slices + 1e-6) / (slices - 1);
      double v = n.velocity() + (ramp > 0 ? (1 - n.velocity()) * ramp : n.velocity() * ramp);
      v *= k.gain[j];
      if (key >= 0 && key <= 127 && v > 1e-3 && off - on > 1e-9) out.add(new Voice(key, Math.min(1, v), on, off));
    }
    return out;
  }

  /** Status-line text for a command just typed. */
  public static String explain(FxCommand c) {
    String what = switch (c.kind()) {
      case NATIVE -> switch (c.letter()) {
        case 'Q' -> c.param() >= TICKS_PER_ROW ? "delay is 00-0B ticks (" + TICKS_PER_ROW + " ticks = one row), not played" : "delay " + c.param() + " ticks";
        case 'M' -> "velocity " + Keymap.hex2(Math.min(127, c.param() / 2)) + " (volume / 2)";
        case 'P' -> "pan " + Keymap.hex2(c.param()) + " (00 left, 80 centre, FF right)";
        case 'Y' -> c.param() == 0 ? "chance is 01-FF (Renoise's Y00 is not played)" : "chance " + Keymap.hex2(c.param());
        case 'C' -> c.x() == 0 ? c.y() == 0 ? "cut needs 1-F ticks: C01-C0F" : "cut after " + c.y() + " ticks" : "volume " + Integer.toHexString(c.x()).toUpperCase() + " after " + c.y() + " ticks";
        case 'R' -> c.y() == 0 ? "retrigger is Rxy: a note every y ticks" : "retrigger every " + c.y() + " ticks, the whole note";
        case 'A' -> c.param() == 0 ? "arpeggio is Axy: +x and +y semitones" : "arpeggio +" + c.x() + " +" + c.y();
        default -> FxCommand.usage(c.letter());
      };
      case PLAYER -> FxCommand.usage(c.letter()) + ": not played in Sync";
      case TEXT -> (c.letter() == 'Z' ? "global command" : FxCommand.renoise(c.letter())) + ": kept as text, not played in Sync";
    };
    return c + ": " + what;
  }
}
