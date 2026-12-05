package io.github.fatyzzz.tracker.core;

import java.io.ByteArrayOutputStream;
import java.util.*;

/** Minimal Standard MIDI File support: writes format 0, reads note on/off from format 0/1. */
public final class Smf {
  private Smf() {}

  public static final int PPQ = 960;

  public static byte[] write(List<TNote> notes, double bpm) { return write(notes, bpm, 0, PPQ, null, 4, 4); }

  /** 4/4, no track name. */
  public static byte[] write(Pattern p, double bpm) { return write(p, bpm, null, 4, 4); }

  /** Notes shown in p (muted ones skipped). The track ends at the clip end: notes are cut there, notes starting at or
   *  after it are left out. trackName may be null. Ticks per beat: 960, or 960*LPB when 960 is not a multiple of LPB
   *  (7, 9, 11...), so every row is a whole tick and comes back on its row. */
  public static byte[] write(Pattern p, double bpm, String trackName, int tsNum, int tsDen) {
    List<TNote> notes = new ArrayList<>(p.notesInRows(0, p.rows()));
    notes.removeIf(n -> p.extra(n.id()).mute());
    long lpb = Math.round(1 / p.rowBeats());
    boolean whole = lpb < 1 || Math.abs(lpb * p.rowBeats() - 1) > 1e-9 || PPQ % lpb == 0 || PPQ * lpb > 0x7FFF;
    return write(notes, bpm, p.end(), whole ? PPQ : (int) (PPQ * lpb), trackName, tsNum, tsDen);
  }

  private static byte[] write(List<TNote> notes, double bpm, double endBeats, int ppq, String name, int tsNum, int tsDen) {
    long endTick = endBeats > 0 ? Math.round(endBeats * ppq) : Long.MAX_VALUE;
    List<long[]> ev = new ArrayList<>(); // tick, 1 = on / 0 = off, channel, key, velocity, note index
    for (TNote n : notes) {
      long idx = ev.size() / 2;
      long on = Math.max(0, Math.round(n.start() * ppq)), off = Math.min(endTick, Math.max(on + 1, Math.round(n.end() * ppq)));
      if (on >= endTick) continue; // past the clip end: Bitwig does not play it either
      int ch = n.channel() & 15, key = Pattern.clamp(n.key(), 0, 127);
      ev.add(new long[] {on, 1, ch, key, Pattern.clamp((int) Math.round(n.velocity() * 127), 1, 127), idx});
      ev.add(new long[] {off, 0, ch, key, 0, idx});
    }
    ev.sort(Comparator.<long[]>comparingLong(e -> e[0]).thenComparingLong(e -> e[1])); // offs before ons on the same tick
    // a note-on ends the note still sounding on its channel/key; that note's own later off is dropped
    Map<Long, Long> sounding = new HashMap<>(); // channel*128+key -> note index
    List<long[]> seq = new ArrayList<>();
    for (long[] e : ev) {
      long id = e[2] * 128 + e[3];
      if (e[1] == 0) { if (sounding.remove(id, e[5])) seq.add(e); continue; }
      if (sounding.containsKey(id)) seq.add(new long[] {e[0], 0, e[2], e[3], 0, sounding.get(id)});
      sounding.put(id, e[5]);
      seq.add(e);
    }
    ev = seq;
    ByteArrayOutputStream t = new ByteArrayOutputStream();
    int tempo = Pattern.clamp((int) Math.round(60e6 / (bpm > 0 ? bpm : 120)), 1, 0xFFFFFF);
    byte[] text = name == null ? new byte[0] : name.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    if (text.length > 0) { t.writeBytes(new byte[] {0, (byte) 0xFF, 0x03}); vlq(t, text.length); t.writeBytes(text); }
    int den = Pattern.clamp(31 - Integer.numberOfLeadingZeros(Math.max(tsDen, 1)), 0, 7); // stored as a power of two
    t.writeBytes(new byte[] {0, (byte) 0xFF, 0x58, 4, (byte) Pattern.clamp(tsNum, 1, 127), (byte) den, 24, 8});
    t.writeBytes(new byte[] {0, (byte) 0xFF, 0x51, 3, (byte) (tempo >> 16), (byte) (tempo >> 8), (byte) tempo});
    long now = 0;
    for (long[] e : ev) {
      vlq(t, e[0] - now);
      now = e[0];
      t.writeBytes(new byte[] {(byte) ((e[1] == 1 ? 0x90 : 0x80) | e[2]), (byte) e[3], (byte) e[4]});
    }
    vlq(t, Math.max(0, Math.round(endBeats * ppq) - now));
    t.writeBytes(new byte[] {(byte) 0xFF, 0x2F, 0});
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(new byte[] {'M', 'T', 'h', 'd', 0, 0, 0, 6, 0, 0, 0, 1, (byte) (ppq >> 8), (byte) ppq, 'M', 'T', 'r', 'k'});
    int len = t.size();
    out.writeBytes(new byte[] {(byte) (len >> 24), (byte) (len >> 16), (byte) (len >> 8), (byte) len});
    out.writeBytes(t.toByteArray());
    return out.toByteArray();
  }

  private static void vlq(ByteArrayOutputStream o, long v) {
    v = Math.min(v, 0x0FFFFFFF); // largest delta a MIDI file can hold
    for (int shift = 21; shift > 0; shift -= 7) if (v >= 1L << shift) o.write((int) (v >> shift & 0x7F | 0x80));
    o.write((int) (v & 0x7F));
  }

