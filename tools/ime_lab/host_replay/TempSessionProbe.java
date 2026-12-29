import com.kingzcheung.xime.rime.RimeEngine;
import java.io.*;

/** 九键打一串键，停一下，看 [word] 排第几；然后像查词页那样在 26 键里查一次 nihao，再打同一串键看（12-26 复查：临时会话以前会关掉九键后面词的排法）。
 *  javac -d 目录 tools/ime_lab/android_replay/RimeEngine.java tools/ime_lab/host_replay/TempSessionProbe.java；java -cp 目录 TempSessionProbe 引擎目录 用户目录 92694967486 要 */
public class TempSessionProbe {
  static int rank(RimeEngine e, String keys, String word) {
    for (char c : keys.toCharArray()) { e.nativeProcessKey(c, 0); e.nativeT9FlushRimeInput(); }
    try { long t0 = System.nanoTime(); int st = e.nativeT9RefinementState();
      while (st == 1 && System.nanoTime() - t0 < 3_000_000_000L) { Thread.sleep(5); st = e.nativeT9RefinementState(); }
      if (st == 2) e.nativeRefineT9Sentences(); if (st != 1) e.nativeRefineOmission(); } catch (InterruptedException x) {}
    String[][] rows = e.nativeInspectCandidates(150);
    int at = -1;
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < Math.min(12, rows.length); ++i) sb.append(rows[i][0]).append(' ');
    System.err.println("  n=" + rows.length + " " + sb);
    for (int i = 0; i < rows.length; ++i) if (rows[i][0].equals(word)) { at = i + 1; break; }
    e.nativeT9ClearComposition(1); e.nativeT9FlushRimeInput();
    return at;
  }
  public static void main(String[] a) throws Exception {
    System.load(new File(a[0], "librime_jni.so").getAbsolutePath());
    RimeEngine e = new RimeEngine();
    e.nativeInitialize(a[1], a[1]);
    PrintStream out = new PrintStream(System.out, true, "UTF-8");
    if (!e.nativeCreateSession() || !e.nativeSwitchSchema("t9_pinyin")) throw new Exception("no session");
    e.nativeSetOption("ascii_mode", false);
    String keys = a[2], word = a[3];
    out.println("before lookup: " + word + " at " + rank(e, keys, word));
    String[][] looked = e.nativeLookupCandidates("rime_ice", "nihao", 3);
    out.println("lookup rime_ice nihao -> " + (looked.length > 0 ? looked[0][0] : "(none)"));
    out.println("after lookup:  " + word + " at " + rank(e, keys, word));
    e.nativeDestroy();
  }
}
