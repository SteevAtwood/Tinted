package dev.tinted.engine.model;

import java.util.Objects;

/** Text to evaluate. {@link #toString()} reports only its length. */
public record GuardInput(String text, Source source, String policyId) {
  public GuardInput {
    Objects.requireNonNull(text, "text");
    Objects.requireNonNull(source, "source");
  }

  @Override
  public String toString() {
    return "GuardInput[source="
        + source
        + ", policyId="
        + policyId
        + ", length="
        + text.length()
        + "]";
  }
}
