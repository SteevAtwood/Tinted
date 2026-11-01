package dev.tinted.engine.redaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SaltStoreTest {
  @TempDir Path dir;

  @Test
  void createsAnOwnerOnlySaltInAPrivateDirectory() throws IOException {
    Path file = dir.resolve("app/salt");

    byte[] salt = SaltStore.loadOrCreate(file);

    assertThat(salt).hasSize(Fingerprinter.SALT_BYTES);
    assertThat(Files.getPosixFilePermissions(file))
        .isEqualTo(PosixFilePermissions.fromString("rw-------"));
    assertThat(Files.getPosixFilePermissions(file.getParent()))
        .isEqualTo(PosixFilePermissions.fromString("rwx------"));
  }

  @Test
  void returnsTheSameSaltOnTheNextRun() {
    Path file = dir.resolve("salt");

    assertThat(SaltStore.loadOrCreate(file)).isEqualTo(SaltStore.loadOrCreate(file));
  }

  @Test
  void refusesASaltOtherUsersCanRead() throws IOException {
    Path file = dir.resolve("salt");
    SaltStore.loadOrCreate(file);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));

    assertThatThrownBy(() -> SaltStore.loadOrCreate(file))
        .isInstanceOf(SaltStore.SaltException.class)
        .hasMessageContaining("readable by other users");
  }

  @Test
  void refusesASaltOfTheWrongSize() throws IOException {
    Path file = dir.resolve("salt");
    SaltStore.loadOrCreate(file);
    Files.write(file, new byte[4]);

    assertThatThrownBy(() -> SaltStore.loadOrCreate(file))
        .isInstanceOf(SaltStore.SaltException.class)
        .hasMessageContaining("wrong size");
  }
}
