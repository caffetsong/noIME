import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Random;

/**
 * 按键线程能调的原生函数随机乱调：按偏的落点、邻键、左栏点读音、光标、一个字一个字改、辅助码、忘词、固定、无痕、撤回、
 * 模糊音和纠错的开关、停一下、停到一半来键。参数一半照 App 的写法，一半写坏。只看崩不崩、有没有越界——配上
 * build_host.py --sanitize address 编的引擎（memory_check.sh）才看得见越界；候选对不对由 RandomTypingProbe 查。
 * 参数：引擎库目录、部署好的用户目录（专用的拷贝，会写进学习记录）、种子、每种键盘的步数、方案……
 */
public final class EveryCallProbe {
  static final String LETTERS = "aaaeeeiiiinnnoouughhsszzdjxylmwbctqrkfpv";
  static final String NEIGHBORS = "a:qwsz;b:vghn;c:xdfv;d:serfcx;e:wsdr;f:drtgvc;g:ftyhbv;h:gyujnb;i:ujko;j:huikmn;k:jiolm;l:kop;m:njk;"
      + "n:bhjm;o:iklp;p:ol;q:wa;r:edft;s:awedxz;t:rfgy;u:yhji;v:cfgb;w:qase;x:zsdc;y:tghu;z:asx";
  static final String[] OPTIONS = {"_cyime_pause_omission_off", "_cyime_pause_extra_off", "_cyime_pause_swap_off", "_cyime_merged_neighbor_off",
      "_cyime_digit_omission_off", "_cyime_digit_swap_off", "_cyime_digit_tap_off", "_cyime_candidate_comments", "_cyime_l_letter",
      "traditionalization", "emoji", "cyime_datetime", "extended_charset", "full_shape", "ascii_mode"};
  static final String[] BEFORE = {"我们去", "好的，", "周边有什么酒店呢？", "3", "下午 3:", "\n", "她说", "😀", "\uDE00好", "好\uD83D", "妈妈来了\u001d",
      "\u001d", "\u0000我", "𠮷", "", "a", "我昨天看了王菲演的重庆森林，她在里面特别可爱。我昨天看了王菲演的重庆森林，她在里面特别可爱。\u001d好的，"};
  static final ArrayDeque<String> trace = new ArrayDeque<>();
  static RimeEngine e;
  static Random r;
  static String schema;
  static boolean nine;

  static String text(String s) { return s == null ? "" : s; }
  static void log(String s) { trace.addLast(s); while (trace.size() > 40) trace.removeFirst(); }
  static void flush() { if (nine) e.nativeT9FlushRimeInput(); }
  static char key() { return nine ? (char) ('2' + r.nextInt(8)) : LETTERS.charAt(r.nextInt(LETTERS.length())); }

  static String junk() {
    String[] all = {"", "a", "ni", "zhong", "9", "26", "'", " ", "\t", "我", "我们", "😀", "zz;", "a:;;:", "?;?;?", "-1", "99999999999999999999",
        "0\t1", "^\t", "\n\n", "你好\t", "\u0001", "ang", "v", "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz"};
    return all[r.nextInt(all.length)];
  }

  /** 每个字母一段：按到的字母，后跟旁边的字母和代价（十分之一奈特）；没有落点是 ?。长短有时和编码对不上。 */
  static String touch(String input) {
    StringBuilder out = new StringBuilder();
    int n = Math.max(0, input.length() + (r.nextInt(4) == 0 ? r.nextInt(7) - 3 : 0));
    for (int i = 0; i < n; i++) {
      if (i > 0) out.append(';');
      if (r.nextInt(4) == 0) { out.append('?'); continue; }
      out.append(i < input.length() && r.nextInt(12) > 0 ? input.charAt(i) : key());
      for (int k = r.nextInt(4); k > 0; k--) out.append(nine ? "," : "").append(key()).append(r.nextInt(60));
    }
    return out.toString();
  }

