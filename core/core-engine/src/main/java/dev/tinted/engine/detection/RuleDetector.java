package dev.tinted.engine.detection;

import com.google.re2j.Matcher;
import dev.tinted.engine.redaction.Placeholder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Runs RE2/J rules, skipping any rule whose keywords do not occur in the input. */
public final class RuleDetector implements Detector {
  /** Keeps a long single line from making each match rescan the whole input. */
  private static final int MAX_LINE_CONTEXT = 4096;

  private static final String PLACEHOLDER_KEYWORD = "[[tint:";

  private final RuleSet rules;

  public RuleDetector(RuleSet rules) {
    this.rules = rules;
  }

  @Override
  public String id() {
    return "rules";
  }

  @Override
  public List<RawMatch> detect(CharSequence text) {
    // Lowercasing can change the length, so this copy is for containment checks only.
    String lower = text.toString().toLowerCase(Locale.ROOT);
    List<int[]> placeholders = placeholderSpans(text, lower);
    List<RawMatch> matches = new ArrayList<>();
    for (RuleSet.CompiledRule compiled : rules.compiled()) {
      if (Thread.currentThread().isInterrupted()) {
        throw new ScanInterruptedException();
      }
      Rule rule = compiled.rule();
      if (!rule.keywords().isEmpty() && rule.keywords().stream().noneMatch(lower::contains)) {
        continue;
      }
      Matcher matcher = compiled.pattern().matcher(text);
      while (matcher.find()) {
        if (Thread.currentThread().isInterrupted()) {
          throw new ScanInterruptedException();
        }
        int group = secretGroup(rule, matcher);
        int start = matcher.start(group);
        int end = matcher.end(group);
        if (start < 0 || end <= start || insidePlaceholder(placeholders, start, end)) {
          continue;
        }
        if (rule.entropy() > 0 && Entropy.shannon(text, start, end) <= rule.entropy()) {
          continue;
        }
        if (allowed(compiled, rules.globalAllowlist(), text, matcher, start, end)) {
          continue;
        }
        matches.add(new RawMatch(rule.id(), matcher.start(), matcher.end(), start, end));
      }
    }
    return matches;
  }

  /**
   * Already redacted text must stay quiet, or redacting twice would nest placeholders. This belongs
   * to the engine and not the policy, so no policy can turn it off. Only a known rule id counts, so
   * wrapping a real key in the same brackets does not hide it. Spans come back sorted.
   */
  private List<int[]> placeholderSpans(CharSequence text, String lower) {
    if (!lower.contains(PLACEHOLDER_KEYWORD)) {
      return List.of();
    }
    List<int[]> spans = new ArrayList<>();
    Matcher matcher = Placeholder.pattern().matcher(text);
    while (matcher.find()) {
      if (rules.placeholderSlots().contains(matcher.group(1))) {
        spans.add(new int[] {matcher.start(), matcher.end()});
      }
    }
    return spans;
  }

  private static boolean insidePlaceholder(List<int[]> placeholders, int start, int end) {
    int low = 0;
    int high = placeholders.size() - 1;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      int[] span = placeholders.get(middle);
      if (end <= span[0]) {
        high = middle - 1;
      } else if (start >= span[1]) {
        low = middle + 1;
      } else {
        return span[0] <= start && end <= span[1];
      }
    }
    return false;
  }

  private static boolean allowed(
      RuleSet.CompiledRule compiled,
      List<RuleSet.CompiledAllowlist> global,
      CharSequence text,
      Matcher matcher,
      int start,
      int end) {
    String secret = text.subSequence(start, end).toString();
    String lowerSecret = secret.toLowerCase(Locale.ROOT);
    for (List<RuleSet.CompiledAllowlist> lists : List.of(global, compiled.allowlists())) {
      for (RuleSet.CompiledAllowlist list : lists) {
        if (list.stopwords().stream().anyMatch(lowerSecret::contains)) {
          return true;
        }
        if (!list.patterns().isEmpty()) {
          CharSequence view = view(list.target(), text, matcher, secret);
          if (list.patterns().stream().anyMatch(pattern -> pattern.matcher(view).find())) {
            return true;
          }
        }
      }
    }
    return false;
  }

  private static CharSequence view(
      String target, CharSequence text, Matcher matcher, String secret) {
    return switch (target) {
      case Allowlist.MATCH -> text.subSequence(matcher.start(), matcher.end());
      case Allowlist.LINE -> line(text, matcher.start(), matcher.end());
      default -> secret;
    };
  }

  private static CharSequence line(CharSequence text, int matchStart, int matchEnd) {
    // A regex may consume the newline after the secret. That still belongs to the matched line.
    int lastCharacter = matchEnd;
    while (lastCharacter > matchStart && text.charAt(lastCharacter - 1) == '\n') {
      lastCharacter--;
    }
    int start = matchStart;
    int startLimit = Math.max(0, matchStart - MAX_LINE_CONTEXT);
    while (start > startLimit && text.charAt(start - 1) != '\n') {
      start--;
    }
    int end = lastCharacter;
    int endLimit = Math.min(text.length(), lastCharacter + MAX_LINE_CONTEXT);
    while (end < endLimit && text.charAt(end) != '\n') {
      end++;
    }
    return text.subSequence(start, end);
  }

  private static int secretGroup(Rule rule, Matcher matcher) {
    if (rule.secretGroup() > 0) {
      return rule.secretGroup();
    }
    for (int group = 1; group <= matcher.groupCount(); group++) {
      if (matcher.start(group) >= 0) {
        return group;
      }
    }
    return 0;
  }
}
