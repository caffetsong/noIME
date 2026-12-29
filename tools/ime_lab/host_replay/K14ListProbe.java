import com.kingzcheung.xime.rime.RimeEngine;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** For each line "code\tid" of a list: the first N candidates on SCHEMA, fresh session per run (nothing committed). */
public class K14ListProbe {
  public static void main(String[] args) throws Exception {
    System.load(new File(args[0], "librime_jni.so").getAbsolutePath());
    RimeEngine engine = new RimeEngine();
    engine.nativeInitialize(args[1], args[1]);
    int n = Integer.parseInt(args[4]);
    try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(args[3]), StandardCharsets.UTF_8));
         PrintStream out = new PrintStream(System.out, true, "UTF-8")) {
      if (!engine.nativeCreateSession()) throw new Exception("session unavailable");
      if (!engine.nativeSwitchSchema(args[2])) throw new Exception("schema unavailable");
      engine.nativeSetOption("ascii_mode", false);
      engine.nativeSetNeighborMap("");
      String line;
      while ((line = in.readLine()) != null) {
        String[] f = line.split("\t");
        if (f.length < 2) continue;
        for (char c : f[0].toCharArray()) engine.nativeProcessKey(c, 0);
        String[][] rows = engine.nativeInspectCandidates(n);
        StringBuilder sb = new StringBuilder(f[1]).append('\t').append(f[0]);
        for (String[] r : rows) sb.append('\t').append(r[0]);
        out.println(sb);
        engine.nativeProcessKey(0xff1b, 0);
      }
    } finally { engine.nativeDestroy(); }
  }
}
