package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A subscriber on its own thread. Lines arrive with the time they were read. */
final class TestSubscriber implements AutoCloseable {
  record Line(String text, long nanos) {}

  private static final String END = "<end>";

  final BlockingQueue<Line> lines = new LinkedBlockingQueue<>();
  private final InputStream body;

  TestSubscriber(TestDaemon daemon) throws Exception {
    HttpResponse<InputStream> response =
        daemon
            .client()
            .send(
                daemon.authorized("/v1/events").build(), HttpResponse.BodyHandlers.ofInputStream());
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .contains("text/event-stream; charset=utf-8");
    body = response.body();
    Thread.ofPlatform().daemon().start(this::read);
  }

  private void read() {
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
    lines.add(new Line(END, System.nanoTime()));
  }

  Line nextData() throws InterruptedException {
    while (true) {
      Line line = lines.poll(5, TimeUnit.SECONDS);
      assertThat(line).as("event within the deadline").isNotNull();
      assertThat(line.text()).as("stream still open").isNotEqualTo(END);
      if (line.text().startsWith("data: ")) {
        return line;
      }
    }
  }

  /** Reads until the event with this id has arrived, so everything before it was captured. */
  void awaitEvent(long id) throws Exception {
    long seen = 0;
    while (seen < id) {
      String data = nextData().text().substring("data: ".length());
      seen = TestDaemon.JSON.readTree(data).get("id").asLong();
    }
  }

  boolean awaitLine(String expected, long seconds) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
    while (true) {
      long left = deadline - System.nanoTime();
      Line line = left > 0 ? lines.poll(left, TimeUnit.NANOSECONDS) : null;
      if (line == null) {
        return false;
      }
      if (line.text().equals(expected)) {
        return true;
      }
    }
  }

  boolean ended() throws InterruptedException {
    return awaitLine(END, 5);
  }

  @Override
  public void close() throws IOException {
    body.close();
  }
}
