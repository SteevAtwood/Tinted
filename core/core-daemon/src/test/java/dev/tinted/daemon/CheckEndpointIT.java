package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.tinted.engine.GuardEngine;
import dev.tinted.engine.InputTooLargeException;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.policy.Policy;
import java.io.ByteArrayInputStream;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Order(2)
class CheckEndpointIT {
  private static final String AWS_KEY = "AKIATINTEDFAKE234567";
  private static final String ALL_REDACT =
      """
      [{"match":{"severity":["CRITICAL","HIGH"]},"action":"REDACT"}]
      """;
  private static final Decision CLEAN =
      new Decision(Action.ALLOW, List.of(), Optional.empty(), "default", 0, 0);

  @TempDir Path dir;

  private static JsonNode json(HttpResponse<String> response) throws Exception {
    return TestDaemon.JSON.readTree(response.body());
  }

  @Test
  void aSecretComesBackRedactedWithMetadata() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      JsonNode body = json(daemon.check("key=" + AWS_KEY + "\n"));

      assertThat(body.get("action").asText()).isEqualTo("REDACT");
      assertThat(body.get("redactedText").asText())
          .matches("key=\\[\\[TINT:AWS_ACCESS_KEY_ID:[0-9a-f]{6}]]\n");
      JsonNode finding = body.get("findings").get(0);
      assertThat(finding.get("ruleId").asText()).isEqualTo("aws-access-key-id");
      assertThat(finding.get("start").asInt()).isEqualTo(4);
      assertThat(finding.get("end").asInt()).isEqualTo(4 + AWS_KEY.length());
      assertThat(finding.get("fingerprint").asText()).hasSize(16);
      assertThat(body.get("policyId").asText()).isEqualTo("default");
    }
  }

  private static final String GITHUB_TOKEN = "ghp_TINTEDFAKE0123456789qwertyuiopasdfgh";

  private static final String KEY_REDACT_TOKEN_WARN =
      """
      [{"match":{"ruleId":["aws-access-key-id"]},"action":"REDACT"},
       {"match":{"ruleId":["github-pat"]},"action":"WARN"}]
      """;

  @Test
  void eachFindingCarriesItsOwnAction() throws Exception {
    Policy policy = TestDaemon.policy(KEY_REDACT_TOKEN_WARN, "{}", 4096);
    try (TestDaemon daemon = TestDaemon.real(dir, policy)) {
      JsonNode body = json(daemon.check(AWS_KEY + " " + GITHUB_TOKEN));

      assertThat(body.get("action").asText()).isEqualTo("REDACT");
      assertThat(body.get("findings").findValuesAsText("action")).containsExactly("REDACT", "WARN");
    }
  }

  private static String redactBody(String text) {
    return TestDaemon.JSON
        .createObjectNode()
        .put("text", text)
        .put("source", "CLIPBOARD")
        .toString();
  }

  @Test
  void redactReplacesWarningsTooAndAddsNoEvent() throws Exception {
    Policy policy = TestDaemon.policy(KEY_REDACT_TOKEN_WARN, "{}", 4096);
    try (TestDaemon daemon = TestDaemon.real(dir, policy)) {
      String text = AWS_KEY + " " + GITHUB_TOKEN;

      JsonNode body = json(daemon.post("/v1/redact", redactBody(text)));

      String redacted = body.get("redactedText").asText();
      assertThat(body.get("action").asText()).isEqualTo("REDACT");
      assertThat(redacted.contains(AWS_KEY)).isFalse();
      assertThat(redacted.contains(GITHUB_TOKEN)).isFalse();
      assertThat(daemon.logDir.resolve("audit.jsonl")).doesNotExist();
      assertThat(daemon.counter("redactions")).isEqualTo(1);
      assertThat(daemon.counter("checks")).isZero();
    }
  }

  @Test
  void redactWorksWhilePaused() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      daemon.post("/v1/mode", "{\"mode\":\"OFF\"}");

      JsonNode body = json(daemon.post("/v1/redact", redactBody("key=" + AWS_KEY)));

      assertThat(body.get("redactedText").asText().contains(AWS_KEY)).isFalse();
    }
  }

  @Test
  void redactRefusesTheSameBadInputAsCheck() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir, TestDaemon.policy(ALL_REDACT, "{}", 16))) {
      assertThat(daemon.post("/v1/redact", "not json").statusCode()).isEqualTo(400);
      assertThat(daemon.post("/v1/redact", redactBody("x".repeat(17))).statusCode()).isEqualTo(413);
      assertThat(daemon.send(daemon.request("/v1/redact").GET()).statusCode()).isEqualTo(401);
    }
  }

  @Test
  void cleanTextIsAllowedWithoutRedactedText() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      JsonNode body = json(daemon.check("const answer = 42;\n"));

      assertThat(body.get("action").asText()).isEqualTo("ALLOW");
      assertThat(body.get("findings")).isEmpty();
      assertThat(body.has("redactedText")).isFalse();
      assertThat(body.has("skipped")).isFalse();
    }
  }

  @Test
  void aWarnDecisionHasNoRedactedText() throws Exception {
    String warnAll =
        """
        [{"match":{"severity":["CRITICAL","HIGH"]},"action":"WARN"}]
        """;
    try (TestDaemon daemon = TestDaemon.real(dir, TestDaemon.policy(warnAll, "{}", 4096))) {
      JsonNode body = json(daemon.check("key=" + AWS_KEY));

      assertThat(body.get("action").asText()).isEqualTo("WARN");
      assertThat(body.has("redactedText")).isFalse();
    }
  }

  @Test
  void aLoneSurrogateInTextStillGetsAResponseWithValidOffsets() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      String body = "{\"text\":\"\\ud800 key=" + AWS_KEY + "\",\"source\":\"CLIPBOARD\"}";

      HttpResponse<String> response = daemon.post("/v1/check", body);

      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(json(response).get("findings").get(0).get("start").asInt()).isEqualTo(6);
      assertThat(json(response).get("redactedText").asText()).startsWith("? key=[[TINT:");
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "not json",
        "[]",
        "null",
        "{}",
        "{\"text\":\"x\"}",
        "{\"source\":\"CLIPBOARD\"}",
        "{\"text\":null,\"source\":\"CLIPBOARD\"}",
        "{\"text\":\"x\",\"source\":null}",
        "{\"text\":\"x\",\"source\":\"NOPE\"}",
        "{\"text\":\"x\",\"source\":0}",
        "{\"text\":1,\"source\":\"CLIPBOARD\"}",
        "{\"text\":[\"x\"],\"source\":\"CLIPBOARD\"}",
        "{\"text\":\"x\",\"source\":\"CLIPBOARD\",\"extra\":1}",
        "{\"text\":\"x\",\"text\":\"y\",\"source\":\"CLIPBOARD\"}",
        "{\"text\":\"x\",\"source\":\"CLIPBOARD\"} trailing",
      })
  void aMalformedCheckGets400WithAFixedBody(String body) throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      HttpResponse<String> response = daemon.post("/v1/check", body);

      assertThat(response.statusCode()).isEqualTo(400);
      assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"bad_request\"}}");
    }
  }

  @Test
  void invalidUtf8Gets400() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      byte[] prefix = "{\"text\":\"".getBytes(StandardCharsets.UTF_8);
      byte[] suffix = "\",\"source\":\"CLIPBOARD\"}".getBytes(StandardCharsets.UTF_8);
      byte[] body = new byte[prefix.length + 1 + suffix.length];
      System.arraycopy(prefix, 0, body, 0, prefix.length);
      body[prefix.length] = (byte) 0xC3;
      System.arraycopy(suffix, 0, body, prefix.length + 1, suffix.length);

      HttpResponse<String> response =
          daemon.send(
              daemon.authorized("/v1/check").POST(HttpRequest.BodyPublishers.ofByteArray(body)));

      assertThat(response.statusCode()).isEqualTo(400);
    }
  }

  @Test
  void aBodyOverTheLimitGets413ByContentLength() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir, TestDaemon.policy(ALL_REDACT, "{}", 16))) {
      HttpResponse<String> response = daemon.post("/v1/check", "x".repeat(16 * 6 + 1024 + 1));

      assertThat(response.statusCode()).isEqualTo(413);
      assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"payload_too_large\"}}");
    }
  }

  @Test
  void aChunkedBodyOverTheLimitGets413() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir, TestDaemon.policy(ALL_REDACT, "{}", 16))) {
      byte[] body = "x".repeat(16 * 6 + 1024 + 1).getBytes(StandardCharsets.UTF_8);
      HttpRequest.BodyPublisher chunked =
          HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body));

      HttpResponse<String> response = daemon.send(daemon.authorized("/v1/check").POST(chunked));

      assertThat(response.statusCode()).isEqualTo(413);
    }
  }

  @Test
  void decodedTextOverThePolicyLimitGets413() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir, TestDaemon.policy(ALL_REDACT, "{}", 16))) {
      HttpResponse<String> response = daemon.check("x".repeat(17));

      assertThat(response.statusCode()).isEqualTo(413);
      assertThat(daemon.counter("tooLarge")).isEqualTo(1);
    }
  }

  @Test
  void textAtTheLimitIsCheckedHoweverHeavilyItWasEscaped() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir, TestDaemon.policy(ALL_REDACT, "{}", 4096))) {
      String escaped = "\\u0001".repeat(4096);

      HttpResponse<String> response =
          daemon.post("/v1/check", "{\"text\":\"" + escaped + "\",\"source\":\"CLIPBOARD\"}");

      assertThat(response.statusCode()).isEqualTo(200);
    }
  }

  /** Jackson refuses strings over 20M chars. That is too large, not a malformed request. */
  @Test
  void textOverJacksonsLimitGets413() throws Exception {
    int limit = 16 * 1024 * 1024;
    try (TestDaemon daemon = TestDaemon.real(dir, TestDaemon.policy(ALL_REDACT, "{}", limit))) {
      HttpResponse<String> response = daemon.check("x".repeat(20_000_001));

      assertThat(response.statusCode()).isEqualTo(413);
    }
  }

  @Test
  void modeOffAllowsWithoutCallingTheEngine() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    GuardEngine counting =
        input -> {
          calls.incrementAndGet();
          return CLEAN;
        };
    try (TestDaemon daemon = TestDaemon.with(dir, counting, 4096, Daemon.CHECK_TIMEOUT)) {
      daemon.check("before");
      assertThat(calls).hasValue(1);

      assertThat(daemon.post("/v1/mode", "{\"mode\":\"OFF\"}").statusCode()).isEqualTo(200);
      JsonNode body = json(daemon.check("key=" + AWS_KEY));

      assertThat(body.get("action").asText()).isEqualTo("ALLOW");
      assertThat(body.get("findings")).isEmpty();
      assertThat(body.get("skipped").asBoolean()).isTrue();
      assertThat(calls).hasValue(1);
      assertThat(daemon.counter("skippedOff")).isEqualTo(1);
      assertThat(daemon.counter("checks")).isEqualTo(2);
      assertThat(daemon.counter("scans")).isEqualTo(1);

      daemon.post("/v1/mode", "{\"mode\":\"ON\"}");
      daemon.check("after");
      assertThat(calls).hasValue(2);
    }
  }

  @Test
  void aScanOverTheDeadlineGets503AndIsInterrupted() throws Exception {
    CountDownLatch interrupted = new CountDownLatch(1);
    GuardEngine stuck =
        input -> {
          try {
            new CountDownLatch(1).await();
          } catch (InterruptedException e) {
            interrupted.countDown();
          }
          return CLEAN;
        };
    try (TestDaemon daemon = TestDaemon.with(dir, stuck, 4096, Duration.ofMillis(50))) {
      HttpResponse<String> response = daemon.check("text");

      assertThat(response.statusCode()).isEqualTo(503);
      assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"timeout\"}}");
      assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
      assertThat(daemon.counter("timeouts")).isEqualTo(1);
    }
  }

  @Test
  void theDeadlineGrowsWithTheText() {
    Duration base = Daemon.CHECK_TIMEOUT;

    assertThat(Checker.deadline(base, 0)).isEqualTo(Duration.ofMillis(200));
    assertThat(Checker.deadline(base, 1023)).isEqualTo(Duration.ofMillis(200));
    assertThat(Checker.deadline(base, 100 * 1024)).isEqualTo(Duration.ofMillis(300));
    assertThat(Checker.deadline(base, 1024 * 1024)).isEqualTo(Duration.ofMillis(1224));
  }

  @Test
  void aScanThatMissesTheBaseDeadlineStillAnswersForLargeText() throws Exception {
    GuardEngine slow =
        input -> {
          try {
            TimeUnit.MILLISECONDS.sleep(300);
          } catch (InterruptedException e) {
            throw new IllegalStateException(e.getClass().getName());
          }
          return CLEAN;
        };
    int limit = 2 * 1024 * 1024;
    try (TestDaemon daemon = TestDaemon.with(dir, slow, limit, Duration.ofMillis(50))) {
      assertThat(daemon.check("small").statusCode()).isEqualTo(503);
      assertThat(daemon.check("x".repeat(1024 * 1024)).statusCode()).isEqualTo(200);
    }
  }

  @Test
  void aBusyDaemonGets503InsteadOfQueueingForever() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    GuardEngine stuck =
        input -> {
          while (true) {
            try {
              release.await();
              return CLEAN;
            } catch (InterruptedException e) {
              // Keeps going past its deadline, as a long regex match does.
            }
          }
        };
    try (TestDaemon daemon = TestDaemon.with(dir, stuck, 4096, Duration.ofMillis(20))) {
      List<CompletableFuture<Integer>> statuses = new ArrayList<>();
      int requests = Runtime.getRuntime().availableProcessors() + 32;
      for (int i = 0; i < requests; i++) {
        statuses.add(CompletableFuture.supplyAsync(checkStatus(daemon)));
      }
      List<Integer> seen = statuses.stream().map(CompletableFuture::join).toList();
      release.countDown();

      assertThat(seen).containsOnly(503);
      assertThat(daemon.counter("busy")).isPositive();
    }
  }

  private static Supplier<Integer> checkStatus(TestDaemon daemon) {
    return () -> {
      try {
        return daemon.check("text").statusCode();
      } catch (Exception e) {
        throw new IllegalStateException(e.getClass().getName());
      }
    };
  }

  @Test
  void anEngineFailureGets500WithoutItsMessage() throws Exception {
    GuardEngine failing =
        input -> {
          throw new IllegalStateException("boom " + input.text());
        };
    try (TestDaemon daemon = TestDaemon.with(dir, failing, 4096, Daemon.CHECK_TIMEOUT)) {
      HttpResponse<String> response = daemon.check("marker-text");

      assertThat(response.statusCode()).isEqualTo(500);
      assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"internal\"}}");
      assertThat(Captured.all().contains("marker-text")).isFalse();
    }
  }

  @Test
  void aTooLargeFromTheEngineGets413() throws Exception {
    GuardEngine tooLarge =
        input -> {
          throw new InputTooLargeException(1);
        };
    try (TestDaemon daemon = TestDaemon.with(dir, tooLarge, 4096, Daemon.CHECK_TIMEOUT)) {
      assertThat(daemon.check("text").statusCode()).isEqualTo(413);
    }
  }

  @Test
  void statusReportsCountersAndPolicyMetadata() throws Exception {
    String allowlist =
        """
        {"regexes":["^AKIA"]}
        """;
    try (TestDaemon daemon = TestDaemon.real(dir, TestDaemon.policy(ALL_REDACT, allowlist, 4096))) {
      daemon.check("clean");
      daemon.check("allowlisted " + AWS_KEY);
      daemon.check("ghp_TINTEDFAKE0123456789qwertyuiopasdfgh");

      JsonNode status = json(daemon.get("/v1/status"));

      assertThat(status.get("mode").asText()).isEqualTo("ON");
      assertThat(status.get("policyId").asText()).isEqualTo("default");
      assertThat(status.get("ruleCount").asInt()).isPositive();
      assertThat(status.get("maxInputBytes").asInt()).isEqualTo(4096);
      assertThat(status.get("version").asText()).isNotEqualTo("unknown");
      JsonNode counters = status.get("counters");
      assertThat(counters.get("checks").asInt()).isEqualTo(3);
      assertThat(counters.get("allow").asInt()).isEqualTo(2);
      assertThat(counters.get("redact").asInt()).isEqualTo(1);
      assertThat(counters.get("findings").asInt()).isEqualTo(1);
      assertThat(counters.get("allowlisted").asInt()).isEqualTo(1);
    }
  }

  @Test
  void rulesListsEveryRuleByIdAndShortName() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      JsonNode rules = json(daemon.get("/v1/rules")).get("rules");

      assertThat(rules.size()).isEqualTo(json(daemon.get("/v1/status")).get("ruleCount").asInt());
      JsonNode first = rules.get(0);
      assertThat(first.fieldNames()).toIterable().containsExactly("id", "name");
      assertThat(rules.findValuesAsText("id")).contains("aws-access-key-id");
      assertThat(rules.findValuesAsText("name")).contains("AWS access key");
    }
  }

  @Test
  void anAllowedFingerprintDropsTheFindingAndSurvivesARestart() throws Exception {
    String fingerprint;
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      JsonNode first = json(daemon.check("key=" + AWS_KEY));
      fingerprint = first.get("findings").get(0).get("fingerprint").asText();

      JsonNode added =
          json(daemon.post("/v1/allowlist", "{\"fingerprint\":\"" + fingerprint + "\"}"));
      assertThat(added.get("added").asBoolean()).isTrue();
      assertThat(added.get("size").asInt()).isEqualTo(1);

      JsonNode second = json(daemon.check("key=" + AWS_KEY));
      assertThat(second.get("action").asText()).isEqualTo("ALLOW");
      assertThat(second.get("findings")).isEmpty();
      assertThat(daemon.counter("allowlisted")).isEqualTo(1);
      assertThat(daemon.counter("allowlistAdds")).isEqualTo(1);
      assertThat(json(daemon.get("/v1/status")).get("allowlistSize").asInt()).isEqualTo(1);

      JsonNode again =
          json(daemon.post("/v1/allowlist", "{\"fingerprint\":\"" + fingerprint + "\"}"));
      assertThat(again.get("added").asBoolean()).isFalse();
    }

    try (TestDaemon restarted = TestDaemon.real(dir)) {
      assertThat(json(restarted.check("key=" + AWS_KEY)).get("findings")).isEmpty();
      assertThat(json(restarted.get("/v1/status")).get("allowlistSize").asInt()).isEqualTo(1);
    }
  }

  @Test
  void anAllowlistThatCannotBeSavedAllowsNothingAndSays500() throws Exception {
    // A directory in the file's place: the daemon starts, ignores it, and cannot replace it.
    Files.createDirectories(dir.resolve("data").resolve(AllowlistFile.NAME));
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      String fingerprint =
          json(daemon.check("key=" + AWS_KEY)).get("findings").get(0).get("fingerprint").asText();

      HttpResponse<String> response =
          daemon.post("/v1/allowlist", "{\"fingerprint\":\"" + fingerprint + "\"}");

      assertThat(response.statusCode()).isEqualTo(500);
      assertThat(json(daemon.get("/v1/status")).get("allowlistSize").asInt()).isZero();
      assertThat(daemon.counter("allowlistAdds")).isZero();
      assertThat(json(daemon.check("key=" + AWS_KEY)).get("findings")).hasSize(1);
    }
  }

  @Test
  void allowingTheSameFingerprintTwiceCountsOnce() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      String body = "{\"fingerprint\":\"0123456789abcdef\"}";
      daemon.post("/v1/allowlist", body);
      daemon.post("/v1/allowlist", body);

      assertThat(daemon.counter("allowlistAdds")).isEqualTo(1);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "{}",
        "{\"fingerprint\":null}",
        "{\"fingerprint\":\"short\"}",
        "{\"fingerprint\":\"0123456789ABCDEF\"}",
        "{\"fingerprint\":\"AKIATINTEDFAKE234567\"}",
        "{\"fingerprint\":\"0123456789abcdef\",\"extra\":1}",
      })
  void aBadAllowlistRequestGets400AndAllowsNothing(String body) throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      assertThat(daemon.post("/v1/allowlist", body).statusCode()).isEqualTo(400);
      assertThat(json(daemon.get("/v1/status")).get("allowlistSize").asInt()).isZero();
    }
  }

  @Test
  void healthReportsStatusVersionAndMode() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      JsonNode health = json(daemon.get("/v1/health"));

      assertThat(health.get("status").asText()).isEqualTo("ok");
      assertThat(health.get("mode").asText()).isEqualTo("ON");
      assertThat(health.get("version").asText()).isNotBlank();
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "{}", "{\"mode\":null}", "{\"mode\":\"PAUSED\"}", "{\"mode\":1}", "{\"x\":1}"})
  void anInvalidModeGets400AndChangesNothing(String body) throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      assertThat(daemon.post("/v1/mode", body).statusCode()).isEqualTo(400);
      assertThat(json(daemon.get("/v1/health")).get("mode").asText()).isEqualTo("ON");
    }
  }

  @Test
  void aModeChangeReturnsTheNewStatus() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      JsonNode status = json(daemon.post("/v1/mode", "{\"mode\":\"OFF\"}"));

      assertThat(status.get("mode").asText()).isEqualTo("OFF");
      assertThat(status.has("counters")).isTrue();
    }
  }

  @Test
  void aModeBodyOverItsLimitGets413() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      assertThat(daemon.post("/v1/mode", " ".repeat(2000)).statusCode()).isEqualTo(413);
    }
  }
}
