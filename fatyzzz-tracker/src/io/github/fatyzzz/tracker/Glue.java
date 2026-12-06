package io.github.fatyzzz.tracker;

import bitwig.obf.ISb; // a track's note preview player: beI(ch,key,vel) start, Gef(ch,key,rel) stop, beI() stop all
import bitwig.obf.OnD; // the transport
import bitwig.obf.Pb; // clip content (what piano-roll-framework wraps)
import bitwig.obf.aCG; // a project window's document controller
import bitwig.obf.drf; // the application; EO().asyncExec = UI thread
import bitwig.obf.eOj; // an arranger clip; qVz() its content
import bitwig.obf.gZu; // a timeline event; ie() its start, QfO() its document
import bitwig.obf.TKq; // a clip; Xit() loop on, vce() loop region
import bml.pianoroll.Clip;
import bml.pianoroll.PianoRoll;
import com.bitwig.flt.app.Hvv; // the application controller; mEL() the instance, cCV() the active window

/** Everything that touches Bitwig's obfuscated classes (mac 6.1.7 names). UI thread only. */
final class Glue {
  private Glue() {}

  private static final java.util.Map<String, long[]> SEEN = new java.util.HashMap<>(); // message -> {last print ms, dropped since}

  /** A message repeating within a minute (an error on every frame or note) prints once; its next print carries the count. */
  static synchronized void log(String s) {
    long now = System.currentTimeMillis();
    if (SEEN.size() > 200) SEEN.clear();
    long[] e = SEEN.computeIfAbsent(s, k -> new long[2]);
    if (now - e[0] < 60_000) { e[1]++; return; }
    print(e[1] > 0 ? s + " (x" + (e[1] + 1) + ")" : s);
    e[0] = now;
    e[1] = 0;
  }

  private static void print(String s) {
    try { bml.api.Bml.mod(Options.MOD_ID).log(s); } catch (Throwable t) { System.err.println("[tracker] " + s); }
  }

  /** Logs only with Settings > Mods > fatyzzz Tracker > Debug log on (off by default); a trace, so repeats stay. */
  static void debug(String s) {
    if (Options.debug) print(s);
  }

  /** Runs a handler Bitwig calls (mouse, wheel, menu, action, key, listener): nothing it throws may reach Bitwig. */
  static void guard(String where, Runnable r) {
    try { r.run(); } catch (Throwable t) { log(where + ": " + t); }
  }

  static void ui(Runnable r) {
    drf.EO().asyncExec(() -> guard("ui task", r));
  }

  /** The focused window's project. */
  static aCG project() {
    var w = Hvv.mEL().cCV();
    return w == null ? null : w.Hqm();
  }

  /** The project `clip` lives in: with two projects open the focused window may show the other one. */
  static aCG project(Object clip) {
    try {
      aCG p = clip instanceof gZu g && g.QfO() != null ? Hvv.mEL().beI(g.QfO()) : null;
      if (p != null) return p;
    } catch (Throwable t) { }
    return project();
  }

  static OnD transport() { return transport(null); }

  static OnD transport(Object clip) {
    aCG p = project(clip);
    return p == null ? null : p.byf().XzC();
  }

  static double tempo() { return playTempo(null); }

  /** Tempo in BPM at the play position of the clip's project; 120 if unknown. */
  static double playTempo(Object clip) {
    OnD t = transport(clip);
    return t == null ? 120 : tempoAt(t, t.bcT().getDoubleValue());
  }

  /** Tempo where an arranger clip starts (what an export of it should carry); at the play position for any other clip. */
  static double tempo(Object clip) {
    OnD t = transport(clip);
    if (t == null) return 120;
    boolean arranger = clip != null && arrangerClips(trackOf(clip)).contains(clip);
    return tempoAt(t, arranger ? timelineStart(clip) : t.bcT().getDoubleValue());
  }

  /** Through the tempo map (OnD.BBg: beats to seconds). */
  private static double tempoAt(OnD t, double b) {
    double spb = t.BBg(b + 1) - t.BBg(b);
    return spb > 0 ? 60 / spb : 120;
  }

  /** The clips (BVS) shown in the arranger and launcher detail editors; null when none. */
  static Object arrangerDetailClip() {
    aCG p = project();
    return p == null ? null : p.fmw().MgQ().MgQ().Gtm().getValue();
  }

  static Object launcherDetailClip() {
    aCG p = project();
    return p == null ? null : p.qJX().MgQ().Gtm().getValue();
  }

