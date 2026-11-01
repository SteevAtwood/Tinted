package dev.tinted.engine.model;

/** What a policy decides for a finding. Precedence: BLOCK > REDACT > WARN > ALLOW. */
public enum Action {
  ALLOW,
  WARN,
  REDACT,
  BLOCK
}
