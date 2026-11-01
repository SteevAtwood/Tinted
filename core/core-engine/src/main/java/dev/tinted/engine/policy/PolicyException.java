package dev.tinted.engine.policy;

import java.util.List;

/** A policy file is invalid. Allowlist regexes may be sensitive, so values never appear here. */
public final class PolicyException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  private final transient List<PolicyError> errors;

  public PolicyException(List<PolicyError> errors) {
    super("policy is invalid: " + errors.size() + " problem(s)");
    this.errors = List.copyOf(errors);
  }

  public List<PolicyError> errors() {
    return errors;
  }
}