  /** A clip's note content, or null. */
  static Pb content(Object clip) {
    if (clip instanceof Pb p) return p;
    if (clip instanceof eOj a) return a.qVz();
    return null;
  }

  static Clip pianoRollClip(Object clip) {
    // an audio clip (oFQ) is a Pb too, but holds no notes: only an instrument note clip (QJG) is editable
    return content(clip) instanceof bitwig.obf.QJG c ? PianoRoll.clip(c) : null;
  }

  /** Start of a clip on its timeline (arranger beats for an arranger clip; DrA, a Pb, in 6.1.7), NaN if unknown. */
  static double timelineStart(Object clip) {
    return clip instanceof gZu g ? g.ie() : Double.NaN;
  }

  /** Arranger beat where a clip ends, NaN if unknown. */
  static double timelineEnd(Object clip) {
    return clip instanceof bitwig.obf.tMw d ? timelineStart(clip) + d.ckt() : Double.NaN;
  }

  /** Arranger beat where content beat `b` of an arranger clip first plays (clip offset and loop applied); NaN if unknown. */
  static double toTimeline(Object clip, double b) {
    double s = timelineStart(clip), off = playStart(clip);
    if (Double.isNaN(s)) return Double.NaN;
    if (b >= off - 1e-9) return s + b - off;
    // before the offset: only reachable through the loop
    if (clip instanceof TKq k && k.Xit() && k.vce() != null) {
      double ls = k.vce().ie(), ll = k.vce().ckt();
      if (ll > 0 && b >= ls - 1e-9) return s + (ls + ll - off) + (b - ls);
    }
    return Double.NaN;
  }

  /** Content beat a clip plays at arranger beat `t` (offset and loop applied); NaN outside the clip. */
  static double toContent(Object clip, double t) {
    double s = timelineStart(clip);
    if (Double.isNaN(s) || !(clip instanceof bitwig.obf.tMw d)) return Double.NaN;
    double at = t - s;
    if (at < -1e-9 || at >= d.ckt() - 1e-9) return Double.NaN;
    return contentBeat(clip, at);
  }

  /** Content beat `at` beats after the clip starts playing: offset, then wrapped into the loop. */
  static double contentBeat(Object clip, double at) {
    double beat = at + playStart(clip);
    if (clip instanceof TKq k && k.Xit() && k.vce() != null) {
      double ls = k.vce().ie(), ll = k.vce().ckt();
      if (ll > 0 && beat >= ls + ll) beat = ls + (beat - ls) % ll;
    }
    return beat;
  }

  /** Length the pattern should cover in content beats: the clip's duration or its loop region end. */
  static double length(Object clip) {
    double len = clip instanceof bitwig.obf.tMw d ? d.ckt() : 0;
    if (clip instanceof TKq t && t.Xit() && t.vce() != null) len = Math.max(len, t.vce().ie() + t.vce().ckt());
    return len;
  }

  /** Content beat after which the clip plays nothing: its offset + duration, or the loop end when that comes first. */
  static double loopEnd(Object clip) {
    double end = playStart(clip) + (clip instanceof bitwig.obf.tMw d ? d.ckt() : 0);
    if (clip instanceof TKq t && t.Xit() && t.vce() != null) end = Math.min(end, t.vce().ie() + t.vce().ckt());
    return end;
  }

  static String trackName(Object clip) {
    try {
      Object t = content(clip).cdX().GwM();
      return t instanceof bitwig.obf.PiT p ? p.cb_() : String.valueOf(t);
    } catch (Throwable e) { return "?"; }
  }

  static String clipName(Object clip) {
    try { return clip instanceof bitwig.obf.BVS b ? b.dH_() : "?"; } catch (Throwable e) { return "?"; }
  }

  /** delay = beats from the row start to the note, length = the note's own length in beats. */
  interface RowNote { void play(ISb player, int channel, int key, double velocity, double delay, double length); }

