package dev.tinted.engine.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class PolicyLoaderTest {
  private static final String CANARY = "CANARYPOLICYVALUE";

  private static String valid(String allowlist, String rules) {
    return """
        {"id":"p","version":1,"defaultAction":"ALLOW","maxInputBytes":1024,
         "rules":%s,"allowlist":%s}
        """
        .formatted(rules, allowlist);
  }

  private static final String RULES =
      "[{\"match\":{\"severity\":[\"HIGH\"]},\"action\":\"REDACT\"}]";
  private static final String ALLOW = "{\"fingerprints\":[],\"regexes\":[],\"ruleIds\":[]}";

  private static Policy load(String json) {
    return PolicyLoader.load(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void bundledDefaultPolicyLoads() {
    assertThat(PolicyLoader.bundled().id()).isEqualTo("default");
    assertThat(PolicyLoader.bundled().maxInputBytes()).isEqualTo(1_048_576);
  }

  @Test
  void aValidPolicyLoads() {
    assertThat(load(valid(ALLOW, RULES)).id()).isEqualTo("p");
  }

  @Test
  void toStringOmitsTheAllowlist() {
    Policy policy = load(valid("{\"regexes\":[\"" + CANARY + "\"]}", RULES));

    assertThat(policy.toString().contains(CANARY)).as("toString holds a regex").isFalse();
  }

  static Stream<Arguments> malformed() {
    return Stream.of(
        Arguments.of("broken JSON", "{\"id\":\"" + CANARY, ""),
        Arguments.of("not an object", "[\"" + CANARY + "\"]", ""),
        Arguments.of("trailing tokens", "{} {\"a\":\"" + CANARY + "\"}", ""),
        Arguments.of("duplicate key", "{\"id\":\"a\",\"id\":\"" + CANARY + "\"}", ""),
        Arguments.of(
            "unknown top key",
            valid(ALLOW, RULES).replace("\"id\":\"p\"", "\"id\":\"p\",\"" + CANARY + "\":1"),
            "/"),
        Arguments.of("missing id", valid(ALLOW, RULES).replace("\"id\":\"p\",", ""), "/id"),
        Arguments.of(
            "bad id",
            valid(ALLOW, RULES).replace("\"id\":\"p\"", "\"id\":\"" + CANARY + "\""),
            "/id"),
        Arguments.of(
            "wrong version",
            valid(ALLOW, RULES).replace("\"version\":1", "\"version\":2"),
            "/version"),
        Arguments.of(
            "bad default action",
            valid(ALLOW, RULES)
                .replace("\"defaultAction\":\"ALLOW\"", "\"defaultAction\":\"" + CANARY + "\""),
            "/defaultAction"),
        Arguments.of("zero size", valid(ALLOW, RULES).replace("1024", "0"), "/maxInputBytes"),
        Arguments.of(
            "text size",
            valid(ALLOW, RULES).replace("1024", "\"" + CANARY + "\""),
            "/maxInputBytes"),
        Arguments.of(
            "huge size", valid(ALLOW, RULES).replace("1024", "99999999999"), "/maxInputBytes"),
        Arguments.of("rules not array", valid(ALLOW, "\"" + CANARY + "\""), "/rules"),
        Arguments.of("rule not object", valid(ALLOW, "[\"" + CANARY + "\"]"), "/rules/0"),
        Arguments.of(
            "rule without action",
            valid(ALLOW, "[{\"match\":{\"severity\":[\"HIGH\"]}}]"),
            "/rules/0/action"),
        Arguments.of(
            "rule without match", valid(ALLOW, "[{\"action\":\"WARN\"}]"), "/rules/0/match"),
        Arguments.of(
            "empty match", valid(ALLOW, "[{\"match\":{},\"action\":\"WARN\"}]"), "/rules/0/match"),
        Arguments.of(
            "unknown match key",
            valid(
                ALLOW,
                "[{\"match\":{\""
                    + CANARY
                    + "\":[\"a\"],\"ruleId\":[\"a\"]},\"action\":\"WARN\"}]"),
            "/rules/0/match"),
        Arguments.of(
            "bad severity",
            valid(ALLOW, "[{\"match\":{\"severity\":[\"" + CANARY + "\"]},\"action\":\"WARN\"}]"),
            "/rules/0/match/severity/0"),
        Arguments.of(
            "empty severity",
            valid(ALLOW, "[{\"match\":{\"severity\":[]},\"action\":\"WARN\"}]"),
            "/rules/0/match/severity"),
        Arguments.of(
            "bad action",
            valid(ALLOW, "[{\"match\":{\"ruleId\":[\"a\"]},\"action\":\"" + CANARY + "\"}]"),
            "/rules/0/action"),
        Arguments.of("allowlist not object", valid("\"" + CANARY + "\"", RULES), "/allowlist"),
        Arguments.of(
            "bad fingerprint",
            valid("{\"fingerprints\":[\"" + CANARY + "\"]}", RULES),
            "/allowlist/fingerprints/0"),
        Arguments.of(
            "short fingerprint",
            valid("{\"fingerprints\":[\"7f3a9c\"]}", RULES),
            "/allowlist/fingerprints/0"),
        Arguments.of(
            "bad regex",
            valid("{\"regexes\":[\"(?=" + CANARY + ")\"]}", RULES),
            "/allowlist/regexes/0"),
        Arguments.of(
            "second bad regex",
            valid("{\"regexes\":[\"ok\",\"(" + CANARY + "\"]}", RULES),
            "/allowlist/regexes/1"),
        Arguments.of(
            "regex matching everything",
            valid("{\"regexes\":[\".*\"]}", RULES),
            "/allowlist/regexes/0"),
        Arguments.of("empty regex", valid("{\"regexes\":[\"\"]}", RULES), "/allowlist/regexes/0"),
        Arguments.of(
            "regex with an empty branch",
            valid("{\"regexes\":[\"foo|\"]}", RULES),
            "/allowlist/regexes/0"),
        Arguments.of(
            "empty category",
            valid(
                ALLOW,
                "[{\"match\":{\"severity\":[\"HIGH\"],\"category\":[]},\"action\":\"WARN\"}]"),
            "/rules/0/match/category"),
        Arguments.of(
            "empty rule id list",
            valid(
                ALLOW, "[{\"match\":{\"severity\":[\"HIGH\"],\"ruleId\":[]},\"action\":\"WARN\"}]"),
            "/rules/0/match/ruleId"),
        Arguments.of(
            "blank rule id", valid("{\"ruleIds\":[\" \"]}", RULES), "/allowlist/ruleIds/0"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("malformed")
  void aMalformedPolicyReportsThePathAndNotTheValue(String name, String json, String path) {
    PolicyException thrown = catchThrowableOfType(PolicyException.class, () -> load(json));

    assertThat(thrown).as(name).isNotNull();
    List<PolicyError> errors = thrown.errors();
    assertThat(errors).extracting(PolicyError::path).contains(path);
    String all = thrown.getMessage() + errors;
    assertThat(all.contains(CANARY)).as("%s echoes a value", name).isFalse();
  }

  @Test
  void everyProblemIsReportedAtOnce() {
    String json =
        "{\"id\":1,\"version\":9,\"defaultAction\":\"NOPE\",\"maxInputBytes\":0,\"rules\":[]}";

    PolicyException thrown = catchThrowableOfType(PolicyException.class, () -> load(json));

    assertThat(thrown.errors())
        .extracting(PolicyError::path)
        .contains("/id", "/version", "/defaultAction", "/maxInputBytes");
  }
}
