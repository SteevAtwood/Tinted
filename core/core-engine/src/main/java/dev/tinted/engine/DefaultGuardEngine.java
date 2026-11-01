package dev.tinted.engine;

import dev.tinted.engine.detection.DetectionPipeline;
import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.GuardInput;
import dev.tinted.engine.policy.Policy;
import dev.tinted.engine.redaction.Fingerprinter;
import dev.tinted.engine.redaction.Redactor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Stateless after construction and safe to call from many threads. */
public final class DefaultGuardEngine implements GuardEngine {
  private record Scored(Finding finding, Action action) {}

  /** Which finding names an overlapping group: strongest action, then severity, then length. */
  private static final Comparator<Scored> STRONGEST =
      Comparator.comparing(Scored::action)
          .reversed()
          .thenComparing(s -> s.finding().severity(), Comparator.reverseOrder())
          .thenComparing(s -> s.finding().length(), Comparator.reverseOrder())
          .thenComparing(s -> s.finding().ruleId());

  private final DetectionPipeline pipeline;
  private final Policy policy;

  public DefaultGuardEngine(RuleSet rules, Policy policy, byte[] salt) {
    this.pipeline = new DetectionPipeline(rules, new Fingerprinter(salt));
    this.policy = policy;
  }

  @Override
  public Decision evaluate(GuardInput input) {
    long started = System.nanoTime();
    String text = input.text();
    checkSize(text);

    List<Scored> scored = new ArrayList<>();
    for (Finding finding : pipeline.scan(text)) {
      String secret = text.substring(finding.start(), finding.end());
      if (!policy.allowlisted(finding, secret)) {
        scored.add(new Scored(finding, policy.actionFor(finding)));
      }
    }
    List<Scored> resolved = resolveOverlaps(scored);

    Action action =
        resolved.stream().map(Scored::action).max(Comparator.naturalOrder()).orElse(Action.ALLOW);
    Optional<String> redacted =
        action == Action.REDACT
            ? Optional.of(
                Redactor.redact(
                    text,
                    resolved.stream()
                        .filter(s -> s.action() == Action.REDACT)
                        .map(Scored::finding)
                        .toList()))
            : Optional.empty();
    return new Decision(
        action,
        resolved.stream().map(Scored::finding).toList(),
        redacted,
        policy.id(),
        System.nanoTime() - started);
  }

  private void checkSize(String text) {
    // A char never encodes to fewer than one byte, so the cheap length check cannot reject wrongly.
    int limit = policy.maxInputBytes();
    if (text.length() > limit || text.getBytes(StandardCharsets.UTF_8).length > limit) {
      throw new InputTooLargeException(limit);
    }
  }

  /**
   * Leaves at most one finding per overlapping group. Stronger actions go first and a weaker
   * finding that touches one is dropped, so a {@code WARN} rule can never hide a {@code REDACT} one
   * on the same text. Within one action, findings that overlap merge into the strongest one and it
   * takes the union of their spans, so no part of either secret stays visible.
   */
  private static List<Scored> resolveOverlaps(List<Scored> scored) {
    List<Scored> kept = new ArrayList<>();
    for (Action action : List.of(Action.BLOCK, Action.REDACT, Action.WARN, Action.ALLOW)) {
      List<Scored> candidates =
          scored.stream()
              .filter(s -> s.action() == action)
              .filter(s -> kept.stream().noneMatch(k -> overlap(k.finding(), s.finding())))
              .sorted(Comparator.comparingInt(s -> s.finding().start()))
              .toList();
      List<Scored> group = new ArrayList<>();
      int groupEnd = -1;
      for (Scored candidate : candidates) {
        if (!group.isEmpty() && candidate.finding().start() >= groupEnd) {
          kept.add(merge(group));
          group.clear();
        }
        group.add(candidate);
        groupEnd = Math.max(groupEnd, candidate.finding().end());
      }
      if (!group.isEmpty()) {
        kept.add(merge(group));
      }
    }
    kept.sort(Comparator.comparingInt(s -> s.finding().start()));
    return kept;
  }

  private static boolean overlap(Finding a, Finding b) {
    return a.start() < b.end() && b.start() < a.end();
  }

  private static Scored merge(List<Scored> group) {
    Scored strongest = group.stream().min(STRONGEST).orElseThrow();
    int start = group.stream().mapToInt(s -> s.finding().start()).min().orElseThrow();
    int end = group.stream().mapToInt(s -> s.finding().end()).max().orElseThrow();
    Finding f = strongest.finding();
    return new Scored(
        new Finding(f.ruleId(), f.category(), f.severity(), start, end, f.fingerprint()),
        strongest.action());
  }
}
