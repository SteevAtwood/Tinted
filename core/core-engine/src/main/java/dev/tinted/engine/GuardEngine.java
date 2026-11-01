package dev.tinted.engine;

import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.GuardInput;

/** The whole check: detect, drop allowlisted findings, apply the policy, redact, decide. */
public interface GuardEngine {
  /**
   * @throws InputTooLargeException when the input is over the policy's limit
   */
  Decision evaluate(GuardInput input);

  /**
   * What the user asks for by pressing Clean: like {@link #evaluate}, but everything above {@code
   * ALLOW} gets replaced, including what the policy only warns about or blocks. The policy decides
   * what to do unasked, and this is the user deciding for this one text.
   *
   * @throws InputTooLargeException when the input is over the policy's limit
   */
  default Decision redactAll(GuardInput input) {
    return evaluate(input);
  }
}
