import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/**
 * 学习规则可逆性探针（12-14）。真引擎（host librime_jni.so），每个场景用一份新的空用户目录。
 *
 *   ReversibilityProbe LIB USER SCHEMA MODE CASES OUT [arg]
 *
 * MODE homo   同一编码的两个候选 A（首选）/B：A 先选 20 次（习惯），再选 B 直到 B 第一（nB），再选回 A 直到 A 第一（nA），
 *             再选 B 直到 B 又第一（nB2）。旁观者 C 先选 3 次。记 A/C 的权重变化。
 * MODE forget A×20，选 B 直到第一，长按删除（忘记）B，看 A 回不回第一、A 的权重。
 * MODE unlearn A×20，选 B 直到第一，然后「删掉刚上屏的不学习」撤掉 B 最后一次，看 A。
 * MODE decay  A×40，再上屏 arg 次别的词，再选 B 一次/两次，看 B 什么时候第一。
 * MODE hide   arg=要屏蔽的字：记所有编码前 10 个候选，屏蔽，再记，再恢复，再记，比较。
 * MODE pin    固定 B 到第一，取消固定，比较前 10 个候选是否原样。
 */
public final class ReversibilityProbe {
  static RimeEngine e;
  static File user;

  static void type(String keys) throws Exception {
    e.nativeSetInput("");
    for (char c : keys.toCharArray()) if (!e.nativeProcessKey(c, 0)) throw new Exception("key " + c);
    e.nativeRefineOmission();
  }
  static List<String> top(String keys, int n) throws Exception {
    type(keys);
    String[][] r = e.nativeInspectCandidates(n);
    List<String> out = new ArrayList<>();
    for (String[] row : r) out.add(row[0]);
    return out;
  }
  /** Picks `text` for `keys`; returns the index it had, -1 when not offered. */
  static int pick(String keys, String text) throws Exception {
    List<String> t = top(keys, 60);
    int i = t.indexOf(text);
    if (i < 0) { e.nativeSetInput(""); return -1; }
    if (!e.nativeSelectCandidateByGlobalIndex(i)) { e.nativeSetInput(""); return -2; }
    e.nativeCommit();
    e.nativeSetInput("");
    return i;
  }
  static int pickUntilFirst(String keys, String text, int cap) throws Exception {
    for (int n = 1; n <= cap; n++) {
      if (pick(keys, text) < 0) return -1;
      if (first(keys).equals(text)) return n;
    }
    return 99;
  }
  static String first(String keys) throws Exception { List<String> t = top(keys, 1); return t.isEmpty() ? "" : t.get(0); }

