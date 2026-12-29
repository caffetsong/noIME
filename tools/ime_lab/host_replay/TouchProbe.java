import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * Touch-correction replay (no device). TouchProbe LIB USER CASES OUT NEIGHBORS MODE [SCHEMA]
 * CASES: id, typed letters, target, touch string, intended letters, accepted (| separated).
 * MODE: plain   = neighbours as given, no touch (today's engine);
 *       touch   = neighbours as given + per-letter touch costs (column 4) via nativeSetTouchCosts;
 *       oraclenb = per case neighbour map holding only the intended letter of each missed key (generation oracle).
 * SCHEMA: rime_ice (default) or another schema of USER's schema list, e.g. double_pinyin_flypy (CASES then hold its letters).
 * Output like RealTypingProbe type: id, typed, target, rank in 100, first, -, -, -, -, -, top 10, micros.
 */
public final class TouchProbe {
  public static void main(String[] a) throws Exception {
    RimeEngine.loadReplayLibrary(a[0]);
    RimeEngine e = new RimeEngine();
    e.nativeInitialize(a[1], a[1]);
    String schema = a.length > 6 ? a[6] : "rime_ice";
    if (!new File(a[1], "build/" + schema + ".schema.yaml").isFile()) {
      e.nativeStartMaintenance(true);
      while (e.nativeIsMaintaining()) Thread.sleep(100);
    }
    if (!e.nativeCreateSession() || !e.nativeSwitchSchema(schema)) throw new Exception("no session");
    e.nativeSetOption("ascii_mode", false);
    String mode = a[5];
    java.lang.reflect.Method setTouch = null;
    if (mode.equals("touch")) setTouch = RimeEngine.class.getMethod("nativeSetTouchCosts", String.class);
    List<String> lines = Files.readAllLines(new File(a[2]).toPath(), StandardCharsets.UTF_8);
    try (PrintStream out = new PrintStream(new File(a[3]), "UTF-8")) {
      for (String line : lines) {
        if (line.isEmpty()) continue;
        String[] f = line.split("\t", -1);
        e.nativeSetInput("");
        if (mode.equals("oraclenb")) {
          StringBuilder nb = new StringBuilder();
          java.util.TreeMap<Character, StringBuilder> m = new java.util.TreeMap<>();
          for (int i = 0; i < f[1].length(); ++i)
            if (f[1].charAt(i) != f[4].charAt(i)) m.computeIfAbsent(f[1].charAt(i), k -> new StringBuilder()).append(f[4].charAt(i));
          for (var en : m.entrySet()) { if (nb.length() > 0) nb.append(';'); nb.append(en.getKey()).append(':').append(en.getValue()); }
          e.nativeSetNeighborMap(nb.toString());
        } else {
          e.nativeSetNeighborMap(a[4]);
        }
        long t0 = System.nanoTime();
        String keys = f[1];
        for (int i = 0; i < keys.length(); ++i) {
          if (setTouch != null) {
            String[] ents = f[3].split(";", -1);
            setTouch.invoke(e, String.join(";", java.util.Arrays.copyOf(ents, i + 1)));
          }
          e.beginReplayKey();
          if (!e.nativeProcessKey(keys.charAt(i), 0)) throw new Exception("unhandled " + keys.charAt(i));
        }
        long us = (System.nanoTime() - t0) / 1000;
        String[][] rows = e.nativeInspectCandidates(100);
        int rank = -1;
        for (int i = 0; i < rows.length; ++i) if (rows[i][0].equals(f[2])) { rank = i; break; }
        StringBuilder top = new StringBuilder();
        for (int i = 0; i < Math.min(10, rows.length); ++i) { if (i > 0) top.append('|'); top.append(rows[i][0].replace('\t', ' ').replace('|', '/')); }
        out.println(String.join("\t", f[0], f[1], f[2], String.valueOf(rank), rows.length > 0 ? rows[0][0] : "",
            "", "", "", "", "", top.toString(), String.valueOf(us)));
        e.nativeSetInput("");
        if (setTouch != null) setTouch.invoke(e, "");
      }
    } finally { e.nativeDestroy(); }
  }
}
