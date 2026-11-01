package dev.tinted.engine;

import java.nio.file.Path;
import java.util.Locale;

/** Per-user data locations. Callers pass the result in, so tests can use a temp directory. */
public final class AppDirs {
  private AppDirs() {}

  /** Where the salt, {@code daemon.json}, and settings live. */
  public static Path dataDir() {
    String home = System.getProperty("user.home");
    String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    if (os.contains("mac")) {
      return Path.of(home, "Library", "Application Support", "Tinted");
    }
    if (os.contains("win")) {
      String appData = System.getenv("APPDATA");
      return appData != null ? Path.of(appData, "Tinted") : Path.of(home, "Tinted");
    }
    String xdg = System.getenv("XDG_DATA_HOME");
    // The XDG spec says relative values are invalid and must be ignored.
    return xdg != null && Path.of(xdg).isAbsolute()
        ? Path.of(xdg, "tinted")
        : Path.of(home, ".local", "share", "tinted");
  }

  /** Where {@code audit.jsonl} lives. */
  public static Path logDir() {
    String home = System.getProperty("user.home");
    String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    if (os.contains("mac")) {
      return Path.of(home, "Library", "Logs", "Tinted");
    }
    if (os.contains("win")) {
      return dataDir().resolve("Logs");
    }
    String xdg = System.getenv("XDG_STATE_HOME");
    return xdg != null && Path.of(xdg).isAbsolute()
        ? Path.of(xdg, "tinted")
        : Path.of(home, ".local", "state", "tinted");
  }
}
