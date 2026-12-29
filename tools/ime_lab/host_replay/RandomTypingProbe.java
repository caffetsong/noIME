import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

/**
 * 随机按键：每种键盘打字、选词、退格、空格、标点、大写、固定、忘词、开关无痕，看住三件事：
 * 选中的词一定上屏或留在编码前面；没打完的编码不会一声不响消失；同一屏候选没有重复。
 * ChaosInputProbe 只有三种拼音键盘，查的是清空和异常；这里补上双拼、五笔、仓颉、速成、注音、笔画，查的是文字。
 * -Dpause=true：再加上「光标前有字」和「停一下」。随机给前文（汉字、数字、标点、上一条消息、表情、被切成一半的表情），
 * 随机停下来整理候选（键盘停手后做的那几步），看住：编码不变，候选不重复，打字时看见的首选还翻得到。
 * 参数：引擎库目录、部署用的用户目录（专用的拷贝，会写进学习记录）、种子、每种键盘的步数、方案……
 */
public final class RandomTypingProbe {
  static final ArrayDeque<String> trace = new ArrayDeque<>();
  static final Map<String, Integer> kinds = new TreeMap<>();
  static final Map<String, List<String>> samples = new HashMap<>();
  /** App 按设置写给引擎的开关（ImeSessionController），会改写、增删候选。没有这项的方案不受影响。 */
  static final String[] OPTIONS = {"emoji", "cyime_symbol_names", "cyime_chemical_formulas", "traditionalization",
      "cyime_datetime", "full_shape"};
  /** 光标前的字，键盘照 getTextBeforeCursor 给：可能从表情中间切开；\u001d 前面的是上一条消息（PreviousMessage.kt）。 */
  static final String[] BEFORE = {"我们去", "这家店的", "好的，", "周边有什么酒店呢？", "3", "下午 3:", "25", "2.5", "一共10", "星期2",
      "\n", "。", "她说", "123456789012", "abc", "v2", "😀", "好😀", "\uDE00好", "好\uD83D", "妈妈来了\u001d", "周边有景点吗？\u001d",
      "😀\u001d", "\u001d", "１２", "①", "\u200d", " ", "你好 ", "龘", "𠮷", "𠮷3", "\u001d3", "好的，\u001d，"};
  static final boolean PAUSE = Boolean.getBoolean("pause");
  static int pauses, changed;
  static RimeEngine e;
  static String schema;
  static Random r;

  public static void main(String[] args) throws Exception {
    RimeEngine.loadReplayLibrary(args[0]);
    File user = new File(args[1]);
    long seed = Long.parseLong(args[2]);
    int steps = Integer.parseInt(args[3]);
    e = new RimeEngine();
    e.nativeInitialize(user.getPath(), user.getPath());
    e.nativeEnsureT9SchemaPatches("t9_pinyin");
    boolean deployed = true;
    for (int i = 4; i < args.length; i++) deployed &= new File(user, "build/" + args[i] + ".schema.yaml").isFile();
    if (!deployed) {
      e.nativeStartMaintenance(true);
      while (e.nativeIsMaintaining()) Thread.sleep(100);
    }
    if (!e.nativeCreateSession()) throw new Exception("session unavailable");
    for (int i = 4; i < args.length; i++) {
      schema = args[i];
      r = new Random(seed);
      if (!e.nativeSwitchSchema(schema) || !schema.equals(e.nativeGetCurrentSchema())) { report("方案打不开", ""); continue; }
      e.nativeSetOption("ascii_mode", false);
      e.nativeSetIncognito(false);
      trace.clear();
      clear();
      for (int step = 0; step < steps; step++) step();
      clear();
    }
    e.nativeDestroy();
    int bad = 0;
    for (Map.Entry<String, Integer> kind : kinds.entrySet()) {
      System.out.println(kind.getValue() + "\t" + kind.getKey());
      for (String sample : samples.get(kind.getKey())) System.out.println("    " + sample);
      if (!kind.getKey().contains("（提示）")) bad += kind.getValue();
    }
    if (PAUSE) System.out.println("停顿 " + pauses + " 次，换了首选 " + changed + " 次");
    System.out.println("VIOLATIONS " + bad);
    if (bad != 0) System.exit(1);
  }

