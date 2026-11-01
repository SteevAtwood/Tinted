package dev.tinted.engine.model;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The outcome of an evaluation. {@code redactedText} still holds the user's text around the
 * placeholders, so {@link #toString()} never prints it. {@code allowlisted} counts findings the
 * policy allowlist dropped, which appear nowhere else.
 */
public record Decision(
    Action action,
    List<Finding> findings,
    Optional<String> redactedText,
    String policyId,
    long durationNanos,
    int allowlisted) {
  public Decision {
    Objects.requireNonNull(action, "action");
    Objects.requireNonNull(redactedText, "redactedText");
    findings = List.copyOf(findings);
  }

  @Override
  public String toString() {
    return "Decision[action="
        + action
        + ", findings="
        + findings.size()
        + ", redacted="
        + redactedText.isPresent()
        + ", policyId="
        + policyId
        + ", durationNanos="
        + durationNanos
        + ", allowlisted="
        + allowlisted
        + "]";
  }
}
