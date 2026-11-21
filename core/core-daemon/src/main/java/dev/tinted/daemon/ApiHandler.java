package dev.tinted.daemon;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import dev.tinted.daemon.ApiTypes.AllowlistRequest;
import dev.tinted.daemon.ApiTypes.AllowlistResponse;
import dev.tinted.daemon.ApiTypes.CheckRequest;
import dev.tinted.daemon.ApiTypes.CheckResponse;
import dev.tinted.daemon.ApiTypes.ErrorResponse;
import dev.tinted.daemon.ApiTypes.HealthResponse;
import dev.tinted.daemon.ApiTypes.ModeRequest;
import dev.tinted.daemon.ApiTypes.RuleBody;
import dev.tinted.daemon.ApiTypes.RulesResponse;
import dev.tinted.daemon.ApiTypes.ShutdownResponse;
import dev.tinted.daemon.ApiTypes.StatusResponse;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * The request pipeline. Checks run cheapest first and the first failure ends the request, so
 * nothing reads a body before the caller has proved it holds the token.
 */
final class ApiHandler implements HttpHandler {
  private static final System.Logger LOG = System.getLogger(ApiHandler.class.getName());
  private static final String BEARER = "Bearer ";
  private static final int SMALL_BODY_BYTES = 1024;
  private static final int CHECK_ENVELOPE_BYTES = 1024;

  /** The most JSON can inflate text: one byte can arrive as a six-byte {@code \\u0001} escape. */
  private static final int MAX_ESCAPE_FACTOR = 6;

  @FunctionalInterface
  private interface Endpoint {
    void serve(HttpExchange exchange) throws IOException;
  }

  private record Route(String method, Endpoint endpoint) {}

  /** Passed in, so this class does not depend on the lifecycle that owns it. */
  record Info(
      String version,
      String policyId,
      List<RuleBody> rules,
      int maxInputBytes,
      Function<Finding, Action> actionFor,
      IntSupplier allowlistSize) {
    Info {
      rules = List.copyOf(rules);
    }
  }

  private final Set<String> allowedHosts;
  private final byte[] token;
  private final Info info;
  private final Counters counters;
  private final Checker checker;
  private final EventBus events;
  private final Runnable shutdown;
  private final Allowing allowing;
  private final Map<String, Route> routes;

  /** What the Allow this button does, owned by the daemon's lifecycle. */
  @FunctionalInterface
  interface Allowing {
    /**
     * @return false when the fingerprint was already allowed
     */
    boolean allow(String fingerprint) throws IOException;
  }

  ApiHandler(
      int port,
      String token,
      Info info,
      Counters counters,
      Checker checker,
      EventBus events,
      Runnable shutdown,
      Allowing allowing) {
    this.allowing = allowing;
    this.allowedHosts = Set.of("127.0.0.1:" + port, "localhost:" + port);
    this.token = token.getBytes(StandardCharsets.US_ASCII);
    this.info = info;
    this.counters = counters;
    this.checker = checker;
    this.events = events;
    this.shutdown = shutdown;
    this.routes =
        Map.of(
            "/v1/health", new Route("GET", this::health),
            "/v1/status", new Route("GET", this::status),
            "/v1/rules", new Route("GET", this::rules),
            "/v1/mode", new Route("POST", this::mode),
            "/v1/check", new Route("POST", this::check),
            "/v1/redact", new Route("POST", this::redact),
            "/v1/allowlist", new Route("POST", this::allowlist),
            "/v1/events", new Route("GET", events::stream),
            "/v1/shutdown", new Route("POST", this::shutdown));
  }

  @Override
  public void handle(HttpExchange exchange) {
    try {
      Headers headers = exchange.getResponseHeaders();
      headers.set("Cache-Control", "no-store");
      headers.set("X-Content-Type-Options", "nosniff");
      checkHost(exchange.getRequestHeaders());
      checkOrigin(exchange.getRequestHeaders());
      checkToken(exchange);
      route(exchange).endpoint().serve(exchange);
    } catch (ApiError.Failure e) {
      if (e.error == ApiError.UNAUTHORIZED || e.error == ApiError.FORBIDDEN) {
        // A caller without access gets no connection to keep, or to fill with unread responses.
        exchange.getResponseHeaders().set("Connection", "close");
      }
      sendError(exchange, e.error);
    } catch (IOException e) {
      // The client went away, so nobody is left to answer.
      LOG.log(System.Logger.Level.DEBUG, "connection lost: " + e.getClass().getName());
    } catch (RuntimeException | OutOfMemoryError | StackOverflowError e) {
      LOG.log(System.Logger.Level.WARNING, "request failed: " + e.getClass().getName());
      sendError(exchange, ApiError.INTERNAL);
    } finally {
      exchange.close();
    }
  }

  /** Stops DNS rebinding: a hostile page's requests carry the hostile name here. */
  private void checkHost(Headers headers) {
    List<String> hosts = headers.get("Host");
    if (hosts == null
        || hosts.size() != 1
        || !allowedHosts.contains(hosts.get(0).toLowerCase(Locale.ROOT))) {
      throw new ApiError.Failure(ApiError.FORBIDDEN);
    }
  }

  /** Browsers send Origin on cross-origin requests. The app's main process sends none. */
  private static void checkOrigin(Headers headers) {
    if (headers.containsKey("Origin")) {
      throw new ApiError.Failure(ApiError.FORBIDDEN);
    }
  }

  private void checkToken(HttpExchange exchange) {
    List<String> values = exchange.getRequestHeaders().get("Authorization");
    if (values != null && values.size() == 1 && values.get(0).startsWith(BEARER)) {
      byte[] presented =
          values.get(0).substring(BEARER.length()).getBytes(StandardCharsets.US_ASCII);
      if (MessageDigest.isEqual(presented, token)) {
        return;
      }
    }
    exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
    throw new ApiError.Failure(ApiError.UNAUTHORIZED);
  }

