package io.github.fatyzzz.tracker;

import bitwig.obf.ISb;
import bitwig.obf.OnD;
import io.github.fatyzzz.tracker.core.Audition;
import io.github.fatyzzz.tracker.core.Fx;
import io.github.fatyzzz.tracker.core.FxCommand;
import io.github.fatyzzz.tracker.core.TNote;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Sound: step audition, held-key audition, Free-mode play and Sync-mode playhead follow. UI thread only.
 * tick() does all the timed work (Free rows, delayed note-ons, note-offs) and books its own next call, so nothing
 * depends on the panel being visible. Bitwig's timed note (ISb.beI(ch,key,vel,rel,ms)) is not used: its timer is
 * shared per track, so notes of different lengths would all stop together.
 */
final class Player {
  /** One note of ours; times are System.nanoTime(). offAt 0 = until its key goes up. pattern = played by the clock. */
  private record Sound(ISb player, int channel, int key, float vel, long onAt, long offAt, boolean pattern, String heldBy) {}

  enum Step { ROW, ALL_TRACKS, COLUMN }

  private static final Set<ISb> TOUCHED = Collections.newSetFromMap(new WeakHashMap<>());
  static final Set<Player> LIVE = Collections.newSetFromMap(new WeakHashMap<>());
  /** Wakes tick(); the thread ends after 10 idle seconds, so a closed panel or project leaves none behind. */
  private static final ScheduledThreadPoolExecutor CLOCK = new ScheduledThreadPoolExecutor(1, r -> {
    Thread t = new Thread(r, "fatyzzz-tracker-clock");
    t.setDaemon(true);
    t.setPriority(Thread.MAX_PRIORITY);
    return t;
  });
  static {
    CLOCK.setKeepAliveTime(10, TimeUnit.SECONDS);
    CLOCK.allowCoreThreadTimeOut(true);
  }

  private final State s;
  private final List<Sound> pending = new ArrayList<>(), sounding = new ArrayList<>(); // waiting for onAt / on now
  private long wakeAt; // nanoTime of the booked tick(), 0 = none
  private boolean bitwigPlayed;

  /** Other files read it and set it false to stop; the clock itself is `running`, cleaned up on the next tick(). */
  volatile boolean freePlaying;
  private boolean running;
  boolean toEnd; // the clock plays from the cursor to the end once (Cmd+Enter), not Free mode's loop
  double freeBpm; // Free mode's own tempo; 0 = follow the project's
  private long due; // nanoTime of the next clock row
  private double beat; // its position in the pattern
  private int clockRow = -1; // row the clock played last

  Player(State s) { this.s = s; LIVE.add(this); }

  // ---------------- notes ----------------

  /** Books a note: on at onAt (at once when that has passed), off at offAt. False without a track player. */
  private boolean add(ISb p, int ch, int key, double vel, long onAt, long offAt, boolean pattern, String heldBy) {
    if (p == null) return false;
    // first sound after silence: only a transport start from here on counts (the panel may have been hidden meanwhile)
    if (sounding.isEmpty() && pending.isEmpty() && !freePlaying) bitwigPlayed = bitwigPlaying();
    Sound snd = new Sound(p, ch, key, (float) vel, onAt, offAt, pattern, heldBy);
    if (onAt > System.nanoTime()) pending.add(snd); else on(snd);
    arm();
    return true;
  }

  private void on(Sound snd) {
    // the same key again on this track: end the older note first, or its note-off would later cut this one
    stop(sounding, x -> x.player() == snd.player() && x.channel() == snd.channel() && x.key() == snd.key());
    try {
      snd.player().beI(snd.channel(), snd.key(), snd.vel());
      TOUCHED.add(snd.player());
      sounding.add(snd);
    } catch (Throwable t) { Glue.log("note on: " + t); }
  }

  /** Note-off for every match; one failing track player must not keep the others sounding. */
  private static void stop(List<Sound> on, Predicate<Sound> which) {
    for (Sound snd : on)
      if (which.test(snd)) try { snd.player().Gef(snd.channel(), snd.key(), 0f); } catch (Throwable t) { Glue.log("note off: " + t); }
    on.removeIf(which);
  }

