package io.github.fatyzzz.tools.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Port of the REAPER Chords Voicing v2.0 script: Viterbi DP over per-chord voicing candidates. */
public final class VoiceLeader {
  public enum Pin { NONE, TOP, BASS }

  private VoiceLeader() {}

  static final double W_MOVE = 1.0, W_MOVE_SQ = 0.15, W_TOP = 1.4, BONUS_COMMON = 4.0, W_PARALLEL = 6.0;
  static final double W_CORRIDOR = 0.09, W_INERTIA = 0.8, W_MUD = 5.0, W_BASS_GAP = 0.8;
  static final int BASS_GAP_SOFT = 16, BASS_GAP_MAX = 24;
  static final double FIRST_CHORD_ANCHOR = 2.5;
  static final int MAX_CANDIDATES = 64, MAX_PERMS = 1500;
  static final double CORRIDOR_BASE = 4.0, CORRIDOR_PER_VOICE = 2.5;
  // index = interval of bass above root
  static final int[] BASS_DEGREE_COST = {-6, 7, 7, -1, -1, 7, 5, 5, 5, 7, 4, 4};
  // index = interval of pc above candidate root
  static final int[] ROOT_WEIGHT = {5, 0, 2, 4, 4, 1, 1, 4, 1, 2, 3, 3};

  private record Cand(int[] p, double cost) {}

  public static int[][] solve(int[][] chords, Pin pin) {
    int n = chords.length;
    int[][] out = new int[n][];
    for (int i = 0; i < n; i++) out[i] = chords[i].clone();
    // register corridor: fixed anchor from all written material
    double sum = 0; int cnt = 0, maxVoices = 1;
    for (int[] c : chords) { for (int k : c) sum += k; cnt += c.length; maxVoices = Math.max(maxVoices, c.length); }
    if (cnt == 0) return out;
    double center = sum / cnt, half = CORRIDOR_BASE + CORRIDOR_PER_VOICE * maxVoices;
    double lo = center - half, hi = center + half;

    // 1-note chords are fixed and excluded from the chain
    List<Integer> idx = new ArrayList<>();
    for (int i = 0; i < n; i++) if (chords[i].length >= 2) idx.add(i);
    int m = idx.size();
    if (m == 0) return out;
    List<List<Cand>> cands = new ArrayList<>();
    for (int j = 0; j < m; j++)
      cands.add(candidates(chords[idx.get(j)], lo, hi, j == 0 ? FIRST_CHORD_ANCHOR : 1.0, pin));

    double[] dp = new double[cands.get(0).size()];
    for (int a = 0; a < dp.length; a++) dp[a] = cands.get(0).get(a).cost;
    int[][] back = new int[m][];
    for (int j = 1; j < m; j++) {
      List<Cand> prev = cands.get(j - 1), cur = cands.get(j);
      double[] nd = new double[cur.size()];
      back[j] = new int[cur.size()];
      for (int b = 0; b < cur.size(); b++) {
        double best = Double.POSITIVE_INFINITY; int bk = 0;
        int[] cb = cur.get(b).p;
        for (int a = 0; a < prev.size(); a++) {
          double t = dp[a] + transition(prev.get(a).p, cb);
          if (t < best) { best = t; bk = a; } // strict < : earliest wins ties
        }
        nd[b] = best + cur.get(b).cost;
        back[j][b] = bk;
      }
      dp = nd;
    }
    int bj = 0;
    for (int b = 1; b < dp.length; b++) if (dp[b] < dp[bj]) bj = b;
    for (int j = m - 1; j >= 0; j--) {
      out[idx.get(j)] = cands.get(j).get(bj).p.clone();
      if (j > 0) bj = back[j][bj];
    }
    return out;
  }

  static int minGapAt(int p) { return p < 48 ? 7 : p < 55 ? 5 : p < 62 ? 3 : 2; }

  static boolean isCluster(int[] pcs) {
    boolean[] has = new boolean[12];
    for (int pc : pcs) has[pc] = true;
    for (int s = 0; s < 12; s++) if (has[s] && has[(s + 1) % 12] && has[(s + 2) % 12]) return true;
    return false;
  }

  /** Root pc or -1 when no confident root (cluster / weak match). */
  static int estimateRoot(int[] pcs, int bassPc) {
    if (pcs.length == 1) return pcs[0];
    if (isCluster(pcs)) return -1;
    int bestPc = -1; double best = -1;
    for (int r : pcs) {
      double s = r == bassPc ? 0.5 : 0;
      for (int pc : pcs) s += ROOT_WEIGHT[Math.floorMod(pc - r, 12)];
      if (s > best) { best = s; bestPc = r; }
    }
    return best < (5 + 4 * (pcs.length - 1)) * 0.45 ? -1 : bestPc;
  }