  static void step() {
    if (PAUSE && r.nextInt(5) == 0 && !e.nativeGetInput().isEmpty()) { pause(); look(); return; }
    if (PAUSE && e.nativeGetInput().isEmpty() && digits().isEmpty() && r.nextInt(3) == 0) before();
    int pick = r.nextInt(100);
    // 九键下空格、标点、大写不直接送引擎：App 自己选首选、清空、再上屏。
    if (schema.startsWith("t9") && pick >= 82 && pick < 93) { if (pick < 87) press('\'', 0); else clear(); return; }
    if (pick < 62) press(letter(), 0);
    else if (pick < 70) press('\b', 0xff08);
    else if (pick < 82) choose();
    else if (pick < 87) press(' ', 0);
    else if (pick < 91) press(",.;/-'".charAt(r.nextInt(6)), 0);
    else if (pick < 93) press((char) ('A' + r.nextInt(26)), 0);
    else if (pick < 95) forget();
    else if (pick < 96) pin();
    else if (pick < 97) { boolean on = r.nextBoolean(); log(on ? "开无痕" : "关无痕"); e.nativeSetIncognito(on); }
    else {
      clear();
      if (r.nextInt(3) == 0) {
        String option = OPTIONS[r.nextInt(OPTIONS.length)];
        // 九键选繁体字时 App 先转回简体再交给引擎（RimeEngine.learnedText），这里没有那张表。
        if (schema.startsWith("t9") && option.equals("traditionalization")) option = "emoji";
        boolean on = r.nextBoolean();
        log((on ? "开" : "关") + option);
        e.nativeSetOption(option, on);
      }
    }
    look();
  }

  static final String[] AROUND = {"吃饭然后回家看电视吧", "的", "，好", "", "参观", "你", "是我们", "不😀", "\ud83d", "时间"};

  static void before() {
    String text = r.nextInt(4) == 0 ? null : BEFORE[r.nextInt(BEFORE.length)];
    if (text != null && r.nextInt(4) == 0) text = BEFORE[r.nextInt(BEFORE.length)] + text;
    log("前文[" + text + "]");
    e.nativeSetT9LeftContext(text);
    // 回头改中间的词：光标后面有字，刚删掉几个字。
    String after = r.nextInt(3) == 0 ? AROUND[r.nextInt(AROUND.length)] : null, removed = r.nextInt(3) == 0 ? AROUND[r.nextInt(AROUND.length)] : null;
    log("后文[" + after + "] 删掉[" + removed + "]");
    e.nativeSetTextAfter(after);
    e.nativeSetTextRemoved(removed);
    if (r.nextInt(6) == 0) e.nativeNoteOtherField(r.nextBoolean());
    if (text != null && r.nextInt(4) == 0) e.nativeNoteTypedText(text);
  }

  /** 停手以后键盘做的整理（SentenceEvalProbe、ChatReplay.settle 同样的几步）。 */
  static void pause() {
    String input = e.nativeGetInput(), left = digits();
    String[][] rows = e.nativeInspectCandidates(60);
    String first = rows.length == 0 ? null : rows[0][0];
    log("停");
    pauses++;
    long until = System.currentTimeMillis() + 5000;
    int state = e.nativeT9RefinementState();
    try {
      while (state == 1 && System.currentTimeMillis() < until) { Thread.sleep(2); state = e.nativeT9RefinementState(); }
    } catch (InterruptedException ignored) { }
    if (state == 1) report("整理五秒没做完", input);
    if (state == 2) e.nativeRefineT9Sentences();
    if (state != 1 && !schema.startsWith("t9")) e.nativeRefineOmission();
    if (!e.nativeGetInput().equals(input) || !digits().equals(left)) report("停一下编码变了", input + " → " + e.nativeGetInput());
    rows = e.nativeInspectCandidates(200);
    if (first == null) return;
    if (rows.length == 0) { report("停一下候选没了", input + " 原首选 " + first); return; }
    if (!rows[0][0].equals(first)) changed++;
    for (String[] row : rows) if (row[0].equals(first)) return;
    report("停一下原首选翻不到了", input + " 原首选 " + first + " 现首选 " + rows[0][0]);
  }

  static char letter() {
    if (schema.startsWith("t9")) return (char) ('2' + r.nextInt(8));
    if (schema.startsWith("stroke")) return "hspnz".charAt(r.nextInt(5));
    if (schema.contains("zhuyin")) return "1qaz2wsxedcrfv5tgbyhnujm8ik,9ol.0p;/-3467".charAt(r.nextInt(41));
    if (schema.startsWith("wubi") || schema.contains("cangjie") || schema.contains("quick")) return (char) ('a' + r.nextInt(25));
    // 拼音多打常见音节，纯随机字母几乎不成词。
    return "aaaeeeiiiinnnoouughhsszzdjxylmwbctqrkfpv".charAt(r.nextInt(40));
  }

  static void press(char c, int special) {
    String before = e.nativeGetInput(), left = digits();
    log(special == 0 ? String.valueOf(c) : "退格");
    boolean taken = e.nativeProcessKey(special == 0 ? c : special, 0);
    flush();
    String committed = text(e.nativeCommit()), after = e.nativeGetInput();
    if (!committed.isEmpty()) log("→" + committed);
    if (schema.startsWith("t9") && c >= '2' && c <= '9' && !digits().equals(left + c)) report("按了数字没接在后面", left + " + " + c + " = " + digits());
    if (before.isEmpty() || special != 0) return;
    if (after.isEmpty() && committed.isEmpty()) report("编码消失，什么都没上屏", before + " + " + c);
    if (taken && committed.isEmpty() && after.equals(before) && c != ' ') report("按键没反应（提示）", before + " + " + c);
    if (!taken && !after.isEmpty()) report("键没人接，编码还在（提示）", before + " + " + c);
  }

