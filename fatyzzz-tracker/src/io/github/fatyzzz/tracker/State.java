package io.github.fatyzzz.tracker;

import io.github.fatyzzz.tracker.core.Audition;
import io.github.fatyzzz.tracker.core.Block;
import io.github.fatyzzz.tracker.core.BlockEdits;
import io.github.fatyzzz.tracker.core.Change;
import io.github.fatyzzz.tracker.core.Placed;
import io.github.fatyzzz.tracker.core.Selection;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * What the tracker shows and edits: one lane per track (several side by side in multi-track view), the cursor,
 * the selection and the user settings. UI thread.
 */
final class State {
  private final Runnable repaint;
  final Player play = new Player(this);

  // binding: the detail editor's clip, or a clip picked with track switching
  Object clip;
  private Object lastArr, lastLaunch;
  boolean arranger;
  List<Lane> lanes = List.of(new Lane(null, null, false));
  int lane, firstLane; // cursor lane, leftmost lane on screen
  String title = NO_CLIP;
  static final String NO_CLIP = "no clip: click a note clip", NOT_NOTES = "audio clip: notes cannot be written here";
  private Lane.View boundView; // view state of the bound clip: LPB lives there

  // cursor, selection and settings
  int row, col, sub, top, playRow = -1;
  int octave = Options.octave, step = Options.step, lpb = Options.lpb;
  int anchorRow = -1, anchorCol, anchorSub; // selection anchor in the current lane; -1 = no selection
  double velocity = 100 / 127.0;
  boolean follow = true, free, choke = Options.choke, edit = Options.editOnStart, nextNote, multi, recording;
  io.github.fatyzzz.tracker.core.Scale scale; // null = no scale: Shift+note key inserts its chord, Cmd+F1/F2 move in the scale
  Audition.Length length = Audition.Length.UNTIL_NEXT;
  String status = "";
  boolean help; // the `?` key list is shown over the grid
  boolean chainPlay; // Free play runs on through the touching clips of the track
  int loopFrom = -1, loopTo = -1; // Free play loops rows loopFrom..loopTo (both included); -1 = the whole pattern
  int channel; // MIDI channel 0-15 of typed notes
  static final int NEW_BARS = 4; // length of a new pattern, the size the empty panel shows
  static final String EDIT_OFF = "EDIT is off: keys only play (Esc turns it on)";

  State(Runnable repaint) { this.repaint = repaint; }

  void repaint() { repaint.run(); }

  Lane L() { return lanes.get(Math.min(lane, lanes.size() - 1)); }

  int rows() { return L().pat.rows(); }

  // ---------------- selection ----------------

  /** The selection, or null: one sub-column (Vel, Dly...) when it stays in one column and both ends are on it, else
   *  whole cells, as the painter shows it. */
  Selection selection() {
    if (anchorRow < 0) return null;
    if (anchorCol != col || anchorSub == 0 || sub == 0 || L().isFx(col)) return Selection.cells(anchorRow, anchorCol, row, col);
    Lane l = L();
    return new Selection(anchorRow, anchorCol, l.selSub(anchorSub), row, col, l.selSub(sub));
  }

  /** Selection or, without one, the cursor cell. */
  Selection target() {
    Selection s = selection();
    return s != null ? s : Selection.cell(row, col);
  }

  /** Before a cursor move: Shift starts or keeps a selection, a plain move drops it. */
  void select(boolean extend) {
    if (!extend) anchorRow = -1;
    else if (anchorRow < 0) { anchorRow = row; anchorCol = col; anchorSub = sub; }
  }

  // ---------------- binding ----------------

  private boolean lookupLogged;

  /** Binds whichever detail-editor clip (arranger or launcher) changed last; unbinds a clip that was deleted. */
  void bindToDetailEditor() {
    Object a = null, l = null;
    try { a = Glue.arrangerDetailClip(); } catch (Throwable t) { lookupFailed("arranger", t); }
    try { l = Glue.launcherDetailClip(); } catch (Throwable t) { lookupFailed("launcher", t); }
    Object pick = clip;
    // the detail editor let go of the clip we took from it (project closed), or the clip was deleted; a clip bound by
    // track switching stays while the detail editor is empty
    if (a == null && l == null && (clip == lastArr || clip == lastLaunch) || clip != null && gone(clip)) pick = null;
    if (l != lastLaunch && l != null) pick = l; // the one that changed last wins
    if (a != lastArr && a != null) pick = a;
    if (pick == null) pick = a != null ? a : l;
    if (pick != null && gone(pick)) pick = null;
    lastArr = a;
    lastLaunch = l;
    if (pick != clip) bind(pick, pick != null && pick == a);
  }

