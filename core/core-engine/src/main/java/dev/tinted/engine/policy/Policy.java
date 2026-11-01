package dev.tinted.engine.policy;

import com.google.re2j.Pattern;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Finding;
import java.util.List;
import java.util.Set;

/**
 * A validated policy. Immutable. {@link #toString()} omits the allowlist, which may be sensitive.
 */
public final class Policy {
  private final String id;
  private final Action defaultAction;
  private final int maxInputBytes;
  private final List<PolicyRule> rules;
  private final Set<String> allowedFingerprints;
  private final List<Pattern> allowedRegexes;
  private final Set<String> allowedRuleIds;

  Policy(
      String id,
      Action defaultAction,
      int maxInputBytes,
      List<PolicyRule> rules,
      Set<String> allowedFingerprints,
      List<Pattern> allowedRegexes,
      Set<String> allowedRuleIds) {
    this.id = id;
    this.defaultAction = defaultAction;
    this.maxInputBytes = maxInputBytes;
    this.rules = List.copyOf(rules);
    this.allowedFingerprints = Set.copyOf(allowedFingerprints);
    this.allowedRegexes = List.copyOf(allowedRegexes);
    this.allowedRuleIds = Set.copyOf(allowedRuleIds);
  }

  public String id() {
    return id;
  }

  public int maxInputBytes() {
    return maxInputBytes;
  }

  /** The action of the first matching rule, else the default. */
  public Action actionFor(Finding finding) {
    for (PolicyRule rule : rules) {
      if (rule.matches(finding)) {
        return rule.action();
      }
    }
    return defaultAction;
  }

  /** Allowlist regexes run against the secret value, not the surrounding line. */
  public boolean allowlisted(Finding finding, String secret) {
    return allowedRuleIds.contains(finding.ruleId())
        || allowedFingerprints.contains(finding.fingerprint())
        || allowedRegexes.stream().anyMatch(regex -> regex.matcher(secret).find());
  }

  @Override
  public String toString() {
    return "Policy[id=" + id + ", rules=" + rules.size() + "]";
  }
}