  /** dee of every learned entry: text -> [c, d]. Reads the userdb through the engine's own export. */
  static Map<String, double[]> db() throws Exception {
    File f = new File(user, "probe-export.txt");
    f.delete();
    e.nativeExportUserDictForUndo(f.getAbsolutePath());
    Map<String, double[]> m = new HashMap<>();
    if (!f.isFile()) return m;
    for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
      if (line.startsWith("#")) continue;
      String[] p = line.split("\t");
      if (p.length < 3) continue;
      double c = 0, d = 0, l = -1;
      for (String kv : p[2].split(" ")) {
        if (kv.startsWith("c=")) c = Double.parseDouble(kv.substring(2));
        if (kv.startsWith("d=")) d = Double.parseDouble(kv.substring(2));
        if (kv.startsWith("l=")) l = Double.parseDouble(kv.substring(2));
      }
      m.put(p[1], new double[] {c, d, l < 0 ? c : l});  // l= long-run use (ma-rank-1214); older records: c
    }
    return m;
  }

  /** code of each learned text, from the export */
  static Map<String, String> codes() throws Exception {
    File f = new File(user, "probe-export.txt");
    f.delete();
    e.nativeExportUserDictForUndo(f.getAbsolutePath());
    Map<String, String> m = new HashMap<>();
    for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
      if (line.startsWith("#")) continue;
      String[] p = line.split("\t");
      if (p.length >= 3) m.put(p[1], p[0]);
    }
    return m;
  }
  /** effective dee now (decayed to the present tick) */
  static Map<String, Double> eff() throws Exception {
    File f = new File(user, "probe-export.txt");
    f.delete();
    e.nativeExportUserDictForUndo(f.getAbsolutePath());
    Map<String, Double> m = new HashMap<>();
    long tick = 0;
    List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
    for (String line : lines) if (line.startsWith("#@/tick\t")) tick = Long.parseLong(line.substring(8).trim());
    for (String line : lines) {
      if (line.startsWith("#")) continue;
      String[] p = line.split("\t");
      if (p.length < 3) continue;
      double d = 0; long t = 0;
      for (String kv : p[2].split(" ")) {
        if (kv.startsWith("d=")) d = Double.parseDouble(kv.substring(2));
        if (kv.startsWith("t=")) t = Long.parseLong(kv.substring(2));
      }
      m.put(p[1], d * Math.exp((t - tick) / 200.0));
    }
    return m;
  }
  static double dee(Map<String, double[]> m, String t) { double[] v = m.get(t); return v == null ? 0 : v[1]; }
  /** c/d/l of a record, "-" when not learned */
  static String rec(Map<String, double[]> m, String t) {
    double[] v = m.get(t);
    return v == null ? "-" : (int) v[0] + "/" + fmt(v[1]) + "/" + fmt(v[2]);
  }

  static boolean han(String s) { return !s.isEmpty() && s.codePoints().allMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN); }

  /** A = first, B and C = the next two candidates of the same length as A, all Han. */
  static String[] abc(String keys) throws Exception {
    List<String> t = top(keys, 30);
    e.nativeSetInput("");
    if (t.isEmpty() || !han(t.get(0))) return null;
    String a = t.get(0);
    int len = a.codePointCount(0, a.length());
    List<String> same = new ArrayList<>();
    for (int i = 1; i < t.size() && same.size() < 2; i++) {
      String s = t.get(i);
      if (han(s) && s.codePointCount(0, s.length()) == len && !same.contains(s) && !s.equals(a)) same.add(s);
    }
    if (same.size() < 2) return null;
    return new String[] {a, same.get(0), same.get(1)};
  }

  static String fmt(double v) { return String.format(Locale.ROOT, "%.3f", v); }

  static void filler(int n) throws Exception {
    String[] codes = {"women", "tamen", "keyi", "xianzai", "shijian", "gongzuo", "pengyou", "jintian", "mingtian", "wenti"};
    for (int i = 0; i < n; i++) {
      String k = codes[i % codes.length];
      String f = first(k);
      pick(k, f);
    }
  }

  public static void main(String[] args) throws Exception {
    System.load(new File(args[0], "librime_jni.so").getAbsolutePath());
    user = new File(args[1]);
    new File(user, "logs").mkdirs();
    String schema = args[2], mode = args[3];
    String arg = args.length > 6 ? args[6] : "";
    e = new RimeEngine();
    e.nativeInitialize(args[1], args[1]);
    try (PrintStream out = new PrintStream(new File(args[5]), "UTF-8")) {
      if (!new File(user, "build/" + schema + ".schema.yaml").isFile()) {
        e.nativeStartMaintenance(true);
        while (e.nativeIsMaintaining()) Thread.sleep(100);
      }
      if (!e.nativeCreateSession() || !e.nativeSwitchSchema(schema)) throw new Exception("schema " + schema);
      e.nativeSetOption("ascii_mode", false);
      List<String[]> cases = new ArrayList<>();
      for (String line : Files.readAllLines(new File(args[4]).toPath(), StandardCharsets.UTF_8)) {
        if (line.isEmpty() || line.startsWith("#")) continue;
        cases.add(line.split("\t"));
      }
      switch (mode) {
        case "homo": {
          out.println("#id\tkeys\tA\tB\tC\tnB\tnA\tnB2\tdA_habit\tdA_after_recover\tdC_before_A\tdC_after_A\tdC_end\tcA_end\trecA_habit\trecA_recover\trecC_before\trecC_end");
          for (String[] c : cases) {
            String keys = c[1];
            String[] s = abc(keys);
            if (s == null) { out.println(c[0] + "\t" + keys + "\tskip"); continue; }
            String A = s[0], B = s[1], C = s[2];
            for (int i = 0; i < 3; i++) pick(keys, C);
            Map<String, double[]> m0 = db();
            double dC0 = dee(m0, C);
            for (int i = 0; i < 20; i++) pick(keys, A);
            Map<String, double[]> m1 = db();
            boolean aFirst = first(keys).equals(A);
            int nB = pickUntilFirst(keys, B, 60);
            int nA = pickUntilFirst(keys, A, 60);
            Map<String, double[]> m2 = db();
            int nB2 = pickUntilFirst(keys, B, 60);
            Map<String, double[]> m3 = db();
            out.println(c[0] + "\t" + keys + "\t" + A + "\t" + B + "\t" + C + "\t" + nB + "\t" + nA + "\t" + nB2 + "\t"
                + fmt(dee(m1, A)) + "\t" + fmt(dee(m2, A)) + "\t" + fmt(dC0) + "\t" + fmt(dee(m1, C)) + "\t" + fmt(dee(m3, C))
                + "\t" + (int) (m3.containsKey(A) ? m3.get(A)[0] : 0) + "\t" + rec(m1, A) + "\t" + rec(m2, A) + "\t" + rec(m0, C)
                + "\t" + rec(m3, C) + (aFirst ? "" : "\tA-not-first-after-habit"));
            out.flush();
          }
          break;
        }
        case "forget":
        case "unlearn": {
          out.println("#id\tkeys\tA\tB\tnB\tdA_habit\tdA_after_flip\tfirst_after\tdA_after\top_result\tnB_again\trecA_habit\trecA_after\trecB_after");
          for (String[] c : cases) {
            String keys = c[1];
            String[] s = abc(keys);
            if (s == null) { out.println(c[0] + "\t" + keys + "\tskip"); continue; }
            String A = s[0], B = s[1];
            for (int i = 0; i < 20; i++) pick(keys, A);
            Map<String, double[]> mh = db();
            double dA = dee(mh, A);
            int nB = pickUntilFirst(keys, B, 60);
            double dA1 = dee(db(), A);
            int res;
            if (mode.equals("forget")) {
              List<String> t = top(keys, 60);
              res = e.nativeForgetCandidate(t.indexOf(B), true);
              e.nativeSetInput("");
            } else {
              res = e.nativeUnlearn(B + "\t1");
            }
            String f = first(keys);
            e.nativeSetInput("");
            Map<String, double[]> ma = db();
            double dA2 = dee(ma, A);
            int again = pickUntilFirst(keys, B, 60);
            out.println(c[0] + "\t" + keys + "\t" + A + "\t" + B + "\t" + nB + "\t" + fmt(dA) + "\t" + fmt(dA1) + "\t" + f + "\t" + fmt(dA2)
                + "\t" + res + "\t" + again + "\t" + rec(mh, A) + "\t" + rec(ma, A) + "\t" + rec(ma, B));
            out.flush();
          }
          break;
        }
        case "decay": {
          int fill = Integer.parseInt(arg);
          out.println("#id\tkeys\tA\tB\tfill\tdA_before_B\tfirst_after_1B\tfirst_after_2B\tnB_to_first\tdA_end");
          for (String[] c : cases) {
            String keys = c[1];
            String[] s = abc(keys);
            if (s == null) { out.println(c[0] + "\t" + keys + "\tskip"); continue; }
            String A = s[0], B = s[1];
            for (int i = 0; i < 40; i++) pick(keys, A);
            filler(fill);
            double dA = dee(db(), A);
            pick(keys, B);
            String f1 = first(keys);
            pick(keys, B);
            String f2 = first(keys);
            int n = f2.equals(B) ? 2 : (f1.equals(B) ? 1 : pickUntilFirst(keys, B, 20) + 2);
            if (f1.equals(B)) n = 1;
            out.println(c[0] + "\t" + keys + "\t" + A + "\t" + B + "\t" + fill + "\t" + fmt(dA) + "\t" + f1 + "\t" + f2 + "\t" + n + "\t" + fmt(dee(db(), A)));
            out.flush();
          }
          break;
        }
        case "hide": {
          Map<String, List<String>> before = new LinkedHashMap<>();
          for (String[] c : cases) before.put(c[1], top(c[1], 10));
          e.nativeSetInput("");
          boolean hid = e.nativeHideCandidateText(arg);
          int lost = 0; List<String> where = new ArrayList<>();
          for (String[] c : cases) { List<String> t = top(c[1], 10); if (before.get(c[1]).contains(arg) && !t.contains(arg)) { lost++; where.add(c[1]); } }
          e.nativeSetInput("");
          boolean back = e.nativeRestoreHiddenCandidate(arg);
          int same = 0, diff = 0;
          List<String> dl = new ArrayList<>(); for (String[] c : cases) { List<String> t2 = top(c[1], 10); if (t2.equals(before.get(c[1]))) same++; else { diff++; dl.add(c[1] + ":" + before.get(c[1]) + "->" + t2); } }
          out.println("hide\t" + arg + "\t" + hid + "\tcodes_lost\t" + lost + "\t" + String.join(",", where) + "\trestore\t" + back + "\tsame\t" + same + "\tdiff\t" + diff + "\t" + String.join(" ; ", dl));
          break;
        }
        case "pin": {
          out.println("#id\tkeys\tB\tpinned_first\tunpinned_same_top10");
          for (String[] c : cases) {
            String keys = c[1];
            List<String> before = top(keys, 10);
            if (before.size() < 3) { e.nativeSetInput(""); continue; }
            String B = before.get(2);
            boolean p = e.nativeSetCandidatePinned(B, true);
            e.nativeSetInput("");
            boolean f = first(keys).equals(B);
            type(keys);
            e.nativeSetCandidatePinned(B, false);
            e.nativeSetInput("");
            boolean same = top(keys, 10).equals(before);
            e.nativeSetInput("");
            out.println(c[0] + "\t" + keys + "\t" + B + "\t" + (p && f) + "\t" + same);
            out.flush();
          }
          break;
        }
        case "phone": {
          // arg = "tick,cA,dA,ago,cB": the user dictionary as on a phone that has typed for a long time.
          String[] q = arg.split(",");
          long T = Long.parseLong(q[0]); int cA = Integer.parseInt(q[1]); double dA = Double.parseDouble(q[2]);
          long ago = Long.parseLong(q[3]); int cB = Integer.parseInt(q[4]); long agoB = q.length > 5 ? Long.parseLong(q[5]) : 5000;
          out.println("#id\tkeys\tA\tB\tnB\tnA\tnB2\teffA_start\teffA_after_flip\teffA_after_recover\tfirst_after_300_other\tnB_after_300");
          for (String[] c : cases) {
            String keys = c[1];
            String[] s3 = abc(keys);
            if (s3 == null) { out.println(c[0] + "\t" + keys + "\tskip"); continue; }
            String A = s3[0], B = s3[1];
            pick(keys, A); pick(keys, B);
            Map<String, String> code = codes();
            if (!code.containsKey(A) || !code.containsKey(B)) { out.println(c[0] + "\t" + keys + "\tnocode"); continue; }
            File snap = new File(user, "probe-snap.txt");
            StringBuilder b = new StringBuilder("# Rime user dictionary\n#@/db_name\trime_ice\n#@/db_type\tuserdb\n#@/tick\t" + T + "\n");
            b.append(code.get(A)).append('\t').append(A).append("\tc=").append(cA).append(" d=").append(dA).append(" t=").append(T - ago).append('\n');
            if (cB > 0) b.append(code.get(B)).append('\t').append(B).append("\tc=").append(cB).append(" d=1 t=").append(T - agoB).append('\n');
            Files.write(snap.toPath(), b.toString().getBytes(StandardCharsets.UTF_8));
            e.nativeSetInput("");
            e.nativeRestoreUserDict(snap.getAbsolutePath());
            double e0 = eff().getOrDefault(A, 0.0);
            int nB = pickUntilFirst(keys, B, 30);
            double e1 = eff().getOrDefault(A, 0.0);
            int nA = pickUntilFirst(keys, A, 30);
            double e2 = eff().getOrDefault(A, 0.0);
            int nB2 = pickUntilFirst(keys, B, 30);
            filler(300);
            String f300 = first(keys);
            e.nativeSetInput("");
            out.println(c[0] + "\t" + keys + "\t" + A + "\t" + B + "\t" + nB + "\t" + nA + "\t" + nB2 + "\t" + fmt(e0) + "\t" + fmt(e1) + "\t" + fmt(e2) + "\t" + f300 + "\t");
            out.flush();
          }
          break;
        }
        default: throw new Exception("mode " + mode);
      }
    } finally { e.nativeDestroy(); }
    System.exit(0);
  }
}
