# Tinted — Implementation Plan

> This document is the source of truth for building Tinted v1.
> Work **one phase at a time**, in order. At the end of each phase, run the
> phase's acceptance checks, summarize what was done, and **stop for review** before
> starting the next phase. Do not implement anything marked "out of scope".

---

## 1. What we are building

Tinted is a **local-first "screen protector" for AI tools**. It sits between the
**user** and **any AI application** (Claude Code in a terminal, Claude desktop, ChatGPT in a
browser, Cursor, …) and stops the user from accidentally sending secrets (API keys,
tokens, passwords, private keys) to the model.

- v1 does **not** touch the network, the model, or any API. It never sends anything anywhere.
- v1 watches what the user **copies to the clipboard**. When the copied text contains
  secrets, a small always-on-top pill (Cluely-style) lights up and offers to replace the
  clipboard with a **redacted** version (secrets → placeholders).
- A global hotkey toggles protection: **blue = ON**, **grey = OFF**, **red = core unavailable**.
- v2 (later, not now) adds a local proxy for Claude Code as a second "sensor" plugged into
  the same core and UI.

### Personas / scope
- Single user, personal machine, macOS first (architecture must stay cross-platform).
- Open source, portfolio-quality: tests, benchmarks, threat model, honest limitations.
- No servers, no accounts, no telemetry, no database, no LLM classifier.

### Non-goals for v1 (out of scope)
- Network proxy, Claude Code hooks, browser extension, Accessibility-API input reading.
- Team/enterprise features (central policy, admin lock, per-user tokens).
- Image/OCR scanning of the clipboard.
- Auto-update, code signing, notarization (document only).

---

## 2. Architecture

```
┌──────────────────────────── Electron app (TypeScript) ─────────────────────────────┐
│  main process                                                                      │
│   ├─ TrayController          (menu bar icon: blue / grey / red)                    │
│   ├─ PillWindow              (transparent always-on-top overlay, Cluely-style)     │
│   ├─ HotkeyController        (globalShortcut → toggle mode)                        │
│   ├─ ClipboardSensor         (poll → hash compare → POST /v1/check)                │
│   ├─ CoreProcess             (spawn bundled JRE + core.jar, health check, restart) │
│   └─ CoreClient              (HTTP + SSE client, bearer token)                     │
│  renderer (pill UI)  ← IPC via preload (contextIsolation, no nodeIntegration)      │
└───────────────────────────────────────┬────────────────────────────────────────────┘
                                        │ HTTP on 127.0.0.1:<random port>
                                        │ Authorization: Bearer <local token>
┌───────────────────────────────────────▼────────────────────────────────────────────┐
│  Java core daemon (Java 21)                                                        │
│   api/        HTTP server (JDK HttpServer + platform threads), auth, limits, SSE   │
│   engine/     GuardEngine: detect → evaluate policy → redact → Decision            │
│   detection/  Detector SPI, rule-based detectors (RE2/J), entropy, keyword prefilter│
│   policy/     JSON policy model, validation, precedence, allowlists                │
│   redaction/  deterministic placeholders (HMAC-SHA256 with local salt)             │
│   audit/      metadata-only event log + in-memory event bus                        │
│   state/      Mode (ON / OFF), runtime state                                       │
└────────────────────────────────────────────────────────────────────────────────────┘
```

### Core design rules
1. **The core knows nothing about the source.** Input is `(text, source)`; `source` is an
   enum (`CLIPBOARD`, later `PROXY`, `CLI`). Adapters live outside the engine.
2. **Detectors report, policies decide.** A detector never chooses an action.
3. **Never store, log, print, or emit raw input or secret values** — not in logs, exceptions,
   audit, SSE events, test output, or UI. Only rule id, category, severity, offsets,
   length, fingerprint (HMAC), source, action, duration.
4. **No network I/O in the core.** The daemon binds to `127.0.0.1` only.
5. **Deterministic output.** Same input + same policy + same salt → same decision and same
   redacted text. Required for v2 (prompt caching) and for tests.
6. **Bounded work.** Max input size, linear-time regex (RE2/J), per-request timeout.

---

## 3. Tech stack

