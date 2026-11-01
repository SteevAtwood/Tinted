package dev.tinted.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.Socket;
import java.net.SocketException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Order(1)
class AccessControlIT {
  @TempDir Path dir;
  private TestDaemon daemon;

  @BeforeEach
  void start() throws Exception {
    daemon = TestDaemon.real(dir);
  }

  @AfterEach
  void stop() throws Exception {
    daemon.close();
  }

  private String host() {
    return "127.0.0.1:" + daemon.port;
  }

  private String bearer() {
    return "Authorization: Bearer " + daemon.token + "\r\n";
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/v1/health",
        "/v1/status",
        "/v1/events",
        "/v1/unknown",
        "/other",
      })
  void aRequestWithoutATokenGets401(String path) throws Exception {
    HttpResponse<String> response = daemon.send(daemon.request(path).GET());

    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"unauthorized\"}}");
    assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
  }

  @Test
  void shutdownWithoutATokenGets401AndKeepsRunning() throws Exception {
    HttpResponse<String> response =
        daemon.send(daemon.request("/v1/shutdown").POST(HttpRequest.BodyPublishers.noBody()));

    assertThat(response.statusCode()).isEqualTo(401);
    assertThat(daemon.get("/v1/health").statusCode()).isEqualTo(200);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Bearer wrong", "Bearer ", "Basic abc", "bearer"})
  void aWrongAuthorizationGets401(String value) throws Exception {
    HttpResponse<String> response =
        daemon.send(daemon.request("/v1/health").header("Authorization", value).GET());

    assertThat(response.statusCode()).isEqualTo(401);
  }

  @Test
  void theRightTokenInTheWrongSchemeGets401() throws Exception {
    HttpResponse<String> response =
        daemon.send(daemon.request("/v1/health").header("Authorization", "Basic " + daemon.token));

    assertThat(response.statusCode()).isEqualTo(401);
  }

  @Test
  void aTokenInTheQueryStringGets401() throws Exception {
    HttpResponse<String> response =
        daemon.send(daemon.request("/v1/health?token=" + daemon.token).GET());

    assertThat(response.statusCode()).isEqualTo(401);
  }

  @Test
  void twoAuthorizationHeadersGet401EvenIfBothAreRight() throws Exception {
    String response =
        daemon.raw(
            "GET /v1/health HTTP/1.1\r\nHost: "
                + host()
                + "\r\n"
                + bearer()
                + bearer()
                + "Connection: close\r\n\r\n");

    assertThat(response).startsWith("HTTP/1.1 401");
  }

  @Test
  void theRightTokenGets200() throws Exception {
    HttpResponse<String> response = daemon.get("/v1/health");

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type"))
        .contains("application/json; charset=utf-8");
    assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
    assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
    assertThat(response.headers().map()).doesNotContainKey("access-control-allow-origin");
  }

  @ParameterizedTest
  @ValueSource(strings = {"https://evil.example", "null", "http://127.0.0.1"})
  void anyOriginGets403EvenWithTheToken(String origin) throws Exception {
    HttpResponse<String> response =
        daemon.send(daemon.authorized("/v1/health").header("Origin", origin).GET());

    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"forbidden\"}}");
  }

  @Test
  void anOriginIsRejectedBeforeTheToken() throws Exception {
    HttpResponse<String> response =
        daemon.send(daemon.request("/v1/health").header("Origin", "https://evil.example").GET());

    assertThat(response.statusCode()).isEqualTo(403);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"evil.example", "evil.example:%d", "127.0.0.1", "127.0.0.1:1", "[::1]:%d"})
  void aNonLoopbackHostGets403EvenWithTheToken(String template) throws Exception {
    String response =
        daemon.raw(
            "GET /v1/health HTTP/1.1\r\nHost: "
                + template.formatted(daemon.port)
                + "\r\n"
                + bearer()
                + "Connection: close\r\n\r\n");

    assertThat(response).startsWith("HTTP/1.1 403");
  }

  @Test
  void aMissingHostGets403() throws Exception {
    String response = daemon.raw("GET /v1/health HTTP/1.0\r\n" + bearer() + "\r\n");

    assertThat(response).contains(" 403 ");
  }

  @Test
  void twoHostHeadersAreRefused() throws Exception {
    String response =
        daemon.raw(
            "GET /v1/health HTTP/1.1\r\nHost: "
                + host()
                + "\r\nHost: "
                + host()
                + "\r\n"
                + bearer()
                + "Connection: close\r\n\r\n");

    // Newer Java 21 updates refuse this inside the JDK server, before the pipeline sees it.
    assertThat(response).matches("(?s)HTTP/1\\.1 (400|403) .*");
  }

  @Test
  void localhostIsAllowedAsAHost() throws Exception {
    String response =
        daemon.raw(
            "GET /v1/health HTTP/1.1\r\nHost: localhost:"
                + daemon.port
                + "\r\n"
                + bearer()
                + "Connection: close\r\n\r\n");

    assertThat(response).startsWith("HTTP/1.1 200");
  }

  @Test
  void anUnknownPathGets404WithoutEchoingIt() throws Exception {
    HttpResponse<String> response = daemon.get("/v1/some-unknown-path");

    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"not_found\"}}");
  }

  @Test
  void theWrongMethodGets405() throws Exception {
    HttpResponse<String> response = daemon.get("/v1/check");

    assertThat(response.statusCode()).isEqualTo(405);
    assertThat(response.headers().firstValue("Allow")).contains("POST");
  }

  @Test
  void headIsRejectedWithoutABody() throws Exception {
    HttpResponse<String> response =
        daemon.send(daemon.authorized("/v1/health").method("HEAD", noBody()));

    assertThat(response.statusCode()).isEqualTo(405);
    assertThat(response.body()).isEmpty();
  }

  private static HttpRequest.BodyPublisher noBody() {
    return HttpRequest.BodyPublishers.noBody();
  }

  /**
   * On Java 21 this froze the server when requests ran on virtual threads, because the JDK server
   * blocks inside synchronized methods and each half-sent request pinned a carrier thread.
   */
  @Test
  void halfSentRequestsDoNotStopOtherClients() throws Exception {
    int connections = Runtime.getRuntime().availableProcessors() + 2;
    List<Socket> stalled = new ArrayList<>();
    try {
      for (int i = 0; i < connections; i++) {
        Socket socket = new Socket("127.0.0.1", daemon.port);
        socket.getOutputStream().write('G');
        socket.getOutputStream().flush();
        stalled.add(socket);
      }

      HttpResponse<String> response =
          daemon.send(daemon.authorized("/v1/health").timeout(Duration.ofSeconds(2)));

      assertThat(response.statusCode()).isEqualTo(200);
    } finally {
      for (Socket socket : stalled) {
        socket.close();
      }
    }
  }

  /** Otherwise a client that pipelines requests and never reads holds a connection for good. */
  @Test
  void aRejectedRequestLosesItsConnection() throws Exception {
    String withoutToken = "GET /v1/health HTTP/1.1\r\nHost: " + host() + "\r\n\r\n";
    String withOrigin =
        "GET /v1/health HTTP/1.1\r\nHost: " + host() + "\r\nOrigin: null\r\n" + bearer() + "\r\n";

    // raw() reads to end of stream and fails if the server keeps the connection open.
    assertThat(daemon.raw(withoutToken)).startsWith("HTTP/1.1 401");
    assertThat(daemon.raw(withOrigin)).startsWith("HTTP/1.1 403");
  }

  @Test
  void aSilentConnectionIsClosedAfterTheRequestTimeLimit() throws Exception {
    try (Socket socket = new Socket("127.0.0.1", daemon.port)) {
      socket.setSoTimeout(8_000);

      int read;
      try {
        read = socket.getInputStream().read();
      } catch (SocketException e) {
        read = -1;
      }

      assertThat(read).isEqualTo(-1);
    }
  }

  @Test
  void connectionsOverTheCapAreRefusedAndTheServerRecovers() throws Exception {
    List<Socket> held = new ArrayList<>();
    try {
      for (int i = 0; i < 128; i++) {
        held.add(new Socket("127.0.0.1", daemon.port));
      }

      assertThatThrownBy(() -> daemon.get("/v1/health")).isInstanceOf(IOException.class);
    } finally {
      for (Socket socket : held) {
        socket.close();
      }
    }

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    int status = 0;
    while (status != 200 && System.nanoTime() < deadline) {
      try {
        status = daemon.get("/v1/health").statusCode();
      } catch (IOException e) {
        TimeUnit.MILLISECONDS.sleep(100);
      }
    }
    assertThat(status).isEqualTo(200);
  }

  @Test
  void aHalfSentRequestIsClosedAfterTheRequestTimeLimit() throws Exception {
    try (Socket socket = new Socket("127.0.0.1", daemon.port)) {
      socket.setSoTimeout(12_000);
      socket.getOutputStream().write('G');
      socket.getOutputStream().flush();

      // End of stream or a reset both mean the server hung up. A timeout fails the test.
      int read;
      try {
        read = socket.getInputStream().read();
      } catch (SocketException e) {
        read = -1;
      }

      assertThat(read).isEqualTo(-1);
    }
  }
}
