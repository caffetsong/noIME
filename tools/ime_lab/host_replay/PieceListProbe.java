import com.kingzcheung.xime.rime.RimeEngine;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The listed pieces (没关火, 有点懒: PolicyTranslation::ListPieces) keep to what the user fixed of the reading:
 *   nine keys, a letter slid out among the taps: every candidate of all the keys has it there, and the pieces show their pinyin;
 *   26 and 14 keys, a syllable chosen on the rail after a pause: no piece made before it with another reading stays.
 * 2026-12-25 review: both let pieces of another reading through.
 *
 * PieceListProbe LIB USER   (USER: a disposable copy of a deployed directory). Exit code 1 when one fails.
 */
public final class PieceListProbe {
  static RimeEngine e;
  static int bad = 0;

  static void check(boolean ok, String what) {
    System.out.println((ok ? "PASS " : "FAIL ") + what);
    if (!ok) ++bad;
  }

  static List<String[]> whole(String[][] rows) {
    List<String[]> out = new ArrayList<>();
    for (String[] row : rows) if (row[0].length() == 3) out.add(row);
    return out;
  }

  static boolean has(String[][] rows, String text) {
    for (String[] row : rows) if (row[0].equals(text)) return true;
    return false;
  }

  static void nine(String taps, String letter, String rest, String text, boolean wanted) throws Exception {
    e.nativeSwitchSchema("t9_pinyin");
    e.nativeT9ClearComposition(1); e.nativeT9FlushRimeInput(); e.nativeSetInput("");
    e.nativeSetT9LeftContext("");
    for (char c : taps.toCharArray()) { e.nativeProcessKey(c, 0); e.nativeT9FlushRimeInput(); }
    if (!e.nativeT9FixLetter(letter)) throw new Exception("cannot fix " + letter);
    e.nativeT9FlushRimeInput();
    for (char c : rest.toCharArray()) { e.nativeProcessKey(c, 0); e.nativeT9FlushRimeInput(); }
    long start = System.nanoTime();
    while (e.nativeT9RefinementState() == 1 && System.nanoTime() - start < 3e9) Thread.sleep(2);
    if (e.nativeT9RefinementState() == 2) e.nativeRefineT9Sentences();
    e.nativeRefineWords();
    String[][] rows = e.nativeInspectCandidates(60);
    String wrong = "", name = "nine keys, " + taps + " " + letter + " " + rest;
    for (String[] row : whole(rows)) {
      String pinyin = row[1].replaceAll("[^a-z]", "");
      if (pinyin.length() == taps.length() + 1 + rest.length() && pinyin.charAt(taps.length()) != letter.toLowerCase().charAt(0) || pinyin.isEmpty())
        wrong += row[0] + "(" + row[1] + ") ";
    }
    check(wrong.isEmpty(), name + ": all have it" + (wrong.isEmpty() ? "" : ", not " + wrong));
    check(has(rows, text) == wanted, name + ": " + text + (wanted ? " listed" : " not listed") +
        " " + Arrays.toString(Arrays.stream(rows).limit(8).map(x -> x[0] + "(" + x[1] + ")").toArray()));
  }

  static void letters(String schema, String keys, String text, String reading) throws Exception {
    e.nativeSwitchSchema(schema);
    e.nativeSetInput("");
    e.nativeSetT9LeftContext("");
    for (char c : keys.toCharArray()) e.nativeProcessKey(c, 0);
    e.nativeRefineOmission();
    e.nativeRefineWords();
    check(has(e.nativeInspectCandidates(60), text), schema + " " + keys + ": " + text + " listed");
    for (String encoded : e.nativePinyinSyllableOptions()) {
      String[] value = encoded.split("\\t", -1);
      if (value.length != 5 || !value[1].equals(reading)) continue;
      String[] before = e.nativePinyinEditSnapshot();
      if (!e.nativeSelectPinyinSyllable(before[0], schema, Integer.parseInt(value[2]), Integer.parseInt(value[3]), Integer.parseInt(value[0])))
        throw new Exception("cannot choose " + reading);
      check(!has(e.nativeInspectCandidates(60), text), schema + " " + keys + ": " + text + " gone after " + reading + " is chosen");
      return;
    }
    throw new Exception("no reading " + reading + " in " + Arrays.toString(e.nativePinyinSyllableOptions()));
  }

  public static void main(String[] a) throws Exception {
    RimeEngine.loadReplayLibrary(a[0]);
    e = new RimeEngine();
    e.nativeInitialize(a[1], a[1]);
    e.nativeEnsureT9SchemaPatches("t9_pinyin");
    if (!e.nativeCreateSession()) throw new Exception("no session");
    try {
      e.nativeSwitchSchema("t9_pinyin");
      long start = System.nanoTime();
      while (System.nanoTime() - start < 3e9) Thread.sleep(50);  // the sentence model loads
      nine("6344826", "H", "86", "没关火", true);
      nine("6344826", "G", "86", "没关火", false);
      letters("rime_ice", "youdianlan", "有点懒", "yo");
      letters("pinyin_14jian", "TOUDUABlAB", "有点懒", "tou");
    } finally { e.nativeDestroy(); }
    System.exit(bad == 0 ? 0 : 1);
  }
}
