import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;

/**
 * 简/繁 output (2026-10-30). Before this, the APK carried no OpenCC tables, so turning traditionalization on
 * changed nothing. Arguments: the built library directory and a fresh test user directory listing rime_ice,
 * double_pinyin_flypy, t9_pinyin and pinyin_14jian, with assets/rime_chinese/opencc copied in (never an
 * installed app's data). For each layout the same word must come out simplified with the option off and in
 * Taiwan everyday forms (台灣, 計畫, 了解 — assets/rime_chinese/opencc/cyime_s2tw.json) with it on.
 */
public final class TraditionalOutputProbe {
  static final String T9_DIGITS = "22233344455566677778889999";
  static final String MERGED14_KEYS = "ABCDEDGGUJJlmBOOQEATUCQZTZ";
  /** {pinyin, flypy double pinyin, simplified, Taiwan form} */
  static final String[][] WORDS = {
    {"taiwan", "tdwj", "台湾", "台灣"}, {"jihua", "jihx", "计划", "計畫"}, {"liaojie", "lnjp", "了解", "了解"},
    {"taifeng", "tdfg", "台风", "颱風"}, {"toufa", "tzfa", "头发", "頭髮"}, {"guitai", "gvtd", "柜台", "櫃檯"},
    {"ni", "ni", "你", "妳"}, {"nimen", "nimf", "你们", "妳們"},
    {"zhoujielun", "vzjply", "周杰伦", "周杰倫"}, {"linjunjie", "lbjyjp", "林俊杰", "林俊傑"},
  };
  static int failures = 0;

  public static void main(String[] args) throws Exception {
    RimeEngine.loadReplayLibrary(args[0]);
    File user = new File(args[1]);
    RimeEngine e = new RimeEngine();
    e.nativeInitialize(user.getPath(), user.getPath());
    try {
      for (String config : new String[]{"cyime_s2tw.json", "cyime_s2tw_user.json"}) {
        String path = new File(user, "opencc/" + config).getAbsolutePath();
        for (String[] pair : new String[][]{{"周杰伦的歌", "周杰倫的歌"}, {"听杰倫", "聽杰倫"},
            {"杰威尔音乐", "杰威爾音樂"}, {"李連杰", "李連杰"}, {"杰出的林俊杰", "傑出的林俊傑"},
            {"余先生的其余著作", "余先生的其餘著作"}, {"很赞同按个赞", "很贊同按個讚"}, {"侄子的大炮", "姪子的大砲"},
            {"头发干了", "頭髮乾了"}, {"喂你好", "喂你好"}, {"买衣服干嘛", "買衣服幹嘛"}, {"给赞比亚", "給贊比亞"}, {"点个赞", "點個讚"}, {"你们", "你們"}}) {
          String result = e.nativeOpenccConvert(path, pair[0]);
          check(config + " " + pair[0] + " -> " + result, pair[1].equals(result));
          check(config + " converts its output consistently", result.equals(e.nativeOpenccConvert(path, result)));
        }
      }
      // Back to simplified, for learning and for the text before the cursor (cyime_tw2s.json) and for 注音, 仓颉 (cyime_t2s.json).
      for (String[] pair : new String[][]{{"看著我睡著了", "看着我睡着了"}, {"名著和著作", "名著和著作"}, {"看著書", "看着书"}, {"顯著增加", "显著增加"}, {"林柏叡", "林柏叡"}, {"不要著急", "不要着急"},
          {"暱稱想像揹包", "昵称想象背包"}, {"这个景点的", "这个景点的"}, {"顯著", "显著"}, {"显著", "显著"}}) {
        for (String config : new String[]{"cyime_tw2s.json", "cyime_t2s.json"}) {
          String result = e.nativeOpenccConvert(new File(user, "opencc/" + config).getAbsolutePath(), pair[0]);
          check(config + " " + pair[0] + " -> " + result, pair[1].equals(result));
        }
      }
      String only = e.nativeOpenccConvert(new File(user, "opencc/cyime_tw2s.json").getAbsolutePath(), "妳們的砲彈");
      check("cyime_tw2s.json 妳們的砲彈 -> " + only, only.equals("你们的炮弹"));
      e.nativeEnsureT9SchemaPatches("t9_pinyin");
      if (!new File(user, "build/t9_pinyin.schema.yaml").isFile()) maintain(e);
      if (!e.nativeCreateSession()) throw new Exception("session unavailable");
      for (String schema : new String[] {"rime_ice", "double_pinyin_flypy", "t9_pinyin", "pinyin_14jian"}) {
        boolean t9 = schema.equals("t9_pinyin");
        for (String[] w : WORDS) {
          String code = switch (schema) {
            case "t9_pinyin" -> map(w[0], T9_DIGITS);
            case "pinyin_14jian" -> map(w[0], MERGED14_KEYS);
            case "double_pinyin_flypy" -> w[1];
            default -> w[0];
          };
          for (boolean traditional : new boolean[] {false, true}) {
            if (!e.nativeSwitchSchema(schema)) throw new Exception("schema unavailable: " + schema);
            e.nativeSetOption("ascii_mode", false);
            e.nativeSetOption("traditionalization", traditional);
            clear(e, t9);
            for (char c : code.toCharArray()) {
              e.beginReplayKey();
              if (!e.nativeProcessKey(c, 0)) throw new Exception("unhandled key " + c);
              if (t9) e.nativeT9FlushRimeInput();
            }
            String[][] rows = e.nativeInspectCandidates(8);
            String want = traditional ? w[3] : w[2];
            boolean found = false;
            StringBuilder head = new StringBuilder();
            for (int i = 0; i < Math.min(rows.length, 5); i++) {
              head.append(rows[i][0]).append(' ');
              if (rows[i][0].equals(want)) found = true;
            }
            check(schema + " " + code + (traditional ? " 繁 " : " 简 ") + "→ " + want + " in top 5: " + head, found);
            clear(e, t9);
          }
        }
      }
    } finally { e.nativeDestroy(); }
    System.out.println(failures == 0 ? "PASS" : "FAIL " + failures);
    if (failures > 0) System.exit(1);
  }

  static String map(String letters, String keys) {
    StringBuilder out = new StringBuilder();
    for (char c : letters.toCharArray()) out.append(keys.charAt(c - 'a'));
    return out.toString();
  }

  static void clear(RimeEngine e, boolean t9) {
    if (t9) e.nativeT9ClearComposition(1);
    e.nativeSetInput("");
    if (t9) e.nativeT9FlushRimeInput();
  }

  static void check(String what, boolean ok) {
    if (!ok) failures++;
    System.out.println((ok ? "  ok   " : "  FAIL ") + what);
  }

  static void maintain(RimeEngine e) throws Exception {
    e.nativeStartMaintenance(true);
    long until = System.currentTimeMillis() + 1200000;
    while (e.nativeIsMaintaining()) {
      if (System.currentTimeMillis() > until) throw new Exception("maintenance timeout");
      Thread.sleep(100);
    }
  }
}
