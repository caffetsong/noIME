import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * Read-only sentence evaluation on the shipped engine (no device): type each clause on 9 keys, 14 keys,
 * 26 keys and 小鹤双拼, read the candidates right after the last key and again after the pause refinement
 * (the step the keyboard runs when typing stops), and record where the target clause is.
 *
 * SentenceEvalProbe LIB USER CASES OUT SCHEMAS SHARD/COUNT
 *   CASES: keys.tsv of keys.py (id, text, pinyin, flypy); SCHEMAS: comma list of t9_pinyin, pinyin_14jian,
 *   rime_ice, double_pinyin_flypy, double_pinyin_flypy_14jian, and eval_layout, eval_layout_flypy (layout_schema.py: a layout of
 *   the user's own with two letters on a key, -Dlayout.groups=we,rt,io,sd,fg,jk,xc,bn as given to it); SHARD/COUNT: this process takes rows with index % COUNT == SHARD.
 * Output, one row per schema and case: schema, id, keys, rank right after the last key, rank after the pause
 * (1-based within 100, -1 = absent), first candidate after the pause, first 5 after the pause (| separated),
 * microseconds for typing, microseconds waiting for the refinement, the engine's scoring status
 * ("sentence=ready" once the neural reranker is loaded; "not_requested" on every row means it never loaded,
 * e.g. t9_rerank.vocab missing, and the run does not measure the shipped engine).
 * -Dkey.ms=N waits N ms per key like a typist (default 0); -Dsettle.ms caps the pause wait (default 3000).
 * A sixth CASES column (keys.py of build_context_set.py cases) is set as the text before the cursor; -Dcontext.off=true
 * types the same clauses without it. Texts separated by U+001F: -Dcontext.pick=N takes the Nth; -Dcontext.last=N keeps its
 * last N chars.
 * A seventh column (build_pronoun_set.py): with -Dnote.last=true the engine is told that it was typed before the clause, as
 * the keyboard tells it of every commit; clauses without one ("-") are left out, for nothing takes the one before back.
 * -Drefine.SCHEMA=none | words: on a pause the letter keyboards do nothing, or only weigh a single word by the text before it
 * (nativeRefineWords), as the app did for some layouts and switches before 2026-12-25; not given = the whole pass;
 * full = the whole pass also when the schema names no look-up (漏键, 顺序 switched off: both names empty, read back as null).
 * -Dtype.split=N: a ' after every N syllables, as gliding types them (26 keys, 双拼, 14 keys). -Dtype.exact=true: 14 keys with one
 * letter, in the middle, slid out exactly (lower case). Schema eval_semicolon (layout_schema.py): 小鹤 with ing on ; as 微软双拼 has it.
 * -Drail.count=N: after the pause, choose the readings of the first N syllables on the rail, as a reader who sees the wrong word
 * does, and pause again; three more columns: rank then, first candidate and input
 * then. -Drail.sentences=true: as T9InputController did until 2026-12-25 once a reading was chosen, only whole sentences are weighed. -Dnine.split=N: nine keys, a ' (分词键) after every N syllables.
 * -Dnine.letters=true: nine keys, every letter flicked, so that the input is letters. -Dnine.refine=words | none: after the
 * queued sentence scores, nine keys only weigh a word by the text before it (nativeRefineWords), or do nothing more.
 * -Dtraditional=true: 繁体输出 on; the text before the cursor stands there in traditional characters, as this keyboard put it, and
 * the clause looked for is the traditional one. -Dtraditional.read=simplified: that text goes to the engine turned back into
 * simplified characters (RimeEngine.setLeftContext since 2026-12-25); not given = as it stands, what the app did before.
 * -Dretract=KEYS: one key too many typed and taken back with backspace before the candidates are read: the first of KEYS that is
 * not the last key of the clause. The first rank is then what the reader saw until 2026-12-26 on nine keys, where a pause after a backspace did nothing.
 * -Dlast.keys=N: of the last syllable only the first N keys are typed (0: none), as when the reader looks up in the middle of a
 * word; a candidate then counts when it begins with the clause up to that syllable.
 * -Dstages=true: five more columns, the pause step by step: microseconds until the queued scores were there, microseconds the
 * scores took to be put on (nativeRefineT9Sentences), the first candidate then, microseconds of the look-up after it
 * (nativeRefineOmission), and the first candidate before the pause. Tells how long the last step holds back a first choice
 * that is final already.
 * Schema cyime_zhuyin (注音): the keys are read from -Dzhuyin.keys=FILE (zhuyin_keys.py), -Dzhuyin.tones=typed (default) | none |
 * mainland; run it with -Dtraditional=true, as that keyboard writes, and -Drefine.cyime_zhuyin=full.
 * -Dmixed=true: 中英混输 on, and English in the candidates counts in any case (build_mixed_set.py: iphone for iPhone).
 * -Ddeploy.only=true only deploys the user directory (after a schema was changed).
 * The user directory is a disposable copy; nothing is learned (no candidate is ever chosen).
 */
public final class SentenceEvalProbe {
  static final boolean MIXED = Boolean.getBoolean("mixed");
  static final int LAST_KEYS = Integer.getInteger("last.keys", -1);

  static int rank(String[][] rows, String text) {
    if (LAST_KEYS >= 0) {
      String head = text.substring(0, text.length() - 1);
      for (int i = 0; i < rows.length; i++) if (rows[i].length > 0 && rows[i][0].startsWith(head)) return i + 1;
      return -1;
    }
    for (int i = 0; i < rows.length; i++) if (rows[i].length > 0 && (MIXED ? rows[i][0].equalsIgnoreCase(text) : rows[i][0].equals(text))) return i + 1;
    return -1;
  }

  static String merged14(String letters) {
    StringBuilder b = new StringBuilder();
    for (char c : letters.toCharArray()) if (c >= 'a' && c <= 'z') b.append(T9MixedLearnProbe.KEYS14.charAt(c - 'a'));
    return b.toString();
  }

  /** What tapping the keys of the user's own layout types: a key with two letters sends the first. */
  static String grouped(String letters) {
    StringBuilder b = new StringBuilder();
    for (char c : letters.toCharArray()) {
      char key = c;
      for (String g : System.getProperty("layout.groups", "we,rt,io,sd,fg,jk,xc,bn").split(",")) if (g.indexOf(c) > 0) key = g.charAt(0);
      if (c >= 'a' && c <= 'z') b.append(key);
    }
    return b.toString();
  }

  /** The keys of one syllable. */
  static String typed(String schema, String pinyin, String flypy) {
    switch (schema) {
      case "double_pinyin_flypy": return flypy;
      case "eval_semicolon": return pinyin.endsWith("ing") ? flypy.charAt(0) + ";" : flypy;
      case "double_pinyin_flypy_14jian": return merged14(flypy);
      case "eval_layout": return grouped(pinyin);
      case "eval_layout_flypy": return grouped(flypy);
      default: return schema.equals("t9_pinyin") && Boolean.getBoolean("nine.letters") ? pinyin : T9MixedLearnProbe.digits(pinyin);
    }
  }

  /** Chooses the reading of syllable `index` of the clause on the rail; false when the rail does not offer it. */
  static boolean choose(RimeEngine e, boolean nine, String pinyin, int index) {
    if (nine) {
      boolean taken = e.nativeT9SelectPinyinDirect(pinyin, pinyin.length());
      e.nativeT9FlushRimeInput();
      return taken;
    }
    for (String row : e.nativePinyinSyllableOptions()) {
      String[] option = row.split("\t", -1);
      if (option[1].equals(pinyin))
        return e.nativeSelectPinyinSyllable(e.nativeGetInput(), e.nativeGetCurrentSchema(), Integer.parseInt(option[2]),
            Integer.parseInt(option[3]), Integer.parseInt(option[0]));
    }
    return false;
  }

  static String first(RimeEngine e) {
    String[][] rows = e.nativeInspectCandidates(1);
    return rows.length > 0 ? rows[0][0].replace('\t', ' ') : "";
  }

  /** What the keyboard does when typing stops. */
  static void settle(RimeEngine e, boolean idle, long settleMs) throws Exception {
    long start = System.nanoTime();
    int state = e.nativeT9RefinementState();
    while (state == 1 && (System.nanoTime() - start) / 1_000_000 < settleMs) { Thread.sleep(2); state = e.nativeT9RefinementState(); }
    if (state == 2) e.nativeRefineT9Sentences();
    if (idle && state != 1) e.nativeRefineOmission();
  }

  static int committed, notListed;

  /** Types the keys after `left` and chooses `text`, the way LearnScriptProbe does; nothing when the list has not got it. */
  static void commit(RimeEngine e, boolean nine, boolean idle, long settleMs, String left, String keys, String text) throws Exception {
    e.nativeSetT9LeftContext(left); e.nativeSetTextAfter(null); e.nativeSetTextRemoved(null);
    for (char c : keys.toCharArray()) { e.nativeProcessKey(c, 0); if (nine) e.nativeT9FlushRimeInput(); }
    settle(e, idle, settleMs);
    String[][] rows = e.nativeInspectCandidates(200);
    int at = -1;
    for (int i = 0; i < rows.length && at < 0; i++) if (rows[i].length > 0 && rows[i][0].equals(text)) at = i;
    if (at < 0) notListed++;
    else {
      committed++;
      if (nine) { e.nativeT9SelectCandidate(rows[at][1], text, text.codePointCount(0, text.length())); e.nativeT9FlushRimeInput(); }
      else { e.nativeSelectCandidateByGlobalIndex(at); e.nativeCommit(); }
      e.nativeNoteTypedText(text);
      if (nine) e.nativeT9Memorize(text, "");
    }
    if (nine) { e.nativeT9ClearComposition(1); e.nativeT9FlushRimeInput(); }
    e.nativeSetInput("");
  }

  static java.util.Map<String, String> zhuyin;

  /** Clauses whose keys zhuyin_keys.py has none of are left out (null). */
  static String zhuyinKeys(String id) throws Exception {
    if (zhuyin == null) {
      int column = java.util.Arrays.asList("typed", "none", "mainland").indexOf(System.getProperty("zhuyin.tones", "typed")) + 1;
      zhuyin = new java.util.HashMap<>();
      for (String line : Files.readAllLines(new File(System.getProperty("zhuyin.keys")).toPath(), StandardCharsets.UTF_8)) {
        String[] f = line.split("\t", -1);
        zhuyin.put(f[0], f[column]);
      }
    }
    return zhuyin.get(id);
  }

  static String typed(String schema, String[] f) {
    String[] syllables = f[2].split("'");
    int split = Integer.getInteger(schema.equals("t9_pinyin") ? "nine.split" : "type.split", 0);
    if (f[3].length() != 2 * syllables.length) throw new IllegalArgumentException("flypy " + f[0]);
    StringBuilder keys = new StringBuilder();
    for (int i = 0; i < syllables.length; i++) {
      if (split > 0 && i > 0 && i % split == 0) keys.append('\'');
      String code = typed(schema, syllables[i], f[3].substring(2 * i, 2 * i + 2));
      if (LAST_KEYS >= 0 && i == syllables.length - 1) code = code.substring(0, Math.min(LAST_KEYS, code.length()));
      if (Boolean.getBoolean("type.exact") && schema.equals("pinyin_14jian") && i == syllables.length / 2)
        code = syllables[i].charAt(0) + code.substring(1);
      keys.append(code);
    }
    return keys.toString();
  }

  public static void main(String[] a) throws Exception {
    RimeEngine.loadReplayLibrary(a[0]);
    RimeEngine e = new RimeEngine();
    e.nativeInitialize(a[1], a[1]);
    e.nativeEnsureT9SchemaPatches("t9_pinyin");
    if (!new File(a[1], "build/double_pinyin_flypy.schema.yaml").isFile()) {
      e.nativeStartMaintenance(true);
      while (e.nativeIsMaintaining()) Thread.sleep(100);
    }
    if (Boolean.getBoolean("deploy.only")) {
      if (e.nativeIsMaintaining() || e.nativeStartMaintenance(true)) while (e.nativeIsMaintaining()) Thread.sleep(100);
      e.nativeDestroy();
      return;
    }
    if (!e.nativeCreateSession()) throw new Exception("no session");
    String[] part = a[5].split("/");
    int shard = Integer.parseInt(part[0]), count = Integer.parseInt(part[1]);
    boolean hadAfter = false, hadRemoved = false;
    long settleMs = Long.getLong("settle.ms", 3000), keyMs = Long.getLong("key.ms", 0);
    boolean noContext = Boolean.getBoolean("context.off");
    int pick = Integer.getInteger("context.pick", 0);
    boolean traditional = Boolean.getBoolean("traditional");
    boolean readSimplified = System.getProperty("traditional.read", "").equals("simplified");
    String toTraditional = new File(a[1], "opencc/cyime_s2tw.json").getPath(), toSimplified =
        new File(a[1], new File(a[1], "opencc/cyime_tw2s.json").isFile() ? "opencc/cyime_tw2s.json" : "opencc/cyime_t2s.json").getPath();
    List<String> lines = Files.readAllLines(new File(a[2]).toPath(), StandardCharsets.UTF_8);
    try (PrintStream out = new PrintStream(new File(a[3]), "UTF-8")) {
      for (String schema : a[4].split(",")) {
        if (!e.nativeSwitchSchema(schema)) throw new Exception("schema unavailable " + schema);
        e.nativeSetOption("ascii_mode", false);
        e.nativeSetOption("traditionalization", traditional);
        if (MIXED) e.nativeSetOption("cyime_mixed_input", true);
        T9MixedLearnProbe.schema = schema;
        boolean nine = schema.equals("t9_pinyin");
        // On a pause the keyboard refines like ChatReplay.settle(): nine keys' queued sentence scores, and the
        // spelling/sentence pass of schemas with an edit or omission schema (14 keys, 26 keys, 双拼).
        boolean idle = e.nativeGetSchemaString(schema, "cyime_edit_schema") != null
            || e.nativeGetSchemaString(schema, "cyime_omission_schema") != null
            // 14 键双拼的补查方案是空名（读出来是 null），键盘从 12-25 起停一下照样交给引擎整理（ImeSessionController.pauseRefines）。
            // -Drefine.k14double=true 照这样量；不写 = 以前的键盘，停一下什么也不做。
            || Boolean.getBoolean("refine.k14double") && schema.equals("double_pinyin_flypy_14jian")
            || schema.startsWith("eval_layout")
            || System.getProperty("refine." + schema, "").equals("full");
        // -Dnine.refine=words | none: nine keys after their sentences are weighed, only a word by the text before it, or nothing more.
        String refine = nine ? System.getProperty("nine.refine", "") : System.getProperty("refine." + schema, "");
        for (int n = 1; n < lines.size(); n++) {
          if ((n - 1) % count != shard || lines.get(n).isEmpty()) continue;
          String[] f = lines.get(n).split("\t", -1);
          if (traditional) f[1] = e.nativeOpenccConvert(toTraditional, f[1]);
          if (Boolean.getBoolean("note.last")) {
            if (f.length < 7 || f[6].equals("-")) continue;
            e.nativeNoteTypedText(f[6]);
          }
          // 14 键小鹤双拼：小鹤的键再按到 14 键的合并键上（键位同 14 键全拼）。
          String keys = schema.equals("cyime_zhuyin") ? zhuyinKeys(f[0]) : typed(schema, f);
          if (keys == null) continue;
          if (nine) { e.nativeT9ClearComposition(1); e.nativeT9FlushRimeInput(); } else e.nativeSetInput("");
          // build_context_set.py cases: the text before the clause is what the app reports in front of the cursor.
          // -Dcontext.shuffle=true: the context of a clause far down the list, as if the text box were in another chat.
          String[] row = f;
          if (Boolean.getBoolean("context.shuffle")) row = lines.get(1 + (n - 1 + (lines.size() - 1) / 2) % (lines.size() - 1)).split("\t", -1);
          String[] before = row.length > 5 ? row[5].split("\u001f", -1) : new String[0];
          String given = noContext || before.length == 0 ? null : before[Math.min(pick, before.length - 1)];
          // -Dcontext.last=N: only its last N chars, as the app reads them (getTextBeforeCursor(N), PreviousMessage.MAX_CHARS).
          int last = Integer.getInteger("context.last", 0);
          if (given != null && last > 0 && given.length() > last) given = given.substring(given.length() - last);
          if (traditional && given != null) {
            given = e.nativeOpenccConvert(toTraditional, given);
            if (readSimplified) given = e.nativeOpenccConvert(toSimplified, given);
          }
          // build_middle_set.py: U+001C and then the text after the cursor, and once more what was deleted there.
          // -Dafter.off=true types the word without the one, -Dremoved.off=true without the other, as the keyboard did until
          // 2026-12-26; -Dremoved.same=true: what was deleted was the word itself (deleted too far, and wanted back),
          // -Dremoved.rest=true: the word and everything after it, from the end of the sentence (all of it wanted back, or with the wrong word in it).
          String after = null;
          int cursor = given == null ? -1 : given.indexOf('\u001c');
          if (cursor >= 0) { after = given.substring(cursor + 1); given = given.substring(0, cursor); }
          String removed = null;
          int second = after == null ? -1 : after.indexOf('\u001c');
          if (second >= 0) { removed = after.substring(second + 1); after = after.substring(0, second); }
          if (Boolean.getBoolean("removed.same")) removed = f[1];
          if (Boolean.getBoolean("removed.rest")) { removed = (removed != null ? removed : f[1]) + (after == null ? "" : after); after = null; }
          // -Dremoved.learned=true: what was deleted went in here a moment ago, chosen from the list after the same text, with
          // learning on, as it is for everybody (the user directory learns: it is a disposable copy).
          if (Boolean.getBoolean("removed.learned") && removed != null) commit(e, nine, idle, settleMs, given, keys, removed);
          if (!Boolean.getBoolean("after.off")) { if (after != null || hadAfter) e.nativeSetTextAfter(after); hadAfter = after != null; }
          // -Dcontext.previous=true: the text is the previous message of an empty box, as PreviousMessage.kt gives it.
          e.nativeSetT9LeftContext(given != null && Boolean.getBoolean("context.previous") ? given + "\u001d" : given);
          // After the text before it: the engine notes where that was (RimeEngine.setLeftContext).
          if (!Boolean.getBoolean("removed.off")) { if (removed != null || hadRemoved) e.nativeSetTextRemoved(removed); hadRemoved = removed != null; }
          int fix = Integer.getInteger("nine.fix", 0), at = 0;
          java.util.Map<Integer, Character> fixed = fix > 0 ? new java.util.HashMap<>() : null;
          if (fix > 0) {
            int from = 0;
            String[] syllables = f[2].split("'");
            for (int i = 0; i < syllables.length; from += syllables[i++].length()) if (i > 0 && i % fix == 0) fixed.put(from, syllables[i].charAt(0));
          }
          long t0 = System.nanoTime();
          for (char c : keys.toCharArray()) {
            long k0 = System.nanoTime();
            // -Dnine.fix=N: every Nth syllable but the first is begun by flicking its first letter instead of tapping the key.
            Character flicked = nine && fixed != null ? fixed.get(at++) : null;
            if (flicked != null ? !e.nativeT9FixLetter(String.valueOf(flicked)) : !e.nativeProcessKey(c, 0))
              throw new Exception("unhandled key " + c + " in " + f[0]);
            if (nine) e.nativeT9FlushRimeInput();
            if (keyMs > 0) RimeEngine.waitForKeyInterval(k0, keyMs);
          }
          String retract = System.getProperty("retract", "");
          if (!retract.isEmpty()) {
            char extra = retract.charAt(0) != keys.charAt(keys.length() - 1) || retract.length() == 1 ? retract.charAt(0) : retract.charAt(1);
            for (int code : new int[] {extra, 0xff08}) {
              if (!e.nativeProcessKey(code, 0)) throw new Exception("unhandled key " + code + " in " + f[0]);
              if (nine) e.nativeT9FlushRimeInput();
            }
          }
          long typed = (System.nanoTime() - t0) / 1000;
          String[][] atOnce = e.nativeInspectCandidates(100);
          int immediate = rank(atOnce, f[1]);
          long w0 = System.nanoTime();
          int state = e.nativeT9RefinementState();
          while (state == 1 && (System.nanoTime() - w0) / 1_000_000 < settleMs) { Thread.sleep(5); state = e.nativeT9RefinementState(); }
          boolean stages = Boolean.getBoolean("stages");
          long w1 = System.nanoTime();
          if (state == 2) e.nativeRefineT9Sentences();
          long w2 = System.nanoTime();
          String afterScores = stages ? first(e) : "";
          long w3 = System.nanoTime();
          if (refine.equals("words")) e.nativeRefineWords();
          else if (idle && state != 1 && !refine.equals("none")) e.nativeRefineOmission();
          long w4 = System.nanoTime();
          long waited = (w4 - w0 - (w3 - w2)) / 1000;
          String[][] rows = e.nativeInspectCandidates(100);
          StringBuilder top = new StringBuilder();
          for (int i = 0; i < Math.min(5, rows.length); i++) { if (i > 0) top.append('|'); top.append(rows[i][0].replace('\t', ' ').replace('|', '/')); }
          int rail = Integer.getInteger("rail.count", 0);
          String chosen = "";
          if (rail > 0) {
            String[] syllables = f[2].split("'");
            boolean offered = true;
            for (int i = 0; i < Math.min(rail, syllables.length) && offered; i++) offered = choose(e, nine, syllables[i], i);
            settle(e, idle && !Boolean.getBoolean("rail.sentences"), settleMs);
            String[][] then = e.nativeInspectCandidates(100);
            chosen = "\t" + (offered ? rank(then, f[1]) : -9) + "\t" + (then.length > 0 ? then[0][0].replace('\t', ' ') : "") + "\t" + e.nativeGetInput();
          }
          out.println(String.join("\t", schema, f[0], keys, String.valueOf(immediate), String.valueOf(rank(rows, f[1])),
              rows.length > 0 ? rows[0][0].replace('\t', ' ') : "", top.toString(), String.valueOf(typed), String.valueOf(waited),
              e.nativeT9ScoringStatus()) + chosen + (!stages ? "" : "\t" + (w1 - w0) / 1000 + "\t" + (w2 - w1) / 1000 + "\t" + afterScores +
              "\t" + (w4 - w3) / 1000 + "\t" + (atOnce.length > 0 ? atOnce[0][0].replace('\t', ' ') : "")));
          if (nine) { e.nativeT9ClearComposition(1); e.nativeT9FlushRimeInput(); } else e.nativeSetInput("");
        }
      }
    } finally { e.nativeDestroy(); }
    if (committed + notListed > 0) System.out.println("committed first " + committed + ", not listed " + notListed);
  }
}
