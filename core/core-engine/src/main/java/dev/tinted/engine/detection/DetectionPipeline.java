package dev.tinted.engine.detection;

import dev.tinted.engine.model.Finding;
import dev.tinted.engine.redaction.Fingerprinter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Turns raw matches into findings in a deterministic order. */
public final class DetectionPipeline {
  private static final Comparator<Finding> ORDER =
      Comparator.comparingInt(Finding::start)
          .thenComparingInt(Finding::end)
          .thenComparing(Finding::ruleId);

  private final RuleSet rules;
  private final Detector detector;
  private final Fingerprinter fingerprinter;

  public DetectionPipeline(RuleSet rules, Fingerprinter fingerprinter) {
    this.rules = rules;
    this.detector = new RuleDetector(rules);
    this.fingerprinter = fingerprinter;
  }

  public List<Finding> scan(String text) {
    List<Finding> findings = new ArrayList<>();
    for (RawMatch match : detector.detect(text)) {
      Rule rule = rules.rule(match.ruleId());
      String secret = text.substring(match.secretStart(), match.secretEnd());
      findings.add(
          new Finding(
              rule.id(),
              rule.category(),
              rule.severity(),
              match.secretStart(),
              match.secretEnd(),
              fingerprinter.fingerprint(secret)));
    }
    findings.sort(ORDER);
    return List.copyOf(findings);
  }
}
