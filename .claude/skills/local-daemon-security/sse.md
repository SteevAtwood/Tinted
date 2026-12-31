# Server-sent events on /v1/events

`GET /v1/events` streams `AuditEvent` metadata to the Electron app. It goes through the same Host, Origin, and token checks as every other endpoint. The Electron main process consumes it; the renderer only gets what main forwards over IPC.

## Wire format

```java
Headers h = ex.getResponseHeaders();
h.set("Content-Type", "text/event-stream; charset=utf-8");
h.set("Cache-Control", "no-store");
ex.sendResponseHeaders(200, 0);          // 0 = chunked, stream stays open
OutputStream out = ex.getResponseBody();
```

Each event:

```text
id: 42
event: audit
data: {"id":"...","timestamp":"...","source":"CLIPBOARD","action":"REDACT","findings":[{"ruleId":"aws-access-key-id","category":"cloud-credential","severity":"CRITICAL","fingerprint":"7f3a9c"}],"durationMicros":812}

```

- One `data:` line holding compact JSON, then a blank line.
- `flush()` after every event. The chunked stream buffers otherwise and the 100 ms target fails.
- Send a comment line `: ping` followed by a blank line every 15 seconds so dead connections surface as write errors.
- Map events from `Decision` field by field. The event type has no field that could hold text.

## Fan-out without blocking the engine

The request thread that produced a decision must never wait on a slow subscriber.

- The event bus keeps a set of subscribers. Each subscriber owns a bounded `ArrayBlockingQueue<AuditEvent>` (for example 256) and one virtual thread that takes from the queue and writes to the socket.
- Publishing calls `queue.offer(event)`. If it returns `false`, the subscriber is too slow: close its stream and remove it. The client reconnects and the panel resyncs from `/v1/status`.
- A write that throws `IOException` means the client went away. Remove the subscriber and end its thread.
- On shutdown, close every subscriber's stream before stopping the server.
- Cap the number of concurrent subscribers (a handful is plenty for one app) and reject extras with `503`.

## Reconnects

The Electron client reconnects with backoff after a dropped stream. Event ids are for ordering and dedupe on the client; the daemon does not need to replay missed events. After reconnecting, the client reads `/v1/status` for counters instead of relying on the stream.

## Testing

- Subscribe with `HttpResponse.BodyHandlers.ofInputStream()` on a background thread, parse lines, and push complete events into a `BlockingQueue`.
- Record `System.nanoTime()` when the `/v1/check` response arrives, then `poll` the queue with a deadline. Assert the event arrived within 100 ms. Warm the daemon with one request first so class loading does not count.
- Test a stalled subscriber: open a stream, never read it, fire many checks, and assert `/v1/check` latency stays within its timeout and the stalled subscriber gets dropped.
- Include the raw SSE bytes in the suite-wide grep for fixture secret values.
