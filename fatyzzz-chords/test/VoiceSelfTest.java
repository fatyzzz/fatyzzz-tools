import io.github.fatyzzz.tools.core.VoiceLeader;
import io.github.fatyzzz.tools.core.VoiceLeader.Pin;
import java.util.Arrays;
import java.util.Random;

public class VoiceSelfTest {
  static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }

  static int[] pcs(int[] keys) { int[] c = new int[12]; for (int k : keys) c[k % 12]++; return c; }

  static int movement(int[][] r) {
    int s = 0;
    for (int i = 1; i < r.length; i++) for (int v = 0; v < r[i].length; v++) s += Math.abs(r[i][v] - r[i - 1][Math.min(v, r[i - 1].length - 1)]);
    return s;
  }

  static void common(int[][] in, int[][] out) {
    check(out.length == in.length, "chord count");
    for (int i = 0; i < in.length; i++) {
      check(out[i].length == in[i].length, "length " + i);
      check(Arrays.equals(pcs(out[i]), pcs(in[i])), "pc multiset " + i + " " + Arrays.toString(out[i]));
      for (int v = 0; v < out[i].length; v++) {
        check(out[i][v] >= 0 && out[i][v] <= 127, "range");
        if (v > 0) check(out[i][v] >= out[i][v - 1], "sorted");
      }
    }
  }

  public static void main(String[] a) {
    int[][] prog = {{48, 52, 55}, {53, 57, 60}, {55, 59, 62}, {48, 52, 55}};
    int[][] r = VoiceLeader.solve(prog, Pin.NONE);
    common(prog, r);
    check(movement(r) < movement(prog), "movement " + movement(r) + " vs " + movement(prog) + " " + Arrays.deepToString(r));
    check(Arrays.deepEquals(r, VoiceLeader.solve(prog, Pin.NONE)), "deterministic");

    int[][] t = VoiceLeader.solve(prog, Pin.TOP);
    common(prog, t);
    for (int i = 0; i < prog.length; i++) check(t[i][t[i].length - 1] == prog[i][prog[i].length - 1], "top kept " + i);
    int[][] b = VoiceLeader.solve(prog, Pin.BASS);
    common(prog, b);
    for (int i = 0; i < prog.length; i++) check(b[i][0] == prog[i][0], "bass kept " + i);

    // single notes stay put; doublings keep their count
    int[][] mixed = {{48, 52, 55, 60}, {72}, {53, 57, 60, 65}, {67}, {55, 59, 62, 67}};
    int[][] m = VoiceLeader.solve(mixed, Pin.NONE);
    common(mixed, m);
    check(m[1][0] == 72 && m[3][0] == 67, "single notes unchanged");
    check(Arrays.deepEquals(VoiceLeader.solve(new int[][] {{60}}, Pin.TOP), new int[][] {{60}}), "lone note");

    // extremes stay in range
    int[][] edge = {{0, 4, 7}, {120, 124, 127}, {1, 2, 3}};
    common(edge, VoiceLeader.solve(edge, Pin.NONE));

    // timing: 64 chords of 5 notes
    Random rnd = new Random(1);
    int[][] big = new int[64][];
    int[][] shapes = {{0, 4, 7, 11, 14}, {0, 3, 7, 10, 14}, {0, 4, 7, 10, 14}, {0, 3, 6, 10, 15}};
    for (int i = 0; i < 64; i++) {
      int root = 40 + rnd.nextInt(12);
      int[] s = shapes[rnd.nextInt(shapes.length)];
      big[i] = new int[5];
      for (int v = 0; v < 5; v++) big[i][v] = root + s[v];
    }
    
    long t0 = System.nanoTime();
    int[][] br = VoiceLeader.solve(big, Pin.NONE);
    long ms = (System.nanoTime() - t0) / 1_000_000;
    common(big, br);
    check(ms < 200, "too slow: " + ms + " ms");
    System.out.println("VOICE_OK (" + ms + " ms, " + Arrays.deepToString(r) + ")");
  }
}
