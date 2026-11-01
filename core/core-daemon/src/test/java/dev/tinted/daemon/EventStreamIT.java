package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.tinted.engine.GuardEngine;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.Severity;
import java.io.InputStream;
import java.net.Socket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Order(3)
class EventStreamIT {
  private static final String AWS_KEY = "AKIATINTEDFAKE234567";

  @TempDir Path dir;

  @Test
  void aSubscriberGetsAnEventWithin100msOfTheCheckResponse() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir);
        TestSubscriber subscriber = new TestSubscriber(daemon)) {
      // Class loading on the first event is not what the target measures.
      daemon.check("warm up " + AWS_KEY);
      subscriber.nextData();

      daemon.check("key=" + AWS_KEY);
      long responded = System.nanoTime();
      TestSubscriber.Line line = subscriber.nextData();

      assertThat(TimeUnit.NANOSECONDS.toMillis(line.nanos() - responded)).isLessThan(100);
    }
  }

  @Test
  void anEventHoldsMetadataOnly() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir);
        TestSubscriber subscriber = new TestSubscriber(daemon)) {
      daemon.check("key=" + AWS_KEY);

      String data = subscriber.nextData().text().substring("data: ".length());
      JsonNode event = TestDaemon.JSON.readTree(data);

      assertThat(event.fieldNames())
          .toIterable()
          .containsExactly("id", "timestamp", "source", "action", "findings", "durationMicros");
      assertThat(event.get("findings").get(0).fieldNames())
          .toIterable()
          .containsExactly("ruleId", "category", "severity", "fingerprint", "action");
      assertThat(event.get("action").asText()).isEqualTo("REDACT");
      assertThat(event.get("source").asText()).isEqualTo("CLIPBOARD");
      assertThat(data.contains(AWS_KEY)).as("event contains the secret").isFalse();
    }
  }

  @Test
  void theSameEventReachesTheAuditLog() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir);
        TestSubscriber subscriber = new TestSubscriber(daemon)) {
      daemon.check("key=" + AWS_KEY);

      String data = subscriber.nextData().text().substring("data: ".length());
      List<String> lines = Files.readAllLines(daemon.logDir.resolve("audit.jsonl"));

      assertThat(lines).hasSize(1);
      assertThat(TestDaemon.JSON.readTree(lines.get(0))).isEqualTo(TestDaemon.JSON.readTree(data));
    }
  }

  @Test
  void aCheckWithoutFindingsOrInModeOffIsNotAnEvent() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir);
        TestSubscriber subscriber = new TestSubscriber(daemon)) {
      daemon.check("nothing to see");
      daemon.post("/v1/mode", "{\"mode\":\"OFF\"}");
      daemon.check("key=" + AWS_KEY);
      daemon.post("/v1/mode", "{\"mode\":\"ON\"}");
      daemon.check("second key=" + AWS_KEY);

      JsonNode first =
          TestDaemon.JSON.readTree(subscriber.nextData().text().substring("data: ".length()));

      assertThat(first.get("id").asLong()).isEqualTo(1);
      assertThat(Files.readAllLines(daemon.logDir.resolve("audit.jsonl"))).hasSize(1);
    }
  }

  @Test
  void subscribersOverTheCapGet503() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      List<TestSubscriber> subscribers = new ArrayList<>();
      try {
        for (int i = 0; i < EventBus.MAX_SUBSCRIBERS; i++) {
          subscribers.add(new TestSubscriber(daemon));
        }

        HttpResponse<String> response = daemon.get("/v1/events");

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"busy\"}}");
      } finally {
        for (TestSubscriber subscriber : subscribers) {
          subscriber.close();
        }
      }
    }
  }

  @Test
  void aStalledSubscriberIsDroppedWithoutSlowingChecks() throws Exception {
    // A long rule id makes each event big enough to fill the socket buffers quickly.
    Finding big = new Finding("r".repeat(64 * 1024), "c", Severity.HIGH, 0, 1, "0123456789abcdef");
    Decision decision = new Decision(Action.WARN, List.of(big), Optional.empty(), "default", 0, 0);
    GuardEngine engine = input -> decision;
    try (TestDaemon daemon = TestDaemon.with(dir, engine, 4096, Daemon.CHECK_TIMEOUT);
        Socket stalled = new Socket("127.0.0.1", daemon.port);
        TestSubscriber healthy = new TestSubscriber(daemon)) {
      stalled.setReceiveBufferSize(4096);
      stalled
          .getOutputStream()
          .write(
              ("GET /v1/events HTTP/1.1\r\nHost: 127.0.0.1:"
                      + daemon.port
                      + "\r\nAuthorization: Bearer "
                      + daemon.token
                      + "\r\n\r\n")
                  .getBytes(StandardCharsets.ISO_8859_1));
      stalled.getOutputStream().flush();

      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      long slowest = 0;
      while (daemon.counter("droppedSubscribers") == 0 && System.nanoTime() < deadline) {
        long started = System.nanoTime();
        assertThat(daemon.check("text").statusCode()).isEqualTo(200);
        slowest = Math.max(slowest, System.nanoTime() - started);
        healthy.lines.clear();
      }

      assertThat(daemon.counter("droppedSubscribers")).as("stalled subscriber dropped").isOne();
      assertThat(TimeUnit.NANOSECONDS.toMillis(slowest)).isLessThan(2_000);

      // Its slot is free again, and a blocked write must have ended for that to happen.
      List<TestSubscriber> again = new ArrayList<>();
      try {
        for (int i = 0; i < EventBus.MAX_SUBSCRIBERS - 1; i++) {
          again.add(new TestSubscriber(daemon));
        }
      } finally {
        for (TestSubscriber subscriber : again) {
          subscriber.close();
        }
      }
    }
  }

  @Test
  void aQuietStreamGetsPings() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir);
        TestSubscriber subscriber = new TestSubscriber(daemon)) {
      assertThat(subscriber.awaitLine(": ping", 8)).isTrue();
    }
  }

  @Test
  void aSubscriberThatLeftFreesItsSlotSoon() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir)) {
      for (int i = 0; i < EventBus.MAX_SUBSCRIBERS; i++) {
        new TestSubscriber(daemon).close();
      }

      // The first ping after a client leaves can still succeed, so noticing takes up to two.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
      int status = 0;
      while (status != 200 && System.nanoTime() < deadline) {
        HttpResponse<InputStream> response =
            daemon
                .client()
                .send(
                    daemon.authorized("/v1/events").build(),
                    HttpResponse.BodyHandlers.ofInputStream());
        status = response.statusCode();
        response.body().close();
        TimeUnit.MILLISECONDS.sleep(100);
      }

      assertThat(status).isEqualTo(200);
    }
  }

  @Test
  void shutdownEndsOpenStreams() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir);
        TestSubscriber subscriber = new TestSubscriber(daemon)) {
      daemon.stop();

      assertThat(subscriber.ended()).isTrue();
    }
  }
}
