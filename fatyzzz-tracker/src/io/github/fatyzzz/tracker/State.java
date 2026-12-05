package io.github.fatyzzz.tracker;

import io.github.fatyzzz.tracker.core.Audition;
import io.github.fatyzzz.tracker.core.Change;
import io.github.fatyzzz.tracker.core.Placed;
import io.github.fatyzzz.tracker.core.Selection;
import java.util.ArrayList;
import java.util.List;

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
    if (anchorCol != col || anchorSub == 0 || sub == 0) return Selection.cells(anchorRow, anchorCol, row, col);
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
    if (multi && !arranger && clip != null) status = "all tracks needs an arranger clip";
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
    int rows = Math.max(lpb * 4, (int) Math.ceil(beats / rowBeats - 1e-9));
    if (beats == 0) rows = lpb * 16;
    for (Lane l : ls) { l.build(rowBeats, rows); l.save(); }
    Object keep = L().track;
    lanes = ls;
    lane = bound;
    for (int i = 0; i < ls.size(); i++) if (keep != null && ls.get(i).track == keep) lane = i;
    Lane b = lanes.get(bound);
    title = clip == null ? NO_CLIP : b.prClip == null ? NOT_NOTES : b.name + " / " + Glue.clipName(clip);
    row = Math.max(0, Math.min(row, rows - 1));
    col = Math.min(col, L().columns() - 1);
    sub = Math.min(sub, L().lastSub());
    if (anchorRow >= rows) anchorRow = -1;
    repaint();
  }

  /** Moves to another lane (multi-track view) or binds the neighbour track's clip at the same time. */
  void switchTrack(int d) {
    anchorRow = -1;
    if (lanes.size() > 1) {
      lane = Math.floorMod(lane + d, lanes.size());
      col = Math.min(col, L().columns() - 1);
      sub = Math.min(sub, L().lastSub());
      Glue.selectTrack(L().track);
      return;
    }
    List<Object> ts = Glue.trackList(clip);
    if (clip == null) { // nothing in the detail editor: start at the first clip of the first (or last) track that has one
      for (int k = 0; k < ts.size(); k++) {
        Object t = ts.get(d > 0 ? k : ts.size() - 1 - k);
        List<Object> cs = Glue.arrangerClips(t);
        if (!cs.isEmpty()) { bind(cs.get(0), true); Glue.selectTrack(t); return; }
      }
      status = "no clips in the arranger yet";
      return;
    }
    if (!arranger) { status = "switching tracks works with arranger clips only"; return; }
    int i = ts.indexOf(Glue.trackOf(clip));
    double start = Glue.timelineStart(clip);
    for (int k = 1; k < ts.size(); k++) {
      Object t = ts.get(Math.floorMod(i + d * k, ts.size()));
      Object c = Glue.arrangerClipAt(t, start);
      if (c != null) { bind(c, true); Glue.selectTrack(t); return; }
    }
    status = "no other track has a clip here";
  }

  /** Next / previous arranger clip on the current track (pattern chain); false (and a status) at the end of the chain. */
  boolean chain(int d) {
    Lane l = L();
    if (!l.arranger || l.clip == null || l.track == null) { status = "clip chaining needs an arranger clip"; return false; }
    List<Object> cs = Glue.arrangerClips(l.track);
    int i = cs.indexOf(l.clip) + d;
    if (i < 0 || i >= cs.size() || cs.indexOf(l.clip) < 0) { status = d > 0 ? "last clip on this track" : "first clip on this track"; return false; }
    Object next = cs.get(i);
    if (multi) { clip = next; arranger = true; reload(); } else bind(next, true);
    row = d > 0 ? 0 : rows() - 1;
    return true;
  }

  // ---------------- edits ----------------

  void apply(List<Change> changes, String label) { applyTo(L(), changes, null, label); }

  void apply(Placed p, String label) { applyTo(L(), p.changes(), p.addColumns(), label); }

  private void applyTo(Lane l, List<Change> changes, List<Integer> addColumns, String label) {
    if (!edit) { status = EDIT_OFF; return; }
    String err = l.apply(changes, addColumns, label);
    status = err;
    reload();
  }

  double rowTimeline(int r) { return L().rowTimeline(r); }
}