  static double staticCost(int[] p, double lo, double hi, int[] orig, int rootPc, double anchor) {
    double c = 0;
    int n = p.length;
    for (int k : p) {
      if (k < lo) c += (lo - k) * (lo - k) * W_CORRIDOR;
      else if (k > hi) c += (k - hi) * (k - hi) * W_CORRIDOR;
    }
    for (int i = 1; i < n; i++) {
      int gap = p[i] - p[i - 1], need = minGapAt(p[i - 1]);
      if (gap < need) c += (need - gap) * W_MUD;
    }
    if (n >= 2 && p[1] - p[0] > BASS_GAP_SOFT) c += (p[1] - p[0] - BASS_GAP_SOFT) * W_BASS_GAP;
    if (rootPc >= 0) c += BASS_DEGREE_COST[Math.floorMod(p[0] - rootPc, 12)] * anchor;
    for (int i = 0; i < Math.min(n, orig.length); i++) c += Math.abs(p[i] - orig[i]) * W_INERTIA * anchor;
    return c;
  }

  static boolean isParallel(int[] a, int[] b, int i, int j) {
    int iv = Math.floorMod(a[j] - a[i], 12);
    if (iv != 0 && iv != 7) return false;
    if (Math.floorMod(b[j] - b[i], 12) != iv) return false;
    int mi = b[i] - a[i], mj = b[j] - a[j];
    return (mi > 0 && mj > 0) || (mi < 0 && mj < 0);
  }

  static double transition(int[] prev, int[] cur) {
    int np = prev.length, nc = cur.length, n = Math.max(np, nc);
    double c = 0;
    for (int i = 0; i < n; i++) {
      int d = Math.abs(prev[Math.min(i, np - 1)] - cur[Math.min(i, nc - 1)]);
      double step = d * W_MOVE + d * d * W_MOVE_SQ;
      boolean top = i == n - 1;
      if (top) step *= W_TOP;
      c += step;
      if (d == 0) c -= top ? BONUS_COMMON * W_TOP : BONUS_COMMON;
    }
    int m = Math.min(np, nc);
    for (int i = 0; i < m - 1; i++) if (isParallel(prev, cur, i, i + 1)) c += W_PARALLEL;
    if (m >= 3 && isParallel(prev, cur, 0, m - 1)) c += W_PARALLEL;
    return c;
  }

  static List<Cand> candidates(int[] orig, double lo, double hi, double anchor, Pin pin) {
    int n = orig.length;
    int[] counts = new int[12];
    for (int k : orig) counts[k % 12]++;
    int[] pcs = java.util.stream.IntStream.range(0, 12).filter(pc -> counts[pc] > 0).toArray();
    int root = estimateRoot(pcs, orig[0] % 12);
    List<Cand> all = new ArrayList<>();
    if (root < 0) {
      // no root: keep the written shape, only octave shifts
      for (int oct = -2; oct <= 2; oct++) {
        int[] p = new int[n];
        boolean ok = true;
        for (int i = 0; i < n && ok; i++) { p[i] = orig[i] + oct * 12; ok = p[i] >= 0 && p[i] <= 127; }
        if (ok) all.add(new Cand(p, staticCost(p, lo, hi, orig, -1, anchor)));
      }
    } else {
      int bassLo = Math.max(0, (int) Math.floor(lo) - 14), bassHi = Math.min(127, (int) Math.ceil(hi));
      for (int[] order : orders(pcs, counts, n)) {
        for (int bass = bassLo + Math.floorMod(order[0] - bassLo, 12); bass <= bassHi; bass += 12) {
          for (int drop = 0; drop <= 12; drop += 12) {
            int[] p = build(order, bass);
            p[0] -= drop;
            if (p[0] < 0 || p[n - 1] > 127 || p[1] - p[0] > BASS_GAP_MAX || p[n - 1] > hi + 20 || p[0] < lo - 20) continue;
            all.add(new Cand(p, staticCost(p, lo, hi, orig, root, anchor)));
          }
        }
      }
    }
    if (pin == Pin.TOP) all.removeIf(c -> c.p[n - 1] != orig[n - 1]);
    else if (pin == Pin.BASS) all.removeIf(c -> c.p[0] != orig[0]);
    if (all.isEmpty()) return List.of(new Cand(orig.clone(), 0));
    all.sort(Comparator.comparingDouble(Cand::cost)); // stable: generation order breaks ties
    return all.size() > MAX_CANDIDATES ? new ArrayList<>(all.subList(0, MAX_CANDIDATES)) : all;
  }

  /** All bottom-to-top orders of the pc multiset, capped at MAX_PERMS. */
  static List<int[]> orders(int[] pcs, int[] counts, int n) {
    List<int[]> out = new ArrayList<>();
    rec(pcs, counts.clone(), new int[n], 0, out);
    return out;
  }

  private static boolean rec(int[] pcs, int[] counts, int[] acc, int depth, List<int[]> out) {
    if (depth == acc.length) {
      if (out.size() >= MAX_PERMS) return false;
      out.add(acc.clone());
      return true;
    }
    for (int pc : pcs) {
      if (counts[pc] == 0) continue;
      counts[pc]--; acc[depth] = pc;
      boolean ok = rec(pcs, counts, acc, depth + 1, out);
      counts[pc]++;
      if (!ok) return false;
    }
    return true;
  }

  /** Stacks each next pc at the nearest pitch strictly above the previous (unison doubling -> octave). */
  static int[] build(int[] order, int bass) {
    int[] p = new int[order.length];
    p[0] = bass;
    for (int i = 1; i < order.length; i++) {
      int step = Math.floorMod(order[i] - p[i - 1], 12);
      p[i] = p[i - 1] + (step == 0 ? 12 : step);
    }
    return p;
  }

}
