package dev.tinted.engine.detection;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import dev.tinted.engine.DefaultGuardEngine;
import dev.tinted.engine.GuardEngine;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.GuardInput;
import dev.tinted.engine.model.Source;
import dev.tinted.engine.policy.PolicyLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Runs every fixture through the whole engine with the real default policy. */
class FixtureRedactionTest {
  private static final Path ROOT = Path.of(System.getProperty("tinted.fixtures"));
  private static final GuardEngine ENGINE =
      new DefaultGuardEngine(RuleSet.bundled(), PolicyLoader.bundled(), new byte[32]);

  private static List<JsonNode> cases(String label) throws IOException {
    List<JsonNode> cases = new ArrayList<>();
    for (JsonNode c :
        JsonMapper.builder()
            .build()
            .readTree(ROOT.resolve("manifest.json").toFile())
            .path("cases")) {
      if (c.path("label").asText().equals(label)) {
        cases.add(c);
      }
    }
    return cases;
  }

  static Stream<String> truePositives() throws IOException {
    return cases("TP").stream().map(c -> c.path("file").asText());
  }

  static Stream<String> falsePositives() throws IOException {
    return cases("FP").stream().map(c -> c.path("file").asText());
  }

  private static Decision check(String text) {
    return ENGINE.evaluate(new GuardInput(text, Source.CLI, null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("truePositives")
  void redactedFixtureHoldsNoSecretAndRescansClean(String file) throws IOException {
    String text = Files.readString(ROOT.resolve(file));

    Decision decision = check(text);

    assertThat(decision.findings()).as("%s has findings", file).isNotEmpty();
    assertThat(decision.action()).isNotEqualTo(Action.ALLOW);
    if (decision.action() != Action.REDACT) {
      return;
    }
    String redacted = decision.redactedText().orElseThrow();
    for (Finding finding : decision.findings()) {
      String secret = text.substring(finding.start(), finding.end());
      assertThat(redacted.contains(secret)).as("%s still holds a value", file).isFalse();
    }
    Set<String> redactedRules =
        decision.findings().stream().map(Finding::ruleId).collect(Collectors.toSet());
    Decision again = check(redacted);
    assertThat(again.findings().stream().map(Finding::ruleId).filter(redactedRules::contains))
        .as("%s found again after redaction", file)
        .isEmpty();
    assertThat(check(text).redactedText().orElseThrow().equals(redacted))
        .as("%s is not repeatable", file)
        .isTrue();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("falsePositives")
  void falsePositiveFixtureIsAllowed(String file) throws IOException {
    Decision decision = check(Files.readString(ROOT.resolve(file)));

    assertThat(decision.action()).as(file).isEqualTo(Action.ALLOW);
    assertThat(decision.findings()).as(file).isEmpty();
  }
}
