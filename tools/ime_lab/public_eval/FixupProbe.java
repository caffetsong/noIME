import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * What it takes to put a wrong sentence right (no device): type a clause, pause, and when the first candidate is not
 * the clause pick, as a person does, the longest candidate that begins the rest of the clause among the first LOOK;
 * pause again, and so on until the first candidate is all of the rest (one more tap or a space).
 * -Dstrategy=near: not the longest but the one that costs least (cost()): nobody looks through 60 words for a longer one.
 * -Dseed=FILE: with a user dictionary (*.userdb.txt, as SeedReplay), for someone who has typed for a while.
 * -Dtrace=true: a STEP line for every pick, with the first 16 candidates there.
 * After the first pick the rest is also typed afresh behind the picked text (as if that had been committed): what the
 * engine can do for the same keys after the same text, the bar for what follows a pick.
 *
 * FixupProbe LIB USER CASES OUT SCHEMAS SHARD/COUNT      (arguments of SentenceEvalProbe; -Dlook=N, default 100)
 * Output, one row per schema and case: schema, id, text, right at once (1/0), picks in all (-1 = gave up), sum of the
 * places picked at, picked first, rest after it, place of the rest right after the pick, place after the pause, first
 * candidate then, place when the rest is typed afresh, first candidate then, first candidate before any pick.
 * Nothing is committed, so nothing is learned.
 */
public final class FixupProbe {
  static RimeEngine e;
  static boolean nine, idle;

  static void clear() {
    if (nine) { e.nativeT9ClearComposition(1); e.nativeT9FlushRimeInput(); } else e.nativeSetInput("");
  }

  static void type(String keys) throws Exception {
    clear();
    for (char c : keys.toCharArray()) {
      if (!e.nativeProcessKey(c, 0)) throw new Exception("unhandled key " + c);
      if (nine) e.nativeT9FlushRimeInput();
    }
  }

  /** What the keyboard does when typing stops (ImeSessionController, T9InputController). */
  static void pause() throws Exception {
    long start = System.nanoTime();
    int state = e.nativeT9RefinementState();
    while (state == 1 && (System.nanoTime() - start) / 1_000_000 < 3000) { Thread.sleep(2); state = e.nativeT9RefinementState(); }
    if (state == 2) e.nativeRefineT9Sentences();
    if (idle && state != 1) e.nativeRefineOmission();
    e.nativeRefineWords();
  }

  /** What picking there costs a person: the tap, looking past the others, less what a longer word saves later. */
  static double cost(int place, String text) { return 1 + place / 6.0 - 0.6 * (text.length() - 1); }

  static String first(String[][] rows) { return rows.length > 0 ? rows[0][0].replace('\t', ' ') : ""; }