  private void lookupFailed(String which, Throwable t) {
    if (!lookupLogged) Glue.log("detail editor " + which + " clip unreadable (logged once): " + t);
    lookupLogged = true;
  }

  /** The clip left its track (deleted, or its track is gone). */
  private boolean gone(Object c) {
    if (Glue.content(c) == null) return false; // audio clip: it has no note content to find its track by
    Object t = Glue.trackOf(c);
    if (t == null) return true;
    return c == clip && arranger && !Glue.arrangerClips(t).contains(c);
  }

  void bind(Object c, boolean arr) {
    for (Lane l : lanes) l.save(); // mute/solo clicks since the last reload
    clip = c;
    arranger = arr;
    Glue.debug("bound " + (clip == null ? "nothing" : Glue.trackName(clip) + " / " + Glue.clipName(clip)));
    lanes = List.of(new Lane(null, null, false)); // the cursor goes to the bound clip's lane
    lane = 0;
    anchorRow = -1;
    loopFrom = loopTo = -1;
    reload();
  }

  /** LPB of the bound clip (F3/F4, the LPB field); kept with the clip. */
  void setLpb(int v) {
    lpb = Math.max(1, Math.min(32, v));
    reload();
  }

  /** Rebuilds the lanes from Bitwig (clip notes, tracks in multi-track view). */
  void reload() {
    Object curTrack = clip == null ? null : Glue.trackOf(clip);
    List<Lane> ls = new ArrayList<>();
    int bound = 0;
    if (multi && arranger && clip != null) {
      // each track shows its clip that covers the bound clip's start, from that beat on
      double start = Glue.timelineStart(clip);
      for (Object t : Glue.trackList(clip)) {
        if (t == curTrack) { bound = ls.size(); ls.add(new Lane(t, clip, true)); continue; }
        Object c = Glue.arrangerClipAt(t, start);
        double off = c == null ? 0 : Glue.toContent(c, start);
        ls.add(new Lane(t, c, true, Double.isNaN(off) ? 0 : off));
      }
    } else if (multi && clip != null) { // launcher: each track shows its clip in the bound clip's scene, from beat 0
      int scene = Glue.sceneIndex(clip);
      for (Object t : Glue.trackList(clip)) {
        if (t == curTrack) { bound = ls.size(); ls.add(new Lane(t, clip, false)); continue; }
        ls.add(new Lane(t, scene < 0 ? null : Glue.sceneClip(t, scene), false));
      }
    }
    if (ls.isEmpty()) ls.add(new Lane(curTrack, clip, arranger));
    else Glue.debug("tracks view: " + ls.size() + " tracks, " + ls.stream().filter(x -> x.clip != null).count() + " with a clip at the bound clip's start");
    // LPB belongs to the bound clip: a change (here or a direct write to lpb) goes into its view, a new clip brings its own
    Lane.View v = ls.get(bound).view;
    if (boundView != null && lpb != (boundView.lpb > 0 ? boundView.lpb : Options.lpb)) boundView.lpb = lpb;
    if (v != boundView) lpb = v.lpb > 0 ? v.lpb : Options.lpb;
    boundView = v;
    double rowBeats = 1.0 / lpb, beats = 0;
    for (Lane l : ls) { l.readNotes(); beats = Math.max(beats, l.wantedBeats()); }
    int rows = Math.max(barRows(), (int) Math.ceil(beats / rowBeats - 1e-9));
    if (beats == 0) rows = barRows() * NEW_BARS;
    for (Lane l : ls) { l.build(rowBeats, rows); l.save(); }
    Object keep = L().track;
    lanes = ls;
    lane = bound;
    for (int i = 0; i < ls.size(); i++) if (keep != null && ls.get(i).track == keep) lane = i;
    Lane b = lanes.get(bound);
    title = clip == null ? NO_CLIP : b.prClip == null ? NOT_NOTES : b.name + " / " + Glue.clipName(clip);
    row = Math.max(0, Math.min(row, rows - 1));
    col = Math.min(col, L().allCols() - 1);
    sub = Math.min(sub, L().lastSub(col));
    if (anchorRow >= rows) anchorRow = -1;
    if (loopTo >= rows) loopFrom = loopTo = -1;
    repaint();
  }

