package dev.tinted.engine.redaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class FingerprinterTest {
  private static byte[] salt(int fill) {
    byte[] salt = new byte[Fingerprinter.SALT_BYTES];
    Arrays.fill(salt, (byte) fill);
    return salt;
  }

  @Test
  void sameSecretAndSaltGiveTheSameFingerprint() {
    Fingerprinter fingerprinter = new Fingerprinter(salt(1));

    assertThat(fingerprinter.fingerprint("value")).isEqualTo(fingerprinter.fingerprint("value"));
  }

  @Test
  void differentSaltGivesADifferentFingerprint() {
    assertThat(new Fingerprinter(salt(1)).fingerprint("value"))
        .isNotEqualTo(new Fingerprinter(salt(2)).fingerprint("value"));
  }

  @Test
  void fingerprintIsSixteenLowercaseHexCharacters() {
    assertThat(new Fingerprinter(salt(1)).fingerprint("value")).matches("[0-9a-f]{16}");
  }

  @Test
  void rejectsASaltOfTheWrongSize() {
    assertThatThrownBy(() -> new Fingerprinter(new byte[8]))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
