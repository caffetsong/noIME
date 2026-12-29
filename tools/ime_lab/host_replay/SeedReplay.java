import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * The preset-user-dictionary half of scripts/learning_gate.py without org.json, an APK or an Android SDK: the same steps
 * as ChatReplay --modes continuous (no key delay), writing only the fields the gate reads. Run by tools/ime_lab/seed_check.py.
 * Arguments: library dir, an already deployed user dir (a copy, it is written to), schema (rime_ice, pinyin_14jian or
 * t9_pinyin), cases (id, text, pinyin separated by spaces; tab separated), output jsonl, optional *.userdb.txt.
 * With "deploy" for the schema it only deploys the user dir (once, before it is copied).
 */
public final class SeedReplay {
  static final RimeEngine engine = new RimeEngine();
  static PrintWriter out;
  static String schema;

  public static void main(String[] args) throws Exception {
    RimeEngine.loadReplayLibrary(args[0]);
    schema = args[2];
    File user = new File(args[1]);
    engine.nativeInitialize(user.getPath(), user.getPath());
    if (schema.equals("deploy")) {
      for (String each : new String[] {"rime_ice", "pinyin_14jian", "t9_pinyin"}) engine.nativeEnsureT9SchemaPatches(each);
      engine.nativeStartMaintenance(true);
      while (engine.nativeIsMaintaining()) Thread.sleep(100);
      engine.nativeDestroy();
      return;
    }
    if (!new File(user, "build/" + schema + ".schema.yaml").isFile()) throw new Exception("not deployed: " + schema);
    if (args.length > 5) {
      String name = "";
      for (String line : Files.readAllLines(Paths.get(args[5])))
        if (line.startsWith("#@/db_name\t")) name = line.substring(11).trim().replaceAll("\\.userdb$", "");
      long[] restored = engine.nativeHostRestoreUserDict(args[5], name);
      if (restored == null || restored[0] <= 0) throw new Exception("could not restore " + args[5]);
    }
    if (!engine.nativeCreateSession() || !engine.nativeSwitchSchema(schema)) throw new Exception("no session: " + schema);
    engine.nativeSetOption("ascii_mode", false);
    engine.nativeSetOption("full_shape", false);
    boolean idle = engine.nativeGetSchemaString(schema, "cyime_edit_schema") != null;
    List<String> cases = Files.readAllLines(Paths.get(args[3]));
    Path output = Paths.get(args[4]);
    out = new PrintWriter(Files.newBufferedWriter(output));
    for (String line : cases) {
      String[] fields = line.split("\t");
      String[] pinyin = fields[2].split(" ");
      engine.nativeT9ClearComposition(1);
      engine.nativeT9FlushRimeInput();
      if (!schema.equals("t9_pinyin")) engine.nativeSetInput("");
      StringBuilder sent = new StringBuilder();
      for (int i = 0; i < pinyin.length; i++) {
        String keys = keys(pinyin[i]);
        for (int k = 0; k < keys.length(); k++) {
          engine.nativeProcessKey(keys.charAt(k), 0);
          engine.nativeT9FlushRimeInput();
          sent.append(keys.charAt(k));
          if (k == keys.length() - 1) emit(fields[0], "key_immediate", fields[1], i + 1, sent.toString());
          else engine.nativeInspectCandidates(20);  // the keyboard reads them at every key
        }
      }
      settle(idle);
      emit(fields[0], "clause_settled", fields[1], pinyin.length, sent.toString());
    }
    out.close();
    engine.nativeDestroy();
  }

  static void settle(boolean idle) throws Exception {
    long start = System.nanoTime();
    int state;
    while ((state = engine.nativeT9RefinementState()) == 1 && System.nanoTime() - start < 5_000_000_000L) Thread.sleep(5);
    if (state == 1) throw new Exception("refinement did not finish");
    if (state == 2) engine.nativeRefineT9Sentences();
    if (idle) engine.nativeRefineOmission();
  }

  static String keys(String pinyin) {
    if (schema.equals("rime_ice")) return pinyin;
    String pairs = "qwQerEtyTuiUopOasAdfDghGjkJzxZcvCbnB";
    StringBuilder keys = new StringBuilder();
    for (char ch : pinyin.toCharArray()) {
      int at = pairs.indexOf(ch);
      keys.append(schema.equals("t9_pinyin") ? "22233344455566677778889999".charAt(ch - 'a')
          : at < 0 ? ch : pairs.charAt(at - at % 3 + 2));
    }
    return keys.toString();
  }

  static void emit(String id, String stage, String text, int characters, String sent) {
    String prefix = text.substring(0, text.offsetByCodePoints(0, characters));
    String[][] candidates = engine.nativeInspectCandidates(100);
    int rank = -1;
    for (int i = 0; i < candidates.length && rank < 0; i++) if (prefix.equals(candidates[i][0])) rank = i + 1;
    out.println("{\"stage\":" + quote(stage) + ",\"id\":" + quote(id) + ",\"sent_keys\":" + quote(sent)
        + ",\"expected_prefix\":" + quote(prefix) + ",\"syllable_boundary\":true,\"target_prefix_rank\":" + rank
        + ",\"rows\":[" + (candidates.length > 0 ? "{\"text\":" + quote(candidates[0][0]) + "}" : "") + "]}");
  }

  static String quote(String text) {
    StringBuilder quoted = new StringBuilder("\"");
    for (char ch : text.toCharArray()) {
      if (ch == '"' || ch == '\\') quoted.append('\\').append(ch);
      else if (ch < 32) quoted.append(String.format("\\u%04x", (int) ch));
      else quoted.append(ch);
    }
    return quoted.append('"').toString();
  }
}
