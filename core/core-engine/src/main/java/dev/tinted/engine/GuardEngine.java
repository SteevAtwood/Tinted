package dev.tinted.engine;

import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.GuardInput;

/** The whole check: detect, drop allowlisted findings, apply the policy, redact, decide. */
public interface GuardEngine {
  /**
   * @throws InputTooLargeException when the input is over the policy's limit
   */
  Decision evaluate(GuardInput input);
}