  private void stop(Predicate<Sound> which) {
    stop(sounding, which);
    pending.removeIf(which);
  }

  void stopAll() { stop(x -> true); }

  /** A typed note: sounds while key `key` (its name) is down. Choke cuts other audition notes, never the clock's. */
  void hold(String key, int pitch, double vel) {
    String k = String.valueOf(key); // never null: a sound without a holder would not end on key-up
    if (s.choke) stop(x -> !x.pattern() && !k.equals(x.heldBy()));
    add(player(s.L()), 0, pitch, vel, 0, 0, false, k);
  }

  /** A lane without a clip sounds on its own track, else on Bitwig's selected track (T031), else as Lane.player() says. */
  private static ISb player(Lane l) {
    if (l.clip == null) {
      ISb p = Glue.trackPlayer(l.track != null ? l.track : Clips.selectedTrack(null));
      if (p != null) return p;
    }
    return l.player();
  }

  private static Object track(Lane l) { return l.track != null ? l.track : Glue.trackOf(l.clip); }

  /** Key up: ends what that key holds; any other key (arrows, Shift) holds nothing. */
  void release(String key) { stop(x -> x.heldBy() != null && x.heldBy().equals(key)); }

  /** Focus left the panel: the key-ups will not arrive. */
  void releaseAll() { stop(x -> x.heldBy() != null); }

  /**
   * Everything that is due: Bitwig's transport starting, clock rows, delayed note-ons, note-offs. Called by the
   * panel's ticker and by our own wake, safe at any time (also hidden or after dispose()).
   */
  void tick() {
    boolean playing = bitwigPlaying();
    if (playing && !bitwigPlayed) { freePlaying = false; stopAll(); } // Bitwig plays the clip now: ours on top doubles it
    bitwigPlayed = playing;
    if (running && !freePlaying) endRun();
    long now = System.nanoTime();
    // a failing row must not take the note-offs below with it
    try { while (freePlaying && now >= due) row(now); } catch (Throwable t) { Glue.log("clock: " + t); endRun(); }
    for (Sound snd : List.copyOf(pending)) {
      if (now < snd.onAt()) continue;
      pending.remove(snd);
      if (snd.offAt() == 0 || now < snd.offAt()) on(snd); // a note that is already over stays silent
    }
    stop(sounding, x -> x.offAt() != 0 && now >= x.offAt());
    arm();
  }

  /** Books the next tick() at the earliest deadline. */
  private void arm() {
    long now = System.nanoTime(), at = freePlaying ? due : Long.MAX_VALUE;
    for (Sound x : pending) at = Math.min(at, x.onAt());
    for (Sound x : sounding) if (x.offAt() != 0) at = Math.min(at, x.offAt());
    if (!sounding.isEmpty()) at = Math.min(at, now + 100_000_000L); // keep watching Bitwig's transport while a key is held
    if (at == Long.MAX_VALUE || wakeAt > now && wakeAt <= at) return; // nothing to do, or a wake is booked early enough
    wakeAt = at;
    CLOCK.schedule(() -> Glue.ui(this::tick), at - now, TimeUnit.NANOSECONDS);
  }

  private boolean bitwigPlaying() {
    try {
      OnD t = Glue.transport(s.clip);
      return t != null && t.QDQ();
    } catch (Throwable e) { return false; }
  }

  // ---------------- tempo ----------------

  /** Free mode's tempo: its own once set, the project's until then. */
  double freeBpm() { return freeBpm > 0 ? freeBpm : Glue.playTempo(s.clip); }

  /** Takes effect on the next row of a running clock. */
  void setFreeBpm(double bpm) { freeBpm = Math.max(20, Math.min(999, bpm)); }

  /** The clock is running (Free play, or play to end). */
  boolean isPlayingFree() { return freePlaying; }

  /** One beat in nanoseconds at the tempo the tracker plays at. */
  private double beatNanos() { return 60e9 / Math.max(1, s.free ? freeBpm() : Glue.playTempo(s.clip)); }

  // ---------------- rows ----------------

