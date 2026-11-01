package dev.tinted.engine.redaction;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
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

  public static byte[] loadOrCreate(Path file) {
    try {
      byte[] created = createIfAbsent(file);
      return created != null ? created : read(file);
    } catch (IOException e) {
      throw new SaltException("cannot access salt file " + file);
    }
  }

  private static byte[] createIfAbsent(Path file) throws IOException {
    if (Files.exists(file)) {
      return null;
    }
    createPrivateDirectories(file.getParent());
    byte[] salt = new byte[Fingerprinter.SALT_BYTES];
    new SecureRandom().nextBytes(salt);
    try (var out =
        Files.newByteChannel(
            file,
            Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
            privateFile(file))) {
      out.write(java.nio.ByteBuffer.wrap(salt));
      return salt;
    } catch (FileAlreadyExistsException e) {
      return null;
    }
  }

  private static byte[] read(Path file) throws IOException {
    if (isPosix(file)) {
      Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(file);
      if (permissions.stream().anyMatch(SaltStore::isGroupOrOther)) {
        throw new SaltException("salt file is readable by other users: " + file);
      }
    }
    byte[] salt = Files.readAllBytes(file);
    if (salt.length != Fingerprinter.SALT_BYTES) {
      throw new SaltException("salt file has the wrong size: " + file);
    }
    return salt;
  }

  private static void createPrivateDirectories(Path dir) throws IOException {
    if (dir == null || Files.exists(dir)) {
      return;
    }
    if (isPosix(dir.getRoot())) {
      Files.createDirectories(
          dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    } else {
      Files.createDirectories(dir);
    }
  }

  private static FileAttribute<?>[] privateFile(Path file) throws IOException {
    if (isPosix(file.getParent())) {
      return new FileAttribute<?>[] {
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
      };
    }
    return new FileAttribute<?>[0];
  }

  private static boolean isPosix(Path path) {
    return path != null && path.getFileSystem().supportedFileAttributeViews().contains("posix");
  }

  private static boolean isGroupOrOther(PosixFilePermission permission) {
    return switch (permission) {
      case OWNER_READ, OWNER_WRITE, OWNER_EXECUTE -> false;
      default -> true;
    };
  }
}