  /** Moves to another lane (multi-track view) or binds the neighbour track's note clip: the one at the bound clip's
   *  start (launcher: scene), else that track's nearest one. Audio-only tracks are passed over; a track with no clip
   *  at all cannot be shown without one, so it is skipped and named in the status. */
  void switchTrack(int d) {
    anchorRow = -1;
    if (lanes.size() > 1) {
      lane = Math.floorMod(lane + d, lanes.size());
      col = Math.min(col, L().allCols() - 1);
      sub = Math.min(sub, L().lastSub(col));
      Glue.selectTrack(L().track);
      return;
    }
    List<Object> ts = Glue.trackList(clip);
    if (clip == null) { // nothing in the detail editor: start at the first clip of the first (or last) track that has one
      for (int k = 0; k < ts.size(); k++) {
        Object t = ts.get(d > 0 ? k : ts.size() - 1 - k);
        Object c = Glue.arrangerNoteClipNear(t, 0);
        if (c != null) { bind(c, true); Glue.selectTrack(t); return; }
      }
      status = "no note clips in the arranger yet";
      return;
    }
    int i = ts.indexOf(Glue.trackOf(clip)), scene = arranger ? 0 : Math.max(0, Glue.sceneIndex(clip));
    // an audio clip has no content to find its track by
    for (int k = 0; i < 0 && k < ts.size(); k++) if (Glue.arrangerClips(ts.get(k)).contains(clip) || Glue.launcherClips(ts.get(k)).contains(clip)) i = k;
    double start = arranger ? Glue.timelineStart(clip) : 0;
    List<String> empty = new ArrayList<>();
    for (int k = 1; k < ts.size(); k++) {
      Object t = ts.get(Math.floorMod(i + d * k, ts.size()));
      // the bound clip's own timeline first; a track with clips only on the other one is still a stop
      Object a = Glue.arrangerNoteClipNear(t, start), l = Glue.launcherNoteClipNear(t, scene), c = arranger ? (a != null ? a : l) : (l != null ? l : a);
      if (c != null) {
        bind(c, c == a);
        Glue.selectTrack(t);
        if (!empty.isEmpty()) status = "skipped " + String.join(", ", empty) + ": no clip there yet";
        return;
      }
      if (Glue.arrangerClips(t).isEmpty() && Glue.launcherClips(t).stream().allMatch(java.util.Objects::isNull)) empty.add(Glue.name(t));
    }
    status = "no other track has a note clip";
  }

  /** Shows another clip: in all-tracks view it becomes the bound clip and the lanes follow, else it is bound. */
  private void open(Object c, boolean arr) {
    if (multi) { clip = c; arranger = arr; reload(); } else bind(c, arr);
  }

  /** Next / previous clip on the current track: the arranger neighbour, or the launcher clip in the next / previous
   *  scene; false (and a status) when there is none. */
  boolean chain(int d) {
    Lane l = L();
    if (l.clip == null || l.track == null) { status = "no clip to step from"; return false; }
    Object next;
    if (l.arranger) {
      List<Object> cs = Glue.arrangerClips(l.track);
      int i = cs.indexOf(l.clip) + d;
      if (i < 0 || i >= cs.size() || cs.indexOf(l.clip) < 0) { status = d > 0 ? "last clip on this track" : "first clip on this track"; return false; }
      next = cs.get(i);
    } else {
      // shortcut: steps to the adjacent scene only, an empty slot stops it; skip empty slots once Glue gives a scene count
      int sc = Glue.sceneIndex(l.clip) + d;
      next = sc < 0 || sc - d < 0 ? null : Glue.sceneClip(l.track, sc);
      if (next == null) { status = "no clip in the " + (d > 0 ? "next" : "previous") + " scene of this track"; return false; }
    }
    open(next, l.arranger);
    row = d > 0 ? 0 : rows() - 1;
    return true;
  }