  /**
   * Books the notes starting on row r of lane l (col -1 = all) minus muted columns and muted notes, each at its own
   * place inside the row (Dly, off-grid, retriggers). t0 = nanoTime of the row start. The clock plays note lengths
   * as written, cut at `cap`; an audition uses the length mode.
   */
  private int playRow(Lane l, int r, int col, long t0, double beatNs, boolean pattern, long cap) {
    ISb p = null;
    int count = 0;
    for (FxCommand c : l.rowFx(r)) { // the player's own commands: X stops what plays, ZT sets the Free tempo
      if (c.letter() == 'X' && pattern) stop(Sound::pattern);
      if (c.letter() == 'Z' && c.sub() == 'T' && pattern && s.free && c.param() >= 20) setFreeBpm(c.param());
    }
    for (TNote n : Audition.plan(l.pat, r, 1, col, null)) {
      if (pattern && Math.random() >= l.pat.extra(n.id()).chance()) continue; // chance only in playback: an audition always sounds
      if (p == null) p = l.player();
      long on = t0 + (long) (Math.max(0, n.start() - l.pat.rowStart(r)) * beatNs);
      // Fx of the note's rows (R, A, U, D, I, O, Cxy) become plain notes: the player has note on / off only
      List<Fx.Voice> vs = l.fx.isEmpty() ? List.of() : Fx.voices(l.pat, n, l::rowFx);
      boolean plain = vs.size() == 1 && vs.get(0).key() == n.key() && Math.abs(vs.get(0).velocity() - n.velocity()) < 1e-6;
      if (vs.isEmpty() && !l.fx.isEmpty()) continue; // faded or cut to nothing
      if (vs.isEmpty() || plain) {
        double len = pattern ? n.duration() : Audition.length(l.pat, n, s.length, 1);
        if (add(p, n.channel(), n.key(), n.velocity(), on, Math.min(cap, on + Math.max(1, (long) (len * beatNs))), pattern, null)) count++;
      } else {
        for (Fx.Voice v : vs) { // an audition of a note with Fx plays its written length, so the command is heard whole
          long von = on + (long) (v.on() * beatNs);
          if (von < cap && add(p, n.channel(), v.key(), v.velocity(), von, Math.min(cap, on + Math.max(von - on + 1, (long) (v.off() * beatNs))), pattern, null)) count++;
        }
      }
    }
    return count;
  }

  /** Step audition: sound the current row, move the playhead there, advance by the edit step. */
  void stepAudition(Step mode) {
    if (s.choke) stop(x -> !x.pattern());
    s.status = "";
    Lane l = s.L();
    double from = s.rowTimeline(s.row), width = l.pat.rowBeats(), beatNs = beatNanos();
    long now = System.nanoTime();
    Object own = track(l);
    // the cursor's lane plays from the pattern, so its muted columns and the length mode count on all tracks too
    int n = playRow(l, s.row, mode == Step.COLUMN ? s.col : -1, now, beatNs, false, Long.MAX_VALUE);
    if (mode == Step.ALL_TRACKS) {
      boolean asWritten = s.length == Audition.Length.NOTE || s.length == Audition.Length.UNTIL_NEXT;
      int[] others = {0};
      Glue.RowNote out = (p, ch, key, vel, delay, len) -> {
        long on = now + (long) (delay * beatNs);
        if (add(p, ch, key, vel, on, on + Math.max(1, (long) ((asWritten ? len : width) * beatNs)), false, null)) others[0]++;
      };
      int scene = Double.isNaN(from) && l.clip != null ? Glue.sceneIndex(l.clip) : -1;
      Predicate<Object> skip = t -> t == own; // own: already played above, not a second time
      if (!Double.isNaN(from)) Glue.notesStarting(l.clip, from, from + width, skip, out);
      else if (scene >= 0) Glue.launcherNotesStarting(l.clip, scene, l.pat.rowStart(s.row) + l.offset - Glue.playStart(l.clip), width, skip, out);
      else s.status = "all tracks needs an arranger or launcher clip";
      Glue.debug("all tracks row " + s.row + (scene >= 0 ? " in scene " + scene : " at arranger beat " + from) + ": " + n + " notes here, " + others[0] + " on other tracks");
    } else {
      Glue.debug((mode == Step.COLUMN ? "column " + s.col + " " : "") + "row " + s.row + ": " + n + " notes, length " + s.length);
    }
    movePlayhead(s.row);
    int step = Math.max(1, s.step); // Step 0 is for typing chords; Enter still walks
    if (s.row + step >= l.pat.rows() && nextClip()) return; // past the last row: on into the track's next clip
    s.row = Audition.advance(l.pat, s.row, step, true);
  }

