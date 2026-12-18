package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AllowlistFileTest {
  private static final String FP_A = "0123456789abcdef";
  private static final String FP_B = "fedcba9876543210";

  @TempDir Path dir;

  @Test
  void loadsNothingWhenThereIsNoFile() {
    assertThat(new AllowlistFile(dir).load().size()).isZero();
  }

  @Test
  void savesAndLoadsFingerprintsInAPrivateSortedFile() throws Exception {
    AllowlistFile file = new AllowlistFile(dir);

    file.save(Set.of(FP_B, FP_A));

    assertThat(file.load().snapshot()).containsExactlyInAnyOrder(FP_A, FP_B);
    assertThat(Files.getPosixFilePermissions(dir.resolve("allowlist.json")))
        .isEqualTo(PosixFilePermissions.fromString("rw-------"));
    String json = Files.readString(dir.resolve("allowlist.json"));
    assertThat(json.indexOf(FP_A)).isLessThan(json.indexOf(FP_B));
    assertThat(json).doesNotContain("value", "text");
  }

  @Test
  void ignoresABrokenFileAndEntriesThatAreNotFingerprints() throws Exception {
    Files.writeString(dir.resolve("allowlist.json"), "{ not json");
    assertThat(new AllowlistFile(dir).load().size()).isZero();

    Files.writeString(
        dir.resolve("allowlist.json"),
        "{\"version\":1,\"fingerprints\":[\"" + FP_A + "\",\"AKIATINTEDFAKE234567\",\"short\"]}");

    assertThat(new AllowlistFile(dir).load().snapshot()).containsExactly(FP_A);
  }

  @Test
  void aFileWithoutTheListLoadsAsEmptyInsteadOfStoppingTheDaemon() throws Exception {
    Files.writeString(dir.resolve("allowlist.json"), "{\"version\":1}");
    assertThat(new AllowlistFile(dir).load().size()).isZero();

    Files.writeString(dir.resolve("allowlist.json"), "{\"version\":1,\"fingerprints\":null}");
    assertThat(new AllowlistFile(dir).load().size()).isZero();
  }

  @Test
  void aFileHoldingJsonNullLoadsAsEmptyInsteadOfStoppingTheDaemon() throws Exception {
    Files.writeString(dir.resolve("allowlist.json"), "null");

    assertThat(new AllowlistFile(dir).load().size()).isZero();
  }

  @Test
  void recognizesAFingerprint() {
    assertThat(AllowlistFile.isFingerprint(FP_A)).isTrue();
    assertThat(AllowlistFile.isFingerprint("0123456789ABCDEF")).isFalse();
    assertThat(AllowlistFile.isFingerprint("0123456789abcde")).isFalse();
    assertThat(AllowlistFile.isFingerprint(null)).isFalse();
  }
}
