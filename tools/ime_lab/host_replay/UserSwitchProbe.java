import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 方案里的开关（user.yaml）：改了就要在盘上，几个线程一起改谁的都不能丢。UserSwitchProbe LIB USER   退出码 0 = 过。
 * 1. 会话开着时改一个开关，不关引擎，盘上就要有（安卓收掉进程时没有机会关引擎）；
 * 2. 三个线程各改 200 个开关，另一个线程不停换方案：全都读得回来，盘上也都在，没有剩下的临时文件；
 * 3. 盘上的文件任何时候读都是整份的（写到一半被收掉不会只剩半份）。
 */
public final class UserSwitchProbe {
  public static void main(String[] a) throws Exception {
    RimeEngine.loadReplayLibrary(a[0]);
    RimeEngine e = new RimeEngine();
    e.nativeInitialize(a[1], a[1]);
    if (!e.nativeCreateSession()) throw new Exception("no session");
    File file = new File(a[1], "user.yaml");
    boolean ok = true;
    e.nativeSwitchSchema("rime_ice");
    e.nativeSetUserConfigBool("var/option/saved_at_once", true);
    e.nativeSetUserConfigString("var/probe_text", "写下来");
    String disk = read(file);
    if (!disk.contains("saved_at_once: true") || !disk.contains("写下来")) { System.out.println("坏：改了没写盘"); ok = false; }
    AtomicInteger running = new AtomicInteger(3), torn = new AtomicInteger(), reads = new AtomicInteger();
    Thread[] writers = new Thread[3];
    for (int t = 0; t < 3; t++) {
      final int id = t;
      writers[t] = new Thread(() -> {
        for (int i = 0; i < 200; i++) {
          e.nativeSetUserConfigBool("var/option/w" + id + "_" + i, true);
          if (!e.nativeGetUserConfigBool("var/option/w" + id + "_" + i)) torn.incrementAndGet();
        }
        running.decrementAndGet();
      });
      writers[t].start();
    }
    Thread reader = new Thread(() -> {
      while (running.get() > 0) {
        try { if (!read(file).contains("saved_at_once: true")) torn.addAndGet(1000); reads.incrementAndGet(); }
        catch (java.io.IOException x) { torn.addAndGet(1000); }
      }
    });
    reader.start();
    int switched = 0;
    while (running.get() > 0) e.nativeSwitchSchema(switched++ % 2 == 0 ? "pinyin_14jian" : "rime_ice");
    for (Thread w : writers) w.join();
    reader.join();
    disk = read(file);
    int lost = 0, unwritten = 0;
    for (int t = 0; t < 3; t++) for (int i = 0; i < 200; i++) {
      if (!e.nativeGetUserConfigBool("var/option/w" + t + "_" + i)) lost++;
      if (!disk.contains("w" + t + "_" + i + ": true")) unwritten++;
    }
    System.out.println("600 个开关：丢了 " + lost + "，没写盘 " + unwritten + "；写完当场读不到 " + torn.get() % 1000
        + "，盘上半份 " + torn.get() / 1000 + " / " + reads.get() + " 次；同时换方案 " + switched + " 次");
    if (lost + unwritten + torn.get() > 0) ok = false;
    if (new File(a[1], "user.yaml.saving").exists()) { System.out.println("坏：剩下了临时文件"); ok = false; }
    e.nativeDestroy();
    System.out.println(ok ? "过" : "没过");
    System.exit(ok ? 0 : 1);
  }

  static String read(File f) throws java.io.IOException { return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : ""; }
}
