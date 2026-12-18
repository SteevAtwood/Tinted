package dev.tinted.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.tinted.engine.detection.Rule;
import dev.tinted.engine.detection.RuleSet;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RulesImportTest {
  private static final Path RULES = Path.of(System.getProperty("tinted.rules"));

  @TempDir Path dir;

  private void copyInputs() throws IOException {
    for (String name : List.of("gitleaks.toml", "tinted-curated.json", "tinted-rule-meta.json")) {
      Files.copy(RULES.resolve(name), dir.resolve(name));
    }
  }

  @Test
  void committedRuleFileMatchesARegeneration() throws IOException {
    copyInputs();

    RulesImport.run(dir);

    assertThat(Files.mismatch(dir.resolve("tinted-rules.json"), RULES.resolve("tinted-rules.json")))
        .as("rules/tinted-rules.json is stale, run `tinted rules import`")
        .isEqualTo(-1);
    assertThat(Files.mismatch(dir.resolve("import-report.txt"), RULES.resolve("import-report.txt")))
        .as("rules/import-report.txt is stale, run `tinted rules import`")
        .isEqualTo(-1);
  }

  @Test
  void importedRulesLoadAndCuratedRulesStayMarked() throws IOException {
    copyInputs();

    RulesImport.Summary summary = RulesImport.run(dir);

    assertThat(summary.imported() + summary.skipped()).isEqualTo(summary.total());
    try (InputStream in = Files.newInputStream(dir.resolve("tinted-rules.json"))) {
      List<Rule> rules = RuleSet.load(in).rules();
      assertThat(rules.stream().filter(rule -> rule.source().equals("tinted")).count())
          .isEqualTo(summary.curated());
      assertThat(rules.stream().filter(rule -> rule.source().equals("gitleaks")).count())
          .isEqualTo(summary.imported());
      assertThat(rules).extracting(Rule::id).doesNotHaveDuplicates();
    }
  }

  @Test
  void everyUpstreamRuleIsImportedOrListedWithAReason() throws IOException {
    copyInputs();

    RulesImport.run(dir);

    String report = Files.readString(dir.resolve("import-report.txt"));
    assertThat(report).contains("83d9cd684c87d95d656c1458ef04895a7f1cbd8e");
    assertThat(report).contains("pkcs12-file: path-only");
    assertThat(report).contains("aws-access-token: excluded:");
  }

  @Test
  void curatedRulesInheritUpstreamAllowlists() throws IOException {
    copyInputs();

    RulesImport.run(dir);

    try (InputStream in = Files.newInputStream(dir.resolve("tinted-rules.json"))) {
      RuleSet rules = RuleSet.load(in);
      assertThat(rules.rule("aws-access-key-id").allowlists()).isNotEmpty();
      assertThat(rules.rule("generic-api-key").allowlists()).isNotEmpty();
      assertThat(rules.rule("generic-env-secret").allowlists()).isNotEmpty();
    }
  }

  @Test
  void aRuleMarkedWholeMatchGetsOneGroupAroundItsRegex() throws IOException {
    copyInputs();

    RulesImport.run(dir);

    try (InputStream in = Files.newInputStream(dir.resolve("tinted-rules.json"))) {
      RuleSet rules = RuleSet.load(in);
      for (String id : List.of("jwt-base64", "microsoft-teams-webhook")) {
        assertThat(rules.rule(id).secretGroup()).as(id).isEqualTo(1);
        assertThat(rules.rule(id).regex()).as(id).startsWith("(").endsWith(")");
      }
    }
  }

  @Test
  void anUpstreamRuleWhoseFirstGroupIsNotTheSecretStopsTheImport() throws IOException {
    copyInputs();
    Path meta = dir.resolve("tinted-rule-meta.json");
    String withoutMark =
        Files.readString(meta)
            .replace("\"jwt-base64\": {\n      \"wholeMatch\": true\n    },\n    ", "");
    assertThat(withoutMark).doesNotContain("jwt-base64");
    Files.writeString(meta, withoutMark);

    assertThatThrownBy(() -> RulesImport.run(dir))
        .isInstanceOf(RulesImport.ImportException.class)
        .hasMessageContaining("jwt-base64")
        .hasMessageContaining("wholeMatch");
    assertThat(Files.exists(dir.resolve("tinted-rules.json"))).isFalse();
  }

  @Test
  void aNamedOrRepeatedCaptureGroupIsPartial() {
    assertThat(RulesImport.hasPartialGroup("id-(?P<kind>a|b)[0-9]{20}")).isTrue();
    assertThat(RulesImport.hasPartialGroup("[a-z]{8}-([a-z]{4}-){3}[a-z]{12}")).isTrue();
    assertThat(RulesImport.hasPartialGroup("key=([a-z0-9]+)+")).isTrue();
    assertThat(RulesImport.hasPartialGroup("x([a-z]{2})*y")).isTrue();
  }

  @Test
  void aPlainCaptureGroupIsNotPartial() {
    assertThat(RulesImport.hasPartialGroup("(?i)token[:=]\\s*([a-z0-9]{32})")).isFalse();
    assertThat(RulesImport.hasPartialGroup("(?:ab){3}([0-9]{10})?")).isFalse();
    // Brackets and escapes only look like groups.
    assertThat(RulesImport.hasPartialGroup("[()+]{3}\\(\\)+([a-f0-9]{8})")).isFalse();
    assertThat(RulesImport.hasPartialGroup("[]()*]+[^])+]x")).isFalse();
  }

  @Test
  void namesFitTheUiAndReadWell() {
    assertThat(RulesImport.nameFromId("adafruit-api-key")).isEqualTo("Adafruit API key");
    assertThat(RulesImport.nameFromId("aws-amazon-bedrock-api-key-long-lived").length())
        .isLessThanOrEqualTo(24);
    assertThat(RulesImport.nameFromId("x".repeat(40))).hasSize(24);
  }

  @Test
  void anInvalidCuratedRuleStopsTheImportWithoutWritingOutput() throws IOException {
    copyInputs();
    Files.writeString(
        dir.resolve("tinted-curated.json"),
        """
        {"version":1,"rules":[{"id":"BAD ID","name":"N","description":"d","regex":"a",
        "secretGroup":0,"keywords":[],"entropy":0,"category":"c","severity":"HIGH",
        "source":"tinted"}]}
        """);

    assertThatThrownBy(() -> RulesImport.run(dir)).isInstanceOf(RulesImport.ImportException.class);
    assertThat(Files.exists(dir.resolve("tinted-rules.json"))).isFalse();
  }

  @Test
  void anUnknownUpstreamKeyStopsTheImport() throws IOException {
    copyInputs();
    Path toml = dir.resolve("gitleaks.toml");
    Files.writeString(
        toml, Files.readString(toml).replace("[[rules]]\n", "[[rules]]\nrequired = 1\n"));

    assertThatThrownBy(() -> RulesImport.run(dir)).isInstanceOf(RulesImport.ImportException.class);
  }

  @Test
  void aMissingInputIsAnErrorNamingTheDirectory() {
    assertThatThrownBy(() -> RulesImport.run(dir))
        .isInstanceOf(RulesImport.ImportException.class)
        .hasMessageContaining(dir.toString());
  }
}
