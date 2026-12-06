package io.github.fatyzzz.tracker.core;

/** One FX column command, Renoise style "0Lxx": letter + hex parameter, or a global "ZLxx" (letter 'Z', sub L).
 *  The text is what the tracker keeps (FxStore); Fx says what each letter does to the notes and to the player. */
public record FxCommand(char letter, int param, char sub) {
  public FxCommand(char letter, int param) { this(letter, param, '0'); }

  /** Written into Bitwig's note properties, so Bitwig plays them itself (Sync). */
  public static final String NATIVE = "ACMPQRYUDIOVTN";
  /** Only the tracker's own player (Free mode, Enter) acts on them: X stops the notes, ZT sets the Free tempo. */
  public static final String PLAYER = "X";
  /** Renoise letters kept as text only: a Bitwig note has no place for them. */
  public static final String TEXT = "GSBELWJ";
  public static final String LETTERS = NATIVE + PLAYER + TEXT + "Z";
  /** Second letter of a global Z command. */
  public static final String Z_SUBS = "TLKGBD";
  private static final String HEX = "0123456789ABCDEF"; // Character.digit would also take Arabic-Indic and full-width digits

  public enum Kind { NATIVE, PLAYER, TEXT }

  public Kind kind() {
    if (letter == 'Z') return sub == 'T' ? Kind.PLAYER : Kind.TEXT;
    return NATIVE.indexOf(letter) >= 0 ? Kind.NATIVE : PLAYER.indexOf(letter) >= 0 ? Kind.PLAYER : Kind.TEXT;
  }

  /** "0Q06", "0q06", "Q06" or "ZT80"; null for blank, "....", "0000", an unknown letter or bad hex. */
  public static FxCommand parse(String s) {
    if (s == null) return null;
    s = s.strip().toUpperCase(java.util.Locale.ROOT);
    if (s.length() == 3) s = "0" + s;
    if (s.length() != 4) return null;
    int hi = HEX.indexOf(s.charAt(2)), lo = HEX.indexOf(s.charAt(3));
    if (hi < 0 || lo < 0) return null;
    if (s.charAt(0) == 'Z') return Z_SUBS.indexOf(s.charAt(1)) < 0 ? null : new FxCommand('Z', hi * 16 + lo, s.charAt(1));
    if (s.charAt(0) != '0' || s.charAt(1) == 'Z' || LETTERS.indexOf(s.charAt(1)) < 0) return null;
    return new FxCommand(s.charAt(1), hi * 16 + lo);
  }

  /** What a letter is typed for, shown while its digits are typed. */
  public static String usage(char letter) {
    return switch (letter) {
      case 'A' -> "Axy: arpeggio, the note, +x and +y semitones, one step per tick";
      case 'C' -> "C0y: cut the note after y ticks; Cxy: drop to volume x after y ticks (12 ticks = one row)";
      case 'M' -> "Mxx: note volume 00-FF (velocity = xx / 2)";
      case 'P' -> "Pxx: pan, 00 left, 80 centre, FF right";
      case 'Q' -> "Qxx: delay the note by xx ticks (00-0B, 12 ticks = one row)";
      case 'R' -> "Rxy: retrigger the note every y ticks, x fades the volume (1-7 down, 9-F up)";
      case 'Y' -> "Yxx: chance 01-FF that the note plays";
      case 'U' -> "Uxx: slide the pitch up, xx/16 semitone per tick";
      case 'D' -> "Dxx: slide the pitch down, xx/16 semitone per tick";
      case 'I' -> "Ixx: fade the volume in, xx/255 per tick";
      case 'O' -> "Oxx: fade the volume out, xx/255 per tick";
      case 'V' -> "Vxy: vibrato, speed x, depth y";
      case 'T' -> "Txy: tremolo, speed x, depth y";
      case 'N' -> "Nxy: auto pan, speed x, depth y";
      case 'X' -> "Xxx: stop all notes (tracker player only)";
      case 'Z' -> "ZTxx: tempo in Free mode; ZL ZK ZG ZB ZD are kept as text";
      default -> renoise(letter) == null ? "" : letter + "xx: " + renoise(letter) + " (kept as text, not played)";
    };
  }

  /** What Renoise's command letters without a Bitwig counterpart do; null for any other letter. */
  public static String renoise(char letter) {
    return switch (letter) {
      case 'G' -> "glide to note"; case 'S' -> "sample slice / offset"; case 'B' -> "play backwards";
      case 'E' -> "envelope position"; case 'L' -> "track volume"; case 'W' -> "track surround width";
      case 'J' -> "track routing";
      default -> null;
    };
  }

  public int x() { return param >> 4 & 15; }
  public int y() { return param & 15; }
  @Override public String toString() { return (letter == 'Z' ? "Z" + sub : "0" + letter) + Keymap.hex2(param & 255); }
}
