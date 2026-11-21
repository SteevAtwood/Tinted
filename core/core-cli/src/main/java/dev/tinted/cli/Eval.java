package dev.tinted.cli;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import dev.tinted.engine.detection.DetectionPipeline;
import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.redaction.Fingerprinter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * {@code tinted eval}: detection quality over the fixture corpus. A finding is a true positive when
 * its rule and line match an expectation, and its length when the expectation gives one. Every
 * other finding is a false positive, every unmatched expectation a false negative. Adversarial
 * files are scored by their recorded status alone, because a side effect such as a generic rule
 * warning about an obfuscated assignment is neither a hit nor a false alarm.
 */
final class Eval {
  private static final JsonMapper MAPPER =
      JsonMapper.builder()
          .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .enable(SerializationFeature.INDENT_OUTPUT)
          .serializationInclusion(JsonInclude.Include.ALWAYS)
          .build();

  record Expected(String ruleId, int line, Integer length) {}

  record Case(
      String file, String rule, String label, List<Expected> expect, String status, String note) {}

  record Manifest(int version, List<Case> cases) {}

  /**
   * Per-rule counts. Rates are null, printed as n/a, when nothing could be counted. {@code tpFiles}
   * and {@code fpFiles} say how big the corpus behind the rates is, in fixture files.
   */
  record RuleReport(
      int tp, int fp, int fn, Double precision, Double recall, int tpFiles, int fpFiles) {}

  record Adversarial(int caught, int missed) {}

  record Report(
      int cases,
      int rulesInSet,
      Map<String, RuleReport> rules,
      int falsePositiveFiles,
      int noisyFalsePositiveFiles,
      int falsePositiveFindings,
      Adversarial adversarial) {}

  /** A recorded adversarial status that no longer holds. */
  static final class StatusException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    StatusException(String message) {
      super(message);
    }
  }

  private Eval() {}

  static Report run(Path manifestFile) throws IOException {
    Manifest manifest;
    try {
      manifest = MAPPER.readValue(manifestFile.toFile(), Manifest.class);
    } catch (JacksonException e) {
      throw new IOException("manifest is not valid", e);
    }
    Path root = manifestFile.toAbsolutePath().getParent();
    RuleSet rules = RuleSet.bundled();
    DetectionPipeline pipeline = new DetectionPipeline(rules, new Fingerprinter(new byte[32]));

    Map<String, int[]> counts = new TreeMap<>();
    Map<String, int[]> filesPerRule = new TreeMap<>();
    int fpFiles = 0;
    int noisyFpFiles = 0;
    int fpFindings = 0;
    int caught = 0;
    int missed = 0;
    List<String> wrongStatus = new ArrayList<>();
    for (Case c : manifest.cases()) {
      String text = Files.readString(root.resolve(c.file()), StandardCharsets.UTF_8);
      List<Finding> findings = pipeline.scan(text);
      if (c.label().equals("ADV")) {
        boolean caughtNow =
            findings.stream().anyMatch(f -> f.ruleId().equals(c.rule()) && f.length() >= 20);
        String actual = caughtNow ? "caught" : "missed";
        if (!actual.equals(c.status())) {
          wrongStatus.add(c.file() + " is " + actual + ", manifest says " + c.status());
        }
        if (caughtNow) {
          caught++;
        } else {
          missed++;
        }
        continue;
      }
      if (c.label().equals("FP")) {
        filesPerRule.computeIfAbsent(c.rule(), k -> new int[2])[1]++;
      } else {
        for (String ruleId : c.expect().stream().map(Expected::ruleId).distinct().toList()) {
          filesPerRule.computeIfAbsent(ruleId, k -> new int[2])[0]++;
        }
      }
      List<Expected> unmatched = new ArrayList<>(c.expect());
      for (Finding finding : findings) {
        Expected match =
            unmatched.stream().filter(e -> matches(e, finding, text)).findFirst().orElse(null);
        if (match != null) {
          unmatched.remove(match);
          counts.computeIfAbsent(finding.ruleId(), k -> new int[3])[0]++;
        } else {
          counts.computeIfAbsent(finding.ruleId(), k -> new int[3])[1]++;
        }
      }
      for (Expected e : unmatched) {
        counts.computeIfAbsent(e.ruleId(), k -> new int[3])[2]++;
      }
      if (c.label().equals("FP")) {
        fpFiles++;
        if (!findings.isEmpty()) {
          noisyFpFiles++;
          fpFindings += findings.size();
        }
      }
    }
    if (!wrongStatus.isEmpty()) {
      throw new StatusException(String.join("\n", wrongStatus));
    }
    Map<String, RuleReport> perRule = new TreeMap<>();
    for (String ruleId : filesPerRule.keySet()) {
      counts.computeIfAbsent(ruleId, k -> new int[3]);
    }
    for (Map.Entry<String, int[]> entry : counts.entrySet()) {
      int[] n = entry.getValue();
      int[] files = filesPerRule.getOrDefault(entry.getKey(), new int[2]);
      perRule.put(
          entry.getKey(),
          new RuleReport(
              n[0],
              n[1],
              n[2],
              rate(n[0], n[0] + n[1]),
              rate(n[0], n[0] + n[2]),
              files[0],
              files[1]));
    }
    return new Report(
        manifest.cases().size(),
        rules.rules().size(),
        perRule,
        fpFiles,
        noisyFpFiles,
        fpFindings,
        new Adversarial(caught, missed));
  }

  private static boolean matches(Expected expected, Finding finding, String text) {
    return expected.ruleId().equals(finding.ruleId())
        && expected.line() == lineOf(text, finding.start())
        && (expected.length() == null || expected.length() == finding.length());
  }

  private static int lineOf(String text, int offset) {
    int line = 1;
    for (int i = text.indexOf('\n'); i >= 0 && i < offset; i = text.indexOf('\n', i + 1)) {
      line++;
    }
    return line;
  }

  private static Double rate(int numerator, int denominator) {
    return denominator == 0 ? null : (double) numerator / denominator;
  }

  static void writeJson(Report report, Path file) throws IOException {
    Files.writeString(file, MAPPER.writeValueAsString(report) + "\n", StandardCharsets.UTF_8);
  }

  /** The Markdown table that docs/benchmarks.md quotes. Rows sorted by rule id. */
  static void printMarkdown(Report report, PrintStream out) {
    out.printf(
        "%d cases, %d rules in the set, %d with fixtures.%n%n",
        report.cases(), report.rulesInSet(), report.rules().size());
    out.println("| Rule | Precision | Recall | TP | FP | FN | Fixture files |");
    out.println("| --- | --- | --- | --- | --- | --- | --- |");
    for (Map.Entry<String, RuleReport> entry : report.rules().entrySet()) {
      RuleReport r = entry.getValue();
      out.printf(
          "| %s | %s | %s | %d | %d | %d | %d TP, %d FP |%n",
          entry.getKey(),
          format(r.precision()),
          format(r.recall()),
          r.tp(),
          r.fp(),
          r.fn(),
          r.tpFiles(),
          r.fpFiles());
    }
    out.printf(
        "%n%d of %d false-positive files produced findings, %d findings in all.%n",
        report.noisyFalsePositiveFiles(),
        report.falsePositiveFiles(),
        report.falsePositiveFindings());
    out.printf(
        "adversarial: %d caught, %d missed.%n",
        report.adversarial().caught(), report.adversarial().missed());
  }

  private static String format(Double rate) {
    return rate == null ? "n/a" : String.format(Locale.ROOT, "%.2f", rate);
  }
}
