package dev.tinted.engine.policy;

import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.Severity;
import java.util.Set;

/**
 * One line of a policy. A rule matches when every condition it sets holds; an empty set means that
 * condition is not set.
 */
public record PolicyRule(
    Set<Severity> severities, Set<String> categories, Set<String> ruleIds, Action action) {
  public PolicyRule {
    severities = Set.copyOf(severities);
    categories = Set.copyOf(categories);
    ruleIds = Set.copyOf(ruleIds);
  }

  boolean matches(Finding finding) {
    return (severities.isEmpty() || severities.contains(finding.severity()))
        && (categories.isEmpty() || categories.contains(finding.category()))
        && (ruleIds.isEmpty() || ruleIds.contains(finding.ruleId()));
  }
}
