package dev.tinted.engine.detection;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.google.re2j.Pattern;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.redaction.Fingerprinter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class FixtureManifestTest {
  private static final Path ROOT = Path.of(System.getProperty("tinted.fixtures"));
  private static final Pattern DEFAULT_ALLOWLIST =
      Pattern.compile("(?i)example|dummy|changeme|xxxx");
  private static final DetectionPipeline PIPELINE =
      new DetectionPipeline(RuleSet.bundled(), new Fingerprinter(new byte[32]));

  record Expected(String ruleId, int line, int length) {}

  record Case(String file, String rule, String label, List<Expected> expect) {}

  record Manifest(int version, List<Case> cases) {}

  private static Manifest manifest() throws IOException {
    return JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build()
        .readValue(ROOT.resolve("manifest.json").toFile(), Manifest.class);
  }

  static Stream<String> caseFiles() throws IOException {
    return manifest().cases().stream().map(Case::file);
  }

  private static String read(String file) throws IOException {
    return Files.readString(ROOT.resolve(file), StandardCharsets.UTF_8);
  }

  private static int lineOf(String text, int offset) {
    return (int) text.substring(0, offset).chars().filter(c -> c == '\n').count() + 1;
  }

  // The name uses only the file path, so fixture text stays out of test reports.
  @ParameterizedTest(name = "{0}")
  @MethodSource("caseFiles")
  void fixtureProducesExactlyTheExpectedFindings(String file) throws IOException {
    Case c =
        manifest().cases().stream().filter(x -> x.file().equals(file)).findFirst().orElseThrow();
    String text = read(file);

    List<Expected> actual =
        PIPELINE.scan(text).stream()
            .map(f -> new Expected(f.ruleId(), lineOf(text, f.start()), f.length()))
            .toList();

    assertThat(actual).containsExactlyInAnyOrderElementsOf(c.expect());
  }

  @Test
  void everyCuratedRuleHasTwoTruePositivesAndTwoFalsePositives() throws IOException {
    Map<String, List<Case>> byRule =
        manifest().cases().stream().collect(Collectors.groupingBy(Case::rule));

    assertThat(RuleSet.bundled().rules().stream().filter(r -> r.source().equals("tinted")))
        .allSatisfy(
            rule -> {
              List<Case> cases = byRule.getOrDefault(rule.id(), List.of());
              assertThat(cases.stream().filter(c -> c.label().equals("TP")).count())
                  .as("true positives for %s", rule.id())
                  .isGreaterThanOrEqualTo(2);
              assertThat(cases.stream().filter(c -> c.label().equals("FP")).count())
                  .as("false positives for %s", rule.id())
                  .isGreaterThanOrEqualTo(2);
            });
  }

  @Test
  void everyFixtureFileIsInTheManifest() throws IOException {
    Set<String> listed = manifest().cases().stream().map(Case::file).collect(Collectors.toSet());
    try (Stream<Path> files = Files.walk(ROOT)) {
      assertThat(
              files
                  .filter(Files::isRegularFile)
                  .map(path -> ROOT.relativize(path).toString())
                  .filter(name -> name.contains("/") && !name.endsWith(".gitkeep")))
          .allSatisfy(name -> assertThat(listed).contains(name));
    }
  }

  @Test
  void truePositiveValuesSurviveTheDefaultAllowlist() throws IOException {
    for (Case c : manifest().cases()) {
      String text = read(c.file());
      for (Finding finding : PIPELINE.scan(text)) {
        boolean allowlisted =
            DEFAULT_ALLOWLIST.matcher(text.substring(finding.start(), finding.end())).find();
        assertThat(allowlisted).as("%s holds an allowlisted value", c.file()).isFalse();
      }
    }
  }

  @Test
  void everyDetectedFixtureValueCarriesTheFakeMarker() throws IOException {
    for (Case c : manifest().cases()) {
      String text = read(c.file());
      for (Finding finding : PIPELINE.scan(text)) {
        String value = text.substring(finding.start(), finding.end());
        assertThat(value.toLowerCase(java.util.Locale.ROOT).contains("tintedfake"))
            .as("%s holds a %s value without the fake marker", c.file(), finding.ruleId())
            .isTrue();
      }
    }
  }

  @Test
  void noFixtureHoldsAKnownRealCredential() throws Exception {
    Set<String> knownReal =
        Files.readAllLines(ROOT.resolve(".known-real")).stream()
            .map(String::strip)
            .filter(line -> !line.isEmpty())
            .collect(Collectors.toSet());
    List<String> offenders = new ArrayList<>();
    MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
    for (Case c : manifest().cases()) {
      String text = read(c.file());
      for (Finding finding : PIPELINE.scan(text)) {
        byte[] secret =
            text.substring(finding.start(), finding.end()).getBytes(StandardCharsets.UTF_8);
        if (knownReal.contains(HexFormat.of().formatHex(sha256.digest(secret)))) {
          offenders.add(c.file());
        }
      }
    }
    assertThat(offenders).isEmpty();
  }
}
