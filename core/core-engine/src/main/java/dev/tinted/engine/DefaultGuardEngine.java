package dev.tinted.engine;

import dev.tinted.engine.detection.DetectionPipeline;
import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.detection.ScanInterruptedException;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.GuardInput;
import dev.tinted.engine.policy.Policy;
import dev.tinted.engine.policy.RuntimeAllowlist;
import dev.tinted.engine.redaction.Fingerprinter;
import dev.tinted.engine.redaction.Redactor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Stateless after construction and safe to call from many threads. Detection, fingerprinting,
 * allowlisting, and merging check for interruption, so a caller that gave up gets its CPU back. A
 * single regex match cannot be stopped, and neither can the short redaction step.
 */
public final class DefaultGuardEngine implements GuardEngine {
  record Scored(Finding finding, Action action) {}

  /** Which finding names an overlapping group: strongest action, then severity, then length. */
  private static final Comparator<Scored> STRONGEST =
      Comparator.comparing(Scored::action)
          .reversed()
          .thenComparing(s -> s.finding().severity(), Comparator.reverseOrder())
          .thenComparing(s -> s.finding().length(), Comparator.reverseOrder())
          .thenComparing(s -> s.finding().ruleId());

  private final DetectionPipeline pipeline;
  private final Policy policy;
  private final RuntimeAllowlist runtimeAllowlist;
  private final Fingerprinter fingerprinter;

  public DefaultGuardEngine(RuleSet rules, Policy policy, byte[] salt) {
    this(rules, policy, new RuntimeAllowlist(), salt);
  }

  /**
   * @param runtimeAllowlist fingerprints allowed while running, on top of the policy's own list.
   *     The engine reads it on every scan, so an addition applies to the next check.
   */
  public DefaultGuardEngine(
      RuleSet rules, Policy policy, RuntimeAllowlist runtimeAllowlist, byte[] salt) {
    this.fingerprinter = new Fingerprinter(salt);
    this.pipeline = new DetectionPipeline(rules, fingerprinter);
    this.policy = policy;
    this.runtimeAllowlist = runtimeAllowlist;
  }

  @Override
  public Decision evaluate(GuardInput input) {
    return run(input, false);
  }

  @Override
  public Decision redactAll(GuardInput input) {
    return run(input, true);
  }

  private Decision run(GuardInput input, boolean everything) {
    long started = System.nanoTime();
    String text = input.text();
    checkSize(text);

    List<Scored> scored = new ArrayList<>();
    int allowlisted = 0;
    for (Finding finding : pipeline.scan(text)) {
      ScanInterruptedException.throwIfInterrupted();
      String secret = text.substring(finding.start(), finding.end());
      if (policy.allowlistedByRuleOrRegex(finding, secret)) {
        allowlisted++;
      } else {
        scored.add(new Scored(finding, policy.actionFor(finding)));
      }
    }
    // Looking for an allowed member costs a pass over the findings a group covers. Most checks
    // have no allowed finding at all, and then every group stands as it merged.
    boolean anyAllowed =
        scored.stream().anyMatch(s -> allowedFingerprint(s.finding().fingerprint()));
    List<Scored> byStart = new ArrayList<>(anyAllowed ? scored : List.of());
    byStart.sort(Comparator.comparingInt(s -> s.finding().start()));
    int from = 0;
    List<Scored> resolved = new ArrayList<>();
    for (Scored group : resolveOverlaps(scored, text)) {
      ScanInterruptedException.throwIfInterrupted();
      // A merge can widen a span, and the widened span gets its own fingerprint: that is the one
      // the user sees, cleans, and allows. So fingerprints are checked on what the merge produced.
      if (allowedFingerprint(group.finding().fingerprint())) {
        allowlisted++;
        continue;
      }
      if (!anyAllowed) {
        resolved.add(group);
        continue;
      }
      // Else one member of the group may be allowed, say a key the user accepted that now sits
      // inside a password literal. That member goes, and what is left merges again on its own.
      // Groups come sorted by start, so a finding that ends before this one is behind every later
      // group too, and the search never has to go back to it.
      while (from < byStart.size()
          && byStart.get(from).finding().end() <= group.finding().start()) {
        from++;
      }
      List<Scored> members = new ArrayList<>();
      for (int i = from;
          i < byStart.size() && byStart.get(i).finding().start() < group.finding().end();
          i++) {
        if (overlaps(byStart.get(i).finding(), group.finding())) {
          members.add(byStart.get(i));
        }
      }
      List<Scored> kept =
          members.stream().filter(s -> !allowedFingerprint(s.finding().fingerprint())).toList();
      if (kept.size() == members.size()) {
        resolved.add(group);
      } else {
        allowlisted += members.size() - kept.size();
        resolved.addAll(resolveOverlaps(kept, text));
      }
    }
    resolved.sort(Comparator.comparingInt(s -> s.finding().start()));

    Action strongest =
        resolved.stream().map(Scored::action).max(Comparator.naturalOrder()).orElse(Action.ALLOW);
    Action action = everything && strongest != Action.ALLOW ? Action.REDACT : strongest;
    Optional<String> redacted =
        action == Action.REDACT
            ? Optional.of(
                Redactor.redact(
                    text,
                    resolved.stream()
                        .filter(
                            s ->
                                everything
                                    ? s.action() != Action.ALLOW
                                    : s.action() == Action.REDACT)
                        .map(Scored::finding)
                        .toList()))
            : Optional.empty();
    return new Decision(
        action,
        resolved.stream().map(Scored::finding).toList(),
        redacted,
        policy.id(),
        System.nanoTime() - started,
        allowlisted);
  }

