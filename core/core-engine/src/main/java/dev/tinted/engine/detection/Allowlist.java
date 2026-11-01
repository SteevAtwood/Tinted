package dev.tinted.engine.detection;

import java.util.List;

/**
 * Values a rule must not report, as part of what the rule means. Separate from the user's policy
 * allowlist.
 *
 * @param target what {@code regexes} run against: {@code secret}, {@code match}, or {@code line}
 * @param stopwords lowercase substrings checked against the secret, whatever the target is
 */
public record Allowlist(String target, List<String> regexes, List<String> stopwords) {
  public static final String SECRET = "secret";
  public static final String MATCH = "match";
  public static final String LINE = "line";

  public Allowlist {
    target = target == null ? SECRET : target;
    regexes = regexes == null ? List.of() : List.copyOf(regexes);
    stopwords = stopwords == null ? List.of() : List.copyOf(stopwords);
  }
}
