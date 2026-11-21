package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The daemon as the app will run it: a separate JVM, with only {@code user.home} redirected. */
@Order(4)
class DaemonProcessIT {
  @TempDir Path home;
  private final List<Process> processes = new ArrayList<>();
  private Path dataDir;
  private Path logDir;

  /** Spelled out, because AppDirs in this JVM would read environment the child does not get. */
  @BeforeEach
  void locateDirectories() {
    Captured.start();
    boolean mac = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    dataDir =
        mac
            ? home.resolve("Library/Application Support/Tinted")
            : home.resolve(".local/share/tinted");
    logDir = mac ? home.resolve("Library/Logs/Tinted") : home.resolve(".local/state/tinted");
  }

  @AfterEach
  void killLeftovers() throws Exception {
    for (Process process : processes) {
      process.destroyForcibly();
      process.waitFor(10, TimeUnit.SECONDS);
      capture(process);
    }
  }

  private Process launch(String... args) throws IOException {
    String classPath =
        System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
    List<String> command = new ArrayList<>();
    command.add(ProcessHandle.current().info().command().orElseThrow());
    command.add("-Duser.home=" + home);
    command.add("-cp");
    command.add(classPath);
    command.add("dev.tinted.daemon.Main");
    command.addAll(List.of(args));
    ProcessBuilder builder = new ProcessBuilder(command);
    builder.environment().remove("XDG_DATA_HOME");
    builder.environment().remove("XDG_STATE_HOME");
    builder.environment().remove("APPDATA");
    builder.redirectErrorStream(true);
    builder.redirectOutput(home.resolve("output-" + processes.size() + ".log").toFile());
    Process process = builder.start();
    processes.add(process);
    return process;
  }

  private String output(Process process) throws IOException {
    return Files.readString(home.resolve("output-" + processes.indexOf(process) + ".log"));
  }

  private void capture(Process process) throws IOException {
    Captured.add(output(process));
  }

  private JsonNode awaitDaemonFile() throws Exception {
    Path file = dataDir.resolve(DaemonFile.NAME);
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (System.nanoTime() < deadline) {
      if (Files.exists(file)) {
        return TestDaemon.JSON.readTree(Files.readAllBytes(file));
      }
      TimeUnit.MILLISECONDS.sleep(20);
    }
    throw new AssertionError("daemon.json did not appear");
  }

