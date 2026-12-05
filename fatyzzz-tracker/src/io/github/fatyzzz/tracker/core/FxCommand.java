package io.github.fatyzzz.tracker.core;

/** One FX column command, Renoise style "0Lxx": letter + hex parameter. See Fx for what each letter does. */
public record FxCommand(char letter, int param) {
  /** Arpeggio, Cut, note volume (M), Pan, delay (Q), Retrigger, probabilitY: Renoise's letters. */
  public static final String LETTERS = "ACMPQRY";
  private static final String HEX = "0123456789ABCDEF"; // Character.digit would also take Arabic-Indic and full-width digits

  /** "0Q06", "0q06" or "Q06"; null for blank, "....", "0000", an unknown letter or bad hex. */
  public static FxCommand parse(String s) {
    if (s == null) return null;
    s = s.strip().toUpperCase(java.util.Locale.ROOT);
    if (s.length() == 4 && s.charAt(0) == '0') s = s.substring(1);
    if (s.length() != 3 || LETTERS.indexOf(s.charAt(0)) < 0) return null;
    int hi = HEX.indexOf(s.charAt(1)), lo = HEX.indexOf(s.charAt(2));
    return hi < 0 || lo < 0 ? null : new FxCommand(s.charAt(0), hi * 16 + lo);
  }

  /** What a letter is typed for, shown while its digits are typed. */
  public static String usage(char letter) {
    return switch (letter) {
      case 'A' -> "Axy: arpeggio, the note, +x and +y semitones";
      case 'C' -> "C0y: cut the note after y ticks (12 ticks = one row)";
      case 'M' -> "Mxx: note volume 00-FF (velocity = xx / 2)";
      case 'P' -> "Pxx: pan, 00 left, 80 centre, FF right";
      case 'Q' -> "Qxx: delay the note by xx ticks (00-0B, 12 ticks = one row)";
      case 'R' -> "Rxy: retrigger every y ticks (x is ignored)";
      case 'Y' -> "Yxx: chance 01-FF that the note plays";
      default -> "";
    };
  }

  /** What Renoise's other command letters do (they have no place in a Bitwig clip); null for a letter Renoise does not use. */
  public static String renoise(char letter) {
    return switch (letter) {
      case 'U' -> "pitch slide up"; case 'D' -> "pitch slide down"; case 'G' -> "glide to note";
      case 'I' -> "volume fade in"; case 'O' -> "volume fade out"; case 'S' -> "sample slice / offset";
      case 'B' -> "play backwards"; case 'E' -> "envelope position"; case 'V' -> "vibrato"; case 'T' -> "tremolo";
      case 'N' -> "auto pan"; case 'L' -> "track volume"; case 'W' -> "track surround width"; case 'J' -> "track routing";
      case 'X' -> "stop all notes and effects";
      case 'Z' -> "phrase trigger, and the global ZT ZL ZK ZG ZB ZD: tempo, LPB, ticks, groove, break, delay";
      default -> null;
    };
  }

  public int x() { return param >> 4 & 15; }
  public int y() { return param & 15; }
  @Override public String toString() { return "0" + letter + Keymap.hex2(param & 255); }
}
