package dev.tinted.daemon;

import com.fasterxml.jackson.core.JacksonException;
import dev.tinted.engine.policy.RuntimeAllowlist;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;

/**
 * {@code allowlist.json}: the fingerprints the user allowed through the app, kept across restarts.
 * It holds fingerprints only, never a value, and the policy file is never touched. A broken file is
 * logged and ignored, which costs the user their earlier choices and not their protection.
 */
final class AllowlistFile {
  static final String NAME = "allowlist.json";
  private static final System.Logger LOG = System.getLogger(AllowlistFile.class.getName());
  private static final int MAX_BYTES = 1024 * 1024;

  record Contents(int version, List<String> fingerprints) {}

  private final Path file;
  private final ReentrantLock lock = new ReentrantLock();

  AllowlistFile(Path dir) {
    this.file = dir.resolve(NAME);
  }

  RuntimeAllowlist load() {
    RuntimeAllowlist allowlist = new RuntimeAllowlist();
    try {
      if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
        return allowlist;
      }
      if (Files.size(file) > MAX_BYTES) {
        LOG.log(System.Logger.Level.WARNING, "allowlist file is too large, ignoring it");
        return allowlist;
      }
      Contents contents = Json.MAPPER.readValue(Files.readAllBytes(file), Contents.class);
      if (contents == null) {
        // The JSON document "null" parses, and gives no object to read.
        LOG.log(System.Logger.Level.WARNING, "allowlist file is not valid, ignoring it");
        return allowlist;
      }
      int ignored = 0;
      for (String fingerprint :
          contents.fingerprints() == null ? List.<String>of() : contents.fingerprints()) {
        if (isFingerprint(fingerprint)) {
          allowlist.add(fingerprint);
        } else {
          ignored++;
        }
      }
      if (ignored > 0) {
        LOG.log(System.Logger.Level.WARNING, "allowlist entries ignored: " + ignored);
      }
    } catch (JacksonException e) {
      LOG.log(System.Logger.Level.WARNING, "allowlist file is not valid, ignoring it");
    } catch (IOException e) {
      LOG.log(System.Logger.Level.WARNING, "cannot read the allowlist: " + e.getClass().getName());
    }
    return allowlist;
  }

  /** Writes the whole set. Sorted, so two daemons with the same choices write the same bytes. */
  void save(Set<String> fingerprints) throws IOException {
    lock.lock();
    try {
      Set<String> sorted = new TreeSet<>(fingerprints);
      Path dir = file.getParent();
      Path temp = Files.createTempFile(dir, ".allowlist", ".tmp", PrivateFiles.fileAttributes(dir));
      try {
        Files.write(temp, Json.bytes(new Contents(1, List.copyOf(sorted))));
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
      } finally {
        Files.deleteIfExists(temp);
      }
    } finally {
      lock.unlock();
    }
  }

  static boolean isFingerprint(String value) {
    if (value == null || value.length() != 16) {
      return false;
    }
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) {
        return false;
      }
    }
    return true;
  }
}
