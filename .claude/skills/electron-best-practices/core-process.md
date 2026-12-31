# Core process and client

Read when changing `CoreProcess` (spawn, readiness, health, restart, shutdown) or `CoreClient` (HTTP calls, SSE). Contract: `docs/IMPLEMENTATION_PLAN.md` §7 (daemon API) and §8 "Core process lifecycle". Daemon-side rules live in the `local-daemon-security` skill.

## Spawn

```ts
import { spawn } from 'node:child_process';

const javaBin = app.isPackaged
  ? path.join(process.resourcesPath, 'jre', 'bin', 'java')
  : devJava(); // JAVA_HOME/bin/java; check major version >= 21 first
const jar = app.isPackaged
  ? path.join(process.resourcesPath, 'core', 'core-daemon.jar')
  : path.resolve(app.getAppPath(), '../core/core-daemon/target/core-daemon.jar');

const child = spawn(javaBin, ['-jar', jar], {
  shell: false,
  stdio: ['pipe', 'pipe', 'pipe'],
  env: minimalEnv(), // PATH, HOME, LANG, TMPDIR only
});
```

- Arguments as an array with `shell: false`. Nothing user-controlled goes into arguments.
- Pass a minimal environment. `JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS`, and `_JAVA_OPTIONS` are read by the JVM and can load agents; strip them.
- Drain stdout and stderr (a full pipe blocks the child). Treat the output as untrusted: never forward it to the renderer, cap what you keep, and log only line counts or known metadata fields.
- If Electron main crashes, the daemon is orphaned. One fix is a daemon that exits when its stdin reaches EOF, with stdin kept as a pipe. That needs core-side support; raise it rather than adding it silently.
- Dev mode: if Java 21 is missing, enter `ERROR` with a clear reason instead of throwing.

## Readiness

1. Poll for `daemon.json` (every ~100 ms, total budget 5 s with the health check). A crashed previous run can leave a stale file: accept it only when `pid === child.pid`.
2. Check the file mode before reading it: `(stat.mode & 0o077) === 0` and owner is the current user. Refuse otherwise.
3. Parse as `unknown` and validate: integer port 1 to 65535, non-empty token, pid number, version string.
4. `GET /v1/health` with the token. Success sets `ON` or `OFF` from the reported mode; anything else within 5 s total is `ERROR`.

## Health, restart, errors

- Health every 2 s with a short timeout (~1 s). A failure or the child's `exit` event moves the state machine to `ERROR` immediately; Phase 4 requires red within 3 s.
- Restart backoff: 1 s, 2 s, 5 s, then every 30 s. The Retry button restarts now and resets the backoff.
- `401` means the token no longer matches: re-read `daemon.json` once, then `ERROR`.
- Map failures to the pill reasons in DESIGN.md §10: `core offline` (no process or connection refused) and `core not responding` (timeouts, `503`).
- `CoreProcess` emits events; the state machine decides what the UI shows.

## Shutdown

```ts
let quitting = false;
app.on('before-quit', (event) => {
  if (quitting) return;
  event.preventDefault();
  quitting = true;
  void core.shutdown().finally(() => app.quit());
});
```

`core.shutdown()` sends `POST /v1/shutdown`, waits up to 2 s for `exit`, then `child.kill('SIGTERM')` and, if still alive, `SIGKILL`. `SIGKILL` skips the daemon's shutdown hook, which is why readiness checks the pid in `daemon.json`. After quit, no Java process from this run may remain.

## HTTP client

- Use Node's global `fetch` or `node:http` against `http://127.0.0.1:<port>`. Write `127.0.0.1`, not `localhost`, which can resolve to `::1` while the daemon listens on IPv4.
- Send `Authorization: Bearer <token>`. The daemon rejects any `Origin` header; an integration test against the real daemon proves the client sends none.
- Every call has a timeout: `signal: AbortSignal.timeout(ms)`. `/v1/check` has a 200 ms server budget; give the client a little more and treat a timeout or `503` as the error state the plan describes.
- Read bodies as `unknown` (`const body: unknown = await res.json()`) and validate at the boundary with hand-written guards (see `typescript-best-practices`). `redactedText` is present only when `action === 'REDACT'`.
- Errors and logs name the endpoint, status, and duration. Never the request body, the response body, or the token.

## Events stream

Electron's Node may not provide a global `EventSource`; verify against the pinned version. A small parser over the fetch stream is enough:

```ts
const res = await fetch(`${base}/v1/events`, { headers: auth, signal });
if (!res.ok || !res.body) throw new CoreError('events', res.status);
const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
let buffer = '';
for (;;) {
  const { value, done } = await reader.read();
  if (done) break;
  buffer = (buffer + value).replace(/\r\n/g, '\n');
  if (buffer.length > 64 * 1024) throw new CoreError('events', 'frame too large');
  for (let sep = buffer.indexOf('\n\n'); sep !== -1; sep = buffer.indexOf('\n\n')) {
    const data = buffer.slice(0, sep).split('\n')
      .filter((line) => line.startsWith('data:'))
      .map((line) => line.slice(5).trimStart())
      .join('\n');
    buffer = buffer.slice(sep + 2);
    if (data) onEvent(parseAuditEvent(JSON.parse(data) as unknown));
  }
}
```

Reconnect with backoff when the stream ends while health is fine. Events during the gap are lost; the feed is best effort, the counters come from `/v1/status`.
