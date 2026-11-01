package dev.tinted.engine.detection;

import com.google.re2j.Matcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Runs RE2/J rules, skipping any rule whose keywords do not occur in the input. */
public final class RuleDetector implements Detector {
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
        int group = secretGroup(rule, matcher);
        int start = matcher.start(group);
        int end = matcher.end(group);
        if (start < 0 || end <= start) {
          continue;
        }
        if (rule.entropy() > 0 && Entropy.shannon(text, start, end) < rule.entropy()) {
          continue;
        }
        matches.add(new RawMatch(rule.id(), matcher.start(), matcher.end(), start, end));
      }
    }
    return matches;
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
