package dev.tinted.engine.redaction;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Set;

/** Loads the local salt, creating it with owner-only permissions on first use. */
public final class SaltStore {
  private SaltStore() {}

  /** Thrown when the salt file cannot be used. Messages name the path only. */
  public static final class SaltException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    SaltException(String message) {
      super(message);
    }
  }

  public static byte[] loadOrCreate(Path saltFile) {
    Path file = saltFile.toAbsolutePath();
    try {
      checkDirectory(file.getParent());
      if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
        create(file);
      }
      return read(file);
    } catch (IOException e) {
      throw new SaltException("cannot access salt file " + file);
    }
  }

  /**
   * Writes the salt completely to a private temp file, then links it into place. The link is atomic
   * and fails if the name exists, so concurrent first runs agree on one salt and nobody sees a
   * partial file.
   */
  private static void create(Path file) throws IOException {
    Path dir = file.getParent();
    if (isPosix(dir)) {
      Files.createDirectories(
          dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    } else {
      Files.createDirectories(dir);
    }
    Path temp =
        isPosix(dir)
            ? Files.createTempFile(
                dir,
                ".salt",
                ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            : Files.createTempFile(dir, ".salt", ".tmp");
    try {
      byte[] salt = new byte[Fingerprinter.SALT_BYTES];
      new SecureRandom().nextBytes(salt);
      try (FileChannel out = FileChannel.open(temp, StandardOpenOption.WRITE)) {
        ByteBuffer buffer = ByteBuffer.wrap(salt);
        while (buffer.hasRemaining()) {
          out.write(buffer);
        }
        out.force(true);
      }
      Files.createLink(file, temp);
    } catch (FileAlreadyExistsException e) {
      // Another process created it first. Its salt wins.
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  private static byte[] read(Path file) throws IOException {
    BasicFileAttributes attributes =
        Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    if (!attributes.isRegularFile()) {
      throw new SaltException("salt file is not a regular file: " + file);
    }
    if (isPosix(file)) {
      Set<PosixFilePermission> permissions =
          Files.readAttributes(file, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
              .permissions();
      if (permissions.stream().anyMatch(SaltStore::isGroupOrOther)) {
        throw new SaltException("salt file is readable by other users: " + file);
      }
    }
    byte[] salt;
    try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      salt = in.readNBytes(Fingerprinter.SALT_BYTES + 1);
    }
    if (salt.length != Fingerprinter.SALT_BYTES) {
      throw new SaltException("salt file has the wrong size: " + file);
    }
    return salt;
  }

  /** Someone who can write to the directory could swap the salt, so that is refused. */
  private static void checkDirectory(Path dir) throws IOException {
    if (!Files.isDirectory(dir) || !isPosix(dir)) {
      return;
    }
    Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(dir);
    if (permissions.contains(PosixFilePermission.GROUP_WRITE)
        || permissions.contains(PosixFilePermission.OTHERS_WRITE)) {
      throw new SaltException("salt directory is writable by other users: " + dir);
    }
  }

  private static boolean isPosix(Path path) {
    return path.getFileSystem().supportedFileAttributeViews().contains("posix");
  }

  private static boolean isGroupOrOther(PosixFilePermission permission) {
    return switch (permission) {
      case OWNER_READ, OWNER_WRITE, OWNER_EXECUTE -> false;
      default -> true;
    };
  }
}
