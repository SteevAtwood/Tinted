package dev.tinted.engine.detection;

/** A rule file cannot be used. Messages name the rule and the problem, never file content. */
public final class RuleSetException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public RuleSetException(String message) {
    super(message);
  }
}
