import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * What learning does, step by step (2026-12-19, learning_effect.py writes the scripts and reads the rows).
 *
 *   LearnScriptProbe LIB USER SCHEMA SCRIPT OUT
 *
 * USER: a disposable, prepared user directory (deployed on first use); one user dictionary for the whole script, as
 * on a phone. Keys are what the layout sends: letters, nine-key digits, 14-key merged capitals. Everything goes
 * through the app's own JNI path (nine keys: T9 processor, flush, nativeT9SelectCandidate, nativeT9Memorize; other
 * layouts: select by global index, commit; every reading after the pause step). SCRIPT lines, tab separated:
 *   M label keys text   type the keys, read the candidates, commit nothing  -> place of `text` (0: not listed)
 *   T keys text         type the keys and commit `text`: whole when listed, else the longest pieces left to right
 *                       (what a user does who corrects the sentence by hand)
 *   R n keys text       T, n times
 *   F keys              type the keys and commit the first candidate (accepting what is offered)
 *   K keys mark         type the keys, then `mark` through Rime (a mark of the scheme commits the first candidate)
 *   C [text]            the text before the cursor for the lines that follow, as the app tells the engine when a
 *                       composition starts (no text: unknown, as before any C line)
 *   O option 1|0        a session option for the lines that follow (O cyime_mixed_input 1: 中英混输 on)
 *   I 1|0               incognito on or off for the lines that follow, as the app sets it
 *   N 1|0               the keyboard went to another text field (1: of another app), as the app tells the engine:
 *                       what was typed last (他/她/它, recent_pronoun.h) counts half, or no longer
 *   U text              the word just committed was deleted: nativeUnlearn, as 「删掉刚打的词不学习」 calls it
 *   S file              what the user dictionary holds now, written to `file` (Rime's text snapshot)
 *   # ...               copied to OUT
 * OUT has one row per line: M label keys text place first-five | T keys text whole/pieces/"" rank_before first-four
 * | R n keys text ok=<commits that worked> | F keys committed-text | K keys mark committed-text.
 */
public final class LearnScriptProbe {
  static boolean t9;
  /** The text before what is being decoded: `left`, then each pick of the composition (nine keys). */
  static String before;
  static String schema;
  static String left;  // the text before the cursor; null: unknown
  static boolean incognito;

  static String qwertyNeighbors() {
    String[] rows = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    double[] offset = {0, 0.5, 1.5};
    StringBuilder out = new StringBuilder();
    for (int r = 0; r < 3; r++)
      for (int i = 0; i < rows[r].length(); i++) {
        if (out.length() > 0) out.append(';');
        out.append(rows[r].charAt(i)).append(':');
        for (int r2 = 0; r2 < 3; r2++)
          for (int j = 0; j < rows[r2].length(); j++) {
            if (r2 == r && j == i) continue;
            if (Math.abs(r2 - r) <= 1 && Math.abs(j + offset[r2] - i - offset[r]) <= 1.0) out.append(rows[r2].charAt(j));
          }
      }
    return out.toString();
  }

  static void clear(RimeEngine e) {
    if (t9) { e.nativeT9ClearComposition(1); e.nativeT9FlushRimeInput(); }
    e.nativeSetInput("");
  }

  static void type(RimeEngine e, String keys) throws Exception {
    clear(e);
    e.nativeSetT9LeftContext(left);
    before = left;
    for (char c : keys.toCharArray()) {
      long t = System.nanoTime();
      if (!e.nativeProcessKey(c, 0)) throw new Exception("unhandled key " + c + " in " + keys);
      if (t9) e.nativeT9FlushRimeInput();
      e.nativeInspectCandidates(5);
      RimeEngine.waitForKeyInterval(t, 15);
    }
    // The pause after the last key, as on the phone: nine keys finish their refinement, the others take the pause step.
    if (t9) {
      long start = System.nanoTime();
      int state = e.nativeT9RefinementState();
      while (state == 1 && System.nanoTime() - start < 2_000_000_000L) { Thread.sleep(5); state = e.nativeT9RefinementState(); }
      if (state == 2) e.nativeRefineT9Sentences();
      // Then the look-up of slips and the choice of the word by the text before (T9InputController.scheduleRefinement).
      if (state != 1) e.nativeRefineOmission();
    } else {
      e.nativeRefineOmission();
    }
  }

  static String[][] rows(RimeEngine e) { return e.nativeInspectCandidates(200); }

  static int rank(String[][] rows, String text) {
    for (int i = 0; i < rows.length; i++) if (rows[i].length > 0 && rows[i][0].equals(text)) return i + 1;
    return 0;
  }

  static String head(String[][] rows, int n) {
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < Math.min(n, rows.length); i++) {
      if (i > 0) b.append(" | ");
      b.append(rows[i][0].replace('\t', ' ').replace('\n', ' '));
    }
    return b.toString();
  }

  /** Selects candidate `index` of the current list; returns the text taken, or null. `full[0]`: nothing is left. */
  static String select(RimeEngine e, String[][] r, int index, boolean[] full) throws Exception {
    String t = r[index][0];
    if (t9) {
      // As the app does (RimeEngine.selectQueuedT9Candidate): a pick is text before the keys still to decode.
      if (before != null) { before += t; e.nativeSetT9LeftContext(before); }
      full[0] = e.nativeT9SelectCandidate(r[index][1], t, t.codePointCount(0, t.length()));
      e.nativeT9FlushRimeInput();
      if (!full[0]) {
        String remaining = e.nativeT9GetRemainingDigits();
        if (!remaining.isEmpty() && !remaining.equals(e.nativeGetInput())) e.nativeSetInput(remaining);
        e.nativeT9FlushRimeInput();
      }
    } else {
      if (!e.nativeSelectCandidateByGlobalIndex(index)) return null;
      String committed = e.nativeCommit();
      full[0] = committed != null && !committed.isEmpty();
    }
    return t;
  }

  static void finish(RimeEngine e, String text) {
    if (!incognito) e.nativeNoteTypedText(text);  // as the keyboard tells of every commit it may remember
    if (t9) {
      e.nativeT9Memorize(text, "");
      e.nativeT9ClearComposition(1);
      e.nativeT9FlushRimeInput();
    }
    e.nativeSetInput("");
  }

  /** Commits the target: "whole" when it was listed, "pieces" when picked left to right, "" when impossible. */
  static String commitTarget(RimeEngine e, String target) throws Exception {
    String done = "";
    boolean[] full = {false};
    boolean whole = false;
    for (int step = 0; step < 16 && !full[0]; step++) {
      String[][] r = rows(e);
      String rest = target.substring(done.length());
      int best = -1;
      for (int i = 0; i < r.length; i++) {
        String t = r[i][0];
        if (t.isEmpty() || !rest.startsWith(t)) continue;
        if (best < 0 || t.length() > r[best][0].length()) best = i;
      }
      if (best < 0) { clear(e); return ""; }
      String t = select(e, r, best, full);
      if (t == null) { clear(e); return ""; }
      if (step == 0 && t.equals(target)) whole = true;
      done += t;
    }
    if (!full[0] || !done.equals(target)) { clear(e); return ""; }
    finish(e, target);
    return whole ? "whole" : "pieces";
  }


  /** Commits the first candidate again and again until the composition is done (accepting what is offered). */
  static String commitFirst(RimeEngine e) throws Exception {
    StringBuilder done = new StringBuilder();
    boolean[] full = {false};
    for (int step = 0; step < 16 && !full[0]; step++) {
      String[][] r = rows(e);
      if (r.length == 0) { clear(e); return ""; }
      String t = select(e, r, 0, full);
      if (t == null) { clear(e); return ""; }
      done.append(t);
    }
    if (!full[0]) { clear(e); return ""; }
    finish(e, done.toString());
    return done.toString();
  }

  public static void main(String[] args) throws Exception {
    System.load(new File(args[0], "librime_jni.so").getAbsolutePath());
    new File(args[1], "logs").mkdirs();
    schema = args[2];
    t9 = schema.equals("t9_pinyin");
    RimeEngine e = new RimeEngine();
    e.nativeInitialize(args[1], args[1]);
    try (PrintStream out = new PrintStream(new File(args[4]), "UTF-8")) {
      if (t9) e.nativeEnsureT9SchemaPatches(schema);
      if (!e.nativeCreateSession()) throw new Exception("session unavailable");
      if (!e.nativeSwitchSchema(schema)) throw new Exception("schema unavailable " + schema);
      e.nativeSetOption("ascii_mode", false);
      if (schema.equals("rime_ice")) e.nativeSetNeighborMap(qwertyNeighbors());
      for (String line : Files.readAllLines(new File(args[3]).toPath(), StandardCharsets.UTF_8)) {
        if (line.isEmpty() || line.startsWith("#")) { if (line.startsWith("#")) out.println(line); continue; }
        String[] c = line.split("\t");
        if (c[0].equals("C")) {
          left = c.length > 1 ? c[1] : null;
        } else if (c[0].equals("O")) {
          e.nativeSetOption(c[1], c[2].equals("1"));
        } else if (c[0].equals("I")) {
          incognito = c[1].equals("1");
          e.nativeSetIncognito(incognito);
        } else if (c[0].equals("T")) {
          type(e, c[1]);
          String[][] r = rows(e);
          int at = rank(r, c[2]);
          out.println("T\t" + c[1] + "\t" + c[2] + "\t" + commitTarget(e, c[2]) + "\trank_before=" + at + "\t" + head(r, 4));
        } else if (c[0].equals("P")) {
          // What was typed before places were kept (the association's record: before, word, times), counted as
          // RimeEngine.learnContext counts it. Prints the rows counted.
          out.println("P\t" + e.nativeLearnContext(c[1] + "\t" + c[2] + "\t" + c[3]));
        } else if (c[0].equals("R")) {
          int n = Integer.parseInt(c[1]), ok = 0;
          for (int i = 0; i < n; i++) { type(e, c[2]); if (!commitTarget(e, c[3]).isEmpty()) ok++; }
          out.println("R\t" + n + "\t" + c[2] + "\t" + c[3] + "\tok=" + ok);
        } else if (c[0].equals("U")) {
          out.println("U\t" + c[1] + "\t" + e.nativeUnlearn(c[1] + "\t1"));
        } else if (c[0].equals("S")) {
          out.println("S\t" + c[1] + "\t" + e.nativeExportUserDictForUndo(new File(c[1]).getAbsolutePath()));
        } else if (c[0].equals("F")) {
          type(e, c[1]);
          out.println("F\t" + c[1] + "\t" + commitFirst(e));
        } else if (c[0].equals("N")) {
          e.nativeNoteOtherField(c[1].equals("1"));
        } else if (c[0].equals("K")) {
          type(e, c[1]);
          e.nativeProcessKey(c[2].charAt(0), 0);
          out.println("K\t" + c[1] + "\t" + c[2] + "\t" + e.nativeCommit());
          clear(e);
        } else if (c[0].equals("M")) {
          type(e, c[2]);
          String[][] r = rows(e);
          out.println("M\t" + c[1] + "\t" + c[2] + "\t" + c[3] + "\t" + rank(r, c[3]) + "\t" + head(r, 5));
          clear(e);
        }
        out.flush();
      }
    } finally { e.nativeDestroy(); }
    System.exit(0);
  }
}
