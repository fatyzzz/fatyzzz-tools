package io.github.fatyzzz.tracker.core;

import java.util.*;

/** Records notes played in Free mode and turns them into Adds for a clip. beats = (t - t0) * bpm / 60e9. */
public final class FreeRecorder {
  private record Rec(int channel, int key, double start, double end, double velocity) {}

  private final double bpm, rowBeats;
  private long t0;
  private final List<Rec> done = new ArrayList<>();
  private final Map<Integer, Rec> held = new LinkedHashMap<>(); // channel*128+key -> open note (end unused)

  public FreeRecorder(double bpm, int lpb) { this.bpm = bpm; rowBeats = 1.0 / lpb; }

  private double beats(long tNanos) { return Math.max(0, (tNanos - t0) * bpm / 60e9); }

  /** Starts a new take; earlier notes are dropped. */
  public void start(long t0Nanos) { t0 = t0Nanos; done.clear(); held.clear(); }

  /** A key that is still held is closed first. Velocity <= 0 is a note-off (MIDI convention). */
  public void noteOn(long tNanos, int channel, int key, double velocity) {
    noteOff(tNanos, channel, key);
    if (velocity > 0) held.put(channel * 128 + key, new Rec(channel, key, beats(tNanos), 0, Math.min(1, velocity)));
  }

  /** Ignored when the key is not held. */
  public void noteOff(long tNanos, int channel, int key) {
    Rec r = held.remove(channel * 128 + key);
    if (r != null) done.add(new Rec(r.channel(), r.key(), r.start(), beats(tNanos), r.velocity()));
  }

  /** Closes every held note. */
  public void stop(long tNanos) {
    for (Rec r : List.copyOf(held.values())) noteOff(tNanos, r.channel(), r.key());
  }

  /** End of the last finished note. */
  public double lengthBeats() { return done.stream().mapToDouble(Rec::end).max().orElse(0); }

  /** quantize: start and end go to the nearest row, at least 1 row long. raw: exact times, at least 1/256 row long.
   *  clipLengthBeats > 0: notes starting at/after it are dropped and ends are trimmed. Held notes are left out.
   *  Notes that end up with the same channel/key/start are merged into the longer one. */
  public List<Change.Add> changes(boolean quantize, double clipLengthBeats) {
    Map<List<Object>, Change.Add> out = new LinkedHashMap<>();
    for (Rec r : done) {
      double s = r.start(), e = r.end(), min = quantize ? rowBeats : rowBeats / 256;
      if (quantize) { s = Math.round(s / rowBeats) * rowBeats; e = Math.round(e / rowBeats) * rowBeats; }
      if (e - s < min) e = s + min;
      if (clipLengthBeats > 0) {
        if (s >= clipLengthBeats - 1e-9) continue;
        e = Math.min(e, clipLengthBeats);
      }
      out.merge(List.of(r.channel(), r.key(), s), new Change.Add(r.channel(), r.key(), s, e - s, r.velocity()),
          (a, b) -> b.duration() > a.duration() ? b : a);
    }
    List<Change.Add> list = new ArrayList<>(out.values());
    list.sort(Comparator.comparingDouble(Change.Add::start));
    return list;
  }
}