| Area | Choice | Notes |
|---|---|---|
| Core language | Java 21 (LTS) | records, sealed types |
| Build | Maven 3.9+, multi-module | `core-engine`, `core-daemon`, `core-cli`, `core-bench` |
| Regex | RE2/J (`com.google.re2j`) | linear time → no ReDoS; gitleaks rules are RE2-style |
| JSON | Jackson | policies, API payloads |
| TOML | `jackson-dataformat-toml` | importing gitleaks rules (build-time conversion is fine too) |
| HTTP server | JDK `com.sun.net.httpserver.HttpServer` | no framework; platform-thread executor, because the server blocks inside `synchronized` and pins virtual threads on Java 21 (§7) |
| Tests | JUnit 5, AssertJ | parameterized tests over fixtures |
| Benchmarks | JMH | separate module |
| Desktop app | Electron (current stable), TypeScript, Vite | `electron-builder` for dmg |
| App tests | Vitest (unit), Playwright for Electron (smoke) | |
| JRE bundling | `jlink` minimal runtime | shipped in Electron `extraResources` |
| CI | GitHub Actions | macOS + Linux runners for core |

Pin exact dependency versions in `pom.xml` / `package.json`. Do not use `latest` ranges.

---

## 4. Repository layout

```
tinted/
├── README.md
├── LICENSE                       # Apache-2.0 (or MIT — decide in Phase 0)
├── THIRD_PARTY_NOTICES.md        # gitleaks rules attribution (MIT)
├── docs/
│   ├── IMPLEMENTATION_PLAN.md    # this file
│   ├── architecture.md
│   ├── threat-model.md
│   ├── policy-reference.md       # policy format and how findings become a decision
│   └── benchmarks.md
├── core/
│   ├── pom.xml                   # parent
│   ├── core-engine/              # pure library, no I/O except reading policy/rules
│   │   └── src/main/java/dev/tinted/engine/
│   │       ├── GuardEngine.java
│   │       ├── model/            # GuardInput, Decision, Finding, Action, Severity, Source
│   │       ├── detection/        # Detector, RuleDetector, EntropyDetector, RuleSet, loader
│   │       ├── policy/           # Policy, PolicyRule, Allowlist, PolicyLoader, validator
│   │       ├── redaction/        # Redactor, PlaceholderFormat, Fingerprinter
│   │       └── audit/            # AuditEvent, AuditSink
│   ├── core-daemon/              # HTTP API, state, event bus, process lifecycle
│   ├── core-cli/                 # `tinted scan`, `policy validate`, `rules list`
│   └── core-bench/               # JMH
├── rules/
│   ├── gitleaks.toml             # vendored upstream file (pinned commit) — see Phase 1
│   ├── tinted-curated.json       # hand-written rules
│   ├── tinted-rule-meta.json     # pinned commit, excludes, category, severity, wholeMatch overrides
│   ├── tinted-rules.json         # generated rule set the engine loads, never edited by hand
│   └── import-report.txt         # generated: counts and every skipped rule with its reason
├── policies/
│   └── default.json
├── fixtures/
│   ├── manifest.json             # labels: expected findings per file
│   ├── true-positives/
│   ├── false-positives/          # benign code that looks secret-ish
│   └── adversarial/              # split, encoded, obfuscated secrets
├── app/                          # Electron
│   ├── package.json
│   ├── electron-builder.yml
│   ├── src/main/                 # main process (TS)
│   ├── src/preload/
│   └── src/renderer/             # pill UI
├── site/                         # website, published with GitHub Pages (Phase 8)
│   ├── public/                   # the page: index.html, styles.css, icons, fonts/
│   └── site.test.mjs             # the page's numbers and wording against their sources
└── .github/workflows/
    ├── core.yml
    ├── app.yml
    └── site.yml
```

All test secrets in fixtures must be **fake but format-valid**, built around the visible marker
`TINTEDFAKE` in the rule's alphabet (e.g. `AKIATINTEDFAKE234567`). AWS's documented example key
does not work here, because its rule allowlists it. Never commit a real credential. Add a CI step that
fails if a fixture matches a known real-key allowlist file (`fixtures/.known-real` stays empty).

---

## 5. Core contracts (Java)

Illustrative — keep names, refine details.

