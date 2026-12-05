package io.github.fatyzzz.tracker.core;

/** One FX column command, Renoise style "0Lxx": letter + hex parameter. See Fx for what each letter does. */
public record FxCommand(char letter, int param) {
  /** Delay, Velocity, Pan, Cut, Retrigger, Arpeggio. */
  public static final String LETTERS = "DVPCRA";
  private static final String HEX = "0123456789ABCDEF"; // Character.digit would also take Arabic-Indic and full-width digits

  /** "0D40", "0d40" or "D40"; null for blank, "....", "0000", an unknown letter or bad hex. */
  public static FxCommand parse(String s) {
    if (s == null) return null;
    s = s.strip().toUpperCase(java.util.Locale.ROOT);
    if (s.length() == 4 && s.charAt(0) == '0') s = s.substring(1);
    if (s.length() != 3 || LETTERS.indexOf(s.charAt(0)) < 0) return null;
    int hi = HEX.indexOf(s.charAt(1)), lo = HEX.indexOf(s.charAt(2));
    return hi < 0 || lo < 0 ? null : new FxCommand(s.charAt(0), hi * 16 + lo);
  }

  public int x() { return param >> 4 & 15; }
  public int y() { return param & 15; }
  @Override public String toString() { return "0" + letter + Keymap.hex2(param & 255); }
}
