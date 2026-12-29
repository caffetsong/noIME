import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 26 键停顿后补出的「少按一个字母」读法（2026-12-21，这也敢草车：想打超车，chao 少按了 h）。
 * Arguments: LIB USER NEIGHBORS. USER is a disposable copy of a deployed rime_ice user directory with the word model
 * (t9_ngram.lm); NEIGHBORS is the 26-key neighbour map the app sets. Each input is typed, then the pause refresh runs
 * (RefineOmission). The typed reading keeps the first place; the common word with one letter left out comes within the
 * first three; a reading with two or more syllables changed that the word model finds unlikely is not offered in the
 * first five; a correctly typed common word gains no correction.
 */
public class PauseOmissionProbe {
  // input, first (typed reading), wanted within the first three (or null), not in the first five (or null)
  static final String[][] CASES = {
      {"caoche", "槽车", "超车", null},
      {"cifan", "此番", "吃饭", null},
      {"side", "死的", "是的", null},
      {"jingcang", "经藏", "经常", null},
      {"zheyegancaoche", null, null, "这也感到错愕"},
      {"zheyeganchaoche", "这也敢超车", null, "这个站超车"},
      {"suoyi", "所以", null, null},
      {"zhidao", "知道", null, null},
  };

  public static void main(String[] args) throws Exception {
    System.load(new File(args[0], "librime_jni.so").getAbsolutePath());
    RimeEngine engine = new RimeEngine();
    engine.nativeInitialize(args[1], args[1]);
    engine.nativeStartMaintenance(true);
    while (engine.nativeIsMaintaining()) Thread.sleep(100);
    List<String> failures = new ArrayList<>();
    try {
      if (!engine.nativeCreateSession() || !engine.nativeSwitchSchema("rime_ice")) throw new Exception("schema unavailable");
      engine.nativeSetOption("ascii_mode", false);
      engine.nativeSetNeighborMap(args[2]);
      for (String[] c : CASES) {
        for (char ch : c[0].toCharArray()) engine.nativeProcessKey(ch, 0);
        engine.nativeRefineOmission();
        String[][] rows = engine.nativeInspectCandidates(5);
        engine.nativeProcessKey(0xff1b, 0);
        List<String> top = new ArrayList<>();
        List<String> corrected = new ArrayList<>();
        for (String[] row : rows) {
          top.add(row[0]);
          if (row[1].equals("纠错")) corrected.add(row[0]);
        }
        System.out.println(c[0] + " => " + top);
        if (top.isEmpty()) { failures.add(c[0] + ": no candidates"); continue; }
        if (c[1] != null && !top.get(0).equals(c[1])) failures.add(c[0] + " first should stay " + c[1] + ": " + top);
        if (c[2] != null && !top.subList(0, Math.min(3, top.size())).contains(c[2]))
          failures.add(c[0] + " should offer " + c[2] + " within the first three: " + top);
        if (c[3] != null && top.contains(c[3])) failures.add(c[0] + " should not offer " + c[3] + ": " + top);
        if (c[2] == null && c[3] == null && !corrected.isEmpty())
          failures.add(c[0] + " typed right gained corrections " + corrected + ": " + top);
      }
    } finally {
      engine.nativeDestroy();
    }
    for (String failure : failures) System.out.println("FAIL " + failure);
    System.out.println(failures.isEmpty() ? "PASS" : "FAILED " + failures.size());
    if (!failures.isEmpty()) System.exit(1);
  }
}
