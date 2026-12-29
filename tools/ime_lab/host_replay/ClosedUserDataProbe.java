import com.kingzcheung.xime.rime.RimeEngine;
import java.io.File;

/**
 * Restoring a backup, exporting and merging learned words replace user dictionaries after closing the engine
 * (RimeEngine.withClosedUserData). This probe opens schemas, closes the engine and checks that no *.userdb
 * directory is still open: Windows refuses to rename a directory that holds an open file. While a schema is
 * selected at least one dictionary must refuse, otherwise the check itself proves nothing. The round is
 * repeated because the engine is reopened in the same process afterwards. Windows only. Arguments: the built
 * library directory, a copy of a deployed user directory (never an installed app's data), schema ids.
 */
public final class ClosedUserDataProbe {
  public static void main(String[] args) throws Exception {
    RimeEngine.loadReplayLibrary(args[0]);
    File user = new File(args[1]);
    RimeEngine e = new RimeEngine();
    int failures = 0;
    for (int round = 1; round <= 2; round++) {
      e.nativeInitialize(user.getPath(), user.getPath());
      if (!e.nativeCreateSession()) throw new Exception("session unavailable");
      int open = 0;
      for (int i = 2; i < args.length; i++) {
        if (!e.nativeSwitchSchema(args[i])) throw new Exception("cannot select " + args[i]);
        open += openDictionaries(user, "round " + round + ", " + args[i]);
      }
      if (open == 0) { System.out.println("FAIL no dictionary was open while typing; the check is void"); failures++; }
      e.nativeDestroy();
      failures += openDictionaries(user, "round " + round + ", engine closed");
    }
    System.out.println(failures == 0 ? "RESULT pass" : "RESULT fail: " + failures);
    System.out.flush();
    Runtime.getRuntime().halt(failures == 0 ? 0 : 1);
  }

  private static int openDictionaries(File user, String when) throws Exception {
    int open = 0;
    File[] files = user.listFiles((dir, name) -> name.endsWith(".userdb"));
    for (File file : files == null ? new File[0] : files) {
      File moved = new File(user, file.getName() + ".probe");
      if (!file.renameTo(moved)) { open++; System.out.println(when + ": " + file.getName() + " is open"); }
      else if (!moved.renameTo(file)) throw new Exception("cannot restore " + file);
    }
    if (open == 0) System.out.println(when + ": all closed");
    return open;
  }
}