  /**
   * Every arranger note starting in [from, to) beats on every track of `clip`'s project (also inside groups) that
   * `skip` does not refuse, handed out with its track's preview player. Muted clips and muted notes stay silent, as in Bitwig.
   * Maps the beat into each clip by hand: Bitwig's playback walk (v3r.Gef(.., ckR, RYp, ee)) reported no notes when
   * tried live.
   */
  static void notesStarting(Object clip, double from, double to, java.util.function.Predicate<Object> skip, RowNote out) {
    for (bitwig.obf.PiT t : tracks(clip)) {
      if (skip.test(t)) continue;
      for (Object ev : (java.util.List<?>) t.CGR().beI()) {
        if (!(ev instanceof gZu g) || !(ev instanceof bitwig.obf.tMw d)) continue;
        double at = from - g.ie();
        if (at < -1e-9 || at >= d.ckt() - 1e-9) continue;
        clipNotes(t, ev, at, to - from, out);
      }
    }
  }

  /** Launcher scene index (slot) holding `clip`, -1 if none. */
  static int sceneIndex(Object clip) {
    // Bitwig's own route (Wg.YfP): a launcher clip's parent is its slot, neH() the slot's index in the "slots" list.
    // Not PiT.cBV()/MgQ(i): cBV() is one clip's slot index (Wg.EVg), never a count; MgQ(i) reads the preview_slots list.
    try { return clip instanceof TKq k && k.K_() instanceof bitwig.obf.bYY s ? s.neH() : -1; } catch (Throwable e) { return -1; }
  }

  /** Every note starting `at` beats (width `width`) after launch in the clips of launcher scene `scene`, like notesStarting. */
  static void launcherNotesStarting(Object clip, int scene, double at, double width, java.util.function.Predicate<Object> skip, RowNote out) {
    for (bitwig.obf.PiT t : tracks(clip)) {
      if (skip.test(t) || !(sceneClip(t, scene) instanceof TKq c)) continue;
      if (!c.Xit() && at >= length(c) - playStart(c) - 1e-9) continue; // a one-shot clip that has ended
      clipNotes(t, c, at, width, out);
    }
  }

  /** The clip in launcher slot `scene` of a track, or null (empty slot, no such scene, unreadable). */
  static Object sceneClip(Object track, int scene) {
    try {
      if (!(track instanceof bitwig.obf.PiT t) || scene < 0) return null;
      var slot = t.sCA(scene); // the "slots" list; past the last scene it throws, which means no clip
      return slot == null ? null : slot.Ml2();
    } catch (IndexOutOfBoundsException e) { return null;
    } catch (Throwable e) { log("scene clip: " + e); return null; }
  }

  /** A track's launcher clips by scene (null for an empty slot). */
  static java.util.List<Object> launcherClips(Object track) {
    var out = new java.util.ArrayList<Object>();
    if (!(track instanceof bitwig.obf.PiT t)) return out;
    // shortcut: probes slots until Bitwig throws, capped at 1024 scenes; read the scene count once a call for it is known
    try { for (int i = 0; i < 1024; i++) { var slot = t.sCA(i); out.add(slot == null ? null : slot.Ml2()); }
    } catch (IndexOutOfBoundsException e) { // past the last scene
    } catch (Throwable e) { log("launcher clips: " + e); }
    return out;
  }

  /** The track's note clip to show for arranger beat `beat`: the one covering it, else the nearest in time; null if none. */
  static Object arrangerNoteClipNear(Object track, double beat) {
    Object best = null;
    double bestGap = Double.MAX_VALUE;
    for (Object c : arrangerClips(track)) {
      if (pianoRollClip(c) == null) continue; // audio clip
      double gap = Double.isNaN(beat) ? 0 : Math.max(0, Math.max(timelineStart(c) - beat, beat - timelineEnd(c) + 1e-6));
      if (gap < bestGap) { best = c; bestGap = gap; }
    }
    return best;
  }

  /** The track's launcher note clip in `scene`, else in the nearest scene that has one; null if none. */
  static Object launcherNoteClipNear(Object track, int scene) {
    Object best = null;
    java.util.List<Object> cs = launcherClips(track);
    for (int i = 0; i < cs.size(); i++)
      if (cs.get(i) != null && pianoRollClip(cs.get(i)) != null && (best == null || Math.abs(i - scene) < Math.abs(cs.indexOf(best) - scene))) best = cs.get(i);
    return best;
  }

  /** A track's preview player, or null. */
  static ISb trackPlayer(Object track) {
    try { return track instanceof bitwig.obf.PiT t ? t.mEL().ckt() : null; } catch (Throwable e) { log("track player: " + e); return null; }
  }

