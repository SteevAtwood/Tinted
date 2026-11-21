package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Phase 3 acceptance grep. Runs last, so {@link Captured} already holds what every other
 * integration test made the daemon emit, then adds every fixture and the risky paths on purpose.
 */
@Order(Integer.MAX_VALUE)
class NoSecretsLeakIT {
  private static final String ALPHABET =
      "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";

  @TempDir Path dir;

  private static String canary() {
    SecureRandom random = new SecureRandom();
    StringBuilder value = new StringBuilder("ghp_TINTEDCANARY");
    while (value.length() < 40) {
      value.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
    }
    return value.toString();
  }

  @Test
  void nothingTheSuiteCapturedHoldsAFixtureSecretACanaryOrAToken() throws Exception {
    String canary = canary();
    List<String> secrets = new ArrayList<>();
    String token;
    try (TestDaemon daemon = TestDaemon.real(dir);
        TestSubscriber events = new TestSubscriber(daemon)) {
      token = daemon.token;
      assertThat(detected(daemon, canary)).as("the rules detect the canary").isEqualTo(1);
      secrets.addAll(fixtureSecrets(daemon));
      driveRiskyPaths(daemon, canary);

      // Everything the stream sent about those checks is captured once the last event arrives.
      long lastEvent = lastAuditId(daemon);
      assertThat(lastEvent).as("fixtures produced events").isGreaterThan(20);
      events.awaitEvent(lastEvent);
    }
    assertThat(secrets).as("fixtures produced secrets to search for").hasSizeGreaterThan(20);

    String captured = Captured.all();
    String lowerCaptured = captured.toLowerCase(Locale.ROOT);

    assertThat(captured.length()).as("the suite captured output").isGreaterThan(1000);
    assertThat(captured.contains(canary)).as("captured output holds the canary").isFalse();
    assertThat(lowerCaptured.contains(canary.toLowerCase(Locale.ROOT)))
        .as("captured output holds the lower-cased canary")
        .isFalse();
    assertThat(captured.contains(token)).as("captured output holds the token").isFalse();
    List<String> leaked = secrets.stream().filter(captured::contains).toList();
    assertThat(leaked.size()).as("fixture secrets found in captured output").isZero();
  }

  private static long lastAuditId(TestDaemon daemon) throws Exception {
    List<String> lines = Files.readAllLines(daemon.logDir.resolve("audit.jsonl"));
    return TestDaemon.JSON.readTree(lines.get(lines.size() - 1)).get("id").asLong();
  }

  private static int detected(TestDaemon daemon, String text) throws Exception {
    return TestDaemon.JSON.readTree(daemon.check(text).body()).get("findings").size();
  }

  /** Every fixture goes through the real API, and the spans it reports give the values to find. */
  private static List<String> fixtureSecrets(TestDaemon daemon) throws Exception {
    Path root = Path.of(System.getProperty("tinted.fixtures"));
    JsonNode manifest = TestDaemon.JSON.readTree(Files.readAllBytes(root.resolve("manifest.json")));
    List<String> secrets = new ArrayList<>();
    for (JsonNode testCase : manifest.get("cases")) {
      String text =
          Files.readString(root.resolve(testCase.get("file").asText()), StandardCharsets.UTF_8);
      HttpResponse<String> response = daemon.check(text);
      assertThat(response.statusCode()).isEqualTo(200);
      for (JsonNode finding : TestDaemon.JSON.readTree(response.body()).get("findings")) {
        secrets.add(text.substring(finding.get("start").asInt(), finding.get("end").asInt()));
      }
    }
    return secrets;
  }

  private static void driveRiskyPaths(TestDaemon daemon, String canary) throws Exception {
    daemon.post("/v1/check", "{\"text\":\"" + canary);
    daemon.post("/v1/check", "not json " + canary);
    daemon.post("/v1/check", "{\"text\":\"x\",\"source\":\"" + canary + "\"}");
    daemon.post("/v1/check", "{\"text\":\"x\",\"source\":\"CLIPBOARD\",\"" + canary + "\":1}");
    daemon.post("/v1/check", "{\"text\":\"" + canary + "\",\"text\":\"" + canary + "\"}");
    daemon.post("/v1/mode", "{\"mode\":\"" + canary + "\"}");
    daemon.post("/v1/mode", " ".repeat(2000) + canary);
    try {
      daemon.post("/v1/check", "x".repeat(8 * 1024 * 1024) + canary);
    } catch (IOException e) {
      // The server stops reading after its 413, so the client can lose the response to a reset.
    }
    daemon.check(canary + "x".repeat(1024 * 1024));
    daemon.post("/v1/redact", "{\"text\":\"" + canary);
    daemon.post("/v1/allowlist", "{\"fingerprint\":\"" + canary + "\"}");
    daemon.post("/v1/redact", "{\"text\":\"" + canary + "\",\"source\":\"CLIPBOARD\"}");
    daemon.get("/v1/" + canary);
    daemon.get("/v1/health?value=" + canary);
    daemon.send(daemon.authorized("/v1/health").header("Origin", canary));
    daemon.send(daemon.request("/v1/health").header("Authorization", "Bearer " + canary));
    daemon.raw(
        "POST /v1/check HTTP/1.1\r\nHost: "
            + canary
            + "\r\nAuthorization: Bearer "
            + daemon.token
            + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
    daemon.raw("BAD " + canary + " REQUEST\r\n\r\n");
  }
}
