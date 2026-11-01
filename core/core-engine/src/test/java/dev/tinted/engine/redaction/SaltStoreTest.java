package dev.tinted.engine.redaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
  void concurrentFirstRunsAgreeOnOneSaltAndLeaveNoTempFiles() throws Exception {
    for (int round = 0; round < 50; round++) {
      Path file = dir.resolve("round" + round + "/salt");
      int threads = 8;
      CountDownLatch start = new CountDownLatch(1);
      List<Future<byte[]>> results = new ArrayList<>();
      try (var pool = Executors.newFixedThreadPool(threads)) {
        for (int i = 0; i < threads; i++) {
          results.add(
              pool.submit(
                  () -> {
                    start.await();
                    return SaltStore.loadOrCreate(file);
                  }));
        }
        start.countDown();
        byte[] first = results.get(0).get();
        for (Future<byte[]> result : results) {
          assertThat(result.get()).isEqualTo(first);
        }
      }
      try (var files = Files.list(file.getParent())) {
        assertThat(files.toList()).containsExactly(file);
      }
    }
  }

  @Test
  void refusesASymlink() throws IOException {
    Path target = dir.resolve("elsewhere");
    Files.write(target, new byte[Fingerprinter.SALT_BYTES]);
    Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-------"));
    Path file = dir.resolve("salt");
    Files.createSymbolicLink(file, target);

    assertThatThrownBy(() -> SaltStore.loadOrCreate(file))
        .isInstanceOf(SaltStore.SaltException.class)
        .hasMessageContaining("not a regular file");
  }

  @Test
  void refusesADirectoryOthersCanWrite() throws IOException {
    Path shared = dir.resolve("shared");
    Files.createDirectory(shared);
    Files.setPosixFilePermissions(shared, PosixFilePermissions.fromString("rwxrwxrwx"));

    assertThatThrownBy(() -> SaltStore.loadOrCreate(shared.resolve("salt")))
        .isInstanceOf(SaltStore.SaltException.class)
        .hasMessageContaining("writable by other users");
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
