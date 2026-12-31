---
name: local-daemon-security
description: "Use when building or reviewing the core daemon's loopback HTTP API, bearer token, Host/Origin checks, daemon.json, SSE events, audit log, shutdown, or the v2 local proxy."
---

# Local daemon security

The core daemon (`core/core-daemon`) is an HTTP API on `127.0.0.1` that the Electron app calls with a bearer token. The contract lives in `docs/IMPLEMENTATION_PLAN.md` §7 and Phase 3. Read it and the hard rules in `CLAUDE.md` first. This skill covers how to build that contract safely. Java conventions come from `java-best-practices`; what may appear in logs, events, and errors comes from `leak-safety`.

Read [sse.md](sse.md) when working on `/v1/events`, the event bus, or SSE tests.

## Who can reach the daemon

- Any process running as the user (or as another local user) can connect to a loopback port. The token is the only thing that separates the Tinted app from them.
- A web page in any browser can send requests to `127.0.0.1`, and through DNS rebinding can make a hostile domain resolve to it. Host and Origin checks stop this.
- Root and malware running as the user are out of scope (`docs/threat-model.md`). Do not add complexity aimed at them.

## Request pipeline

Run the checks in this order, cheapest rejection first, and stop at the first failure. Nothing reads the body before step 4.

1. **Host.** Accept only `127.0.0.1:<port>` and `localhost:<port>`, plus `[::1]:<port>` if the server bound to the IPv6 loopback. Build the allowed set from the actual bound address. Otherwise `403`.
2. **Origin.** Any `Origin` header, including `Origin: null`, gets `403`. Browsers send `Origin` on cross-origin requests. The Electron main-process client must send none: Node's `http` module sends none; verify for `fetch` or Electron's `net` module if the app uses them, with a test against the real daemon.
3. **Auth.** Exactly one `Authorization` header, of the form `Bearer <token>`, compared in constant time. Otherwise `401`. This applies to every endpoint, `/v1/health` and `/v1/shutdown` included.
4. **Method and path.** Unknown path `404`, wrong method `405`. Do not echo the path.
5. **Body size.** Enforced while reading (below). Over the limit `413`.
6. **Parse.** Strict Jackson mapping into a request record. Malformed `400` with a fixed code.
7. **Mode.** When mode is `OFF`, `/v1/check` returns `ALLOW` with empty findings and never calls the engine.
8. **Evaluate** under the timeout.

## Server setup

```java
HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
server.createContext("/v1/", this::handle);
server.start();
int port = server.getAddress().getPort();
```

Port `0` lets the OS pick a free port; the real port goes into `daemon.json`. Never bind `0.0.0.0` or a fixed port.

## Token

```java
byte[] raw = new byte[32];
new SecureRandom().nextBytes(raw);
String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
byte[] expected = token.getBytes(StandardCharsets.US_ASCII);

boolean authorized(Headers headers) {
  List<String> values = headers.get("Authorization");
  if (values == null || values.size() != 1 || !values.get(0).startsWith("Bearer ")) return false;
  byte[] presented = values.get(0).substring("Bearer ".length()).getBytes(StandardCharsets.US_ASCII);
  return MessageDigest.isEqual(presented, expected);
}
```

- Generate a fresh token on every daemon start. Keep it in memory and in `daemon.json` only.
- Accept the token only in the `Authorization` header. A token in a query string ends up in logs and history.
- Never log the token, the header, or `daemon.json` contents.

## Body limits

`Content-Length` can be absent (chunked) or wrong, so the limit holds while reading:

```java
byte[] readBounded(HttpExchange ex, int limit) throws IOException {
  String declared = ex.getRequestHeaders().getFirst("Content-Length");
  if (declared != null && parseLongOrMinusOne(declared) > limit) throw new PayloadTooLarge();
  try (InputStream in = ex.getRequestBody()) {
    byte[] body = in.readNBytes(limit + 1);
    if (body.length > limit) throw new PayloadTooLarge();
    return body;
  }
}
```

JSON escaping inflates text (a control character becomes six bytes), so the body cap and the `maxInputBytes` limit on the decoded text are two different numbers. Pick the rule (for example, body cap of `maxInputBytes` plus a fixed envelope allowance, then a UTF-8 length check on `text`), document it in `docs/policy-reference.md`, and test both. A `413` tells the client to treat the input as `BLOCK`: do not paste it. Document that semantics with the API.

