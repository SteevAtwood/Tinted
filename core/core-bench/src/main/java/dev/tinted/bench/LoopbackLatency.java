package dev.tinted.bench;

import dev.tinted.daemon.Daemon;
import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.policy.Policy;
import dev.tinted.engine.policy.RuntimeAllowlist;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * End-to-end latency of {@code POST /v1/check} over loopback, as the app sees it: start a daemon in
 * a temp directory, warm it up, then time N requests on one kept-alive connection.
 *
 * <p>Run: {@code java -cp benchmarks.jar dev.tinted.bench.LoopbackLatency [requests] [sizeBytes]}
 */
public final class LoopbackLatency {
  private LoopbackLatency() {}

  public static void main(String[] args) throws Exception {
    int requests = args.length > 0 ? Integer.parseInt(args[0]) : 2000;
    int sizeBytes = args.length > 1 ? Integer.parseInt(args[1]) : 10240;
    Path dir = Files.createTempDirectory("tinted-bench");
    Policy policy = BenchEngine.policy();
    Daemon daemon =
        Daemon.start(
            new Daemon.Config(
                dir.resolve("data"),
                dir.resolve("logs"),
                BenchEngine.create(),
                policy.id(),
                RuleSet.bundled().rules(),
                policy.maxInputBytes(),
                Daemon.CHECK_TIMEOUT,
                policy::actionFor,
                new RuntimeAllowlist()));
    daemon.publish();
    try {
      run(dir.resolve("data"), requests, sizeBytes);
    } finally {
      daemon.stop();
      try (Stream<Path> files = Files.walk(dir)) {
        files.sorted(Comparator.reverseOrder()).forEach(LoopbackLatency::delete);
      }
    }
  }

  private static void run(Path dataDir, int requests, int sizeBytes) throws Exception {
    String info = Files.readString(dataDir.resolve("daemon.json"));
    int port = Integer.parseInt(field(info, "\"port\":", ","));
    String token = field(info, "\"token\":\"", "\"");
    HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    for (String findings : new String[] {"none", "dense"}) {
      String body = body(SyntheticText.generate(sizeBytes, findings, 7L));
      HttpRequest request =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/check"))
              .timeout(Duration.ofSeconds(10))
              .header("Authorization", "Bearer " + token)
              .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
              .build();
      for (int i = 0; i < 3000; i++) {
        send(client, request);
      }
      long[] nanos = new long[requests];
      for (int i = 0; i < requests; i++) {
        long started = System.nanoTime();
        send(client, request);
        nanos[i] = System.nanoTime() - started;
      }
      Arrays.sort(nanos);
      System.out.printf(
          Locale.ROOT,
          "/v1/check %d bytes, %s: p50 %.2f ms, p95 %.2f ms, p99 %.2f ms over %d requests on one"
              + " kept-alive connection%n",
          sizeBytes,
          findings,
          nanos[requests / 2] / 1e6,
          nanos[requests * 95 / 100] / 1e6,
          nanos[requests * 99 / 100] / 1e6,
          requests);
    }
  }

  private static void send(HttpClient client, HttpRequest request) throws Exception {
    HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
    if (response.statusCode() != 200) {
      throw new IllegalStateException("status " + response.statusCode());
    }
  }

  /** A JSON body by hand, so the benchmark jar does not need a JSON library of its own. */
  private static String body(String text) {
    StringBuilder out = new StringBuilder(text.length() + 64).append("{\"text\":\"");
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        default -> out.append(c);
      }
    }
    return out.append("\",\"source\":\"CLIPBOARD\"}").toString();
  }

  private static String field(String json, String key, String end) {
    int start = json.indexOf(key) + key.length();
    return json.substring(start, json.indexOf(end, start));
  }

  private static void delete(Path path) {
    try {
      Files.delete(path);
    } catch (IOException e) {
      // A leftover temp file is not worth failing the run over.
    }
  }
}