  private static void clipNotes(bitwig.obf.PiT t, Object clip, double at, double width, RowNote out) {
    Clip c = muted(clip) || muted(content(clip)) ? null : pianoRollClip(clip); // the flag may sit on the arranger event or on its content
    if (c == null) return;
    double beat = contentBeat(clip, at);
    ISb player = null;
    for (var n : c.notesBetween(beat - 1e-6, beat + width)) {
      if (n.start() < beat - 1e-9 || n.start() >= beat + width - 1e-9 || muted(n.bitwigNote())) continue;
      if (player == null) player = t.mEL().ckt();
      out.play(player, n.channel(), n.key(), n.velocity(), Math.max(0, n.start() - beat), n.end() - n.start());
    }
  }

  /** The mute flag of a clip or a note (tYX is a base class of both). */
  private static boolean muted(Object clipOrNote) {
    return clipOrNote instanceof bitwig.obf.tYX m && m.WYl();
  }

  /** Every track that holds clips, in arranger order, including tracks inside (nested) groups; `clip` picks the project. */
  private static java.util.List<bitwig.obf.PiT> tracks(Object clip) {
    var out = new java.util.ArrayList<bitwig.obf.PiT>();
    aCG w = project(clip);
    if (w != null && w.byf() instanceof com.bitwig.flt.document.core.master.CmH p && p.svk() != null) collect(p.svk(), out);
    return out;
  }

  private static void collect(com.bitwig.flt.document.core.master.wDt group, java.util.List<bitwig.obf.PiT> out) {
    for (int i = 0; i < group.qaW(); i++) {
      Object c = group.VNw(i);
      if (c instanceof bitwig.obf.PiT t) out.add(t);
      if (c instanceof com.bitwig.flt.document.core.master.wDt g) collect(g, out); // a group track: walk its children
    }
  }

  /** Where a clip starts playing inside its content (the clip's offset), 0 if unknown. */
  static double playStart(Object clip) {
    try { return clip instanceof TKq k ? k.LYs().np2().ie() : 0; } catch (Throwable e) { return 0; }
  }

  static String name(Object track) {
    try { return track instanceof bitwig.obf.PiT p ? p.cb_() : String.valueOf(track); } catch (Throwable e) { return "?"; }
  }

  /** A track's colour as 0xRRGGBB, or -1. */
  static int trackColour(Object track) {
    try { return track instanceof bitwig.obf.PiT p ? Theme.rgb(p.Bqd().beI()) : -1; } catch (Throwable e) { return -1; }
  }

  /** The track (PiT) owning a clip, or null. */
  static Object trackOf(Object clip) {
    try { return content(clip).cdX().GwM(); } catch (Throwable e) { return null; }
  }

  static java.util.List<Object> trackList() { return trackList(null); }

  /** The tracks of the project `clip` lives in. */
  static java.util.List<Object> trackList(Object clip) { return new java.util.ArrayList<>(tracks(clip)); }

  /** A track's arranger clips sorted by start. */
  static java.util.List<Object> arrangerClips(Object track) {
    var out = new java.util.ArrayList<Object>();
    if (track instanceof bitwig.obf.PiT t)
      for (Object ev : (java.util.List<?>) t.CGR().beI()) if (ev instanceof gZu && ev instanceof bitwig.obf.tMw) out.add(ev);
    out.sort(java.util.Comparator.comparingDouble(o -> ((gZu) o).ie()));
    return out;
  }

  /** The track's arranger clip covering arranger beat `beat` (it may start earlier), or null. */
  static Object arrangerClipAt(Object track, double beat) {
    for (Object c : arrangerClips(track)) {
      double start = ((gZu) c).ie();
      if (beat >= start - 1e-6 && beat < start + ((bitwig.obf.tMw) c).ckt() - 1e-6) return c;
    }
    return null;
  }

  /** Selects the track in Bitwig like a click on its header (what a controller's selectInEditor does). */
  static void selectTrack(Object track) {
    if (!(track instanceof bitwig.obf.PiT t)) return;
    try { t.z3j().vNR().ymo().unz((com.bitwig.ramona.core.IqI) (Object) t); } catch (Throwable e) { log("select track: " + e); }
  }

  /** The preview player of the track owning this clip. */
  static ISb player(Object clip) {
    Pb c = content(clip);
    return c == null ? null : c.cdX().GwM().mEL().ckt();
  }

  // ---------------- per-note extras (pan, timbre, pressure, chance, mute) ----------------

