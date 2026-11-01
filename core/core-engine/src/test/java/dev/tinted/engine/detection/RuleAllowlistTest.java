package dev.tinted.engine.detection;

import static org.assertj.core.api.Assertions.assertThat;

import dev.tinted.engine.model.Finding;
import dev.tinted.engine.redaction.Fingerprinter;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class RuleAllowlistTest {
  private static DetectionPipeline pipeline(String global, String allowlists) {
    String json =
        """
        {"version":1,"globalAllowlists":%s,"rules":[{"id":"r","name":"R","description":"d",
        "regex":"key=([a-z0-9]+)","secretGroup":1,"keywords":["key="],"entropy":0,"category":"c",
        "severity":"HIGH","source":"tinted","allowlists":%s}]}
        """
            .formatted(global, allowlists);
    RuleSet rules = RuleSet.load(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    return new DetectionPipeline(rules, new Fingerprinter(new byte[32]));
  }

  private static List<Finding> scanWithRuleAllowlist(String allowlist, String text) {
    return pipeline("[]", "[" + allowlist + "]").scan(text);
  }

  @Test
  void aRegexAllowlistRunsAgainstTheSecretByDefault() {
    String allowlist = "{\"regexes\":[\"^safe\"]}";

    assertThat(scanWithRuleAllowlist(allowlist, "key=safe1")).isEmpty();
    assertThat(scanWithRuleAllowlist(allowlist, "safe key=other1")).hasSize(1);
  }

  @Test
  void aMatchTargetSeesTheWholeMatch() {
    String allowlist = "{\"target\":\"match\",\"regexes\":[\"^key=abc\"]}";

    assertThat(scanWithRuleAllowlist(allowlist, "key=abc1")).isEmpty();
    assertThat(scanWithRuleAllowlist(allowlist, "abc key=other1")).hasSize(1);
  }

  @Test
  void aLineTargetSeesOnlyTheMatchedLine() {
    String allowlist = "{\"target\":\"line\",\"regexes\":[\"# ok\"]}";

    assertThat(scanWithRuleAllowlist(allowlist, "key=abc1 # ok")).isEmpty();
    assertThat(scanWithRuleAllowlist(allowlist, "# ok\nkey=abc1\n# ok")).hasSize(1);
  }

  @Test
  void aLineTargetDoesNotReadTheNextLineWhenTheRegexConsumedTheNewline() {
    String json =
        """
        {"version":1,"rules":[{"id":"r","name":"R","description":"d",
        "regex":"key=([a-z0-9]+)\\\\n","secretGroup":1,"keywords":["key="],"entropy":0,
        "category":"c","severity":"HIGH","source":"tinted",
        "allowlists":[{"target":"line","regexes":["^import"]}]}]}
        """;
    RuleSet rules = RuleSet.load(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    DetectionPipeline pipeline = new DetectionPipeline(rules, new Fingerprinter(new byte[32]));

    assertThat(pipeline.scan("key=abc1\nimport x\n")).hasSize(1);
  }

  @Test
  void aStopwordChecksTheSecretWhateverTheTarget() {
    String allowlist = "{\"target\":\"line\",\"stopwords\":[\"word\"]}";

    assertThat(scanWithRuleAllowlist(allowlist, "key=myword1")).isEmpty();
    assertThat(scanWithRuleAllowlist(allowlist, "word key=abc1")).hasSize(1);
  }

  @Test
  void aGlobalAllowlistAppliesToEveryRule() {
    DetectionPipeline pipeline = pipeline("[{\"regexes\":[\"^safe\"]}]", "[]");

    assertThat(pipeline.scan("key=safe1")).isEmpty();
    assertThat(pipeline.scan("key=other1")).hasSize(1);
  }

  @Test
  void bundledGlobalRegexDropsOnlyExactBooleanWords() {
    DetectionPipeline bundled =
        new DetectionPipeline(RuleSet.bundled(), new Fingerprinter(new byte[32]));

    assertThat(bundled.scan("AKIATINTEDFAKEFALSE2")).hasSize(1);
    assertThat(bundled.scan("password = \"false\"\n")).isEmpty();
  }

  @Test
  void bundledGenericRuleKeepsPasswordsThatHoldCommonWords() {
    DetectionPipeline bundled =
        new DetectionPipeline(RuleSet.bundled(), new Fingerprinter(new byte[32]));

    assertThat(bundled.scan("password: Admin+Welcome2024!\n"))
        .extracting(Finding::ruleId)
        .contains("generic-api-key");
  }

  @Test
  void aLongSingleLineStaysBounded() {
    DetectionPipeline bundled =
        new DetectionPipeline(RuleSet.bundled(), new Fingerprinter(new byte[32]));
    String line = "token=q7Tf2Xk9Lm4Zp1 ".repeat(50_000);

    long start = System.nanoTime();
    bundled.scan(line);

    assertThat((System.nanoTime() - start) / 1_000_000_000).isLessThan(30);
  }

  @Test
  void bundledRulesDropAwsDocumentedExampleKey() {
    DetectionPipeline bundled =
        new DetectionPipeline(RuleSet.bundled(), new Fingerprinter(new byte[32]));

    assertThat(bundled.scan("AKIAIOSFODNN7EXAMPLE")).isEmpty();
  }

  @Test
  void bundledGenericRulesIgnoreVariablesAndWordsFromTheAllowlist() {
    DetectionPipeline bundled =
        new DetectionPipeline(RuleSet.bundled(), new Fingerprinter(new byte[32]));

    assertThat(bundled.scan("TOKEN=$API_TOKEN_FROM_VAULT\nsecret = \"${SECRET_FROM_VAULT}\"\n"))
        .isEmpty();
    assertThat(bundled.scan("error: Invalid token: Unauthorized\n")).isEmpty();
    assertThat(bundled.scan("API_KEY=your_api_key_here\n")).isEmpty();
  }
}
