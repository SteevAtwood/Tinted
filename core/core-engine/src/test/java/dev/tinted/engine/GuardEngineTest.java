package dev.tinted.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.detection.ScanInterruptedException;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.GuardInput;
import dev.tinted.engine.model.Severity;
import dev.tinted.engine.model.Source;
import dev.tinted.engine.policy.Policy;
import dev.tinted.engine.policy.PolicyLoader;
import dev.tinted.engine.policy.RuntimeAllowlist;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class GuardEngineTest {
  private static final String AWS_KEY = "AKIATINTEDFAKE234567";
  private static final String GITHUB_TOKEN = "ghp_TINTEDFAKE0123456789qwertyuiopasdfgh";

  private static byte[] salt(int fill) {
    byte[] salt = new byte[32];
    Arrays.fill(salt, (byte) fill);
    return salt;
  }

  private static GuardEngine engine(Policy policy) {
    return new DefaultGuardEngine(RuleSet.bundled(), policy, salt(1));
  }

  private static Policy policy(String rules, String allowlist, String defaultAction, int limit) {
    String json =
        """
        {"id":"t","version":1,"defaultAction":"%s","maxInputBytes":%d,"rules":%s,"allowlist":%s}
        """
            .formatted(defaultAction, limit, rules, allowlist);
    return PolicyLoader.load(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
  }

  private static final GuardEngine DEFAULT = engine(PolicyLoader.bundled());

  private static Decision check(GuardEngine engine, String text) {
    return engine.evaluate(new GuardInput(text, Source.CLI, null));
  }

  private static String redacted(Decision decision) {
    return decision.redactedText().orElseThrow();
  }

  @Test
  void aCriticalFindingIsRedactedAndOnlyTheSecretChanges() {
    Decision decision = check(DEFAULT, "before AWS_KEY=" + AWS_KEY + "\r\nafter\n");

    assertThat(decision.action()).isEqualTo(Action.REDACT);
    assertThat(redacted(decision))
        .matches("before AWS_KEY=\\[\\[TINT:AWS_ACCESS_KEY_ID:[0-9a-f]{6}]]\r\nafter\n");
  }

  @Test
  void allowlistedFindingsAreCountedButNotReported() {
    GuardEngine engine =
        engine(
            policy(
                """
                [{"match":{"severity":["CRITICAL","HIGH"]},"action":"REDACT"}]
                """,
                """
                {"regexes":["^AKIA"]}
                """,
                "ALLOW",
                4096));

    Decision decision = check(engine, "first " + AWS_KEY + " second " + AWS_KEY);

    assertThat(decision.findings()).isEmpty();
    assertThat(decision.action()).isEqualTo(Action.ALLOW);
    assertThat(decision.allowlisted()).isEqualTo(2);
  }

  @Test
  void aFingerprintAllowedAtRuntimeDropsTheFindingFromTheNextCheck() {
    RuntimeAllowlist allowed = new RuntimeAllowlist();
    GuardEngine engine =
        new DefaultGuardEngine(RuleSet.bundled(), PolicyLoader.bundled(), allowed, salt(1));
    String text = "key=" + AWS_KEY;

    Decision before = check(engine, text);
    assertThat(before.action()).isEqualTo(Action.REDACT);
    assertThat(allowed.add(before.findings().get(0).fingerprint())).isTrue();

    Decision after = check(engine, text);
    assertThat(after.action()).isEqualTo(Action.ALLOW);
    assertThat(after.findings()).isEmpty();
    assertThat(after.allowlisted()).isEqualTo(1);
    // A different secret is still caught: the fingerprint names one value, not the rule.
    assertThat(check(engine, "key=AKIATINTEDFAKE765432").action()).isEqualTo(Action.REDACT);
  }

  /** The password rule's value holds the key, so the two merge into one wider finding. */
  private static final String MERGED = "password = \"" + AWS_KEY + "-extra1\"";

  @Test
  void allowingAMergedFindingWorksOnTheFingerprintTheUserSaw() {
    RuntimeAllowlist allowed = new RuntimeAllowlist();
    GuardEngine engine =
        new DefaultGuardEngine(RuleSet.bundled(), PolicyLoader.bundled(), allowed, salt(1));

    Decision before = check(engine, MERGED);
    assertThat(before.findings()).hasSize(1);
    String widened = before.findings().get(0).fingerprint();
    assertThat(widened).isNotEqualTo(check(engine, AWS_KEY).findings().get(0).fingerprint());

    allowed.add(widened);
    Decision after = check(engine, MERGED);

    assertThat(after.action()).isEqualTo(Action.ALLOW);
    assertThat(after.findings()).isEmpty();
    assertThat(after.allowlisted()).isEqualTo(1);
  }

  @Test
  void anAllowedKeyInsideAPasswordLiteralLeavesOnlyTheWeakerFinding() {
    RuntimeAllowlist allowed = new RuntimeAllowlist();
    GuardEngine engine =
        new DefaultGuardEngine(RuleSet.bundled(), PolicyLoader.bundled(), allowed, salt(1));
    allowed.add(check(engine, AWS_KEY).findings().get(0).fingerprint());

    Decision decision = check(engine, MERGED);

    assertThat(decision.action()).isEqualTo(Action.WARN);
    assertThat(decision.findings()).extracting(Finding::ruleId).doesNotContain("aws-access-key-id");
    assertThat(decision.allowlisted()).isEqualTo(1);
  }

  /** Distinct fake keys, one per line, in the alphabet the AWS rule asks for. */
  private static String manyKeys(int count) {
    String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    StringBuilder text = new StringBuilder();
    for (int i = 0; i < count; i++) {
      text.append("id ")
          .append("AKIATINTEDFAKE2345")
          .append(alphabet.charAt(i / 32))
          .append(alphabet.charAt(i % 32))
          .append('\n');
    }
    return text.toString();
  }

  @Test
  void oneAllowedFindingAmongManyDropsOnlyItself() {
    RuntimeAllowlist allowed = new RuntimeAllowlist();
    GuardEngine engine =
        new DefaultGuardEngine(RuleSet.bundled(), PolicyLoader.bundled(), allowed, salt(1));
    String text = manyKeys(300);
    Decision before = check(engine, text);
    assertThat(before.findings()).hasSize(300);
    Finding chosen = before.findings().get(150);
    String chosenKey = text.substring(chosen.start(), chosen.end());
    allowed.add(chosen.fingerprint());

    Decision after = check(engine, text);

    assertThat(after.findings()).hasSize(299);
    assertThat(after.findings()).extracting(Finding::start).doesNotContain(chosen.start());
    assertThat(after.allowlisted()).isEqualTo(1);
    assertThat(redacted(after)).contains(chosenKey).doesNotContain("AKIATINTEDFAKE2345AA");
  }

  @Test
  void anAllowedMemberOfALateGroupIsFoundAfterManyEarlierGroups() {
    RuntimeAllowlist allowed = new RuntimeAllowlist();
    GuardEngine engine =
        new DefaultGuardEngine(RuleSet.bundled(), PolicyLoader.bundled(), allowed, salt(1));
    allowed.add(check(engine, AWS_KEY).findings().get(0).fingerprint());
    String text = manyKeys(200) + MERGED + "\n" + manyKeys(5);

    Decision decision = check(engine, text);

    // The key inside the password literal is allowed, and the literal's own finding stays.
    assertThat(decision.findings()).hasSize(206);
    assertThat(decision.allowlisted()).isEqualTo(1);
    assertThat(redacted(decision)).contains(MERGED);
  }

  @Test
  void aPolicyFingerprintAlsoCoversAMergedFinding() {
    String widened = check(DEFAULT, MERGED).findings().get(0).fingerprint();
    GuardEngine engine =
        engine(
            policy(
                """
                [{"match":{"severity":["CRITICAL","HIGH","MEDIUM"]},"action":"REDACT"}]
                """,
                "{\"fingerprints\":[\"" + widened + "\"]}",
                "ALLOW",
                4096));

    Decision decision = check(engine, MERGED);

    assertThat(decision.findings()).isEmpty();
    assertThat(decision.allowlisted()).isEqualTo(1);
  }

  @Test
  void noAllowlistedFindingsCountsZero() {
    assertThat(check(DEFAULT, "key " + AWS_KEY).allowlisted()).isZero();
  }

  @Test
  void anInterruptDuringDetectionStopsTheEvaluation() {
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> check(DEFAULT, "key " + AWS_KEY))
          .isInstanceOf(ScanInterruptedException.class);
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void anInterruptAfterDetectionStopsTheOverlapMerge() {
    DefaultGuardEngine engine =
        new DefaultGuardEngine(RuleSet.bundled(), PolicyLoader.bundled(), salt(1));
    List<DefaultGuardEngine.Scored> scored =
        List.of(
            new DefaultGuardEngine.Scored(
                new Finding("rule", "category", Severity.HIGH, 0, 4, "0123456789abcdef"),
                Action.REDACT));

    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> engine.resolveOverlaps(scored, "text"))
          .isInstanceOf(ScanInterruptedException.class);
    } finally {
      Thread.interrupted();
    }
  }

  private static final String WARN_ALL =
      """
      [{"match":{"severity":["CRITICAL","HIGH"]},"action":"WARN"}]
      """;

  @Test
  void redactAllReplacesWhatThePolicyOnlyWarnsAbout() {
    GuardEngine engine = engine(policy(WARN_ALL, "{}", "ALLOW", 4096));
    String text = "key=" + AWS_KEY + "\n";

    Decision warned = check(engine, text);
    Decision redacted = engine.redactAll(new GuardInput(text, Source.CLIPBOARD, null));

    assertThat(warned.action()).isEqualTo(Action.WARN);
    assertThat(warned.redactedText()).isEmpty();
    assertThat(redacted.action()).isEqualTo(Action.REDACT);
    assertThat(redacted(redacted)).matches("key=\\[\\[TINT:AWS_ACCESS_KEY_ID:[0-9a-f]{6}]]\n");
  }

  @Test
  void redactAllAlsoReplacesWarningsLeftByAnOrdinaryRedaction() {
    String mixed =
        """
        [{"match":{"ruleId":["aws-access-key-id"]},"action":"REDACT"},
         {"match":{"ruleId":["github-pat"]},"action":"WARN"}]
        """;
    GuardEngine engine = engine(policy(mixed, "{}", "ALLOW", 4096));
    String text = AWS_KEY + " " + GITHUB_TOKEN;

    String ordinary = redacted(check(engine, text));
    String everything = redacted(engine.redactAll(new GuardInput(text, Source.CLIPBOARD, null)));

    assertThat(ordinary.contains(GITHUB_TOKEN)).isTrue();
    assertThat(everything.contains(GITHUB_TOKEN)).isFalse();
    assertThat(everything.contains(AWS_KEY)).isFalse();
  }

  @Test
  void redactAllLeavesWhatThePolicyAllows() {
    GuardEngine engine = engine(policy("[]", "{}", "ALLOW", 4096));
    Decision decision = engine.redactAll(new GuardInput("key=" + AWS_KEY, Source.CLIPBOARD, null));

    assertThat(decision.action()).isEqualTo(Action.ALLOW);
    assertThat(decision.redactedText()).isEmpty();
  }

  @Test
  void redactAllReplacesWhatThePolicyBlocks() {
    String block =
        """
        [{"match":{"severity":["CRITICAL","HIGH"]},"action":"BLOCK"}]
        """;
    GuardEngine engine = engine(policy(block, "{}", "ALLOW", 4096));

    Decision decision = engine.redactAll(new GuardInput("key=" + AWS_KEY, Source.CLIPBOARD, null));

    assertThat(decision.action()).isEqualTo(Action.REDACT);
    assertThat(redacted(decision).contains(AWS_KEY)).isFalse();
  }

  @Test
  void cleanTextIsAllowedWithoutRedactedText() {
    Decision decision = check(DEFAULT, "const answer = 42;\n");

    assertThat(decision.action()).isEqualTo(Action.ALLOW);
    assertThat(decision.findings()).isEmpty();
    assertThat(decision.redactedText()).isEmpty();
  }

  @Test
  void aMediumFindingWarnsWithoutRedactedText() {
    Decision decision = check(DEFAULT, "DB_PASSWORD=Xk9.mQ2vLp7Rt4z\n");

    assertThat(decision.action()).isEqualTo(Action.WARN);
    assertThat(decision.redactedText()).isEmpty();
  }

  @Test
  void sameInputAndSaltGiveTheSameDecisionAndBytes() {
    String text = "AWS=" + AWS_KEY + " token=" + GITHUB_TOKEN;

    Decision first = check(DEFAULT, text);
    Decision second = check(DEFAULT, text);

    assertThat(redacted(first)).isEqualTo(redacted(second));
    assertThat(first.findings()).isEqualTo(second.findings());
  }

  @Test
  void aDifferentSaltChangesPlaceholdersAndKeepsTheirShape() {
    GuardEngine other = new DefaultGuardEngine(RuleSet.bundled(), PolicyLoader.bundled(), salt(2));

    String first = redacted(check(DEFAULT, AWS_KEY));
    String second = redacted(check(other, AWS_KEY));

    assertThat(first).isNotEqualTo(second);
    assertThat(second).matches("\\[\\[TINT:AWS_ACCESS_KEY_ID:[0-9a-f]{6}]]");
  }

  @Test
  void theSameSecretTwiceSharesOnePlaceholder() {
    String out = redacted(check(DEFAULT, AWS_KEY + " and " + AWS_KEY));

    String placeholder = out.substring(0, out.indexOf(' '));
    assertThat(out).isEqualTo(placeholder + " and " + placeholder);
  }

  @Test
  void redactingRedactedTextChangesNothing() {
    String once = redacted(check(DEFAULT, "password = \"Xk9mQ2vLp7Rt4z\"\nkey " + AWS_KEY));

    Decision again = check(DEFAULT, once);

    assertThat(again.findings().stream().map(Finding::ruleId)).doesNotContain("aws-access-key-id");
    assertThat(again.redactedText().orElse(once)).isEqualTo(once);
  }

  @Test
  void aPlaceholderInGenericContextIsNotAFinding() {
    assertThat(check(DEFAULT, "password = \"[[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]\"\n").findings())
        .isEmpty();
    assertThat(check(DEFAULT, "token: [[TINT:GENERIC_API_KEY:7f3a9c-2]]\n").findings()).isEmpty();
  }

  @Test
  void overlappingRulesOnOneSpanGiveOneFindingNamedByTheStrongest() {
    Decision decision = check(DEFAULT, "GITHUB_TOKEN=" + GITHUB_TOKEN + "\n");

    assertThat(decision.findings()).extracting(Finding::ruleId).containsExactly("github-pat");
    assertThat(redacted(decision)).matches("GITHUB_TOKEN=\\[\\[TINT:GITHUB_PAT:[0-9a-f]{6}]]\n");
  }

  @Test
  void aKeyInsideALongerValueTakesTheWholeValue() {
    Decision decision = check(DEFAULT, "password = \"secret9-" + AWS_KEY + "-more7\"\n");

    String out = redacted(decision);
    assertThat(out.contains(AWS_KEY)).as("key survived").isFalse();
    assertThat(out.contains("secret9")).as("start of the value survived").isFalse();
    assertThat(out.contains("more7")).as("end of the value survived").isFalse();
    assertThat(check(DEFAULT, out).findings()).isEmpty();
  }

  @Test
  void mergedSpansOfDifferentValuesGetDifferentPlaceholders() {
    String first = redacted(check(DEFAULT, "password = \"aaa1-" + AWS_KEY + "\"\n"));
    String second = redacted(check(DEFAULT, "password = \"bbb2-" + AWS_KEY + "\"\n"));

    assertThat(first).isNotEqualTo(second);
  }

  @Test
  void bytesAroundASecretSurviveBomEmojiAndCarriageReturns() {
    String before = "\uFEFF🔑 é\r\nkey ";
    String after = " 🧪\r\n";

    String out = redacted(check(DEFAULT, before + AWS_KEY + after));

    assertThat(out).startsWith(before).endsWith(after);
  }

  @Test
  void theDefaultAllowlistOnlyDropsWholePlaceholderWords() {
    assertThat(check(DEFAULT, "password = \"changeme\"\n").findings()).isEmpty();
    assertThat(check(DEFAULT, "password = \"xxxxxxxxxx\"\n").findings()).isEmpty();
    assertThat(check(DEFAULT, "ghp_TINTEDFAKEXXXX0123456789qwertyuiopas").action())
        .isEqualTo(Action.REDACT);
    assertThat(check(DEFAULT, "postgres://app:ExampleCorp9Tq7@db.internal/app").action())
        .isEqualTo(Action.REDACT);
  }

  @Test
  void placeholderShapedTextAroundARealSecretDoesNotHideIt() {
    assertThat(check(DEFAULT, "[[TINT:" + AWS_KEY + ":abcdef]]").action()).isEqualTo(Action.REDACT);
    assertThat(check(DEFAULT, "DB_PASSWORD=[[TINT:NOTAKNOWNRULE:abcdef]]\n").findings())
        .isNotEmpty();
  }

  @Test
  void aWeakLongerFindingDoesNotHideAStrongerOneInsideIt() {
    Decision decision = check(DEFAULT, "password = \"prefix-" + AWS_KEY + "-suffix\"\n");

    assertThat(decision.action()).isEqualTo(Action.REDACT);
    assertThat(redacted(decision).contains(AWS_KEY)).as("key survived").isFalse();
    assertThat(decision.findings())
        .extracting(Finding::ruleId)
        .containsExactly("aws-access-key-id");
  }

  @Test
  void partlyOverlappingRedactedFindingsLeaveNoPartVisible() {
    Policy redactAll =
        policy(
            "[{\"match\":{\"severity\":[\"MEDIUM\",\"HIGH\",\"CRITICAL\"]},\"action\":\"REDACT\"}]",
            "{}",
            "ALLOW",
            1024);
    String text = "password = \"prefix-" + AWS_KEY + "\"\n";

    String out = redacted(check(engine(redactAll), text));

    assertThat(out.contains("prefix")).as("generic value survived").isFalse();
    assertThat(out.contains(AWS_KEY)).as("key survived").isFalse();
    assertThat(out).startsWith("password = \"[[TINT:").endsWith("]]\"\n");
  }

  @Test
  void theFirstMatchingPolicyRuleWins() {
    Policy policy =
        policy(
            "[{\"match\":{\"ruleId\":[\"aws-access-key-id\"]},\"action\":\"WARN\"},"
                + "{\"match\":{\"severity\":[\"CRITICAL\"]},\"action\":\"REDACT\"}]",
            "{}",
            "ALLOW",
            1024);

    assertThat(check(engine(policy), AWS_KEY).action()).isEqualTo(Action.WARN);
  }

  @Test
  void aMatchNeedsEveryConditionItSets() {
    Policy policy =
        policy(
            "[{\"match\":{\"severity\":[\"CRITICAL\"],\"category\":[\"nope\"]},\"action\":\"BLOCK\"}]",
            "{}",
            "WARN",
            1024);

    assertThat(check(engine(policy), AWS_KEY).action()).isEqualTo(Action.WARN);
  }

  @Test
  void theHighestActionDecidesAndBlockReturnsNoText() {
    Policy policy =
        policy(
            "[{\"match\":{\"ruleId\":[\"aws-access-key-id\"]},\"action\":\"BLOCK\"},"
                + "{\"match\":{\"ruleId\":[\"github-pat\"]},\"action\":\"REDACT\"}]",
            "{}",
            "ALLOW",
            1024);

    Decision decision = check(engine(policy), AWS_KEY + " " + GITHUB_TOKEN);

    assertThat(decision.action()).isEqualTo(Action.BLOCK);
    assertThat(decision.redactedText()).isEmpty();
  }

  @Test
  void withMixedActionsOnlyRedactFindingsAreReplaced() {
    String text = "DB_PASSWORD=Xk9.mQ2vLp7Rt4z\n" + AWS_KEY;

    String out = redacted(check(DEFAULT, text));

    assertThat(out).startsWith("DB_PASSWORD=Xk9.mQ2vLp7Rt4z\n[[TINT:AWS_ACCESS_KEY_ID:");
  }

  @Test
  void allowlistsDropFindingsBeforeThePolicy() {
    String fingerprint = check(DEFAULT, AWS_KEY).findings().get(0).fingerprint();
    String redactCritical = "[{\"match\":{\"severity\":[\"CRITICAL\"]},\"action\":\"REDACT\"}]";

    assertThat(
            check(
                    engine(
                        policy(
                            redactCritical,
                            "{\"fingerprints\":[\"" + fingerprint + "\"]}",
                            "ALLOW",
                            1024)),
                    AWS_KEY)
                .findings())
        .isEmpty();
    assertThat(
            check(
                    engine(
                        policy(
                            redactCritical,
                            "{\"ruleIds\":[\"aws-access-key-id\"]}",
                            "ALLOW",
                            1024)),
                    AWS_KEY)
                .findings())
        .isEmpty();
    assertThat(
            check(
                    engine(
                        policy(redactCritical, "{\"regexes\":[\"^AKIATINTED\"]}", "ALLOW", 1024)),
                    AWS_KEY)
                .findings())
        .isEmpty();
    assertThat(
            check(
                    engine(policy(redactCritical, "{\"regexes\":[\"^AWS\"]}", "ALLOW", 1024)),
                    "AWS " + AWS_KEY)
                .findings())
        .hasSize(1);
  }

  @Test
  void aDifferentSecretWithTheSameShortFingerprintGetsASuffix() {
    Finding first =
        new Finding("r-one", "c", dev.tinted.engine.model.Severity.HIGH, 0, 1, "abcdef0000000001");
    Finding second =
        new Finding("r-one", "c", dev.tinted.engine.model.Severity.HIGH, 2, 3, "abcdef0000000002");
    Finding repeat =
        new Finding("r-one", "c", dev.tinted.engine.model.Severity.HIGH, 4, 5, "abcdef0000000001");

    String out =
        dev.tinted.engine.redaction.Redactor.redact(
            "a b c", java.util.List.of(first, second, repeat));

    assertThat(out)
        .isEqualTo("[[TINT:R_ONE:abcdef]] [[TINT:R_ONE:abcdef-2]] [[TINT:R_ONE:abcdef]]");
  }

  @Test
  void theSizeLimitCountsUtf8BytesAndRunsBeforeScanning() {
    GuardEngine small = engine(policy("[]", "{}", "ALLOW", 10));

    assertThat(check(small, "1234567890").action()).isEqualTo(Action.ALLOW);
    assertThatThrownBy(() -> check(small, "1234567890a"))
        .isInstanceOf(InputTooLargeException.class);
    assertThatThrownBy(() -> check(small, "яяяяяя")).isInstanceOf(InputTooLargeException.class);
    assertThat(check(small, "яяяяя").action()).isEqualTo(Action.ALLOW);
  }

  @Test
  void anInputTooLargeMessageHoldsOnlyTheLimit() {
    GuardEngine small = engine(policy("[]", "{}", "ALLOW", 4));

    assertThatThrownBy(() -> check(small, AWS_KEY))
        .satisfies(e -> assertThat(e.getMessage().contains(AWS_KEY)).isFalse());
  }
}