  /** On into the track's next arranger clip; without one nothing changes, also not the status line. */
  private boolean nextClip() {
    String status = s.status;
    boolean moved = s.chain(1);
    if (!moved) s.status = status;
    return moved;
  }

  private void movePlayhead(int r) {
    double b = s.rowTimeline(r);
    OnD t = Glue.transport(s.clip);
    if (!Double.isNaN(b) && t != null && !t.QDQ()) t.byf(b);
  }

  static void panic() {
    Glue.debug("panic: all notes off on " + TOUCHED.size() + " track players");
    for (ISb p : List.copyOf(TOUCHED)) try { p.beI(); } catch (Throwable t) { Glue.log("panic: " + t); }
    for (Player p : List.copyOf(LIVE)) {
      p.sounding.clear();
      p.pending.clear();
      p.freePlaying = p.running = false;
      p.clockRow = p.s.playRow = -1;
      p.s.repaint();
    }
  }

  void dispose() {
    freePlaying = running = false;
    stopAll();
    LIVE.remove(this);
  }

  // ---------------- sync follow ----------------

  /** Sync mode, every tick: shows Bitwig's playhead row; the cursor goes along only with Follow on. */
  void followPlayhead() {
    OnD t = Glue.transport(s.clip);
    Lane l = s.L();
    double b = syncBeat(l, t);
    // the playhead ran out of the arranger clip we were following: on into the track's next clip (pattern chain)
    if (Double.isNaN(b) && l.arranger && l.clip != null && s.follow && s.playRow >= 0 && t != null && t.QDQ()
        && t.bcT().getDoubleValue() >= Glue.timelineEnd(l.clip) - 1e-9 && nextClip()) {
      l = s.L();
      b = syncBeat(l, t);
      s.playRow = -1;
    }
    if (Double.isNaN(b)) { // not playing, or playing elsewhere; also a launcher clip whose position is unknown
      if (s.playRow != -1 && !freePlaying) { s.playRow = -1; s.repaint(); }
      return;
    }
    int r = (int) Math.floor(b / l.pat.rowBeats() + 1e-9);
    int pr = r >= 0 && r < l.pat.rows() ? r : -1;
    if (pr != s.playRow) {
      s.playRow = pr;
      if (pr >= 0 && s.follow) s.row = pr;
      Glue.debug("follow: playhead row " + pr);
      s.repaint();
    }
  }

  /** Pattern beat (row 0 = 0) Bitwig plays now in lane l's clip; NaN when stopped, outside the clip or unknown. */
  private static double syncBeat(Lane l, OnD t) {
    try {
      if (t == null || l.clip == null || !t.QDQ()) return Double.NaN;
      double b = (l.arranger ? Glue.toContent(l.clip, t.bcT().getDoubleValue()) : Clips.launcherBeat(l.clip)) - l.offset;
      return b >= -1e-9 ? Math.max(0, b) : Double.NaN;
    } catch (Throwable e) { Glue.log("play position: " + e); return Double.NaN; }
  }

  // ---------------- free play / play to end ----------------

  /** Clock timing, per pass of the pattern: how late each row's notes went out after its deadline. */
  private long lateSum, lateMax, lateRows, dropped;

  void toggleFreePlay() { run(false); }

  /** Cmd+Enter: plays every lane from the cursor row to the end of the pattern once. */
  void playToEnd() { run(true); }

  private void run(boolean once) {
    if (freePlaying) { endRun(); return; }
    if (running) endRun(); // stopped from outside a moment ago, not tidied up yet
    if (bitwigPlaying()) { s.status = "Bitwig is playing: stop it first (Space)"; return; }
    bitwigPlayed = false;
    freePlaying = running = true;
    toEnd = once;
    beat = s.L().pat.rowStart(s.row);
    due = System.nanoTime();
    lateSum = lateMax = lateRows = dropped = 0;
    Glue.debug((once ? "play to end" : "free play") + " from row " + s.row + " at " + 60e9 / beatNanos() + " bpm, " + s.lanes.size() + " lanes");
    tick();
  }