  private boolean allowedFingerprint(String fingerprint) {
    return policy.allowlistedFingerprint(fingerprint) || runtimeAllowlist.contains(fingerprint);
  }

  private static boolean overlaps(Finding a, Finding b) {
    return a.start() < b.end() && b.start() < a.end();
  }

  private void checkSize(String text) {
    // A char never encodes to fewer than one byte, so the cheap length check cannot reject wrongly.
    int limit = policy.maxInputBytes();
    if (text.length() > limit || text.getBytes(StandardCharsets.UTF_8).length > limit) {
      throw new InputTooLargeException(limit);
    }
  }

  /**
   * Leaves one finding per overlapping group. Everything above {@code ALLOW} merges: the strongest
   * finding decides the action and names the result, and the result covers the union of the spans.
   * So a {@code WARN} rule can never hide a {@code REDACT} one, and redacting a key inside a longer
   * value also replaces the rest of that value instead of leaving it visible and unreported. An
   * {@code ALLOW} finding touching any of those has nothing to add and is dropped.
   */
  List<Scored> resolveOverlaps(List<Scored> scored, String text) {
    ScanInterruptedException.throwIfInterrupted();
    List<Scored> byStart = new ArrayList<>(scored);
    byStart.sort(Comparator.comparingInt(s -> s.finding().start()));

    List<Scored> kept = new ArrayList<>();
    List<Scored> group = new ArrayList<>();
    int groupEnd = -1;
    for (Scored candidate : byStart) {
      ScanInterruptedException.throwIfInterrupted();
      if (candidate.action() == Action.ALLOW) {
        continue;
      }
      if (!group.isEmpty() && candidate.finding().start() >= groupEnd) {
        kept.add(merge(group, text));
        group.clear();
      }
      group.add(candidate);
      groupEnd = Math.max(groupEnd, candidate.finding().end());
    }
    if (!group.isEmpty()) {
      kept.add(merge(group, text));
    }
    return withAllowedFindings(byStart, kept, text);
  }

  private List<Scored> withAllowedFindings(List<Scored> byStart, List<Scored> kept, String text) {
    List<Scored> all = new ArrayList<>(kept);
    List<Scored> allowedGroup = new ArrayList<>();
    int groupEnd = -1;
    int next = 0;
    for (Scored candidate : byStart) {
      ScanInterruptedException.throwIfInterrupted();
      if (candidate.action() != Action.ALLOW) {
        continue;
      }
      Finding finding = candidate.finding();
      while (next < kept.size() && kept.get(next).finding().end() <= finding.start()) {
        next++;
      }
      if (next < kept.size() && kept.get(next).finding().start() < finding.end()) {
        continue;
      }
      if (!allowedGroup.isEmpty() && finding.start() >= groupEnd) {
        all.add(merge(allowedGroup, text));
        allowedGroup.clear();
      }
      allowedGroup.add(candidate);
      groupEnd = Math.max(groupEnd, finding.end());
    }
    if (!allowedGroup.isEmpty()) {
      all.add(merge(allowedGroup, text));
    }
    all.sort(Comparator.comparingInt(s -> s.finding().start()));
    return all;
  }

  private Scored merge(List<Scored> group, String text) {
    Scored strongest = group.stream().min(STRONGEST).orElseThrow();
    int start = group.stream().mapToInt(s -> s.finding().start()).min().orElseThrow();
    int end = group.stream().mapToInt(s -> s.finding().end()).max().orElseThrow();
    Finding f = strongest.finding();
    // The fingerprint has to describe what gets replaced, or two different values would share one
    // placeholder.
    boolean widened = start != f.start() || end != f.end();
    String fingerprint =
        widened ? fingerprinter.fingerprint(text.substring(start, end)) : f.fingerprint();
    return new Scored(
        new Finding(f.ruleId(), f.category(), f.severity(), start, end, fingerprint),
        strongest.action());
  }
}