```java
package dev.tinted.engine.model;

public enum Source { CLIPBOARD, CLI, PROXY /* v2 */ }
public enum Severity { LOW, MEDIUM, HIGH, CRITICAL }
public enum Action { ALLOW, WARN, REDACT, BLOCK }   // precedence: BLOCK > REDACT > WARN > ALLOW

public record GuardInput(String text, Source source, String policyId) {}

public record Finding(
    String ruleId,          // e.g. "aws-access-key-id"
    String category,        // e.g. "cloud-credential"
    Severity severity,
    int start, int end,     // offsets in input (never the value itself)
    String fingerprint      // 16 hex chars of the HMAC of the value, for allowlisting & dedup
) {}

public record Decision(
    Action action,
    List<Finding> findings,
    Optional<String> redactedText,   // present only when action == REDACT
    String policyId,
    long durationNanos,
    int allowlisted                  // findings the policy allowlist dropped; only for /v1/status
) {}
```

```java
public interface Detector {
    String id();
    List<RawMatch> detect(CharSequence text);   // RawMatch: ruleId, start, end, secretGroupStart/End
}

public interface GuardEngine {
    Decision evaluate(GuardInput input);
}
```

`Finding.toString()` and every model `toString()` must **not** include text content.
Add a unit test that asserts this for every record.

### Placeholder format
```
[[TINT:<RULE_ID_UPPER>:<fp6>]]      e.g.  [[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]
```
- `fp6` = first 6 hex chars of `HMAC-SHA256(salt, secretValue)`, which are also the first 6 of
  `Finding.fingerprint`. 24 bits are enough to label a placeholder but too few to allowlist by.
- Salt: 32 random bytes generated on first run, stored at
  `~/Library/Application Support/Tinted/salt` (macOS; use platform dirs elsewhere),
  file mode `0600`. Never logged.
- Same secret → same placeholder across runs. Different secrets with an fp collision get a
  `-2`, `-3` suffix within one input.
- Only the **secret group** of a match is replaced (e.g. in `AWS_SECRET=abc…`, keep `AWS_SECRET=`).

---

## 6. Policy format (`policies/default.json`)

```json
{
  "id": "default",
  "version": 1,
  "defaultAction": "ALLOW",
  "maxInputBytes": 1048576,
  "rules": [
    { "match": { "severity": ["CRITICAL", "HIGH"] }, "action": "REDACT" },
    { "match": { "category": ["private-key"] },       "action": "REDACT" },
    { "match": { "severity": ["MEDIUM"] },            "action": "WARN" },
    { "match": { "ruleId": ["generic-api-key"] },     "action": "WARN" }
  ],
  "allowlist": {
    "fingerprints": [],
    "regexes": ["(?i)^(?:example|dummy|changeme|x{4,})$"],
    "ruleIds": []
  }
}
```

