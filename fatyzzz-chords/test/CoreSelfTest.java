import io.github.fatyzzz.tools.core.*;
import java.util.*;

public class CoreSelfTest {
  static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
  static void eq(Object exp, Object act, String what) { check(Objects.equals(exp, act), what + ": expected " + exp + " got " + act); }
  static void arr(int[] exp, int[] act, String what) { check(Arrays.equals(exp, act), what + ": expected " + Arrays.toString(exp) + " got " + Arrays.toString(act)); }

  public static void main(String[] a) {
    // C major triad, all inversions/voicings -> root C
    for (int[] k : new int[][] {{60, 64, 67}, {64, 67, 72}, {67, 72, 76}, {40, 55, 60}}) eq(0, ChordRecognizer.identify(k).rootPc(), "C root " + Arrays.toString(k));
    // E2 G3 C4: open inversion; root picked by pitch class (Lua bug selected nothing)
    arr(new int[] {2}, ChordRoles.pick(new int[] {40, 55, 60}, Role.ROOT, false), "open voicing root");
    // power chord: fifth is G (Lua had no dyad fifths)
    Chord c5 = ChordRecognizer.identify(new int[] {60, 67, 72});
    eq(0, c5.rootPc(), "C5 root"); eq(-1, c5.third(), "C5 third"); eq(7, c5.fifth(), "C5 fifth");
    arr(new int[] {1}, ChordRoles.pick(new int[] {60, 67, 72}, Role.FIFTH, false), "C5 fifth pick");
    // documented ambiguity (Lil Chordbox order): C E G A with C in bass = C6; E in bass -> Am7 (root A)
    eq("C 6", ChordRecognizer.identify(new int[] {60, 64, 67, 69}).name(), "C6");
    eq(9, ChordRecognizer.identify(new int[] {64, 67, 69, 72}).rootPc(), "E G A C -> Am7");
    eq(9, ChordRecognizer.identify(new int[] {57, 60, 64, 67}).rootPc(), "Am7 root position");
    // sus and fixed omit3
    eq(5, ChordRecognizer.identify(new int[] {60, 65, 67}).third(), "Csus4 third");
    eq(2, ChordRecognizer.identify(new int[] {60, 62, 67}).third(), "Csus2 third");
    eq(-1, ChordRecognizer.identify(new int[] {60, 62, 67, 70}).third(), "9 omit3 third");
    Chord g7 = ChordRecognizer.identify(new int[] {55, 59, 62, 65});
    eq(7, g7.rootPc(), "G7 root"); eq(4, g7.third(), "G7 3rd"); eq(7, g7.fifth(), "G7 5th"); eq(10, g7.seventh(), "G7 7th");
    Chord bdim = ChordRecognizer.identify(new int[] {59, 62, 65});
    eq(6, bdim.fifth(), "dim b5"); eq(8, ChordRecognizer.identify(new int[] {60, 64, 68}).fifth(), "aug #5");
    eq(-1, ChordRecognizer.identify(new int[] {60, 64, 70}).fifth(), "7 omit5 fifth");
    check(ChordRecognizer.identify(new int[] {60, 72}) == null, "octave -> null");
    check(ChordRecognizer.identify(new int[] {60, 61, 62, 63}) == null, "cluster -> null");
    // roles: doublings, bass/top, unrecognised fallback
    int[] cmaj = {48, 60, 64, 67, 72, 76};
    arr(new int[] {0, 1, 4}, ChordRoles.pick(cmaj, Role.ROOT, true), "root doublings");
    arr(new int[] {0}, ChordRoles.pick(cmaj, Role.ROOT, false), "root lowest");
    arr(new int[] {2, 5}, ChordRoles.pick(cmaj, Role.THIRD, true), "third doublings");
    arr(new int[] {}, ChordRoles.pick(cmaj, Role.SEVENTH, true), "no seventh");
    arr(new int[] {5}, ChordRoles.pick(cmaj, Role.TOP, false), "top");
    arr(new int[] {1, 2}, ChordRoles.pick(new int[] {64, 60, 60}, Role.BASS, true), "bass same key");
    arr(new int[] {1}, ChordRoles.pick(new int[] {62, 60, 61}, Role.ROOT, false), "cluster root -> bass");
    arr(new int[] {}, ChordRoles.pick(new int[] {62, 60, 61}, Role.THIRD, false), "cluster third empty");

    // Diatonic
    int[] cMajor = {0, 2, 4, 5, 7, 9, 11};
    arr(new int[] {71, 74, 77}, Diatonic.stack(67, cMajor, new int[] {2, 4, 6}, null), "G7 in C");
    eq("7", Diatonic.quality(Diatonic.intervals(7, cMajor, new int[] {2, 4, 6}, null)), "G7 quality");
    arr(new int[] {65, 69}, Diatonic.stack(62, cMajor, new int[] {2, 4}, null), "Dm in C");
    arr(new int[] {64, 67, 71, 74}, Diatonic.stack(60, cMajor, new int[] {2, 4, 6, 8}, null), "Cmaj9");
    arr(new int[] {65, 68}, Diatonic.stack(61, cMajor, new int[] {2, 4}, null), "C# keeps root, borrows C quality");
    arr(new int[] {63, 67}, Diatonic.stack(60, null, new int[] {2, 4}, new int[] {3, 7}), "no key -> minor");
    arr(new int[] {}, Diatonic.stack(125, cMajor, new int[] {2, 4}, null), "125 F: A/C above 127 dropped");
    arr(new int[] {124, 127}, Diatonic.stack(120, cMajor, new int[] {2, 4}, null), "120 C: E G fit");
    arr(new int[] {124}, Diatonic.stack(120, cMajor, new int[] {2, 6}, null), "120 C: B (131) dropped");
    eq("min", Diatonic.quality(new int[] {3, 7}), "min"); eq("m7b5", Diatonic.quality(new int[] {3, 6, 10}), "m7b5");
    eq("maj7(9)", Diatonic.quality(new int[] {4, 7, 11, 14}), "maj9");
    int[] aMinPent = {0, 2, 4, 7, 9}; // A minor pentatonic: C D E G A
    arr(new int[] {62, 67}, Diatonic.stack(57, aMinPent, new int[] {2, 4}, null), "pentatonic A: D G (wraps octave)");

    // Grouper: tolerance chain from first start, lane separation, ordering
    List<NoteIn> notes = List.of(
        new NoteIn(0, 67, 0.0, 1, "A"), new NoteIn(1, 60, 0.1, 1, "A"), new NoteIn(2, 64, 0.125, 1, "A"),
        new NoteIn(3, 72, 0.13, 1, "A"), new NoteIn(4, 50, 0.0, 1, "B"), new NoteIn(5, 40, 2.0, 3, "A"));
    List<List<NoteIn>> g = ChordGrouper.group(notes, 0.125);
    eq(4, g.size(), "group count");
    eq(List.of(1, 2, 0), g.get(0).stream().map(NoteIn::index).toList(), "group 0 sorted by key");
    eq(List.of(4), g.get(1).stream().map(NoteIn::index).toList(), "lane B separate, after lane A at same start");
    eq(List.of(3), g.get(2).stream().map(NoteIn::index).toList(), "0.13 beyond tolerance");
    eq(List.of(5), g.get(3).stream().map(NoteIn::index).toList(), "later group");
    eq(6, ChordGrouper.group(notes, 0).stream().mapToInt(List::size).sum(), "exact tolerance keeps all notes");
    System.out.println("CORE_OK");
  }
}
