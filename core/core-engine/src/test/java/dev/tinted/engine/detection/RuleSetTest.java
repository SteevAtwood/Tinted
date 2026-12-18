package dev.tinted.engine.detection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RuleSetTest {
  private static final String CANARY = "CANARY_VALUE_IN_RULE_FILE";

  private static String rule(String overrides) {
    return """
        {"version":1,"rules":[{"id":"r","name":"R","description":"d","regex":"(a+)","secretGroup":1,
        "keywords":["a"],"entropy":0,"category":"c","severity":"HIGH","source":"tinted"%s}]}
        """
        .formatted(overrides);
  }

  private static RuleSet load(String json) {
    return RuleSet.load(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void bundledRulesLoadAndHaveShortNames() {
    assertThat(RuleSet.bundled().rules())
        .isNotEmpty()
        .allSatisfy(rule -> assertThat(rule.name().length()).isLessThanOrEqualTo(24));
  }

  @Test
  void loadsAValidRule() {
    assertThat(load(rule("")).rule("r").severity().name()).isEqualTo("HIGH");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{",
        "null",
        "{\"version\":2,\"rules\":[]}",
        "{\"version\":1,\"rules\":[],\"CANARY_VALUE_IN_RULE_FILE\":1}",
        "{\"version\":1,\"rules\":[{\"id\":\"CANARY_VALUE_IN_RULE_FILE\"}]}",
        "{\"version\":1,\"rules\":[{\"id\":\"r\",\"name\":\"R\",\"regex\":\"(?=CANARY_VALUE_IN_RULE_FILE)\",\"keywords\":[],\"category\":\"c\",\"severity\":\"HIGH\"}]}",
      })
  void invalidFilesFailWithoutEchoingContent(String json) {
    assertThatThrownBy(() -> load(json))
        .isInstanceOf(RuleSetException.class)
        .satisfies(
            e ->
                assertThat(e.getMessage().contains(CANARY))
                    .as("message echoes the rule file")
                    .isFalse());
  }

  @Test
  void rejectsANameLongerThanTwentyFourCharacters() {
    String json = rule("").replace("\"name\":\"R\"", "\"name\":\"" + "x".repeat(25) + "\"");

    assertThatThrownBy(() -> load(json)).hasMessageContaining("at most 24");
  }

  @Test
  void rejectsAGroupTheRegexDoesNotHave() {
    String json = rule("").replace("\"secretGroup\":1", "\"secretGroup\":2");

    assertThatThrownBy(() -> load(json)).hasMessageContaining("capture group");
  }

  @Test
  void rejectsUppercaseKeywords() {
    String json = rule("").replace("[\"a\"]", "[\"A\"]");

    assertThatThrownBy(() -> load(json)).hasMessageContaining("lowercase");
  }
}