  private void endRun() {
    freePlaying = running = false;
    stop(Sound::pattern);
    reportLateness();
    clockRow = s.playRow = -1;
    s.repaint();
  }

  /** The clock row that is due. Tempo and rows per beat are read again on every row, so changing them needs no restart. */
  private void row(long now) {
    double rb = s.L().pat.rowBeats(), beatNs = beatNanos(), end = passEnd(rb);
    if (beat >= end - 1e-9) { // end of the pass
      reportLateness();
      if (loopRow() >= 0) beat = loopRow() * rb;
      else if (s.chainPlay && !(toEnd && lastInChain()) && s.chainNext()) { beat = 0; rb = s.L().pat.rowBeats(); } // W1
      else if (toEnd) { endRun(); Glue.debug("play to end: done"); return; }
      else beat = 0;
      end = passEnd(rb);
    }
    int r = (int) Math.floor(beat / rb + 1e-9);
    long late = now - due;
    // after a stall (plugin window, GC) the missed rows keep their place in time but stay silent: no burst
    if (late > rb * beatNs) dropped++;
    else {
      long passEnd = due + (long) ((end - beat) * beatNs); // notes end with the pass, so the loop needs no "all off"
      for (Lane l : s.lanes) if (r < l.pat.rows()) playRow(l, r, -1, due, beatNs, true, passEnd);
      lateSum += late;
      lateMax = Math.max(lateMax, late);
      lateRows++;
    }
    beat = (r + 1) * rb;
    due += (long) (rb * beatNs);
    clockRow = s.playRow = r;
    if (s.follow) s.row = r;
    s.repaint();
  }

  /** First row of the Free loop (T154; loopTo is its last row), -1 without one. Play to end ignores it. */
  private int loopRow() {
    return !toEnd && s.loopFrom >= 0 && s.loopTo >= s.loopFrom && s.loopFrom < s.rows() ? s.loopFrom : -1;
  }

  /** Beat where the clock's pass ends: the loop's end once the clock is in or before the loop, else the pattern's end. */
  private double passEnd(double rb) {
    double len = s.rows() * rb, loopEnd = Math.min(s.loopTo + 1, s.rows()) * rb;
    return loopRow() >= 0 && beat < loopEnd + 1e-9 ? loopEnd : len;
  }

  /** The bound clip is the last of its chain run (chainPos index counted from 0): play to end stops there. */
  private boolean lastInChain() {
    int[] p = s.chainPos();
    return p[0] + 1 >= p[1];
  }

  /** Recording (Shift+F7): the row playing now, in Free play or while Bitwig plays the cursor lane's clip; -1 otherwise.
   *  A late key stays on its row, which has already played, so the clock does not sound the new note a second time. */
  int recordRow() {
    if (s.recording && freePlaying) return !toEnd && clockRow < s.rows() ? clockRow : -1;
    double b = recBeat();
    int r = Double.isNaN(b) ? -1 : (int) Math.floor(b / s.L().pat.rowBeats() + 1e-9);
    return r < s.rows() ? r : -1;
  }

  /** Recording: the pattern beat playing now (Free clock, or Bitwig playing the cursor lane's clip); NaN otherwise. */
  double recBeat() {
    if (!s.recording) return Double.NaN;
    // beat/due belong to the next clock row, so step back by the time still left until it
    if (freePlaying) return toEnd ? Double.NaN : Math.max(0, beat - (due - System.nanoTime()) / beatNanos());
    return syncBeat(s.L(), Glue.transport(s.clip));
  }

  private void reportLateness() {
    if (lateRows + dropped > 0)
      Glue.debug(String.format("free pass: %d rows, notes sent %.2f ms late on average, %.2f ms max, %d late rows dropped (deadline -> player call on the UI thread)",
          lateRows, lateRows == 0 ? 0 : lateSum / 1e6 / lateRows, lateMax / 1e6, dropped));
    lateSum = lateMax = lateRows = dropped = 0;
  }
}
