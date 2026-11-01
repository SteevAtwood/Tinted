package dev.tinted.engine.audit;

import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.Severity;
import dev.tinted.engine.model.Source;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;

/**
 * What the audit log and the event stream record about a decision. Built field by field from a
 * {@link Decision}, and no field can hold input text, offsets into it, or the redacted text.
 */
public record AuditEvent(
    long id,
    String timestamp,
    Source source,
    Action action,
    List<AuditFinding> findings,
    long durationMicros) {
  public AuditEvent {
    findings = List.copyOf(findings);
  }

  /** The part of a finding that may be recorded. */
  public record AuditFinding(
      String ruleId, String category, Severity severity, String fingerprint, Action action) {}

  /**
   * @param actionFor what the policy does with one finding, which can be less than the decision's
   *     action when a text holds both a key and something it only warns about
   */
  public static AuditEvent of(
      long id, Instant at, Source source, Decision decision, Function<Finding, Action> actionFor) {
    return new AuditEvent(
        id,
        at.toString(),
        source,
        decision.action(),
        decision.findings().stream()
            .map(
                f ->
                    new AuditFinding(
                        f.ruleId(),
                        f.category(),
                        f.severity(),
                        f.fingerprint(),
                        actionFor.apply(f)))
            .toList(),
        decision.durationNanos() / 1_000);
  }
}
