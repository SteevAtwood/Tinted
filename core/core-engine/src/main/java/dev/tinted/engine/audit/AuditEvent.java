package dev.tinted.engine.audit;

import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Severity;
import dev.tinted.engine.model.Source;
import java.time.Instant;
import java.util.List;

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
      String ruleId, String category, Severity severity, String fingerprint) {}

  public static AuditEvent of(long id, Instant at, Source source, Decision decision) {
    return new AuditEvent(
        id,
        at.toString(),
        source,
        decision.action(),
        decision.findings().stream()
            .map(f -> new AuditFinding(f.ruleId(), f.category(), f.severity(), f.fingerprint()))
            .toList(),
        decision.durationNanos() / 1_000);
  }
}