  static void step() {
    int pick = r.nextInt(100);
    String input = text(e.nativeGetInput());
    if (pick < 42) {
      if (r.nextInt(3) == 0) { String t = touch(input + key()); log("落点" + t); e.nativeSetTouchCosts(t); }
      char c = key();
      log(String.valueOf(c));
      e.nativeProcessKey(c, 0); flush();
    } else if (pick < 48) { log("退格"); e.nativeProcessKey(0xff08, 0); flush(); }
    else if (pick < 60) pause();
    else if (pick < 66) choose();
    else if (pick < 70) {
      if (nine) {
        String[] some = {"qing", "jia", "wo", "ni", "zh", "shuang", "a", "g", junk()};
        String p = some[r.nextInt(some.length)];
        int n = r.nextInt(5) == 0 ? r.nextInt(12) - 3 : p.length();
        log("读音" + p + "/" + n); e.nativeT9SelectPinyinDirect(p, n);
        if (r.nextInt(3) == 0) { String l = String.valueOf((char) ('a' + r.nextInt(26))); log("定字母" + l); e.nativeT9FixLetter(l); }
        flush();
      } else syllable(input);
    } else if (pick < 73) { int at = r.nextInt(input.length() + 4) - 1; log("光标" + at); e.nativeSetCaret(at); }
    else if (pick < 76) edit();
    else if (pick < 79) {
      String s = r.nextInt(3) == 0 ? junk() : (r.nextBoolean() ? "^" : String.valueOf(r.nextInt(input.length() + 2))) + "\t" + (char) ('a' + r.nextInt(26));
      log("辅助码" + s); e.nativeSetAuxCode(s.getBytes(StandardCharsets.UTF_8)); e.nativeGetAuxCode();
    } else if (pick < 82) { String o = OPTIONS[r.nextInt(OPTIONS.length)]; boolean on = r.nextBoolean(); log((on ? "开" : "关") + o); e.nativeSetOption(o, on); }
    else if (pick < 86) {
      String b = r.nextInt(5) == 0 ? null : BEFORE[r.nextInt(BEFORE.length)];
      log("前文" + b); e.nativeSetT9LeftContext(b);
      if (b != null && r.nextInt(3) == 0) e.nativeNoteTypedText(b);
      if (r.nextInt(5) == 0) e.nativeNoteOtherField(r.nextBoolean());
    } else if (pick < 88) { String[][] rows = e.nativeInspectCandidates(10); if (rows.length > 0) { int i = r.nextInt(rows.length); log("忘" + rows[i][0]); e.nativeForgetCandidate(i, true); } }
    else if (pick < 90) { String[][] rows = e.nativeInspectCandidates(10); if (rows.length > 0) { int i = r.nextInt(rows.length); log("固定" + rows[i][0]); e.nativeSetCandidatePinned(rows[i][0], r.nextInt(3) > 0); } }
    else if (pick < 91) { boolean on = r.nextBoolean(); log("无痕" + on); e.nativeSetIncognito(on); }
    else if (pick < 92) { String n = r.nextInt(4) == 0 ? junk() : r.nextInt(4) == 0 ? "" : NEIGHBORS; log("邻键" + n.length()); e.nativeSetNeighborMap(n); }
    else if (pick < 94) {
      StringBuilder s = new StringBuilder(); for (int i = r.nextInt(40); i > 0; i--) s.append(r.nextInt(12) == 0 ? '\'' : key());
      log("整串" + s); if (nine) { e.nativeT9ClearComposition(1); flush(); } e.nativeSetInput(s.toString()); flush();
    } else if (pick < 95) { log("坏落点"); e.nativeSetTouchCosts(junk()); }
    else if (pick < 96) { log("放模型"); e.nativeRestSecondModel(); e.nativeReleaseT9ModelPages(); }
    else { log("清空"); if (nine) { e.nativeT9ClearComposition(r.nextInt(2)); flush(); } e.nativeSetInput(""); e.nativeCommit(); }
    if (r.nextInt(4) == 0) { e.nativePinyinEditSnapshot(); e.nativeSentenceEditSnapshot(); e.nativePinyinSyllableOptions(); }
    e.nativeInspectCandidates(r.nextInt(5) == 0 ? 300 : 20);
  }

  static void pause() {
    log("停");
    long until = System.currentTimeMillis() + 3000;
    while (e.nativeT9RefinementState() == 1 && System.currentTimeMillis() < until) Thread.yield();
    Thread later = null;
    if (r.nextInt(3) == 0) {
      final int wait = r.nextInt(120); final boolean commit = r.nextInt(3) == 0;
      later = new Thread(() -> { try { Thread.sleep(wait); } catch (InterruptedException x) { return; } e.nativeKeyWaiting(commit); });
      later.start();
    }
    boolean awaited = r.nextInt(4) == 0;
    if (awaited) e.nativeSetRefinementAwaited(true);
    if (nine) e.nativeRefineT9Sentences();
    if (r.nextInt(4) == 0) e.nativeRefineWords(); else e.nativeRefineOmission();
    if (awaited) e.nativeSetRefinementAwaited(false);
    e.nativeRefinementGaveWay();
    if (later != null) try { later.join(); } catch (InterruptedException x) { throw new RuntimeException(x); }
  }

