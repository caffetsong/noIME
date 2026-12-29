import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Prints the first candidates after every key of fixed inputs, to compare two engines or two data layouts with
 * diff. Arguments: the built library directory, the user directory, the directory of the deployed set (the same
 * one unless the two are kept apart) and schema ids; OUT names the file to write. Number keys pick candidates, so
 * words are learned: the user directory must be disposable and hold no *.userdb, or the previous run shows through.
 *
 * With DECOY=1 the user directory must be empty: it is first filled with a same-named file of nonsense for every
 * script, table and source of the deployed set. The output must equal the run without it: whatever the engine
 * reads while typing comes from the set in use, never from the files being edited. Models (*.lm, *.gram, *.onnx)
 * are looked for in the user directory first on purpose and are not faked.
 */
public final class DeployedSetProbe {
  static final String[] PINYIN = {"nihao", "womenjintianquchifan", "momodi", "zhongguo", "shurufa", "ni", "shi", "haode",
      "zhongwenhunda", "woyongandroid", "dakaiwifi", "xiexieni", "aini", "xiao", "wx", "ok", "the", "hello", "nihaoma",
      "jintiantianqibucuo", "lishiyoujiu", "chongqing", "nvhai", "xianggang", "N20240210", "U4e00", "R123", "cC1+2", "co2", "h2o",
      "alpha", "jiantou", "xing", "uUrenren"};
  static final String[] DIGITS = {"64426", "9466", "65", "94664486", "744824", "968", "546842662854326", "64", "4263", "843",
      "94664682674824326", "5426842642854382"};
  static final String[] STROKES = {"a", "ab", "hqi", "jd", "su", "rmmf", "oiar", "1j", "su3cl3"};

  public static void main(String[] a) throws Exception {
    File user = new File(a[1]), shared = new File(a[2]);
    String[] learned = user.list((dir, name) -> name.endsWith(".userdb"));
    if (learned != null && learned.length > 0) throw new Exception("learned words left by an earlier run: " + learned[0]);
    if ("1".equals(System.getenv("DECOY"))) decoy(shared, user);
    RimeEngine.loadReplayLibrary(a[0]);
    RimeEngine e = new RimeEngine();
    e.nativeInitialize(user.getPath(), shared.getPath());
    if (!e.nativeCreateSession()) throw new Exception("session unavailable");
    StringBuilder out = new StringBuilder();
    for (int i = 3; i < a.length; i++) {
      String schema = a[i];
      if (!new File(shared, "build/" + schema + ".schema.yaml").isFile()) throw new Exception("not compiled: " + schema);
      if (!e.nativeSwitchSchema(schema) || !schema.equals(e.nativeGetCurrentSchema())) throw new Exception("cannot select " + schema);
      boolean nine = schema.equals("t9_pinyin") || schema.endsWith("_t9");
      String[] inputs = nine ? DIGITS : schema.startsWith("cyime_") ? STROKES : PINYIN;
      for (String option : new String[] {"", "traditionalization", "cyime_mixed_input", "cyime_symbol_names", "cyime_chemical_formulas"}) {
        e.nativeSetOption("ascii_mode", false);
        if (!option.isEmpty()) e.nativeSetOption(option, true);
        for (String input : inputs) {
          if (nine) { e.nativeT9ClearComposition(1); e.nativeT9FlushRimeInput(); } else e.nativeSetInput("");
          for (int k = 0; k < input.length(); k++) {
            e.nativeProcessKey(input.charAt(k), 0);
            if (nine) e.nativeT9FlushRimeInput();
            show(out, e, schema, option, input.substring(0, k + 1));
          }
          if (e.nativeRefineT9Sentences()) show(out, e, schema, option, input + " (sentences)");
          if (e.nativeRefineOmission()) show(out, e, schema, option, input + " (slips)");
        }
        if (!option.isEmpty()) e.nativeSetOption(option, false);
      }
    }
    Files.write(new File(System.getenv("OUT")).toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
    System.out.flush();
    Runtime.getRuntime().halt(0);
  }

  private static void show(StringBuilder out, RimeEngine e, String schema, String option, String typed) {
    out.append(schema).append('\t').append(option).append('\t').append(typed).append('\t');
    for (String[] row : e.nativeInspectCandidates(12)) out.append(String.join("/", row)).append(' ');
    out.append('\n');
  }

  private static void decoy(File shared, File user) throws Exception {
    String[] present = user.list();
    if (present == null || present.length > 0) throw new Exception("DECOY needs an empty user directory");
    List<File> pending = new ArrayList<>();
    pending.add(shared);
    int count = 0;
    while (!pending.isEmpty()) {
      File dir = pending.remove(pending.size() - 1);
      for (File f : dir.listFiles()) {
        String path = shared.toPath().relativize(f.toPath()).toString().replace('\\', '/');
        if (f.isDirectory()) {
          if (!path.equals("build") && !path.equals("logs") && !path.endsWith(".userdb")) pending.add(f);
          continue;
        }
        if (path.endsWith(".lm") || path.endsWith(".gram") || path.endsWith(".onnx") || path.equals("user.yaml") || path.equals("installation.yaml")) continue;
        String text = path.endsWith(".lua") ? "error('read from the files being edited')\n"
            : path.endsWith(".json") ? "{}" : path.endsWith(".yaml") ? "decoy: true\n...\n诱饵\tnihao\t999999999\n"
            : "#! common\t1\n诱饵\tnihao\t9\nni\t999999999\n";
        File target = new File(user, path);
        target.getParentFile().mkdirs();
        Files.write(target.toPath(), text.getBytes(StandardCharsets.UTF_8));
        count++;
      }
    }
    System.out.println("decoys " + count);
  }
}