  private Route route(HttpExchange exchange) {
    Route route = routes.get(exchange.getRequestURI().getPath());
    if (route == null) {
      throw new ApiError.Failure(ApiError.NOT_FOUND);
    }
    if (!route.method().equals(exchange.getRequestMethod())) {
      exchange.getResponseHeaders().set("Allow", route.method());
      throw new ApiError.Failure(ApiError.METHOD_NOT_ALLOWED);
    }
    return route;
  }

  private void health(HttpExchange exchange) throws IOException {
    sendJson(exchange, 200, new HealthResponse("ok", info.version(), checker.mode()));
  }

  private void status(HttpExchange exchange) throws IOException {
    sendJson(exchange, 200, statusBody());
  }

  private StatusResponse statusBody() {
    return new StatusResponse(
        checker.mode(),
        info.version(),
        info.policyId(),
        info.rules().size(),
        info.maxInputBytes(),
        info.allowlistSize().getAsInt(),
        counters.snapshot());
  }

  private void rules(HttpExchange exchange) throws IOException {
    sendJson(exchange, 200, new RulesResponse(info.rules()));
  }

  private void mode(HttpExchange exchange) throws IOException {
    ModeRequest request = parse(readBody(exchange, SMALL_BODY_BYTES), ModeRequest.class);
    if (request.mode() == null) {
      throw new ApiError.Failure(ApiError.BAD_REQUEST);
    }
    checker.setMode(request.mode());
    sendJson(exchange, 200, statusBody());
  }

  private void check(HttpExchange exchange) throws IOException {
    CheckRequest request = readTextRequest(exchange);
    Decision decision = checker.check(request.text(), request.source());
    sendJson(
        exchange, 200, CheckResponse.of(decision, info.actionFor(), checker.wasSkipped(decision)));
  }

  private void redact(HttpExchange exchange) throws IOException {
    CheckRequest request = readTextRequest(exchange);
    sendJson(
        exchange,
        200,
        CheckResponse.of(checker.redact(request.text(), request.source()), info.actionFor()));
  }

  private CheckRequest readTextRequest(HttpExchange exchange) throws IOException {
    // Text that fits the policy's limit must fit the body limit however the client escaped it. The
    // engine then checks the decoded text against the limit itself.
    int limit = info.maxInputBytes() * MAX_ESCAPE_FACTOR + CHECK_ENVELOPE_BYTES;
    CheckRequest request = parse(readBody(exchange, limit), CheckRequest.class);
    if (request.text() == null || request.source() == null) {
      throw new ApiError.Failure(ApiError.BAD_REQUEST);
    }
    return request;
  }

  /** A fingerprint is metadata, so unlike text it may be checked for shape before anything else. */
  private void allowlist(HttpExchange exchange) throws IOException {
    AllowlistRequest request = parse(readBody(exchange, SMALL_BODY_BYTES), AllowlistRequest.class);
    if (!AllowlistFile.isFingerprint(request.fingerprint())) {
      throw new ApiError.Failure(ApiError.BAD_REQUEST);
    }
    boolean added;
    try {
      added = allowing.allow(request.fingerprint());
    } catch (IOException e) {
      // The file could not be written, so nothing was allowed. The app keeps offering the button.
      LOG.log(System.Logger.Level.WARNING, "cannot save the allowlist: " + e.getClass().getName());
      throw new ApiError.Failure(ApiError.INTERNAL);
    }
    if (added) {
      counters.allowlistAdds.increment();
    }
    sendJson(exchange, 200, new AllowlistResponse(added, info.allowlistSize().getAsInt()));
  }

  private void shutdown(HttpExchange exchange) throws IOException {
    sendJson(exchange, 202, new ShutdownResponse("stopping"));
    exchange.close();
    shutdown.run();
  }

  /** The limit holds while reading, because Content-Length can be absent or wrong. */
  private byte[] readBody(HttpExchange exchange, int limit) throws IOException {
    String declared = exchange.getRequestHeaders().getFirst("Content-Length");
    if (declared != null && Long.parseLong(declared) > limit) {
      tooLarge();
    }
    try (InputStream in = exchange.getRequestBody()) {
      byte[] body = in.readNBytes(limit + 1);
      if (body.length > limit) {
        tooLarge();
      }
      return body;
    }
  }

  private void tooLarge() {
    counters.tooLarge.increment();
    throw new ApiError.Failure(ApiError.PAYLOAD_TOO_LARGE);
  }

  /** Jackson's messages can quote what it read, so none of them leave this method. */
  private <T> T parse(byte[] body, Class<T> type) {
    try {
      T value = Json.MAPPER.readValue(body, type);
      if (value == null) {
        throw new ApiError.Failure(ApiError.BAD_REQUEST);
      }
      return value;
    } catch (JacksonException e) {
      if (e instanceof StreamConstraintsException
          || e.getCause() instanceof StreamConstraintsException) {
        tooLarge();
      }
      throw new ApiError.Failure(ApiError.BAD_REQUEST);
    } catch (IOException e) {
      throw new ApiError.Failure(ApiError.BAD_REQUEST);
    }
  }

  private static void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
    byte[] bytes = Json.bytes(body);
    exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
    if (exchange.getRequestMethod().equals("HEAD")) {
      exchange.sendResponseHeaders(status, -1);
      return;
    }
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }

  private static void sendError(HttpExchange exchange, ApiError error) {
    try {
      sendJson(exchange, error.status, ErrorResponse.of(error));
    } catch (IOException e) {
      // The response had already started or the client left.
      LOG.log(System.Logger.Level.DEBUG, "cannot send error: " + error.code);
    }
  }
}
