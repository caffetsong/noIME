import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * Touch-correction replay for any schema, pause included (no device).
 * MergedTouchProbe LIB USER CASES OUT SCHEMA NEIGHBORS MODE [OPTION...]
 * CASES: id, typed codes, target, touch string, intended codes (touch_sim/gen_merged.py).
 * MODE plain | touch as in TouchProbe. OPTION: session options switched on for the run (cyime_t9_typing_correction).
 * -Duserdb=FILE.userdb.txt (its name in -Duserdb.name, rime_ice) starts with those words learned.
 * -Dkey.ms=N waits N ms per key like a typist (default 0).
 * Output columns like TouchProbe (touch_sim/score.py, cmp.py read them); the candidates are those after the pause the
 * keyboard refines in, column 6 is the rank right after the last key and column 7 the microseconds the pause took;
 * column 8 is the first candidate right after the last key (what was seen while typing), column 9 its rank after the pause,
 * column 12 the microseconds all the keys took, column 13 each key's.
 */
public final class MergedTouchProbe {
  static int rank(String[][] rows, String text) {
    for (int i = 0; i < rows.length; ++i) if (rows[i][0].equals(text)) return i;
    return -1;
  }

  public static void main(String[] a) throws Exception {
    RimeEngine.loadReplayLibrary(a[0]);
    RimeEngine e = new RimeEngine();
    e.nativeInitialize(a[1], a[1]);
    e.nativeEnsureT9SchemaPatches("t9_pinyin");
    String schema = a[4];
    if (!new File(a[1], "build/" + schema + ".schema.yaml").isFile()) {
      e.nativeStartMaintenance(true);
      while (e.nativeIsMaintaining()) Thread.sleep(100);
    }
    String learned = System.getProperty("userdb", "");  // a *.userdb.txt: someone who has used the keyboard for a while
    if (!learned.isEmpty()) {
      long[] restored = e.nativeHostRestoreUserDict(learned, System.getProperty("userdb.name", "rime_ice"));
      if (restored == null || restored[0] <= 0) throw new Exception("could not restore " + learned);
    }
    if (!e.nativeCreateSession() || !e.nativeSwitchSchema(schema)) throw new Exception("no session");
    e.nativeSetOption("ascii_mode", false);
    for (int i = 7; i < a.length; ++i) e.nativeSetOption(a[i], true);
    boolean nine = schema.equals("t9_pinyin"), touch = a[6].equals("touch");
    boolean idle = e.nativeGetSchemaString(schema, "cyime_edit_schema") != null
        || e.nativeGetSchemaString(schema, "cyime_omission_schema") != null
        || schema.startsWith("double_pinyin");  // 14 keys: an empty name, refined all the same (InputProfile.pauseRefines)
    long keyMs = Long.getLong("key.ms", 0);
    // -Drail.keys=KEYS.tsv (public_eval/keys.py: id, text, pinyin): after the pause the reading of the first syllable is chosen
    // on the nine-key rail and the pause taken again; the candidates and column 7 are those then. -Drail.moved=true: the touch
    // points of the keys left move with them.
    java.util.Map<String, String> first = null;
    if (!System.getProperty("rail.keys", "").isEmpty()) {
      first = new java.util.HashMap<>();
      for (String line : Files.readAllLines(new File(System.getProperty("rail.keys")).toPath(), StandardCharsets.UTF_8)) {
        String[] f = line.split("\t", -1);
        first.put(f[0], f[2].split("'")[0]);
      }
    }
    List<String> lines = Files.readAllLines(new File(a[2]).toPath(), StandardCharsets.UTF_8);
    try (PrintStream out = new PrintStream(new File(a[3]), "UTF-8")) {
      for (String line : lines) {
        if (line.isEmpty()) continue;
        String[] f = line.split("\t", -1);
        if (nine) { e.nativeT9ClearComposition(1); e.nativeT9FlushRimeInput(); } else e.nativeSetInput("");
        e.nativeSetNeighborMap(a[5].equals("-") ? "" : a[5]);
        String[] entries = f[3].split(";", -1);
        StringBuilder each = new StringBuilder();
        long t0 = System.nanoTime();
        for (int i = 0; i < f[1].length(); ++i) {
          if (touch) e.nativeSetTouchCosts(String.join(";", java.util.Arrays.copyOf(entries, i + 1)));
          long k0 = System.nanoTime();
          if (!e.nativeProcessKey(f[1].charAt(i), 0)) throw new Exception("unhandled " + f[1].charAt(i));
          if (nine) e.nativeT9FlushRimeInput();
          each.append(i > 0 ? "," : "").append((System.nanoTime() - k0) / 1000);
          if (keyMs > 0) RimeEngine.waitForKeyInterval(k0, keyMs);
        }
        long us = (System.nanoTime() - t0) / 1000;
        String[][] typing = e.nativeInspectCandidates(100);
        int immediate = rank(typing, f[2]);
        String typingFirst = typing.length > 0 ? typing[0][0] : "";
        long w0 = System.nanoTime();
        int state = e.nativeT9RefinementState();
        while (state == 1 && (System.nanoTime() - w0) / 1_000_000 < 3000) { Thread.sleep(2); state = e.nativeT9RefinementState(); }
        if (state == 2) e.nativeRefineT9Sentences();
        if (idle && state != 1) e.nativeRefineOmission();
        long waited = (System.nanoTime() - w0) / 1000;
        if (first != null) {
          String reading = first.get(f[0]);
          int used = reading == null ? 0 : reading.length();
          // Only where its keys were hit: the rail offers the readings of the keys typed.
          if (used == 0 || used > f[1].length() || !f[1].substring(0, used).equals(f[4].substring(0, used))) continue;
          e.nativeT9SelectPinyinDirect(reading, used);
          e.nativeT9FlushRimeInput();
          if (touch) {
            String now = e.nativeGetInput(), left = f[1].substring(used);
            if (!now.endsWith(left)) throw new Exception("input " + now);
            // As TouchTrail.rebase: no points for the letters chosen, the keys left keep theirs.
            e.nativeSetTouchCosts(!Boolean.getBoolean("rail.moved") ? "" : "?;".repeat(now.length() - left.length())
                + String.join(";", java.util.Arrays.copyOfRange(entries, used, entries.length)));
          }
          w0 = System.nanoTime();
          state = e.nativeT9RefinementState();
          while (state == 1 && (System.nanoTime() - w0) / 1_000_000 < 3000) { Thread.sleep(2); state = e.nativeT9RefinementState(); }
          if (state == 2) e.nativeRefineT9Sentences();
          e.nativeRefineWords();
          waited = (System.nanoTime() - w0) / 1000;
        }
        String[][] rows = e.nativeInspectCandidates(100);
        StringBuilder top = new StringBuilder();
        for (int i = 0; i < Math.min(10, rows.length); ++i) { if (i > 0) top.append('|'); top.append(rows[i][0].replace('\t', ' ').replace('|', '/')); }
        out.println(String.join("\t", f[0], f[1], f[2], String.valueOf(rank(rows, f[2])), rows.length > 0 ? rows[0][0] : "",
            String.valueOf(immediate), String.valueOf(waited), typingFirst.replace('\t', ' '), String.valueOf(rank(rows, typingFirst)), e.nativeT9ScoringStatus(), top.toString(), String.valueOf(us), each.toString()));
        if (touch) e.nativeSetTouchCosts("");
      }
    } finally { e.nativeDestroy(); }
  }
}