Semantics:
- Each finding gets the action of the **first matching** policy rule, else `defaultAction`.
- Allowlisted findings are dropped before evaluation (still counted in metrics, not in UI; the
  counter arrives with the daemon's `/v1/status` in Phase 3).
- Allowlist regexes run on the secret value. Anchor them: an unanchored `xxxx` would drop any
  private key that happens to contain those four letters.
- Decision action = highest-precedence action among findings.
- Invalid policy → daemon refuses to start with a clear error (no secrets in message).
- `tinted policy validate <file>` checks schema and reports precise errors.

---

## 7. Daemon API (`core-daemon`)

- Binds `127.0.0.1`, port `0` (OS chooses). On start writes
  `~/Library/Application Support/Tinted/daemon.json` (mode `0600`):
  `{ "port": 51234, "token": "<32 random bytes base64url>", "pid": 1234, "version": "0.1.0" }`.
- Every request requires `Authorization: Bearer <token>`; compare in constant time.
- Reject non-loopback `Host` headers and any `Origin` header (blocks browser DNS-rebinding).
- A second daemon in the same data directory exits with code `3`. An exclusive lock on
  `daemon.lock` decides this, so a killed daemon cannot lock out the next one, and the `daemon.json`
  it left gets replaced. A clean stop deletes `daemon.json`.
- `--exit-on-stdin-eof` stops the daemon when stdin closes. The app spawns it with a pipe it never
  writes to, so a crashed app leaves no daemon behind.
- Request body limit: `6 × maxInputBytes + 1 KiB` on `/v1/check`, because JSON can turn one byte into
  a six-byte escape. The decoded text must then fit `maxInputBytes`. Over either limit → `413`, which
  means the client treats the text as `BLOCK`: it was not scanned and must not be pasted. The server
  stops reading at the limit, so a client still sending can see a connection reset instead of the
  `413`. Clients check the size first and treat a reset during an oversized send the same way.
- The scan in `/v1/check` has a deadline of 200 ms plus 1 ms per 1024 chars of text, so about 1.2 s
  for 1 MiB. On timeout respond `503` (client treats as error state) and interrupt the scan. More
  concurrent scans than the bounded pool holds → `503` as well. The client's own request timeout has
  to be longer than this deadline. Measured on an 8-core Intel i9 with a cold JVM: 1 MiB of source
  takes 350 ms. 1 MiB of nothing but keys (41,000 of them) sits on the deadline and can still get
  `503` until the JVM warms up. Measured again warm under JMH on the same machine: the cost
  follows which keywords occur, not how many secrets, and that 350 ms text hit none. 1 MiB of code
  with one `AWS_ACCESS_KEY_ID=` line, which switches on three rules, took about 1.24 s there, on
  the deadline, and ordinary words such as `password` or `token` landed in the same range. On the
  Apple silicon Mac of `docs/benchmarks.md` the same text takes about 0.4 s at p99, and 1 MiB with
  a key on every tenth line about 0.6 s, so there the deadline holds with room to spare. Older
  Apple silicon has not been measured. **Open:** raise the slope to 2 ms per 1024 chars, or
  accept `503` on texts near the limit.
- Requests run on platform threads. Java 21 pins a virtual thread blocked inside `synchronized`, and
  the JDK server reads requests that way, so as many half-sent requests as there are cores would stop
  the server before any token check (measured: 18 connections on 16 logical cores). A silent or
  half-sent connection is closed after 5 s, a request refused with `401` or `403` loses its
  connection, and the server holds at most 128 connections. A local process can still keep filling
  those 128, which denies service but protects nothing less: the app shows the error state.
- Errors are `{ "error": { "code": "..." } }` with a fixed code: `bad_request`, `unauthorized`,
  `forbidden`, `not_found`, `method_not_allowed`, `payload_too_large`, `internal`, `timeout`, `busy`.

| Method | Path | Body / Response |
|---|---|---|
| `GET` | `/v1/health` | `{ "status": "ok", "version": "...", "mode": "ON" }` |
| `GET` | `/v1/status` | mode, version, policyId, ruleCount, maxInputBytes, allowlistSize, counters since start |
| `GET` | `/v1/rules` | `{ "rules": [{ "id": "...", "name": "..." }] }`, the short names the feed shows |
| `POST` | `/v1/mode` | `{ "mode": "ON" \| "OFF" }` → new status |
| `POST` | `/v1/check` | `{ "text": "...", "source": "CLIPBOARD" }` → `Decision` JSON (redactedText included only for REDACT) |
| `POST` | `/v1/allowlist` | `{ "fingerprint": "<16 hex>" }` → `{ "added": bool, "size": n }`. Kept in `allowlist.json`, honored from the next check on. The Allow this button uses it |
| `POST` | `/v1/redact` | `{ "text": "...", "source": "CLIPBOARD" }` → same shape as `/v1/check`, with everything above `ALLOW` replaced. The Clean button uses it. Works in any mode, and adds no event |
| `GET` | `/v1/events` | SSE stream of `AuditEvent` (metadata only); at most 8 subscribers, then `503` |
| `POST` | `/v1/shutdown` | `202`, then a graceful stop (used by Electron on quit) |

When mode is `OFF`, `/v1/check` returns `ALLOW` with empty findings and does **not** scan.

`/v1/check` responds with `action`, `findings` (`ruleId`, `category`, `severity`, `start`, `end`,
`fingerprint`, and the `action` the policy gives that one finding), `policyId`, `durationNanos`, `redactedText` for `REDACT` only, and `skipped: true` while paused, because nothing was scanned and that is not a clean result. The mode starts
`ON` on every daemon start and lives in memory, so the app restores the user's choice after spawning.

A check that finds nothing produces no event, so the audit log does not become a timeline of every
copy. The counters on `/v1/status` still count it. A quiet stream gets a `: ping` comment every 5 s,
which is also how the daemon notices a subscriber that left, within two pings. A subscriber that falls 256 events
behind is dropped and reconnects. It then reads `/v1/status`, because missed events are not replayed.

`AuditEvent`: `{ id, timestamp, source, action, findings: [{ruleId, category, severity, fingerprint, action}], durationMicros }`.
Also appended as JSON lines to `~/Library/Logs/Tinted/audit.jsonl` (rotate at 5 MB, keep 3). If the
log cannot be written, the check still answers and the `auditFailures` counter grows.

---

## 8. Electron app (`app/`)

> **Visual & interaction spec: `docs/DESIGN.md`** (tokens, glass pill, panel, edge glow,
> motion, copy). Visual reference: `design/mockup.html`. This section covers behaviour;
> DESIGN.md wins on anything visual.

### Windows
- **PillWindow**: a non-activating `type: 'panel'` window on macOS, `frame: false`,
  `transparent: true`, `resizable: false`, `focusable: false`
  (except when expanded), `alwaysOnTop` level `'screen-saver'`,
  `setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true })`,
  `setContentProtection(true)` (hidden from screen capture), top-center of the active display.
  Collapsed: ~180×36 px pill. Expanded on click: ~360×420 panel with the event feed. The window is
  resized tightly around each, with room for the glow.
- **EdgeWindows**: one click-through window per display, hidden whenever no glow rests on it.
- Security: `contextIsolation: true`, `nodeIntegration: false`, `sandbox: true`, strict CSP,
  no remote content, IPC channels whitelisted in preload.

### States
| State | Pill | Tray |
|---|---|---|
| ON | blue glow, shield icon, "Protected · N" | blue shield |
| OFF | grey, "Paused" | grey shield |
| ERROR (core down / unauthorized / timeout) | red, "Not protected" | red shield |
| FINDING | brief brighter pulse + toast row | unchanged |

Respect `prefers-reduced-motion`. Group repeated identical findings (same fingerprint within
60 s) into one feed row with a counter.

### Hotkey
- Default `CommandOrControl+Shift+E` (configurable in `settings.json`; kept for v1 after the manual check with VS Code in front). A new
  hotkey applies after a restart. If it cannot be registered, the tray menu says so.
- A second shortcut, `pillHotkey`, default `CommandOrControl+\`, hides and shows the pill. The
  tray icon and the edge glow stay, and so does protection. It follows the same rules: a change
  applies after a restart, and when it cannot be registered the tray menu shows no shortcut.
- Toggles ON ↔ OFF via `POST /v1/mode`. If the core is down, hotkey shows ERROR state, not OFF.
- Optional reminder: if OFF for > 20 min, pulse grey pill once (setting, default on).

### Clipboard sensor
- Poll `clipboard.readText()` every 500 ms while mode is ON. Compare a keyed HMAC-SHA256 of the text
  with the last seen hash; only changed text is sent to `/v1/check`. The key is random per run and
  never stored, so a hash in memory cannot be brute-forced back into a short password.
- Skip if text is empty, larger than `maxInputBytes` (from `/v1/status`), or equal to the text
  Tinted itself just wrote (track hash of own writes).
- On `REDACT`: show feed row `"AWS access key ×1 · clipboard"` with buttons
  **[Clean clipboard]** **[Keep]** **[Allow this]** (adds the fingerprint to the runtime allowlist
  through `POST /v1/allowlist`; two clicks, since it is for good). Setting `autoClean: true`, off by
  default, cleans without asking.
- On `WARN`: feed row with **[Clean clipboard]** and **[Keep]**. `autoClean` leaves these alone.
- Clean re-reads the clipboard and goes ahead only if it still holds the checked text, so newer
  content is never overwritten. It calls `/v1/redact`, which replaces everything above `ALLOW`, then
  clears the clipboard before writing, so no HTML copy of the secret stays behind.
- `N hidden` counts secrets actually cleaned. A secret still in the clipboard is not hidden, and that
  includes a warning auto-clean left behind, which keeps its **[Clean clipboard]** button.
- Clipboard rows come from the check response. The event stream adds rows only for other sources, so
  a gap in the stream cannot lose a finding, and nothing is counted twice.
- If the clipboard cannot be read three times in a row, the pill shows `Not protected · cannot read
  clipboard`, because `Protected` would not be true.
- Text retention: between a check and a Clean, main holds a hash and metadata, and the text stays in
  the clipboard. After a Clean, main holds the original for 30 s for **Undo**, as one reference that
  is then dropped. JavaScript strings cannot be erased, so a copy may stay in the heap until it is
  collected. The renderer only ever receives metadata.
- Undo restores plain text only, so the rich copy of the original does not come back.
- macOS may show a system prompt for programmatic clipboard access on newer versions. Measured on
  macOS 26.6.2: 40 reads over 20 s from a background Electron process all returned at once, at most
  3 ms each, so nothing blocks. A person still has to confirm that no banner appears
  (`docs/manual-checks.md`).
- Password managers' concealed clipboard items are scanned like any other text in v1.

### Core process lifecycle
- In dev: run `core-daemon` jar with system Java 21. In packaged app: bundled `jlink` runtime
  under `extraResources/jre`.
- Spawn on app start with `--exit-on-stdin-eof` and a stdin pipe held open, wait for `daemon.json` +
  `/v1/health` (timeout 5 s), health-check every 2 s.
- Crash → ERROR state, restart with backoff (1 s, 2 s, 5 s, then every 30 s).
- On quit: `POST /v1/shutdown`, then kill after 2 s.

---

## 9. Phases

Each phase lists tasks and **acceptance criteria (AC)**. A phase is done only when all AC pass.

### Phase 0 — Repository bootstrap
Tasks
- Create layout from §4, `LICENSE`, `README.md` stub, `.gitignore`,
  `.editorconfig`.
- Maven parent + 4 empty modules; Java 21 toolchain; Spotless (google-java-format) or Checkstyle.
- `app/` scaffold: Electron + TS + Vite, ESLint + Prettier, empty pill window that opens.
- GitHub Actions: `core.yml` (`mvn -B verify` on ubuntu + macos), `app.yml` (lint, typecheck, test).

AC
- `cd core && mvn -B verify` passes. `cd app && npm ci && npm run lint && npm run typecheck && npm test` passes.
- `npm run dev` opens a transparent pill window on macOS.

### Phase 1 — Detection engine
Tasks
- Model records (§5), `Detector` SPI, `RuleDetector` on RE2/J.
- Rule set: vendor `gitleaks.toml` from upstream at a **pinned commit**, write a converter
  (`core-cli rules import`) → `rules/tinted-rules.json` (id, description, regex,
  secretGroup, keywords, entropy threshold, category, severity). Record attribution in
  `THIRD_PARTY_NOTICES.md`. Rules whose regex RE2/J cannot compile are skipped and listed in
  the converter's output.
- Keyword prefilter: only run a rule's regex if one of its keywords appears (case-insensitive) —
  this is the main performance lever.
- Shannon-entropy check for rules that define a threshold.
- `Fingerprinter` and the salt file (§5), because the `scan` table prints fingerprints.
- Hand-curated starting set to verify end-to-end even before import:
  AWS access key id, AWS secret key (in assignment context), GitHub tokens (`ghp_`, `github_pat_`),
  Anthropic API key (`sk-ant-`), OpenAI key (`sk-`/`sk-proj-`), Slack tokens, Stripe keys,
  JWT, PEM private key blocks, generic `password|secret|token = "<value>"` assignments.
- Fixtures + `manifest.json`; parameterized tests read the manifest.

AC
- Every curated rule has ≥ 2 true-positive and ≥ 2 false-positive fixtures; all tests green.
- Record-`toString()` leak test passes.
- `tinted scan < file` prints findings as table (ruleId, severity, line:col, length,
  fingerprint) — **never** the value.

### Phase 2 — Policy & redaction
Tasks
- Policy model, loader, validator, precedence (§6), allowlists.
- `Redactor` with deterministic placeholders (§5).
- Overlapping matches: see `docs/policy-reference.md`. No weaker rule may hide a stronger one, no
  part of a redacted secret stays visible, and nothing is redacted twice.
- `GuardEngine` wiring: detect → allowlist → policy → redact → `Decision`.
- CLI: `tinted scan --redact < file` prints redacted text; `tinted policy validate`.

AC
- Same input twice → byte-identical redacted output; different salt → different placeholders.
- Redacted output re-scanned yields zero findings for redacted rules (idempotence test).
- Malformed policies (10+ cases) produce precise validation errors without echoing values.

### Phase 3 — Daemon
Tasks
- HTTP server per §7 with a platform-thread executor, auth filter, Host/Origin checks, size limit,
  timeout, JSON error format.
- Mode state, counters, in-memory event bus, SSE endpoint, audit JSONL sink with rotation.
- `daemon.json` handling with `0600` permissions; delete on shutdown.

AC
- Integration tests (real HTTP on loopback): missing/wrong token → 401; `Origin` present → 403;
  oversize → 413; mode OFF → ALLOW without scanning; SSE delivers an event within 100 ms.
- Grep test over captured logs/audit/SSE during the whole integration suite finds **none** of
  the fixture secret values.

### Phase 4 — Electron shell & states
Tasks
- `CoreProcess` (spawn, health, restart/backoff, shutdown), `CoreClient` (HTTP + SSE).
- Tray icon (3 states), pill collapsed/expanded, hotkey toggle, settings file
  (`~/Library/Application Support/Tinted/settings.json`).
- Event feed rendering from SSE (metadata only).

AC
- Kill the Java process manually → pill turns red within 3 s and recovers after restart.
- Hotkey toggles ON/OFF and the state survives app restart.
- Pill is invisible in a screen recording (content protection) — verify manually, note in docs.

The checks a person has to run are in `docs/manual-checks.md`.

### Phase 5 — Clipboard sensor
Tasks
- Polling sensor (§8), own-write tracking, REDACT / WARN flows, `autoClean` setting.
- Toast row (DESIGN.md §7), since its text and its Undo describe a clean that only exists from here.

AC
- Copy a fixture with an AWS key → feed row appears < 1 s → **[Clean clipboard]** → pasted text
  contains `[[TINT:AWS_ACCESS_KEY_ID:…]]` and no original value.
- Copying benign code from `fixtures/false-positives` produces no rows.
- With mode OFF, nothing is sent to the core (verified by daemon counters).

### Phase 6 — Quality, performance, docs
Tasks
- Detection metrics script (`core-cli eval fixtures/manifest.json`): precision / recall per rule,
  overall false-positive rate; output to `docs/benchmarks.md`.
- JMH: `evaluate()` on 1 KB, 10 KB, 100 KB, 1 MB inputs; with and without findings.
  End-to-end: `/v1/check` latency P50/P95/P99 over loopback.
- Adversarial fixtures: base64-encoded keys, keys split across lines, zero-width chars,
  homoglyphs. Document which are caught and which are not.
- Allowlist-by-fingerprint endpoint `POST /v1/allowlist` + **[Allow this one]** button.
- Docs: `architecture.md` (with diagram), `threat-model.md`, `policy-reference.md`, README
  (what it is, GIF of the pill, install, limitations, benchmarks with machine spec).

AC
- Target (to be validated, not claimed): core `evaluate()` P95 < 10 ms for 10 KB input on an
  M-series Mac. Report actual numbers whatever they are.
- README "Limitations" section exists and matches §11.

### Phase 7 — Packaging
Tasks
- `jlink` minimal runtime (modules from `jdeps`), copied into Electron `extraResources`.
- `electron-builder` dmg for arm64 (+ x64 if easy). Unsigned build documented
  (right-click → Open). Signing/notarization steps documented but not automated.
- Clean-machine install test checklist in `docs/`.

As built: the runtime holds three modules (`java.base`, `jdk.httpserver`, `java.logging`), 33 MB;
`jdeps` also names `java.desktop` and `java.sql`, which Jackson refers to for optional support and
never loads here, and `app/scripts/checkJre.sh` proves the daemon runs on the result. Each dmg is
built on a machine of its architecture: CI's Apple silicon runner makes the arm64 dmg and keeps it
as an artifact, an Intel machine makes the x64 one. Right-click, Open no longer works on macOS 15
and later; `docs/install.md` has the System Settings route. Fuses are flipped after packing and
the binary signed ad hoc. The install steps and the clean-machine table are in
`docs/release-checklist.md`.

AC
- Fresh macOS user account: install dmg, launch, pill turns blue, clipboard flow works,
  no system Java required.

### Phase 8 — Website
Tasks
- One static page in `site/public/`: what Tinted does, how it works, what it catches and what
  gets past, the limits of §11, and the download. Plain HTML and CSS: no script, no build step,
  no dependency.
- Three colors: ink, paper, and a neutral grey. Red is kept for the "Not protected" state.
- The typefaces are files in `site/public/fonts/`, each beside its license. The page loads
  nothing from another host, and its content security policy says so.
- `site/site.test.mjs` compares the numbers on the page with their sources in this repository
  (rule file, default policy, fixture manifest, app version, clipboard sensor, benchmarks) and
  the wording of its drawings with the app's strings, and holds the page to its own promises: no
  script, nothing loaded from another host, links that resolve.
- `.github/workflows/site.yml` runs that check on pull requests and, on `main`, publishes
  `site/public/` with GitHub Pages. A domain of its own can be attached later.

As built: the pill, the toast and the panel rows on the page are drawn in CSS in the page's three
colors. They are not pictures of the app, whose pill is still blue, and the page says so once,
beside the three states; the app takes the same look later (§12). Their wording is the app's, held by the test. The
speed on the page is the loopback p95 of `docs/benchmarks.md`, rounded up to a whole millisecond
and given without the machine, which the document names. Two numbers have no source a test can
read: the count of tests is held to the README's sentence, and the size of the dmg is checked by
hand at a release.

AC
- `node --test site/site.test.mjs` passes, locally and in CI.
- From 360 px to 2560 px wide the page has no horizontal scroll and no control that wraps.
- Served over HTTP, the page requests nothing from another host and its content security policy
  reports no violation.
- A push to `main` publishes the page at the repository's GitHub Pages address.

---

## 10. Testing strategy (summary)

| Layer | What | Tool |
|---|---|---|
| Detectors | per-rule TP/FP fixtures, manifest-driven | JUnit 5 parameterized |
| Engine | policy precedence, allowlist, overlap, determinism, idempotence | JUnit 5 |
| Leak safety | toString, logs, audit, SSE, exceptions contain no secret values | JUnit + log capture |
| Daemon | auth, limits, mode, SSE, lifecycle | JUnit + JDK HttpClient |
| App | state machine, clipboard sensor logic (fake clipboard), core client | Vitest |
| E2E smoke | app launches, core spawns, pill shows ON | Playwright for Electron |
| Website | numbers and wording on the page against their sources; no script, nothing from another host | node:test |
| Perf | JMH + loopback latency | JMH, small Java harness |

---

## 11. Threat model & limitations (the full account is `docs/threat-model.md`)

Protects against: accidental copy-paste of secrets into any AI tool by the user.

Does **not** protect against:
- Content the AI agent reads by itself (files, command output) — that is v2 (proxy).
- Text typed manually (not via clipboard) — v1.5 (Accessibility) may partially cover it.
- Novel or transformed secrets not matched by rules; regex-based detection has misses and false positives.
- A user who turns protection off; malware with the user's privileges; other local apps
  reading the clipboard before Tinted cleans it (there is an unavoidable race window).
- Local history in AI apps retains whatever was actually pasted.

Assets to protect inside Tinted itself: salt, daemon token, audit log (metadata only),
policy files (may contain sensitive allowlist regexes), and the original text during the 30 s Undo
window, in main-process memory only.

Text over `maxInputBytes` is not checked at all. A check that fails three times is given up on, and
the pill shows the error state while it happens.

---

## 12. Later (do not build now)

- **v1.5** — Accessibility-API reading of the focused input field in selected apps.
- **v2** — Local proxy for Claude Code via `ANTHROPIC_BASE_URL` (works with subscription
  login; must forward `authorization` and `anthropic-beta` headers, stream SSE, never log
  the OAuth token). Plugs into the same `GuardEngine` as `Source.PROXY` and inspects
  `tool_result` blocks — what the agent reads by itself.
- Browser extension for claude.ai / chatgpt.com.
- A settings window in place of `settings.json`, where the user picks both shortcuts.
- The app in the website's look: ink, paper, and a neutral grey in place of the blue.
- Windows / Linux pill polish.
- **Client identity data (CID)** — detect client data alongside credentials. Scope and countries
  are open. Likely shape: IBAN and card numbers with checksum validation, email and phone as
  WARN only. Names and addresses cannot be caught reliably by rules, so a local client list is
  the likely option. Tinted stays a guardrail against accidental paste, not a compliance tool.
