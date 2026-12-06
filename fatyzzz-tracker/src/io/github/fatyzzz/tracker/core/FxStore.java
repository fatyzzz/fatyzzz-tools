package io.github.fatyzzz.tracker.core;

import java.util.*;

/** The Fx text of one clip: the typed commands by position in beats and Fx column, plus the number of Fx columns.
 *  It is the source of truth for Fx (the note properties are derived from it) and lives in the clip's hidden
 *  `keywords` string as "[fztrk1 n=2 0.25@0=0A37 1@1=ZT80]", after whatever else that string holds. */
public final class FxStore {
  public static final int MAX_COLS = 8;
  private static final String OPEN = "[fztrk1";
  private static final double UNIT = 1e6; // positions are kept to a millionth of a beat

  private int cols = 1;
  private final TreeMap<Long, String[]> rows = new TreeMap<>(); // round(beat * 1e6) -> text per column (null = empty)

  public int cols() { return cols; }

  /** 1..MAX_COLS; commands in removed columns are dropped. */
  public void setCols(int n) {
    cols = Math.max(1, Math.min(MAX_COLS, n));
    for (var it = rows.values().iterator(); it.hasNext();) {
      String[] r = it.next();
      for (int c = cols; c < MAX_COLS; c++) r[c] = null;
      if (empty(r)) it.remove();
    }
  }

  public boolean isEmpty() { return rows.isEmpty(); }

  private static long key(double beat) { return Math.round(beat * UNIT); }
  private static boolean empty(String[] r) { for (String s : r) if (s != null) return false; return true; }

  /** The 4-character text at a position, null when empty. */
  public String get(double beat, int col) {
    String[] r = rows.get(key(beat));
    return r == null || col < 0 || col >= cols ? null : r[col];
  }

  /** text: a command FxCommand.parse reads, or null / anything else to clear. Returns the text that was there. */
  public String set(double beat, int col, String text) {
    if (col < 0 || col >= cols) return null;
    FxCommand c = FxCommand.parse(text);
    long k = key(beat);
    String[] r = rows.get(k);
    String old = r == null ? null : r[col];
    if (c == null) { if (r != null) { r[col] = null; if (empty(r)) rows.remove(k); } return old; }
    if (r == null) rows.put(k, r = new String[MAX_COLS]);
    r[col] = c.toString();
    return old;
  }

  /** Commands at a position, in column order. */
  public List<FxCommand> at(double beat) {
    String[] r = rows.get(key(beat));
    if (r == null) return List.of();
    List<FxCommand> out = new ArrayList<>();
    for (int c = 0; c < cols; c++) if (r[c] != null) out.add(FxCommand.parse(r[c]));
    return out;
  }

  /** Insert (delta > 0) or delete (delta < 0) time at `from` in one column (col < 0: all): later commands move, the
   *  ones in a deleted span and the ones pushed to `end` or past it go. */
  public void shift(double from, double delta, double end, int col) {
    long f = key(from), d = key(delta), e = key(end);
    List<Object[]> moved = new ArrayList<>();
    for (var en : new ArrayList<>(rows.entrySet())) {
      if (en.getKey() < f) continue;
      String[] r = en.getValue();
      for (int c = 0; c < MAX_COLS; c++) {
        if (r[c] == null || col >= 0 && c != col) continue;
        long to = en.getKey() + d;
        if (to >= f && to < e) moved.add(new Object[] {to, c, r[c]});
        r[c] = null;
      }
      if (empty(r)) rows.remove(en.getKey());
    }
    for (Object[] m : moved) rows.computeIfAbsent((Long) m[0], k -> new String[MAX_COLS])[(Integer) m[1]] = (String) m[2];
  }

  /** Reads the tracker's part of a clip's keywords; anything unreadable in it is skipped. */
  public static FxStore parse(String keywords) {
    FxStore s = new FxStore();
    if (keywords == null) return s;
    int a = keywords.indexOf(OPEN), b = a < 0 ? -1 : keywords.indexOf(']', a);
    if (b < 0) return s;
    for (String part : keywords.substring(a + OPEN.length(), b).trim().split("\\s+")) {
      try {
        int eq = part.indexOf('='), at = part.indexOf('@');
        if (part.startsWith("n=")) s.cols = Math.max(1, Math.min(MAX_COLS, Integer.parseInt(part.substring(2))));
        else if (at > 0 && eq > at) {
          int c = Integer.parseInt(part.substring(at + 1, eq));
          FxCommand cmd = FxCommand.parse(part.substring(eq + 1));
          if (cmd != null && c >= 0 && c < MAX_COLS) s.rows.computeIfAbsent(key(Double.parseDouble(part.substring(0, at))), k -> new String[MAX_COLS])[c] = cmd.toString();
        }
      } catch (RuntimeException e) { /* a damaged entry loses only itself */ }
    }
    s.setCols(s.cols);
    return s;
  }

  /** `keywords` with the tracker's part replaced by this store (removed when there is nothing to keep); the rest of
   *  the string is the user's and stays as it is. */
  public String write(String keywords) {
    String k = keywords == null ? "" : keywords;
    int a = k.indexOf(OPEN), b = a < 0 ? -1 : k.indexOf(']', a);
    String rest = b < 0 ? k : (k.substring(0, a).stripTrailing() + k.substring(b + 1)).strip();
    if (rows.isEmpty() && cols == 1) return rest;
    StringBuilder sb = new StringBuilder(rest);
    if (sb.length() > 0) sb.append(' ');
    sb.append(OPEN).append(" n=").append(cols);
    rows.forEach((key, r) -> {
      for (int c = 0; c < MAX_COLS; c++)
        if (r[c] != null) sb.append(' ').append(beat(key)).append('@').append(c).append('=').append(r[c]);
    });
    return sb.append(']').toString();
  }

  private static String beat(long key) { return java.math.BigDecimal.valueOf(key, 6).stripTrailingZeros().toPlainString(); }
}
