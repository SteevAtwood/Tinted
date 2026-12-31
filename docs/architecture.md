# Architecture

How the pieces fit, and why they are cut where they are. `docs/IMPLEMENTATION_PLAN.md` is the plan this was built from; this page describes what is built.

## The shape

```
┌──────────────────────────── Electron app (TypeScript) ──────────────────────────────┐
│  main process                                                                       │
│   ├─ CoreProcess        spawns the daemon, waits for daemon.json, health every 2 s  │
│   │                     restarts with backoff: 1 s, 2 s, 5 s, then every 30 s       │
│   ├─ CoreClient         HTTP + SSE over 127.0.0.1, bearer token, every call timed   │
│   ├─ ClipboardSensor    reads the clipboard every 500 ms, Clean / Keep / Undo /     │
│   │                     Allow this, auto-clean                                      │
│   ├─ AppController      one state machine: mode, core, findings, rows, toasts       │
│   ├─ PillWindow         the pill and the panel, one transparent click-through window│
│   ├─ EdgeWindows        one click-through window per display, hidden while dark     │
│   └─ TrayController     the menu-bar shield and its menu                            │
│  preload                contextBridge: one function per intent, two subscriptions   │
│  renderer               draws snapshots, sends intents, never sees text             │
└─────────────────────────────────────┬───────────────────────────────────────────────┘
                                      │ HTTP on 127.0.0.1:<random port>
                                      │ Authorization: Bearer <token from daemon.json>
┌─────────────────────────────────────▼───────────────────────────────────────────────┐
│  Java 21 daemon (core-daemon)                                                       │
│   ApiHandler       Host, Origin, token, route, body, in that order                  │
│   Checker          runs each scan under its deadline on a bounded pool, owns mode   │
│   EventBus         fans audit events out to SSE subscribers, bounded queues         │
│   AuditLog         one JSON line per event, rotated at 5 MB                         │
│   AllowlistFile    fingerprints the user allowed, kept across restarts              │
│   DaemonFile       daemon.json: port, token, pid, version                           │
├─────────────────────────────────────────────────────────────────────────────────────┤
│  engine (core-engine, a library with no I/O during a scan)                          │
│   DetectionPipeline → RuleDetector (RE2/J, keyword prefilter, entropy) → findings   │
│   Policy + RuntimeAllowlist → an action per finding → overlap merge → Redactor      │
└─────────────────────────────────────────────────────────────────────────────────────┘
```

Two other front doors share the engine: `core-cli` (`scan`, `scan --redact`, `policy validate`, `rules import`, `eval`) and `core-bench` (JMH and a loopback latency harness).

## One text, one trip

What happens when the user copies a key, in order.

1. **The sensor reads the clipboard.** Every 500 ms, while the mode is on and the core is up. It hashes the text with a per-run HMAC key and compares with the last hash. Unchanged text goes no further. Empty text and text over `maxInputBytes` are skipped.
2. **`POST /v1/check`.** The text goes over loopback with the token. The daemon checks Host, Origin, and the token before reading a byte of the body.
3. **The engine scans.** Rules whose keywords do not occur in the lowercased text are skipped; that prefilter is most of the speed. The rest run as RE2/J regexes, linear in the input. Each match becomes a finding: rule id, span of the secret group, fingerprint.
4. **Allowlists and policy.** A finding is dropped if the policy's allowlist or the runtime allowlist names it. Each remaining finding takes the first matching policy rule's action. Overlapping findings merge into one, and the strongest names it.
5. **The decision comes back** with the findings' metadata, each finding's action, and `redactedText` only when the decision is `REDACT`.
6. **The sensor keeps the hash and the findings' metadata.** The text stays in the clipboard. The state machine adds a row, the pill pulses, a toast offers Clean.
7. **Clean.** The sensor re-reads the clipboard, and stops if it changed. It calls `POST /v1/redact`, which replaces everything above `ALLOW`, including what the policy only warns about, because Clean is the user's choice. It clears the clipboard, writes the redacted text, and holds the original for 30 s for Undo.
8. **The audit event.** The daemon writes one line and sends it on the event stream. The app uses the stream for rows from other sources; clipboard rows come from the check response, so a gap in the stream loses nothing.

## Boundaries, and what crosses them

| Boundary | What crosses | What never does |
| --- | --- | --- |
| Renderer ↔ main (IPC) | Snapshots of metadata: rule names, counts, actions, placeholders, row ids. Intents: toggle, clean, keep, undo, allow(rowId), retry | Clipboard text, redacted text, fingerprints, the token, the port |
| App ↔ daemon (HTTP) | The text to check, the token, metadata back, redacted text for `REDACT` | Nothing else. The daemon makes no outbound connections |
| Daemon ↔ disk | `daemon.json`, `allowlist.json`, `audit.jsonl`, the salt, all `0600` | Text. The audit log holds no offsets either |
| Engine ↔ the world | Rules and the policy, read once at start | A socket, a file, during a scan |

The engine knows the text and a `Source` enum. It does not know where the text came from beyond that, and it never chooses what to do: detectors report, policies decide.

## Why it is cut this way

- **A daemon, not a library in the app.** The scan runs in Java with RE2/J for linear-time matching, and v2 adds a second sensor, a local proxy for Claude Code, that plugs into the same daemon. One engine, several front doors.
- **The renderer is untrusted.** Electron's renderer runs web content with `contextIsolation`, `sandbox`, and a CSP that allows no network. If it were compromised it could ask main to clean or allow a row it names, and nothing more. It cannot read the clipboard, reach the daemon, or see a secret.
- **State in one place.** The app's mode, the core's health, the findings, and what the user did with them live in one reducer, and the windows and tray draw from its snapshots. Every rule in `docs/DESIGN.md` §7 with logic in it has a test against that reducer, with no Electron in the test.
- **Platform threads in the daemon.** The plan said virtual threads. On Java 21 a virtual thread that blocks inside `synchronized` pins its carrier, and the JDK server reads requests that way: 18 half-sent connections with no token froze the server on 16 logical cores. Measured, so the plan changed.
- **Clipboard rows from the check response, not the event stream.** The sensor already has the result. Waiting for the same finding to come back over SSE added a race and a way to lose a row.
- **No native vibrancy.** macOS vibrancy fills the whole window rectangle and cannot match the pill's 18 px radius, so a square of blur would show around it. The glass is more opaque instead, which also keeps text at 4.5:1 over any wallpaper.

## Files on disk

```
~/Library/Application Support/Tinted/
├── salt            32 random bytes, 0600, created on first run, never logged
├── daemon.json     port, token, pid, version; 0600; gone after a clean stop
├── daemon.lock     held for the daemon's life, so a second one exits with code 3
├── allowlist.json  fingerprints the user allowed through Allow this; 0600
├── settings.json   mode, hotkeys, edge glow, auto-clean, pill positions; 0600
└── electron/       Electron's own userData, kept out of the private files' folder
~/Library/Logs/Tinted/
└── audit.jsonl     one JSON line per finding event; rotated at 5 MB, 3 archives kept
```

On Linux the data directory is `$XDG_DATA_HOME/tinted` and the log directory `$XDG_STATE_HOME/tinted`, with the usual fallbacks. On Windows, `%APPDATA%\Tinted` and a `Logs` folder inside it. Only macOS has been run.
