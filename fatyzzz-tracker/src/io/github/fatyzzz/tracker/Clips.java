package io.github.fatyzzz.tracker;

import bitwig.obf.PiT; // a track; unz(start, beats) makes an arranger clip, sCA(i) its launcher slot (MgQ(i) is a preview slot, cBV() a clip's slot index, not a count)
import bitwig.obf.TKq; // a clip; Xit() loop on, vce() loop region
import bitwig.obf.tMw; // an event with a duration; ckt() reads it, Bqk(D) sets it
import bitwig.obf.zqu; // a clip's note timeline; Q1() its play position, Bqk/ymo(NVD) add/remove a listener

/** The Bitwig calls of wave 2, read from bytecode and not yet proven in a live run (research/tracker/wave2-api.md).
 *  UI thread only. Nothing here throws: a failure is logged and leaves the document untouched. */
final class Clips {
  private Clips() {}

  /** The project's time signature as {numerator, denominator}; {4, 4} when unknown. */
  static int[] timeSignature(Object clip) {
    // shortcut: the project's signature only, read a clip's own or a mid-song change when someone uses one
    try {
      if (Glue.transport(clip) instanceof bitwig.obf.yrG y) {
        var ts = new com.bitwig.flt.document.api.document.ApiTransport(y).getTimeSignature();
        if (ts != null && ts.getNumerator() > 0 && ts.getDenominator() > 0) return new int[] {ts.getNumerator(), ts.getDenominator()};
      }
    } catch (Throwable e) { Glue.log("time signature: " + e); }
    return new int[] {4, 4};
  }

  /** A new empty arranger clip, one Bitwig undo step ("Insert Clip"); null when a clip is in the way or Bitwig refused. */
  static Object create(Object track, double arrangerBeat, double beats) {
    try {
      if (!(track instanceof PiT t) || !(arrangerBeat >= 0) || !(beats > 0)) return null;
      Object hit = inRange(track, null, arrangerBeat, arrangerBeat + beats);
      if (hit != null) { // Bitwig's insert clears what it covers
        Glue.log("create clip: \"" + Glue.clipName(hit) + "\" is in the way");
        return null;
      }
      Object c = t.unz(arrangerBeat, beats);
      return Glue.arrangerClips(track).contains(c) ? c : null;
    } catch (Throwable e) { Glue.log("create clip: " + e); return null; }
  }

  /** A new empty looping clip in launcher slot `scene`, one Bitwig undo step; null when the slot is filled or missing. */
  static Object createInSlot(Object track, int scene, double beats) {
    try {
      if (!(track instanceof PiT t) || scene < 0 || !(beats > 0)) return null;
      bitwig.obf.bYY slot;
      try { slot = t.sCA(scene); } catch (IndexOutOfBoundsException e) { slot = null; }
      if (slot == null) { Glue.log("create launcher clip: there is no scene " + (scene + 1)); return null; }
      // Bitwig's call does nothing on a filled slot: the old clip is not a new one
      if (slot.Ml2() != null) { Glue.log("create launcher clip: scene " + (scene + 1) + " is not empty"); return null; }
      slot.LRq().Gef(slot.neH(), beats);
      return slot.Ml2();
    } catch (Throwable e) { Glue.log("create launcher clip: " + e); return null; }
  }

  /** Sets a clip's length in one undo step. Bitwig keeps the notes beyond a shorter end (unplayed); their count is logged. */
  static boolean setLength(Object clip, double beats) {
    try {
      if (!(clip instanceof tMw d) || !(clip instanceof TKq k) || !(beats > 0)) return false;
      Object track = Glue.trackOf(clip);
      boolean arranger = Glue.arrangerClips(track).contains(clip);
      double start = Glue.timelineStart(clip);
      Object hit = arranger ? inRange(track, clip, start + d.ckt(), start + beats) : null;
      if (hit != null) {
        Glue.log("resize clip: \"" + Glue.clipName(hit) + "\" comes next");
        return false;
      }
      var loop = k.Xit() ? k.vce() : null;
      // the loop follows when it is the clip's length; a short repeating loop inside a long arranger clip stays
      boolean moveLoop = loop != null && (!arranger || Math.abs(loop.ie() + loop.ckt() - Glue.length(clip)) < 1e-6);
      if (moveLoop && beats - loop.ie() < 1e-6) {
        if (!arranger) { Glue.log("resize clip: the loop starts after the new end"); return false; }
        moveLoop = false;
      }
      var change = new com.bitwig.flt.document.core.master.dEy();
      if (!change.beI((com.bitwig.ramona.core.ytz) clip, "Resize Clip")) { Glue.log("resize clip: Bitwig refused the undo step"); return false; }
      try {
        d.Bqk(beats);
        if (moveLoop) loop.Bqk(beats - loop.ie());
      } finally {
        if (!change.Gef()) Glue.log("resize clip: Bitwig refused to finish the undo step");
      }
      logBeyond(clip);
      return true;
    } catch (Throwable e) { Glue.log("resize clip: " + e); return false; }
  }

  /** The track selected in Bitwig (the project of `clipOrNull`, else the focused window), or null. */
  static Object selectedTrack(Object clipOrNull) {
    try {
      var p = Glue.project(clipOrNull);
      return p != null && p.byf().vNR().ymo().mEL() instanceof PiT t ? t : null;
    } catch (Throwable e) { Glue.log("selected track: " + e); return null; }
  }

  private static final bitwig.obf.NVD WATCH = e -> { }; // Bitwig's engine reports a clip's play position only while it has a listener
  private static zqu watched;

  /** Content beat a playing launcher clip is at, NaN when it does not play or is unknown (also on the first call for a clip). */
  static double launcherBeat(Object clip) {
    // shortcut: watches one clip at a time and keeps the last listener after the panel closes, add a release call when a second caller appears
    try {
      zqu z = Glue.content(clip) instanceof bitwig.obf.q3A q && q.BBg() instanceof zqu x ? x : null;
      if (z != watched) {
        zqu old = watched;
        watched = null;
        if (old != null) try { old.ymo(WATCH); } catch (Throwable e) { Glue.log("play position, old listener: " + e); }
        if (z != null) { z.Bqk(WATCH); watched = z; }
      }
      double b = z == null ? -1 : z.Q1();
      return b >= 0 ? b : Double.NaN;
    } catch (Throwable e) { Glue.log("launcher play position: " + e); return Double.NaN; }
  }

  /** The first arranger clip of `track` other than `self` that overlaps [from, to), or null. */
  private static Object inRange(Object track, Object self, double from, double to) {
    for (Object c : Glue.arrangerClips(track))
      if (c != self && Glue.timelineStart(c) < to - 1e-6 && Glue.timelineEnd(c) > from + 1e-6) return c;
    return null;
  }

  private static void logBeyond(Object clip) {
    try {
      var pr = Glue.pianoRollClip(clip);
      if (pr == null) return;
      double end = Glue.loopEnd(clip);
      int n = 0;
      for (var note : pr.notesBetween(end - 1e-6, 1e6)) if (note.start() >= end - 1e-6) n++;
      if (n > 0) Glue.log("resize clip: " + n + " notes start beyond the new end; Bitwig keeps them in the clip, unplayed");
    } catch (Throwable e) { Glue.log("resize clip, notes beyond the end: " + e); }
  }
}