  /** A note's extra columns, read from Bitwig's note (c1N); null when unreadable. */
  static io.github.fatyzzz.tracker.core.TNoteX noteExtras(Object bitwigNote) {
    if (!(bitwigNote instanceof bitwig.obf.c1N n)) return null;
    try {
      return new io.github.fatyzzz.tracker.core.TNoteX(expr(n, bitwig.obf.sre.MgQ), expr(n, bitwig.obf.sre.BBg),
          expr(n, bitwig.obf.sre.beI), n.kwH(), n.WYl());
    } catch (Throwable t) { log("note extras: " + t); return null; }
  }

  /** Value of a note expression lane at its first point (a curve has more, see curves()), 0 without one. */
  private static double expr(bitwig.obf.c1N n, bitwig.obf.sre kind) {
    var lane = n.EVg().Gef(kind, false);
    if (!(lane instanceof bitwig.obf.JrA j)) return 0;
    var pts = j.beI();
    return pts.isEmpty() ? 0 : ((bitwig.obf.g13) pts.get(0)).beI();
  }

  static final int CURVE_PAN = 1, CURVE_TIMBRE = 2, CURVE_PRESSURE = 4;

  /**
   * Which expressions of a note are a drawn curve (more than one value), as CURVE_* bits; 0 when unreadable. The
   * columns show only the first point, and writing a value through setNoteExtras flattens the curve.
   */
  static int curves(Object bitwigNote) {
    if (!(bitwigNote instanceof bitwig.obf.c1N n)) return 0;
    try {
      return (curve(n, bitwig.obf.sre.MgQ) ? CURVE_PAN : 0) | (curve(n, bitwig.obf.sre.BBg) ? CURVE_TIMBRE : 0)
          | (curve(n, bitwig.obf.sre.beI) ? CURVE_PRESSURE : 0);
    } catch (Throwable t) { log("note curves: " + t); return 0; }
  }

  private static boolean curve(bitwig.obf.c1N n, bitwig.obf.sre kind) {
    if (!(n.EVg().Gef(kind, false) instanceof bitwig.obf.JrA j)) return false;
    var pts = j.beI();
    for (Object p : pts) if (((bitwig.obf.g13) p).beI() != ((bitwig.obf.g13) pts.get(0)).beI()) return true;
    return false;
  }

  // ---------------- track mute / solo: Bitwig's own, so the mixer and the tracker always agree ----------------

  private static bitwig.obf.ZWV mixer(Object track) { return track instanceof bitwig.obf.yzh t ? t.LYs() : null; }

  static boolean trackMuted(Object track) {
    try { var m = mixer(track); return m != null && m.Bqk().GwM().getBoolValue(); } catch (Throwable t) { log("track mute: " + t); return false; }
  }

  static boolean trackSolo(Object track) {
    try { var m = mixer(track); return m != null && m.tWW(); } catch (Throwable t) { log("track solo: " + t); return false; }
  }

  /** Flips Bitwig's mute (solo = false) or solo of a track, as one undo step. */
  static void toggleTrack(Object track, boolean solo) {
    try {
      var m = mixer(track);
      if (m == null) return;
      var change = new com.bitwig.flt.document.core.master.dEy();
      if (!change.beI((com.bitwig.ramona.core.ytz) track, solo ? "Solo Track" : "Mute Track")) return;
      try { if (solo) m.beI(false); else m.Bqk().GwM().setBoolValue(!m.Bqk().GwM().getBoolValue()); } finally { change.Gef(); }
    } catch (Throwable t) { log("track " + (solo ? "solo: " : "mute: ") + t); }
  }

  // ---------------- Fx: the clip's command text and the note properties derived from it ----------------

  /** The clip's hidden `keywords` string (saved with the project, not in undo), where the tracker keeps its Fx text. */
  static String keywords(Object clip) {
    try { return clip instanceof bitwig.obf.ogn c ? c.FA2() : ""; } catch (Throwable t) { log("read fx text: " + t); return ""; }
  }

  /** False when Bitwig refused; the text then lives only until the clip is reloaded. */
  static boolean setKeywords(Object clip, String text) {
    if (!(clip instanceof bitwig.obf.ogn c)) return false;
    try {
      if (text.equals(c.FA2())) return true;
      var change = new com.bitwig.flt.document.core.master.dEy();
      if (!change.beI((com.bitwig.ramona.core.ytz) clip, "Tracker: Fx")) { log("write fx text: Bitwig refused the undo step"); return false; }
      try { c.Gef(text); } finally { if (!change.Gef()) log("write fx text: Bitwig refused to finish the undo step"); }
      return true;
    } catch (Throwable t) { log("write fx text: " + t); return false; }
  }

