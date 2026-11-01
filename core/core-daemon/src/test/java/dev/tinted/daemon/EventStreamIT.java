package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.tinted.engine.GuardEngine;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.Severity;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Order(3)
class EventStreamIT {
  private static final String AWS_KEY = "AKIATINTEDFAKE234567";

  @TempDir Path dir;

  /** A subscriber on its own thread. Lines arrive with the time they were read. */
  private static final class Subscriber implements AutoCloseable {
    record Line(String text, long nanos) {}

    final BlockingQueue<Line> lines = new LinkedBlockingQueue<>();
    private final InputStream body;

    Subscriber(TestDaemon daemon) throws Exception {
      HttpResponse<InputStream> response =
          daemon
              .client()
              .send(
                  daemon.authorized("/v1/events").build(),
                  HttpResponse.BodyHandlers.ofInputStream());
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.headers().firstValue("Content-Type"))
          .contains("text/event-stream; charset=utf-8");
      body = response.body();
      Thread.ofPlatform()
          .daemon()
          .start(
              () -> {
                try (BufferedReader reader =
                    new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                  String line;
                  while ((line = reader.readLine()) != null) {
                    Captured.add(line);
                    lines.add(new Line(line, System.nanoTime()));
                  }
                } catch (IOException e) {
                  // The stream ended, which some tests expect.
                }
                lines.add(new Line("<end>", System.nanoTime()));
              });
    }

    Line nextData() throws InterruptedException {
      while (true) {
        Line line = lines.poll(5, TimeUnit.SECONDS);
        assertThat(line).as("event within the deadline").isNotNull();
        if (line.text().startsWith("data: ") || line.text().equals("<end>")) {
          return line;
        }
      }
    }

    boolean ended() throws InterruptedException {
      Line line;
      while ((line = lines.poll(5, TimeUnit.SECONDS)) != null) {
        if (line.text().equals("<end>")) {
          return true;
        }
      }
      return false;
    }

    @Override
    public void close() throws Exception {
      body.close();
    }
  }

  @Test
  void aSubscriberGetsAnEventWithin100msOfTheCheckResponse() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir);
        Subscriber subscriber = new Subscriber(daemon)) {
      // Class loading on the first event is not what the target measures.
      daemon.check("warm up " + AWS_KEY);
      subscriber.nextData();

      daemon.check("key=" + AWS_KEY);
      long responded = System.nanoTime();
      Subscriber.Line line = subscriber.nextData();

      assertThat(TimeUnit.NANOSECONDS.toMillis(line.nanos() - responded)).isLessThan(100);
    }
  }

  @Test
  void anEventHoldsMetadataOnly() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir);
        Subscriber subscriber = new Subscriber(daemon)) {
      daemon.check("key=" + AWS_KEY);

      String data = subscriber.nextData().text().substring("data: ".length());
      JsonNode event = TestDaemon.JSON.readTree(data);

      assertThat(event.fieldNames())
          .toIterable()
          .containsExactly("id", "timestamp", "source", "action", "findings", "durationMicros");
      assertThat(event.get("findings").get(0).fieldNames())
          .toIterable()
          .containsExactly("ruleId", "category", "severity", "fingerprint");
      assertThat(event.get("action").asText()).isEqualTo("REDACT");
      assertThat(event.get("source").asText()).isEqualTo("CLIPBOARD");
      assertThat(data.contains(AWS_KEY)).as("event contains the secret").isFalse();
    }
  }

  @Test
  void theSameEventReachesTheAuditLog() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir);
        Subscriber subscriber = new Subscriber(daemon)) {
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
        Subscriber subscriber = new Subscriber(daemon)) {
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
      List<Subscriber> subscribers = new ArrayList<>();
      try {
        for (int i = 0; i < EventBus.MAX_SUBSCRIBERS; i++) {
          subscribers.add(new Subscriber(daemon));
        }

        HttpResponse<String> response = daemon.get("/v1/events");

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"busy\"}}");
      } finally {
        for (Subscriber subscriber : subscribers) {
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
        Subscriber healthy = new Subscriber(daemon)) {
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
      List<Subscriber> again = new ArrayList<>();
      try {
        for (int i = 0; i < EventBus.MAX_SUBSCRIBERS - 1; i++) {
          again.add(new Subscriber(daemon));
        }
      } finally {
        for (Subscriber subscriber : again) {
          subscriber.close();
        }
      }
    }
  }

  @Test
  void shutdownEndsOpenStreams() throws Exception {
    try (TestDaemon daemon = TestDaemon.real(dir);
        Subscriber subscriber = new Subscriber(daemon)) {
      daemon.stop();

      assertThat(subscriber.ended()).isTrue();
    }
  }
}