  static void choose() {
    String[][] rows = e.nativeInspectCandidates(60);
    if (rows.length == 0) return;
    int i = r.nextInt(3) > 0 ? 0 : r.nextInt(rows.length);
    log("选" + i + rows[i][0]);
    if (nine) { e.nativeT9SelectCandidate(rows[i][1], rows[i][0], rows[i][0].codePointCount(0, rows[i][0].length())); flush(); }
    else e.nativeSelectCandidateByGlobalIndex(i);
    if (r.nextBoolean()) e.nativeCommit();
  }

  static void syllable(String input) {
    String[] options = e.nativePinyinSyllableOptions();
    if (options == null) return;
    int start = r.nextInt(input.length() + 2) - 1, end = start + r.nextInt(6) - 1, id = r.nextInt(5) == 0 ? r.nextInt(100000) - 5 : r.nextInt(420);
    // 选项里的头三个数是起点、终点、音节号（写法变了就当乱参数用）。
    if (options.length > 0 && r.nextInt(4) > 0) {
      String[] f = options[r.nextInt(options.length)].split("\t");
      try { start = Integer.parseInt(f[0]); end = Integer.parseInt(f[1]); id = Integer.parseInt(f[2]); } catch (RuntimeException ignored) { }
    }
    log("音节" + start + "-" + end + "#" + id);
    e.nativeSelectPinyinSyllable(input, schema, start, end, id);
    e.nativePinyinSyllablesChosen();
    if (r.nextInt(3) == 0) { log("撤音节"); e.nativeUndoPinyinSyllable(text(e.nativeGetInput()), schema); }
  }

  static void edit() {
    String[] s = e.nativeSentenceEditSnapshot();
    String input = text(e.nativeGetInput());
    if (s == null || input.isEmpty()) return;
    int a = r.nextInt(input.length()), b = Math.min(input.length(), a + 1 + r.nextInt(6));
    String code = r.nextInt(6) == 0 ? junk() : input.substring(a, b);
    log("改字" + a + "-" + b + code);
    String[] words = e.nativeSentenceEditCandidates(code, nine || r.nextBoolean() ? new int[0] : new int[] {r.nextInt(400), 0, 2}, a, b);
    String[][] rows = e.nativeInspectCandidates(1);
    String sentence = rows.length > 0 ? rows[0][0] : "";
    String word = words != null && words.length > 0 ? words[r.nextInt(words.length)].split("\t")[0] : junk();
    int n = sentence.codePointCount(0, sentence.length());
    int from = r.nextInt(n + 1), to = from + r.nextInt(3);
    e.nativeApplySentenceEdit(input, sentence, from, to, code, word, new int[] {r.nextInt(6), r.nextInt(6)}, new int[0]);
  }

  public static void main(String[] a) throws Exception {
    RimeEngine.loadReplayLibrary(a[0]);
    File user = new File(a[1]);
    long seed = Long.parseLong(a[2]);
    int steps = Integer.parseInt(a[3]);
    e = new RimeEngine();
    e.nativeInitialize(user.getPath(), user.getPath());
    e.nativeEnsureT9SchemaPatches("t9_pinyin");
    if (!e.nativeCreateSession()) throw new Exception("session unavailable");
    // 崩在原生代码里时 Java 没机会说话，所以先把最近的步骤写进文件。
    File last = new File(user, "every-call-trace.txt");
    try (java.io.RandomAccessFile out = new java.io.RandomAccessFile(last, "rw")) {
      for (int k = 4; k < a.length; k++) {
        schema = a[k]; nine = schema.startsWith("t9"); r = new Random(seed);
        if (!e.nativeSwitchSchema(schema)) throw new Exception("schema " + schema);
        e.nativeSetOption("ascii_mode", false);
        for (int i = 0; i < steps; i++) {
          step();
          if (Boolean.getBoolean("trace")) { out.setLength(0); out.seek(0); out.write((schema + " " + i + "\n" + String.join(" ", trace)).getBytes(StandardCharsets.UTF_8)); }
        }
        System.out.println(schema + " " + steps + " 步");
      }
    }
    e.nativeDestroy();
    System.out.println("走完了");
  }
}
