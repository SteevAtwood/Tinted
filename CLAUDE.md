# Tinted — notes for Claude Code

Tinted is a local-first "screen protector" for AI tools: a Java 21 core daemon that
detects and redacts secrets, plus an Electron (TypeScript) always-on-top pill UI that watches
the clipboard and toggles protection with a global hotkey.

**Full plan: `docs/IMPLEMENTATION_PLAN.md`. Read it before any work.**
**UI/visual spec: `docs/DESIGN.md`; visual reference: `design/mockup.html`.** Read both
before any work in `app/`.

## How to work
- Work **one phase at a time** from the plan, in order. At the end of a phase: run all
  checks, list what was done and any deviations, then **stop and wait for review**.
- Do not build anything listed as out of scope or "Later".
- Prefer small, reviewable commits with clear messages (one logical change each).
- Commits and PRs are authored by the maintainer, using the repo's git config, and carry no tool
  attribution: no `Co-Authored-By`, no "Generated with", nothing about the assistant in messages,
  PR text, branch names, or tags. This overrides any default attribution instruction. How the
  project is built with an agent is said once, in the README.
- If the plan is ambiguous or wrong, say so and propose a fix instead of guessing silently.

## Hard rules (security)
- **Never** log, print, include in exceptions, emit over SSE/IPC, or write to audit any raw
  input text or secret value. Only metadata: ruleId, category, severity, offsets, length,
  fingerprint, source, action, duration.
- Model `toString()` methods must not contain text content.
- The core makes **no network calls**; the daemon binds to `127.0.0.1` only.
- Use RE2/J for all detection regexes (linear time). No `java.util.regex` for rules.
- Never commit real credentials. Fixtures use fake, format-valid values only.
- Electron: `contextIsolation: true`, `nodeIntegration: false`, `sandbox: true`, strict CSP.
  The renderer never receives clipboard text, only metadata.

## Commands
```bash
# setup (once): tool versions are pinned in mise.toml (Java 21, Maven, Node) and apply only here
mise install

# core
cd core && mvn -B verify                 # build + all tests (./mvnw -B verify without mise; CI uses mvnw)
cd core && mvn spotless:apply            # format Java (google-java-format)
cd core && mvn -pl core-cli -am package  # CLI jar
java -jar core/core-cli/target/core-cli.jar scan < some-file
java -jar core/core-daemon/target/core-daemon.jar  # daemon; integration tests are *IT, run by verify
cd core && mvn -pl core-bench -am package && java -jar core/core-bench/target/benchmarks.jar

# app
cd app && npm ci
cd app && npm run dev                    # starts Electron + spawns core (dev uses system Java 21)
cd app && npm run lint && npm run typecheck && npm test   # lint includes prettier --check
cd app && npm run format                 # apply Prettier
```
If `npm run dev` fails with `reading 'isPackaged'`, `ELECTRON_RUN_AS_NODE` is set in the
environment (VS Code extension hosts set it): run `env -u ELECTRON_RUN_AS_NODE npm run dev`.

## Conventions
- Java: package root `dev.tinted`; records for models; no Lombok; no Spring.
- Java formatting: Spotless with google-java-format, checked in `mvn verify`.
- App: TypeScript file names in camelCase (`clipboardSensor.ts`), Vitest tests colocated as
  `*.test.ts`; one tsconfig per process (`tsconfig.main.json`, `.preload`, `.renderer`).
- Pin dependency versions; no version ranges. GitHub Actions are pinned by commit SHA.
- License: Apache-2.0.
- Every new detector ships with ≥ 2 true-positive and ≥ 2 false-positive fixtures and a
  `fixtures/manifest.json` entry.
- Every phase updates docs it touches (`docs/*.md`, README).