  /** The run of touching arranger clips (each starts where the one before ends) that holds the cursor lane's clip,
   *  in arranger order; empty without an arranger clip. */
  private List<Object> chainRun() {
    Lane l = L();
    if (!l.arranger || l.clip == null || l.track == null) return List.of();
    List<Object> cs = Glue.arrangerClips(l.track);
    int a = cs.indexOf(l.clip), b = a;
    if (a < 0) return List.of();
    while (a > 0 && touching(cs.get(a - 1), cs.get(a))) a--;
    while (b < cs.size() - 1 && touching(cs.get(b), cs.get(b + 1))) b++;
    return cs.subList(a, b + 1);
  }

  private static boolean touching(Object x, Object y) { return Math.abs(Glue.timelineEnd(x) - Glue.timelineStart(y)) < 1e-6; }

  /** Chain play, at the end of a pass: the next clip of the run, the first after the last; false when the run is one clip. */
  boolean chainNext() {
    List<Object> run = chainRun();
    if (run.size() < 2) return false;
    open(run.get((run.indexOf(L().clip) + 1) % run.size()), true);
    return true;
  }

  /** {index, count} of the cursor lane's clip in its run of touching clips; {0, 0} without an arranger clip. */
  int[] chainPos() {
    List<Object> run = chainRun(); // List.of().indexOf(null) throws, so ask only a non-empty run
    return run.isEmpty() ? new int[] {0, 0} : new int[] {Math.max(0, run.indexOf(L().clip)), run.size()};
  }

  /** Beats in a bar of the bound clip's time signature (4/4 when unknown). */
  double barBeats() {
    int[] ts = Clips.timeSignature(clip);
    return ts == null || ts.length < 2 || ts[0] <= 0 || ts[1] <= 0 ? 4 : ts[0] * 4.0 / ts[1];
  }

  /** Rows in one bar at the current LPB. */
  int barRows() { return Math.max(1, (int) Math.round(lpb * barBeats())); }

  // ---------------- clips: new, clone, length ----------------

  /** A new empty pattern on the cursor lane's track: an empty all-tracks lane gets it at the bound clip's time (launcher:
   *  its scene), a lane with a clip right after it (launcher: the next scene); with nothing bound, the selected track
   *  at the playhead's bar. */
  void newClip() {
    if (!edit) { status = EDIT_OFF; return; }
    boolean arr = clip == null || arranger;
    Object c = make(L(), NEW_BARS * barBeats());
    if (c == null) return;
    int keep = lpb;
    open(c, arr);
    if (lpb != keep) setLpb(keep);
    status = "new pattern: " + NEW_BARS + " bars";
  }

  /** A copy of the cursor lane's clip right after it (launcher: the next scene), with all its notes. */
  void cloneClip() {
    if (!edit) { status = EDIT_OFF; return; }
    Lane l = L();
    if (l.prClip == null) { status = l.clip == null ? "no clip to clone" : NOT_NOTES; return; }
    if (l.offset > 0) { status = "this lane shows the clip from its middle: open the clip itself to clone it"; return; }
    Block all = l.pat.columns() == 0 ? null : BlockEdits.copy(l.pat, Selection.all(l.pat));
    String fxText = Glue.keywords(l.clip);
    Object c = make(l, Glue.length(l.clip));
    if (c == null) return;
    if (!fxText.isEmpty()) Glue.setKeywords(c, fxText); // the Fx text goes with the pattern; the pasted notes then follow it
    int keep = lpb; // the block's rows are at this LPB
    open(c, l.arranger);
    if (lpb != keep) setLpb(keep);
    if (all != null) apply(BlockEdits.paste(L().pat, 0, 0, all, BlockEdits.PasteMode.OVERWRITE), "clone pattern");
    if (status.isEmpty()) status = "pattern cloned";
  }

