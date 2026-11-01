package dev.tinted.engine.detection;

import dev.tinted.engine.model.Severity;
import java.util.List;

/**
 * One detection rule as stored in {@code rules/tinted-rules.json}.
 *
 * @param name short UI name, at most 24 characters
 * @param secretGroup capture group holding the secret; 0 means the first group that took part in
 *     the match, or the whole match when the regex has no group that did
 * @param keywords lowercase substrings, at least one must occur for the regex to run; empty means
 *     the regex always runs
 * @param entropy minimum Shannon entropy of the secret group in bits per character; 0 disables the
 *     check
 * @param source {@code tinted} for hand-written rules, {@code gitleaks} for imported ones
 * @param allowlists values this rule must not report
 */
public record Rule(
    String id,
    String name,
    String description,
    String regex,
    int secretGroup,
    List<String> keywords,
    double entropy,
    String category,
    Severity severity,
    String source,
    List<Allowlist> allowlists) {
  public Rule {
    allowlists = allowlists == null ? List.of() : List.copyOf(allowlists);
  }
}
