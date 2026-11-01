package dev.tinted.engine.model;

import java.util.Objects;

/**
 * One detected secret, described by metadata only. Offsets cover the secret group and index UTF-16
 * code units of the input, so they are valid in Java and JavaScript alike.
 */
public record Finding(
    String ruleId, String category, Severity severity, int start, int end, String fingerprint) {
  public Finding {
    Objects.requireNonNull(ruleId, "ruleId");
    Objects.requireNonNull(category, "category");
    Objects.requireNonNull(severity, "severity");
    Objects.requireNonNull(fingerprint, "fingerprint");
    if (start < 0 || end <= start) {
      throw new IllegalArgumentException("invalid span for rule " + ruleId);
    }
  }

  public int length() {
    return end - start;
  }
}
