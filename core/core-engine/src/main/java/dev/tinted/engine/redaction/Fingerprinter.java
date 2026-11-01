package dev.tinted.engine.redaction;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Salted fingerprints of secret values. The first 16 hex characters identify a value for allowlists
 * and dedup; placeholders use the first 6 of those.
 */
public final class Fingerprinter {
  public static final int SALT_BYTES = 32;
  private static final String ALGORITHM = "HmacSHA256";
  private static final int FINGERPRINT_BYTES = 8;

  private final byte[] salt;

  public Fingerprinter(byte[] salt) {
    if (salt.length != SALT_BYTES) {
      throw new IllegalArgumentException("salt must be " + SALT_BYTES + " bytes");
    }
    this.salt = salt.clone();
  }

  public String fingerprint(String secret) {
    try {
      // Mac is not thread-safe, so each call gets its own.
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(salt, ALGORITHM));
      byte[] digest = mac.doFinal(secret.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest, 0, FINGERPRINT_BYTES);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(ALGORITHM + " is unavailable");
    }
  }

  @Override
  public String toString() {
    return "Fingerprinter[]";
  }
}