  /** Makes an empty clip `beats` long where newClip / cloneClip put it; null with a status when it has no room or Bitwig
   *  refused (Clips logs why). */
  private Object make(Lane l, double beats) {
    Object track = l.track != null ? l.track : Clips.selectedTrack(clip);
    if (track == null) { status = "no track for a new clip: select a track first"; return null; }
    if (clip != null && !arranger) {
      Object from = l.clip != null ? l.clip : clip;
      int scene = Glue.sceneIndex(from);
      if (scene < 0) { status = "the clip's scene is unknown"; return null; }
      if (l.clip != null) scene++;
      if (Glue.sceneClip(track, scene) != null) { status = "scene " + (scene + 1) + " of " + Glue.name(track) + " already has a clip"; return null; }
      Object c = Clips.createInSlot(track, scene, beats);
      if (c == null) status = "no clip made (see the log)";
      return c;
    }
    List<Object> cs = Glue.arrangerClips(track);
    double start = l.clip != null ? Glue.timelineEnd(l.clip) : clip != null ? Glue.timelineStart(clip) : playheadBar();
    if (Double.isNaN(start)) { status = "the clip's place in the arranger is unknown"; return null; }
    for (Object c : cs) // Bitwig's insert clears what it covers, so a clip in the way means no
      if (Glue.timelineStart(c) < start + beats - 1e-6 && Glue.timelineEnd(c) > start + 1e-6) {
        status = "no room on " + Glue.name(track) + ": clip \"" + Glue.clipName(c) + "\" is in the way";
        return null;
      }
    Object c = Clips.create(track, start, beats);
    if (c == null) status = "no clip made (see the log)";
    return c;
  }

  /** Arranger beat of the bar the playhead is in (0 when unreadable). */
  private double playheadBar() {
    try {
      bitwig.obf.OnD t = Glue.transport();
      double at = t == null ? 0 : t.bcT().getDoubleValue(), bar = barBeats();
      return Math.max(0, Math.floor(at / bar + 1e-9) * bar);
    } catch (Throwable e) { Glue.log("playhead: " + e); return 0; }
  }

  /** Sets the cursor lane's clip to `bars` bars; refuses to grow into the next arranger clip. */
  void resizeClip(int bars) {
    if (!edit) { status = EDIT_OFF; return; }
    Lane l = L();
    if (l.clip == null) { status = "no clip to resize"; return; }
    if (bars < 1) { status = "a pattern is at least one bar"; return; }
    double beats = bars * barBeats();
    if (l.arranger) {
      double start = Glue.timelineStart(l.clip);
      for (Object c : Glue.arrangerClips(l.track))
        if (c != l.clip && Glue.timelineStart(c) > start + 1e-6 && Glue.timelineStart(c) < start + beats - 1e-6) {
          status = "no room: clip \"" + Glue.clipName(c) + "\" comes next";
          return;
        }
    }
    if (!Clips.setLength(l.clip, beats)) { status = "length not changed (see the log)"; return; }
    status = "pattern is " + bars + (bars == 1 ? " bar" : " bars");
    reload();
  }

  // ---------------- Free play loop, all-tracks solo ----------------

  /** Free play loops the selected rows; without a selection, or with the same rows again, the loop goes off. */
  void loopFromSelection() {
    Selection sel = selection();
    if (sel == null || sel.r0() == loopFrom && sel.r1() == loopTo) {
      status = loopFrom < 0 ? "select rows first (Shift+Up/Down), then loop them" : "loop off";
      loopFrom = loopTo = -1;
      return;
    }
    loopFrom = sel.r0();
    loopTo = Math.min(sel.r1(), rows() - 1);
    status = "Free play loops " + (loopTo - loopFrom + 1) + " rows";
  }

  // ---------------- edits ----------------

  void apply(List<Change> changes, String label) { applyTo(L(), changes, null, label); }

  void apply(Placed p, String label) { applyTo(L(), p.changes(), p.addColumns(), label); }

  private void applyTo(Lane l, List<Change> changes, List<Integer> addColumns, String label) {
    if (!edit) { status = EDIT_OFF; return; }
    String err = l.apply(changes, addColumns, label);
    status = err;
    reload();
    // the Fx text rules its notes: after an edit they follow it again (a typed-over velocity under an M command comes back)
    for (Lane now : lanes) {
      if (now.clip != l.clip || now.offset != l.offset || now.fx.isEmpty() || !err.isEmpty()) continue;
      List<Change> d = io.github.fatyzzz.tracker.core.Fx.derive(now.pat, now::rowFx, 0, now.pat.rows() - 1, "");
      if (!d.isEmpty()) { status = now.apply(d, null, "Fx"); reload(); }
      break;
    }
  }

  /** After an Fx text edit on a lane (its result is the status): the grid is read again. */
  void fx(String err) {
    status = err;
    reload();
  }

  double rowTimeline(int r) { return L().rowTimeline(r); }
}