  private static bitwig.obf.sre laneKind(int kind) {
    return kind == io.github.fatyzzz.tracker.core.Change.LANE_TRANSPOSE ? bitwig.obf.sre.Gef
        : kind == io.github.fatyzzz.tracker.core.Change.LANE_GAIN ? bitwig.obf.sre.sCA : bitwig.obf.sre.MgQ;
  }

  /** True when the note already has what a repeat or lane change asks for: derived Fx is written again after every
   *  edit, and an undo step must only appear when something changes. */
  private static boolean same(bitwig.obf.c1N n, io.github.fatyzzz.tracker.core.Change ch) {
    try {
      if (ch instanceof io.github.fatyzzz.tracker.core.Change.SetRepeat r)
        return r.count() <= 0 ? !n.IvP() || n.neH() == 0 : n.IvP() && n.neH() == r.count() && Math.abs(n.ymo() - r.velEnd()) < 1e-6;
      if (ch instanceof io.github.fatyzzz.tracker.core.Change.SetLane l) {
        java.util.List<?> pts = n.EVg().Gef(laneKind(l.kind()), false) instanceof bitwig.obf.JrA j ? j.beI() : java.util.List.of();
        if (pts.size() != l.times().size()) return false;
        for (int i = 0; i < pts.size(); i++) {
          bitwig.obf.g13 g = (bitwig.obf.g13) pts.get(i);
          if (Math.abs(g.ie() - l.times().get(i)) > 1e-4 || Math.abs(g.beI() - l.values().get(i)) > 1e-4) return false;
        }
        return true;
      }
    } catch (Throwable t) { log("compare fx: " + t); }
    return false;
  }

  /** Writes extras changes ({bitwig note, Change}) as one undo step, through Bitwig's own extension-API note objects. */
  static void setNoteExtras(java.util.List<Object[]> ops, String label) {
    ops = ops.stream().filter(o -> !same((bitwig.obf.c1N) o[0], (io.github.fatyzzz.tracker.core.Change) o[1])).toList();
    if (ops.isEmpty()) return;
    var none = com.bitwig.extension.api.project.parameter.Unit.NONE;
    var change = new com.bitwig.flt.document.core.master.dEy();
    if (!change.beI((com.bitwig.ramona.core.ytz) ops.get(0)[0], label)) throw new IllegalStateException("Bitwig refused the undo step");
    try {
      for (Object[] o : ops) {
        var api = new com.bitwig.flt.document.api.document.ApiInstrumentNoteEvent((bitwig.obf.c1N) o[0]);
        switch ((io.github.fatyzzz.tracker.core.Change) o[1]) {
          case io.github.fatyzzz.tracker.core.Change.SetPan c -> api.getPan().setValue(c.pan(), none);
          case io.github.fatyzzz.tracker.core.Change.SetTimbre c -> api.getTimbre().setValue(c.timbre(), none);
          case io.github.fatyzzz.tracker.core.Change.SetPressure c -> api.getPressure().setValue(c.pressure(), none);
          case io.github.fatyzzz.tracker.core.Change.SetChance c -> api.setChance(c.chance());
          case io.github.fatyzzz.tracker.core.Change.SetRepeat c -> { // count 0 = Bitwig's own "no repeats"
            bitwig.obf.c1N n = (bitwig.obf.c1N) o[0];
            if (c.count() > 0) n.byf(true);
            n.gNZ(Math.max(0, c.count()));
            n.ymo(0.0); // even slices
            n.MgQ(c.count() > 0 ? c.velEnd() : 0); // velocity ramp
          }
          case io.github.fatyzzz.tracker.core.Change.SetLane c -> { // the raw lane: the API's setEvents rescales the values
            bitwig.obf.c1N n = (bitwig.obf.c1N) o[0];
            if (n.EVg().Gef(laneKind(c.kind()), !c.times().isEmpty()) instanceof bitwig.obf.aOd lane) {
              lane.qVz();
              for (int i = 0; i < c.times().size(); i++) lane.beI(c.times().get(i), c.values().get(i));
            }
          }
          case io.github.fatyzzz.tracker.core.Change.SetMute c -> api.setIsMuted(c.mute());
          default -> { }
        }
      }
    } finally {
      if (!change.Gef()) log(label + ": Bitwig refused to finish the undo step");
    }
  }
}
