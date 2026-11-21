package dev.tinted.daemon;

import dev.tinted.engine.model.Decision;
import java.util.concurrent.atomic.LongAdder;

/** Totals since the daemon started, for {@code /v1/status}. Only numbers, never content. */
final class Counters {
  /** Everything {@code /v1/status} reports. */
  record Snapshot(
      long checks,
      long scans,
      long redactions,
      long skippedOff,
      long allow,
      long warn,
      long redact,
      long block,
      long findings,
      long allowlisted,
      long timeouts,
      long busy,
      long tooLarge,
      long auditFailures,
      long droppedSubscribers,
      long allowlistAdds) {}

  final LongAdder checks = new LongAdder();
  final LongAdder scans = new LongAdder();
  final LongAdder redactions = new LongAdder();
  final LongAdder skippedOff = new LongAdder();
  final LongAdder timeouts = new LongAdder();
  final LongAdder busy = new LongAdder();
  final LongAdder tooLarge = new LongAdder();
  final LongAdder auditFailures = new LongAdder();
  final LongAdder droppedSubscribers = new LongAdder();
  final LongAdder allowlistAdds = new LongAdder();
  private final LongAdder allow = new LongAdder();
  private final LongAdder warn = new LongAdder();
  private final LongAdder redact = new LongAdder();
  private final LongAdder block = new LongAdder();
  private final LongAdder findings = new LongAdder();
  private final LongAdder allowlisted = new LongAdder();

  void record(Decision decision) {
    switch (decision.action()) {
      case ALLOW -> allow.increment();
      case WARN -> warn.increment();
      case REDACT -> redact.increment();
      case BLOCK -> block.increment();
    }
    findings.add(decision.findings().size());
    allowlisted.add(decision.allowlisted());
  }

  Snapshot snapshot() {
    return new Snapshot(
        checks.sum(),
        scans.sum(),
        redactions.sum(),
        skippedOff.sum(),
        allow.sum(),
        warn.sum(),
        redact.sum(),
        block.sum(),
        findings.sum(),
        allowlisted.sum(),
        timeouts.sum(),
        busy.sum(),
        tooLarge.sum(),
        auditFailures.sum(),
        droppedSubscribers.sum(),
        allowlistAdds.sum());
  }
}