  private static HttpResponse<String> call(JsonNode info, String method, String path)
      throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + info.get("port").asInt() + path))
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer " + info.get("token").asText())
            .method(method, HttpRequest.BodyPublishers.noBody())
            .build();
    return HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .build()
        .send(request, HttpResponse.BodyHandlers.ofString());
  }

  private static int exitCode(Process process) throws InterruptedException {
    assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("process exited").isTrue();
    return process.exitValue();
  }

  @Test
  void anAllowedFingerprintIsKeptInAPrivateFileAcrossProcesses() throws Exception {
    Process first = launch();
    JsonNode info = awaitDaemonFile();
    String fingerprint = "0123456789abcdef";
    HttpRequest allow =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + info.get("port").asInt() + "/v1/allowlist"))
            .header("Authorization", "Bearer " + info.get("token").asText())
            .POST(HttpRequest.BodyPublishers.ofString("{\"fingerprint\":\"" + fingerprint + "\"}"))
            .build();
    HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    assertThat(client.send(allow, HttpResponse.BodyHandlers.ofString()).statusCode())
        .isEqualTo(200);
    assertThat(Files.getPosixFilePermissions(dataDir.resolve("allowlist.json")))
        .isEqualTo(PosixFilePermissions.fromString("rw-------"));
    first.destroy();
    exitCode(first);

    launch();
    JsonNode next = awaitDaemonFile();
    HttpResponse<String> status = call(next, "GET", "/v1/status");

    assertThat(TestDaemon.JSON.readTree(status.body()).get("allowlistSize").asInt()).isEqualTo(1);
  }

  @Test
  void daemonFileIsPrivateAndHasOnlyTheAgreedFields() throws Exception {
    Process process = launch();
    JsonNode info = awaitDaemonFile();

    assertThat(info.fieldNames()).toIterable().containsExactly("port", "token", "pid", "version");
    assertThat(info.get("pid").asLong()).isEqualTo(process.pid());
    assertThat(info.get("token").asText()).hasSize(43);
    assertThat(Files.getPosixFilePermissions(dataDir.resolve(DaemonFile.NAME)))
        .isEqualTo(PosixFilePermissions.fromString("rw-------"));
    assertThat(Files.getPosixFilePermissions(dataDir))
        .isEqualTo(PosixFilePermissions.fromString("rwx------"));
    assertThat(call(info, "GET", "/v1/health").statusCode()).isEqualTo(200);
  }

  @Test
  void shutdownRespondsThenRemovesDaemonFileAndExits() throws Exception {
    Process process = launch();
    JsonNode info = awaitDaemonFile();

    HttpResponse<String> response = call(info, "POST", "/v1/shutdown");

    assertThat(response.statusCode()).isEqualTo(202);
    assertThat(exitCode(process)).isEqualTo(Main.EXIT_OK);
    assertThat(dataDir.resolve(DaemonFile.NAME)).doesNotExist();
    assertThat(output(process).contains(info.get("token").asText())).isFalse();
  }

  @Test
  void closingStdinStopsADaemonStartedWithTheFlag() throws Exception {
    Process process = launch("--exit-on-stdin-eof");
    awaitDaemonFile();

    process.getOutputStream().close();

    assertThat(exitCode(process)).isEqualTo(Main.EXIT_OK);
    assertThat(dataDir.resolve(DaemonFile.NAME)).doesNotExist();
  }

  /** A stop that arrives before the file is written must not leave a file for a dead daemon. */
  @Test
  void stdinClosedBeforeStartupFinishesLeavesNoDaemonFile() throws Exception {
    Process process = launch("--exit-on-stdin-eof");

    process.getOutputStream().close();

    assertThat(exitCode(process)).isEqualTo(Main.EXIT_OK);
    assertThat(dataDir.resolve(DaemonFile.NAME)).doesNotExist();
  }

  @Test
  void theAuditLogGoesToTheLogDirectory() throws Exception {
    launch();
    JsonNode info = awaitDaemonFile();
    HttpRequest check =
        HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + info.get("port").asInt() + "/v1/check"))
            .header("Authorization", "Bearer " + info.get("token").asText())
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    "{\"text\":\"AKIATINTEDFAKE234567\",\"source\":\"CLIPBOARD\"}"))
            .build();

    HttpResponse<String> response =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build()
            .send(check, HttpResponse.BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(Files.getPosixFilePermissions(logDir.resolve("audit.jsonl")))
        .isEqualTo(PosixFilePermissions.fromString("rw-------"));
  }

  @Test
  void closingStdinDoesNothingWithoutTheFlag() throws Exception {
    Process process = launch();
    JsonNode info = awaitDaemonFile();

    process.getOutputStream().close();
    TimeUnit.MILLISECONDS.sleep(300);

    assertThat(process.isAlive()).isTrue();
    assertThat(call(info, "GET", "/v1/health").statusCode()).isEqualTo(200);
  }

  @Test
  void sigtermRemovesDaemonFile() throws Exception {
    Process process = launch();
    awaitDaemonFile();

    process.destroy();
    exitCode(process);

    assertThat(dataDir.resolve(DaemonFile.NAME)).doesNotExist();
  }

  @Test
  void aKilledDaemonsStaleFileIsReplacedByTheNextOne() throws Exception {
    Process killed = launch();
    JsonNode stale = awaitDaemonFile();
    killed.destroyForcibly();
    exitCode(killed);
    assertThat(dataDir.resolve(DaemonFile.NAME)).exists();

    Process next = launch();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    JsonNode info = awaitDaemonFile();
    while (info.get("pid").asLong() != next.pid() && System.nanoTime() < deadline) {
      TimeUnit.MILLISECONDS.sleep(20);
      info = awaitDaemonFile();
    }

    assertThat(info.get("pid").asLong()).isEqualTo(next.pid());
    assertThat(info.get("token").asText()).isNotEqualTo(stale.get("token").asText());
    assertThat(call(info, "GET", "/v1/health").statusCode()).isEqualTo(200);
  }

  @Test
  void aSecondDaemonExitsWithItsOwnCodeAndLeavesTheFirstRunning() throws Exception {
    launch();
    JsonNode info = awaitDaemonFile();

    Process second = launch();

    assertThat(exitCode(second)).isEqualTo(Main.EXIT_ALREADY_RUNNING);
    assertThat(call(info, "GET", "/v1/health").statusCode()).isEqualTo(200);
  }

  @Test
  void anInvalidPolicyStopsStartupWithoutEchoingIt() throws Exception {
    String canary = "CANARY" + HexFormat.of().toHexDigits(new SecureRandom().nextLong());
    Path policy = home.resolve("bad-policy.json");
    Files.writeString(
        policy,
        """
        {"id":"bad","version":1,"defaultAction":"ALLOW","maxInputBytes":1024,"rules":[],
         "allowlist":{"regexes":["(%s"]}}
        """
            .formatted(canary),
        StandardCharsets.UTF_8);

    Process process = launch("--policy", policy.toString());

    assertThat(exitCode(process)).isEqualTo(Main.EXIT_ERROR);
    String output = output(process);
    assertThat(output).contains("allowlist");
    assertThat(output.contains(canary)).as("policy error echoes the regex").isFalse();
    assertThat(dataDir.resolve(DaemonFile.NAME)).doesNotExist();
  }

  @Test
  void anUnknownArgumentPrintsUsage() throws Exception {
    Process process = launch("--nope");

    assertThat(exitCode(process)).isEqualTo(Main.EXIT_ERROR);
    assertThat(output(process)).contains("usage: core-daemon");
  }
}