  public static void main(String[] a) throws Exception {
    RimeEngine.loadReplayLibrary(a[0]);
    e = new RimeEngine();
    e.nativeInitialize(a[1], a[1]);
    e.nativeEnsureT9SchemaPatches("t9_pinyin");
    if (!new File(a[1], "build/double_pinyin_flypy.schema.yaml").isFile()) {
      e.nativeStartMaintenance(true);
      while (e.nativeIsMaintaining()) Thread.sleep(100);
    }
    String seed = System.getProperty("seed");
    if (seed != null) {
      String name = "";
      for (String line : Files.readAllLines(new File(seed).toPath(), StandardCharsets.UTF_8))
        if (line.startsWith("#@/db_name\t")) name = line.substring(11).trim().replaceAll("\\.userdb$", "");
      long[] restored = e.nativeHostRestoreUserDict(seed, name);
      if (restored == null || restored[0] <= 0) throw new Exception("could not restore " + seed);
    }
    if (!e.nativeCreateSession()) throw new Exception("no session");
    String[] part = a[5].split("/");
    int shard = Integer.parseInt(part[0]), count = Integer.parseInt(part[1]), look = Integer.getInteger("look", 100);
    boolean trace = Boolean.getBoolean("trace");
    boolean near = "near".equals(System.getProperty("strategy"));
    List<String> lines = Files.readAllLines(new File(a[2]).toPath(), StandardCharsets.UTF_8);
    try (PrintStream out = new PrintStream(new File(a[3]), "UTF-8")) {
      for (String schema : a[4].split(",")) {
        if (!e.nativeSwitchSchema(schema)) throw new Exception("schema unavailable " + schema);
        e.nativeSetOption("ascii_mode", false);
        T9MixedLearnProbe.schema = schema;
        nine = schema.equals("t9_pinyin");
        idle = e.nativeGetSchemaString(schema, "cyime_edit_schema") != null
            || e.nativeGetSchemaString(schema, "cyime_omission_schema") != null;
        for (int n = 1; n < lines.size(); n++) {
          if ((n - 1) % count != shard || lines.get(n).isEmpty()) continue;
          String[] f = lines.get(n).split("\t", -1);
          String text = f[1];
          // One syllable per character; the keys of the rest are the keys of its syllables.
          String[] syllables = f[2].split("'");
          String[] codes = new String[syllables.length];
          for (int i = 0; i < codes.length; i++)
            codes[i] = SentenceEvalProbe.typed(schema, syllables[i], f[3].substring(2 * i, 2 * i + 2));
          if (codes.length != text.length()) continue;
          String left = f.length > 5 ? f[5].split("\u001f", -1)[0] : "";
          e.nativeSetT9LeftContext(left);
          type(String.join("", codes));
          pause();
          String[][] rows = e.nativeInspectCandidates(look);
          String shown = first(rows);
          boolean right = shown.equals(text);
          String done = "", picked = "", tail = "", tailFirst = "", freshFirst = "";
          int picks = 0, places = 0, now = 0, after = 0, fresh = 0;
          while (true) {
            String rest = text.substring(done.length());
            int best = -1;
            for (int i = 0; i < rows.length; i++) {
              String t = rows[i][0];
              if (!t.isEmpty() && rest.startsWith(t) && (best < 0 || (near ? cost(i, t) < cost(best, rows[best][0])
                                                                            : t.length() > rows[best][0].length()))) best = i;
            }
            if (best < 0) { picks = -1; break; }
            picks++;
            places += best + 1;
            String t = rows[best][0];
            if (trace) {
              StringBuilder b = new StringBuilder("STEP " + schema + " " + f[0] + " " + rest + " -> " + t + " @" + (best + 1) + " |");
              for (int i = 0; i < Math.min(rows.length, 16); i++) b.append(' ').append(rows[i][0]);
              out.println(b);
            }
            if (t.equals(rest)) break;
            done += t;
            if (nine) {
              // selectQueuedT9Candidate: the choice becomes the text before what is left.
              e.nativeSetT9LeftContext(left + done);
              e.nativeT9SelectCandidate(rows[best][1], t, t.length());
              e.nativeT9FlushRimeInput();
              // The keyboard types the digits left anew (the input itself still holds them all).
              String digits = e.nativeT9GetRemainingDigits();
              if (!digits.isEmpty() && !digits.equals(e.nativeGetInput())) e.nativeSetInput(digits);
              e.nativeT9FlushRimeInput();
            } else if (!e.nativeSelectCandidateByGlobalIndex(best)) { picks = -1; break; }
            if (picks == 1) { picked = t; tail = text.substring(done.length()); now = SentenceEvalProbe.rank(e.nativeInspectCandidates(look), tail); }
            pause();
            rows = e.nativeInspectCandidates(look);
            if (picks == 1) { after = SentenceEvalProbe.rank(rows, tail); tailFirst = first(rows); }
          }
          clear();
          if (!tail.isEmpty()) {
            StringBuilder keys = new StringBuilder();
            for (int i = picked.length(); i < codes.length; i++) keys.append(codes[i]);
            e.nativeSetT9LeftContext(left + picked);
            type(keys.toString());
            pause();
            rows = e.nativeInspectCandidates(look);
            fresh = SentenceEvalProbe.rank(rows, tail);
            freshFirst = first(rows);
            clear();
          }
          out.println(String.join("\t", schema, f[0], text, right ? "1" : "0", "" + picks, "" + places, picked, tail,
              "" + now, "" + after, tailFirst, "" + fresh, freshFirst, shown));
        }
      }
    } finally { e.nativeDestroy(); }
  }
}