  static void choose() {
    String[][] rows = e.nativeInspectCandidates(60);
    if (rows.length == 0) return;
    int index = r.nextInt(3) > 0 ? 0 : r.nextInt(rows.length);
    // 表情、符号没有注释，走另一条路，随机很少碰上：有只对应编码前一段的就多选它。
    if (r.nextInt(3) == 0) for (int i = 0; i < rows.length; i++)
      if (rows[i][1].isEmpty() && Integer.parseInt(rows[i][6]) < e.nativeGetInput().length()) { index = i; break; }
    String text = rows[index][0], before = e.nativeGetInput(), left = digits();
    log("选" + index + text);
    boolean whole = false;
    if (schema.startsWith("t9")) {
      // 同 App：没有注释的候选（表情、符号）对应到编码末尾时整段上屏，只对应前一段时照选词处理（T9InputController）。
      whole = rows[index][1].isEmpty() && !e.nativeT9LeavesDigits(text)
          || e.nativeT9SelectCandidate(rows[index][1], text, text.codePointCount(0, text.length()));
      flush();
    } else e.nativeSelectCandidateByGlobalIndex(index);
    String committed = text(e.nativeCommit()), after = e.nativeGetInput();
    if (!committed.isEmpty()) log("→" + committed);
    if (schema.startsWith("t9")) {   // 九键的上屏由 App 拼：选完只剩后面没用掉的数字
      String now = whole ? "" : digits();
      if (whole && Integer.parseInt(rows[index][6]) < before.replaceAll("[' ]+$", "").length()) report("没选的编码丢了", before + " 选 " + text);
      if (whole && !left.isEmpty()) { e.nativeT9ClearComposition(1); flush(); e.nativeSetInput(""); }
      if (left.isEmpty()) return;
      if (whole != now.isEmpty()) report(whole ? "说选完了却还剩数字" : "没选完却没有剩下的数字", left + " 选 " + text + " 剩 " + now);
      else if (now.length() >= left.length()) report("选了词数字没减少", left + " 选 " + text + " 剩 " + now);
      else if (!left.endsWith(now)) report("剩下的数字不对", left + " 选 " + text + " 剩 " + now);
      if (!now.isEmpty()) e.nativeSetInput(text(e.nativeT9GetRemainingDigits()));   // 同 T9InputController.refreshRemainingInput
      return;
    }
    if (after.isEmpty() && !committed.contains(text)) report("选的词没上屏", before + " 选 " + text + " 得 " + committed);
    if (!after.isEmpty() && !committed.isEmpty() && !committed.contains(text)) report("上屏的不是选的", before + " 选 " + text + " 得 " + committed);
  }

  /** 九键还没选掉的数字；别的键盘为空。 */
  static String digits() {
    return schema.startsWith("t9") ? text(e.nativeT9GetRemainingDigits()).replaceAll("[^2-9]", "") : "";
  }

  static void look() {
    String[][] rows = e.nativeInspectCandidates(60);
    HashSet<String> seen = new HashSet<>();
    for (String[] row : rows) {
      if (row[0].isEmpty()) report("空候选", e.nativeGetInput());
      else if (row[0].indexOf('\uFFFD') >= 0) report("候选有乱码", e.nativeGetInput() + " " + row[0]);
      else if (!seen.add(row[0])) report("候选重复", e.nativeGetInput() + " " + row[0]);
    }
  }

  static void forget() {
    String[][] rows = e.nativeInspectCandidates(10);
    if (rows.length == 0) return;
    int index = r.nextInt(rows.length);
    log("忘" + rows[index][0]);
    e.nativeForgetCandidate(index, true);
  }

  static void pin() {
    String[][] rows = e.nativeInspectCandidates(10);
    if (rows.length == 0) return;
    int index = r.nextInt(rows.length);
    boolean on = r.nextInt(3) > 0;
    log((on ? "固定" : "取消固定") + rows[index][0]);
    e.nativeSetCandidatePinned(rows[index][0], on);
  }

  static void clear() {
    log("清空");
    if (schema.startsWith("t9")) { e.nativeT9ClearComposition(1); e.nativeT9FlushRimeInput(); }
    e.nativeSetInput("");
    e.nativeCommit();
    if (!e.nativeGetInput().isEmpty()) report("清空后还有编码", e.nativeGetInput());
  }

  static void flush() { if (schema.startsWith("t9")) e.nativeT9FlushRimeInput(); }
  static String text(String s) { return s == null ? "" : s; }
  static void log(String op) { trace.addLast(op); while (trace.size() > 18) trace.removeFirst(); }

  static void report(String kind, String detail) {
    String key = schema + " " + kind;
    kinds.merge(key, 1, Integer::sum);
    List<String> list = samples.computeIfAbsent(key, k -> new ArrayList<>());
    if (list.size() < 6) list.add(detail + "    ← " + String.join(" ", trace));
  }
}