  /** notes: the first track that has any. tracksWithNotes counts all of them, so the rest was skipped. */
  public record Read(List<TNote> notes, int tracksWithNotes) {
    public int skippedTracks() { return Math.max(0, tracksWithNotes - 1); }
  }

  public static List<TNote> read(byte[] smf) { return readFile(smf).notes(); }

  /** Notes in beats, ids 0..n-1 ordered by start, key, channel. Only the first track with notes is taken (a clip is
   *  one part; merging a whole song into it is never wanted); everything but note on/off is ignored; a note still on
   *  at the end of its track ends there. Trailing pad bytes and a RIFF (.rmi) wrapper are accepted.
   *  @throws IllegalArgumentException on malformed data or SMPTE time division */
  public static Read readFile(byte[] smf) {
    try {
      return new Reader(smf).file();
    } catch (IndexOutOfBoundsException | NegativeArraySizeException e) {
      throw new IllegalArgumentException("truncated MIDI file", e);
    }
  }

  private static final class Reader {
    final byte[] b;
    int i, limit;
    Reader(byte[] b) { this.b = b; limit = b.length; }

    int u8() { return b[i++] & 0xFF; }
    long u32() { return (long) u8() << 24 | u8() << 16 | u8() << 8 | u8(); }
    boolean tag(String s) { boolean ok = new String(b, i, 4, java.nio.charset.StandardCharsets.ISO_8859_1).equals(s); i += 4; return ok; }
    long vlq() {
      long v = 0;
      for (int n = 0; n < 4; n++) { int c = u8(); v = v << 7 | c & 0x7F; if (c < 0x80) return v; }
      throw new IllegalArgumentException("bad variable-length value");
    }
    int skip(long n) { if (n < 0 || n > limit - i) throw new IndexOutOfBoundsException(); return i += (int) n; }

    Read file() {
      if (b.length >= 12 && tag("RIFF")) { // .rmi: the MIDI file is the "data" chunk, sizes are little-endian
        for (i = 12, limit = 0; limit == 0 && i + 8 <= b.length; ) {
          boolean data = tag("data");
          long len = Integer.toUnsignedLong(Integer.reverseBytes((int) u32()));
          if (data) limit = (int) Math.min(b.length, i + len); else i += (int) Math.min(len + (len & 1), b.length - i);
        }
      } else i = 0;
      if (!tag("MThd")) throw new IllegalArgumentException("not a MIDI file");
      long hlen = u32();
      int format = u8() << 8 | u8();
      i += 2; // track count: chunks are read until the data ends
      int div = u8() << 8 | u8();
      if (hlen < 6 || format > 1) throw new IllegalArgumentException("unsupported MIDI file format " + format);
      if (div >= 0x8000 || div == 0) throw new IllegalArgumentException("unsupported time division");
      skip(hlen - 6);
      List<double[]> notes = new ArrayList<>(); // start, key, channel, duration, velocity
      int tracks = 0, withNotes = 0;
      while (i + 8 <= limit) { // fewer than 8 bytes left is padding, not a chunk
        boolean mtrk = tag("MTrk");
        long len = u32();
        int start = i, end = skip(len);
        if (!mtrk) continue;
        tracks++;
        i = start;
        List<double[]> part = new ArrayList<>();
        track(end, div, part);
        if (!part.isEmpty() && withNotes++ == 0) notes = part;
        i = end;
      }
      if (tracks == 0) throw new IllegalArgumentException("no track");
      notes.sort(Comparator.<double[]>comparingDouble(n -> n[0]).thenComparingDouble(n -> n[1]).thenComparingDouble(n -> n[2]));
      List<TNote> out = new ArrayList<>();
      for (double[] n : notes) out.add(new TNote(out.size(), (int) n[2], (int) n[1], n[0], n[3], n[4]));
      return new Read(List.copyOf(out), withNotes);
    }

    void track(int end, int div, List<double[]> notes) {
      Map<Integer, Deque<long[]>> open = new HashMap<>(); // channel*128+key -> tick, velocity
      long tick = 0;
      int status, running = 0; // running = last channel status; some writers keep using it after a meta event
      while (i < end) {
        tick += vlq();
        int c = u8();
        if (c >= 0x80) status = c; else { i--; status = running; }
        if (status < 0x80) throw new IllegalArgumentException("data byte without status");
        if (status == 0xFF) { u8(); skip(vlq()); continue; }
        if (status == 0xF0 || status == 0xF7) { skip(vlq()); continue; }
        if (status >= 0xF0) throw new IllegalArgumentException("unexpected status " + Integer.toHexString(status));
        running = status;
        int kind = status & 0xF0, d1 = u8(), d2 = kind == 0xC0 || kind == 0xD0 ? 0 : u8();
        if (kind != 0x80 && kind != 0x90) continue;
        int id = (status & 15) * 128 + d1;
        if (kind == 0x90 && d2 > 0) { open.computeIfAbsent(id, k -> new ArrayDeque<>()).add(new long[] {tick, d2}); continue; }
        long[] on = open.containsKey(id) ? open.get(id).poll() : null;
        if (on != null) notes.add(note(id, on, Math.max(tick, on[0] + 1), div));
      }
      if (i > end) throw new IndexOutOfBoundsException();
      for (var e : open.entrySet()) for (long[] on : e.getValue()) notes.add(note(e.getKey(), on, Math.max(tick, on[0] + 1), div));
    }

    static double[] note(int id, long[] on, long off, int div) {
      return new double[] {on[0] / (double) div, id % 128, id / 128, (off - on[0]) / (double) div, on[1] / 127.0};
    }
  }
}
