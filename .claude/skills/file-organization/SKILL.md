---
name: file-organization
description: "Use when creating, moving, naming, splitting, or reviewing Tinted files, folders, Java packages, Maven modules, app modules, fixtures, or docs."
---

# File organization

Use this skill before creating, moving, renaming, or reviewing files and folders in Tinted. The target layout is `docs/IMPLEMENTATION_PLAN.md` §4. When the repository already established a convention that differs from this skill, follow the repository and mention the difference instead of renaming.

## Where code goes

| Area | Path | What goes here |
| --- | --- | --- |
| Engine library | `core/core-engine/src/main/java/dev/tinted/engine/**` | `GuardEngine` and the pure detection pipeline. No I/O except reading policy and rule files. |
| Engine models | `dev/tinted/engine/model/` | Records and enums: `GuardInput`, `Decision`, `Finding`, `Action`, `Severity`, `Source`. No text in any `toString()`. |
| Detection | `dev/tinted/engine/detection/` | `Detector` SPI, `RuleDetector`, `DetectionPipeline`, entropy check, `Rule` and `RuleSet` with its loader, the rule-level `Allowlist`, keyword prefilter. |
| Policy | `dev/tinted/engine/policy/` | `Policy`, `PolicyRule`, `PolicyLoader` and the errors it reports, `RuntimeAllowlist`. |
| Redaction | `dev/tinted/engine/redaction/` | `Redactor`, `Placeholder`, `Fingerprinter`, `SaltStore`. |
| Audit model | `dev/tinted/engine/audit/` | `AuditEvent`, `AuditSink` interface. File sinks live in the daemon. |
| Daemon | `core/core-daemon/src/main/java/dev/tinted/daemon/**` | HTTP server, auth filter, endpoints, mode state, counters, event bus, SSE, audit JSONL sink, `daemon.json` lifecycle. |
| CLI | `core/core-cli/src/main/java/dev/tinted/cli/**` | `tinted scan`, `scan --redact`, `policy validate`, `rules import`, `eval`. |
| Benchmarks | `core/core-bench/src/main/java/dev/tinted/bench/**` | JMH benchmarks only. |
| Rules | `rules/gitleaks.toml`, `rules/tinted-rules.json` | Vendored upstream file at a pinned commit, and the rule set the engine loads. |
| Policies | `policies/default.json` | Shipped policies. |
| Fixtures | `fixtures/manifest.json`, `fixtures/true-positives/`, `fixtures/false-positives/`, `fixtures/adversarial/`, `fixtures/.known-real` | Labeled test inputs with fake, format-valid secrets. `.known-real` stays empty. |
| Electron main | `app/src/main/**` | `TrayController`, `PillWindow`, `ClipboardSensor`, `CoreProcess`, `CoreClient`, `EdgeWindows`, the hotkey, settings. |
| Preload | `app/src/preload/**` | The `contextBridge` API with whitelisted IPC channels. Nothing else. |
| Renderer | `app/src/renderer/**` | Pill, panel, toast, edge glow UI. `styles/tokens.css` holds the `--tint-*` tokens; `i18n/en.json` holds all copy. |
| Shared app types | `app/src/shared/**` | Types-only contracts used by main, preload, and renderer (IPC payloads, state names). No runtime code that pulls Node or DOM APIs. |
| App assets | `app/assets/icon.png`, `app/assets/icons/**` | App icon; shield SVGs and tray PNGs at @1x and @2x. |
| App build | `app/package.json`, `app/electron-builder.yml`, Vite and TS configs | Exact dependency versions. |
| CI | `.github/workflows/core.yml`, `.github/workflows/app.yml` | Core on Ubuntu and macOS; app lint, typecheck, unit tests, smoke tests, and the dmg. |
| Durable docs | `docs/*.md` | `architecture.md`, `threat-model.md`, `policy-reference.md`, `benchmarks.md`, `install.md`, `development.md`, `manual-checks.md`, `release-checklist.md`, plus `IMPLEMENTATION_PLAN.md` and `DESIGN.md`. |
| Decisions and runbooks | `docs/adr/`, `docs/runbooks/`, `docs/delivery-plans/` | Created lazily when the first file is needed. |
| Design reference | `design/mockup.html`, `design/mockup.png` | Visual reference. Not shipped. |
| Root files | `README.md`, `LICENSE`, `THIRD_PARTY_NOTICES.md`, `CLAUDE.md`, `.gitignore`, `.editorconfig` | Project-wide files only. |

Runtime files never live in the repository: `~/Library/Application Support/Tinted/` holds `salt`, `daemon.json`, and `settings.json`; `~/Library/Logs/Tinted/` holds `audit.jsonl`. Code takes the base directory as a parameter so tests can point it at a temp directory.

## Naming and placement rules

### Java

- Package root is `dev.tinted`. One top-level type per file, named after the type.
- Use records for models and value types, enums for closed sets, sealed interfaces for closed hierarchies.
- Keep `core-engine` free of daemon, CLI, HTTP, and Electron concepts. Dependencies point one way: `core-daemon`, `core-cli`, and `core-bench` depend on `core-engine`, never the reverse.
- Tests mirror the main package under `src/test/java`. Unless the repository already chose otherwise, name unit tests `*Test` (Surefire) and loopback HTTP or process-level tests `*IT` (Failsafe), so `mvn -B verify` runs both.
- Tests read fixtures from the repository's `fixtures/` folder through one configured path (for example a Surefire system property), not from per-module copies.

### Rules, policies, fixtures

- `rules/gitleaks.toml` is vendored unchanged; record the upstream commit in `THIRD_PARTY_NOTICES.md`.
- When the converter regenerates `rules/tinted-rules.json`, treat it as generated output. Change the converter, its curated mapping input, or the hand-written rules source, then regenerate.
- Name fixture files after the rule and the case, for example `true-positives/aws-access-key-id-env-file.env` and `false-positives/aws-access-key-id-wrong-alphabet.txt`. Every fixture has a `manifest.json` entry.
- Every new detector ships with at least two true-positive and two false-positive fixtures in the same change.

### App (TypeScript)

- Follow the file naming that Phase 0 established. If none exists yet, use camelCase file names for modules (`clipboardSensor.ts`, `coreClient.ts`) and record the choice in `CLAUDE.md` conventions.
- One main-process component per module, named after the component in the plan's architecture diagram.
- Colocate Vitest unit tests as `*.test.ts` next to the module. Put Playwright Electron smoke tests under `app/e2e/` as `*.spec.ts`.
- Keep IPC channel names and payload types in one shared module so main, preload, and renderer cannot drift.
- Avoid barrel files. Import directly from the owning module.

### Docs

- Update the owning doc instead of creating a parallel one. Architecture goes in `docs/architecture.md`, threat model and limitations in `docs/threat-model.md` and the README, policy format in `docs/policy-reference.md`, measured numbers in `docs/benchmarks.md`.
- ADRs use `docs/adr/NNN-slug.md`. Runbooks use `docs/runbooks/NNN-slug.md`.

### General

- Colocate before promoting. Move code to a shared location only after unrelated consumers establish real reuse.
- Let framework and generator-owned files keep their required names (`pom.xml`, `package.json`, `electron-builder.yml`, Vite and TS configs).
- Do not create folders for later phases or the v2 proxy ahead of time.
