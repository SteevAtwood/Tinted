package dev.tinted.daemon;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** {@code daemon.json}: how the app finds this daemon. Readable by the owner only. */
final class DaemonFile {
  static final String NAME = "daemon.json";

  /** The contents of the file. {@link #toString()} leaves out the token. */
  record Contents(int port, String token, long pid, String version) {
    @Override
    public String toString() {
      return "DaemonFile[port=" + port + ", pid=" + pid + ", version=" + version + "]";
    }
  }

  private DaemonFile() {}

  /** Atomic, so the app never reads half a file. It replaces whatever a killed daemon left. */
  static void write(Path dir, Contents contents) throws IOException {
    Path temp = Files.createTempFile(dir, ".daemon", ".tmp", PrivateFiles.fileAttributes(dir));
    try {
      Files.write(temp, Json.bytes(contents));
      Files.move(temp, dir.resolve(NAME), StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  static void delete(Path dir) throws IOException {
    Files.deleteIfExists(dir.resolve(NAME));
  }
}
