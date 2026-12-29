import com.kingzcheung.xime.rime.RimeEngine;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

/**
 * 九键常用词排第几（2026-12-21「5324 打不出可爱」）：一行一个数字串和要找的词，清空后逐键按完，
 * 记下这个词在候选里排第几（找不到记 -1）和前六个候选。只打字、不上屏、不学习。
 * 参数：编好的库目录、一份已部署的测试用户目录（t9_replay 跑完的 native-run/user 的副本，不要用手机上的数据）、
 * 输入 TSV（数字串<TAB>词<TAB>其余列原样带出）、输出 TSV。判定在 tools/ime_lab/common_word_rank.py。
 */
public final class CommonWordRankProbe {
  static final String SCHEMA = "t9_pinyin";
  static final int LIMIT = 60;

  public static void main(String[] args) throws Exception {
    if (args.length != 4) throw new IllegalArgumentException("LIB USER CASES.tsv OUTPUT.tsv");
    System.load(new File(args[0], "librime_jni.so").getAbsolutePath());
    File logs = new File(args[1], "logs");
    if (!logs.isDirectory() && !logs.mkdirs()) throw new Exception("cannot create native log directory");
    if (!new File(args[1], "build/" + SCHEMA + ".schema.yaml").isFile()) {
      throw new Exception("not a deployed replay root: " + args[1]);
    }
    RimeEngine e = new RimeEngine();
    e.nativeInitialize(args[1], args[1]);
    try {
      e.nativeEnsureT9SchemaPatches(SCHEMA);
      if (!e.nativeCreateSession() || !e.nativeSwitchSchema(SCHEMA)) throw new Exception("session unavailable");
      e.nativeSetOption("ascii_mode", false);
      try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(args[2]), StandardCharsets.UTF_8));
           PrintWriter out = new PrintWriter(new OutputStreamWriter(new FileOutputStream(args[3]), StandardCharsets.UTF_8))) {
        String line;
        while ((line = in.readLine()) != null) {
          if (line.isEmpty() || line.startsWith("#")) continue;
          String[] f = line.split("\t", -1);
          if (f.length < 2 || !f[0].matches("[2-9]+")) throw new Exception("bad case line: " + line);
          // 和回放一样的清空（连九键自己的数字一起清），每个词都从空白开始按。
          e.nativeT9ClearComposition(1);
          for (char digit : f[0].toCharArray()) {
            e.nativeProcessKey(digit, 0);
            e.nativeT9FlushRimeInput();
          }
          String[][] rows = e.nativeInspectCandidates(LIMIT);
          int rank = -1;
          StringBuilder top = new StringBuilder();
          for (int i = 0; i < rows.length; i++) {
            if (rank < 0 && rows[i][0].equals(f[1])) rank = i + 1;
            if (i < 6) top.append(i == 0 ? "" : " ").append(rows[i][0]);
          }
          out.println(f[0] + "\t" + f[1] + "\t" + rank + "\t" + top);
          out.flush();
        }
      }
      e.nativeT9ClearComposition(1);
    } finally {
      e.nativeDestroy();
    }
  }
}