## Timeout

```java
Future<Decision> future = evalExecutor.submit(() -> engine.evaluate(input));
try {
  decision = future.get(200, TimeUnit.MILLISECONDS);
} catch (TimeoutException e) {
  future.cancel(true);
  counters.timeouts().increment();
  sendError(ex, 503, "timeout");
  return;
}
```

Cancellation only works if the engine checks for interruption between rules. RE2/J matching itself does not stop mid-match. The client shows the error state on `503`.

## Responses and errors

- Errors are `{"error":{"code":"payload_too_large"}}` with fixed codes (`unauthorized`, `forbidden`, `not_found`, `method_not_allowed`, `payload_too_large`, `bad_request`, `timeout`, `internal`). Never put input text, parser messages, or exception messages in a response.
- Headers: `Content-Type: application/json; charset=utf-8`, `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`. Never send `Access-Control-Allow-*`.
- `/v1/check` returns `redactedText` only when the action is `REDACT`.
- Build audit events and SSE events by mapping fields explicitly from the `Decision`. Never serialize a `Decision` into the audit log or the event stream; it can carry `redactedText`.

## daemon.json and process lifecycle

- **Single instance.** Hold an exclusive lock for the daemon's lifetime: `FileChannel.open(dir.resolve("daemon.lock"), CREATE, WRITE).tryLock()`. If it returns `null`, another daemon runs; exit with a distinct code and a short message. The OS releases the lock if the process dies, so the lock survives pid reuse better than a pid check.
- **Stale file.** Once the lock is held, any existing `daemon.json` is stale. Overwrite it.
- **Atomic private write.** Create a temp file in the same directory with `rw-------` at creation, write, then `Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE)`. On macOS and Linux this is `rename(2)` and replaces the target; verify on any other OS. Keep the directory at `rwx------`.
- **Contents.** `{ "port", "token", "pid", "version" }` and nothing else.
- **Shutdown.** `POST /v1/shutdown` (authorized) responds `202`, then on another thread: stop accepting requests, close SSE streams, flush and close the audit log, delete `daemon.json`, release the lock, `server.stop(1)`. A shutdown hook runs the same idempotent routine on `SIGTERM`. `SIGKILL` skips it, which is why stale-file handling exists.

## Audit log

- Append one JSON line per `AuditEvent` to `~/Library/Logs/Tinted/audit.jsonl` (injected path in tests), created `rw-------`.
- One writer, guarded by a `ReentrantLock`, so lines never interleave.
- Before an append that would pass 5 MB: close, shift `audit.2.jsonl` to `audit.3.jsonl` (dropping the old `.3`), `audit.1.jsonl` to `.2`, `audit.jsonl` to `.1`, then open a fresh file.
- Fields: id, timestamp, source, action, findings (ruleId, category, severity, fingerprint), durationMicros. Nothing else.

## Keep it small

The daemon needs no TLS on loopback, no CORS, no cookies, no WebSockets, no outbound network calls, and no framework. Each of these adds attack surface without closing a threat in scope.

## Phase 3 acceptance checks

Integration tests over the real loopback socket (see `java-best-practices/testing.md`):

- [ ] Missing token, wrong token, `Basic` scheme, and duplicate `Authorization` headers all get `401`.
- [ ] Any `Origin` gets `403`. A non-loopback `Host` gets `403` (raw socket, since `java.net.http` restricts `Host`).
- [ ] Oversized body gets `413`, both with `Content-Length` and chunked.
- [ ] Mode `OFF` returns `ALLOW` with no findings and the engine call counter does not move.
- [ ] An SSE subscriber receives the event within 100 ms of the `/v1/check` response.
- [ ] `daemon.json` is `rw-------` while running and gone after shutdown.
- [ ] A grep over everything the suite captured (logs, stderr, `audit.jsonl`, SSE bytes, error bodies) finds none of the fixture secret values.

## v2 proxy

The v2 proxy for Claude Code (`ANTHROPIC_BASE_URL`) reuses this pipeline shape but adds the one sanctioned outbound connection, to the Anthropic API. Keep that connection outside `core-engine` (the engine stays network-free) and settle where it lives in the plan before writing it. Forward `authorization`, `anthropic-version`, and `anthropic-beta`, stream SSE responses without buffering whole bodies, and log headers only from an allowlist that excludes `authorization` and `x-api-key`. The OAuth token never reaches a log, an event, or an error.
