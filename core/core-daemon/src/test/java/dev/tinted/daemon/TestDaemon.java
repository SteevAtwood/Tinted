package dev.tinted.daemon;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.tinted.engine.DefaultGuardEngine;
import dev.tinted.engine.GuardEngine;
import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.policy.Policy;
import dev.tinted.engine.policy.PolicyLoader;
import dev.tinted.engine.policy.RuntimeAllowlist;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.function.Function;
import java.util.stream.Stream;

/** A real daemon on a loopback port with temp directories, and a client for it. */
final class TestDaemon implements AutoCloseable {
  static final ObjectMapper JSON = new ObjectMapper();
  private static final RuleSet RULES = RuleSet.bundled();

  private final Daemon daemon;
  private final HttpClient client =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
  final Path dataDir;
  final Path logDir;
  final int port;
  final String token;

  private TestDaemon(Daemon daemon, Path dataDir, Path logDir) throws IOException {
    this.daemon = daemon;
    this.dataDir = dataDir;
    this.logDir = logDir;
    JsonNode info = JSON.readTree(Files.readAllBytes(dataDir.resolve(DaemonFile.NAME)));
    this.port = info.get("port").asInt();
    this.token = info.get("token").asText();
  }

  /** A daemon running the real engine, rules, and default policy, with a fixed salt. */
  static TestDaemon real(Path dir) throws Exception {
    return real(dir, PolicyLoader.bundled());
  }

  static TestDaemon real(Path dir, Policy policy) throws Exception {
    // As Main does: whatever an earlier daemon in this directory allowed is loaded back.
    RuntimeAllowlist allowlist = new AllowlistFile(dir.resolve("data")).load();
    return with(
        dir,
        new DefaultGuardEngine(RULES, policy, allowlist, salt()),
        policy.maxInputBytes(),
        Daemon.CHECK_TIMEOUT,
        policy::actionFor,
        allowlist);
  }

  static TestDaemon with(Path dir, GuardEngine engine, int maxInputBytes, Duration timeout)
      throws Exception {
    return with(
        dir, engine, maxInputBytes, timeout, finding -> Action.WARN, new RuntimeAllowlist());
  }

  private static TestDaemon with(
      Path dir,
      GuardEngine engine,
      int maxInputBytes,
      Duration timeout,
      Function<Finding, Action> actionFor,
      RuntimeAllowlist allowlist)
      throws Exception {
    Captured.start();
    Path data = dir.resolve("data");
    Path logs = dir.resolve("logs");
    Daemon daemon =
        Daemon.start(
            new Daemon.Config(
                data,
                logs,
                engine,
                "default",
                RULES.rules(),
                maxInputBytes,
                timeout,
                actionFor,
                allowlist));
    daemon.publish();
    return new TestDaemon(daemon, data, logs);
  }

  static Policy policy(String rules, String allowlist, int maxInputBytes) {
    String json =
        """
        {"id":"default","version":1,"defaultAction":"ALLOW","maxInputBytes":%d,"rules":%s,"allowlist":%s}
        """
            .formatted(maxInputBytes, rules, allowlist);
    return PolicyLoader.load(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
  }

  private static byte[] salt() {
    byte[] salt = new byte[32];
    Arrays.fill(salt, (byte) 7);
    return salt;
  }

  HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
        .timeout(Duration.ofSeconds(30));
  }

  HttpRequest.Builder authorized(String path) {
    return request(path).header("Authorization", "Bearer " + token);
  }

  HttpResponse<String> get(String path) throws Exception {
    return send(authorized(path).GET());
  }

  HttpResponse<String> post(String path, String body) throws Exception {
    return send(authorized(path).POST(HttpRequest.BodyPublishers.ofString(body)));
  }

  HttpResponse<String> check(String text) throws Exception {
    ObjectNode body = JSON.createObjectNode().put("text", text).put("source", "CLIPBOARD");
    return post("/v1/check", body.toString());
  }

  HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    HttpResponse<String> response =
        client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    capture(response.body());
    return response;
  }

  HttpClient client() {
    return client;
  }

  /** {@code redactedText} is the one intended exit for text, so only the rest is captured. */
  private static void capture(String body) {
    try {
      JsonNode node = JSON.readTree(body);
      if (node instanceof ObjectNode object) {
        object.remove("redactedText");
      }
      Captured.add(String.valueOf(node));
    } catch (IOException e) {
      Captured.add(body);
    }
  }

  long counter(String name) throws Exception {
    return JSON.readTree(get("/v1/status").body()).get("counters").get(name).asLong();
  }

  /** For what the JDK client refuses to send: a bad Host, duplicate headers, HTTP/1.0. */
  String raw(String request) throws IOException {
    try (Socket socket = new Socket("127.0.0.1", port)) {
      socket.setSoTimeout(10_000);
      socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
      socket.getOutputStream().flush();
      InputStream in = socket.getInputStream();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      in.transferTo(out);
      String response = out.toString(StandardCharsets.UTF_8);
      Captured.add(response);
      return response;
    }
  }

  void stop() {
    daemon.stop();
  }

  @Override
  public void close() throws IOException {
    daemon.stop();
    if (Files.isDirectory(logDir)) {
      try (Stream<Path> files = Files.list(logDir)) {
        for (Path file : files.toList()) {
          Captured.add(Files.readString(file));
        }
      }
    }
  }
}
