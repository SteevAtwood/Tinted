---
name: implement
description: "Use when implementing a Tinted phase, feature, or bug fix, refactoring behavior, or carrying out an approved plan section, spec, or issue."
---

# Implement

Deliver the smallest complete change that satisfies the request, stays inside the current phase of `docs/IMPLEMENTATION_PLAN.md`, and keeps every hard rule in `CLAUDE.md`.

## Establish the change

1. Read `CLAUDE.md` and `docs/IMPLEMENTATION_PLAN.md`. For anything under `app/`, also read `docs/DESIGN.md` and `design/mockup.html`.
2. Identify the phase the work belongs to, its tasks and acceptance criteria (AC), and the non-goals and "Later" lists. Work one phase at a time, in order.
3. Check the branch and working tree. Preserve unrelated user changes and identify the comparison base for the final review.
4. Read the current implementation, callers, relevant tests, and fixtures. Find the closest working example before choosing a design.
5. Read `file-organization` for placement. Read the stack skill for the area you touch: `java-best-practices` for `core/`, `electron-best-practices` and `typescript-best-practices` for `app/`, `frontend-design` for anything visual, `secret-detection` for detectors, rules, policy, redaction, or fixtures, `local-daemon-security` for the HTTP API, and `leak-safety` whenever text, logs, errors, events, or IPC are involved.

Before editing, briefly state:

- the observable outcome, the AC it satisfies, and what is outside scope;
- the existing owner, code pattern, and design reference to reuse;
- any new module, interface, dependency, configuration, or shared abstraction and the concrete need for it;
- the checks that can prove the changed behavior;
- any contract the change touches (model records, policy JSON, placeholder format, `daemon.json`, `/v1/*`, SSE events, IPC channels, `settings.json`).

Use the request and repository evidence to settle routine choices. When the plan is ambiguous or wrong, say so and propose a fix instead of guessing. Ask only when an unresolved decision materially changes the outcome, the security model, a contract, or the authorized scope. An already agreed phase does not need another approval round.

## Keep the solution small

Start by extending the existing owner directly. Keep feature-specific code local. Share code when real consumers need the same behavior, not merely because two blocks look similar.

Add an interface, wrapper, cache, retry mechanism, setting, or dependency only when it solves a named requirement or demonstrated problem. A seam with one adapter is indirection; a seam with a production adapter and a test fake is real. Pin every new dependency to an exact version and record why it is needed.

Keep the core design rules intact: the engine takes `(text, source)` and knows nothing about the source, detectors report and policies decide, the core does no network I/O, output is deterministic, and work is bounded.

Refactor within the affected area when it is necessary for correctness or makes the requested change materially easier to maintain. Explain the concrete benefit. Report unrelated improvement ideas separately without implementing them.

Preserve existing contracts. When one must change, identify every consumer (CLI, daemon, app, fixtures, docs) and update them in the same change.

## Build and verify one behavior at a time

For logic changes, add or identify a failing behavior check, implement the outcome, then simplify while it remains green. Repeat for the important failure paths. Use the nearest existing test setup rather than creating a new test framework or dependency layer.

Use the commands in `CLAUDE.md`. Run focused checks while working (a single test class, a single Vitest file), then the module or package checks, then the full `cd core && mvn -B verify` and `cd app && npm run lint && npm run typecheck && npm test` at the end of a phase.

Choose evidence by the claim:

| Change | Evidence needed |
| --- | --- |
| Detector, rule, or rule import | Manifest-driven parameterized tests with at least two true-positive and two false-positive fixtures per rule |
| Policy, allowlist, or redaction | Engine tests for precedence, allowlist order, overlap, determinism, different-salt behavior, and idempotence of redacted output |
| Model records or any text-bearing type | The `toString()` leak test covers the new type |
| Daemon endpoint, auth, limits, SSE | Integration tests over real loopback HTTP, plus the grep-for-secrets test over captured logs, audit, and SSE |
| Electron main-process logic (state machine, clipboard sensor, core client) | Vitest with a fake clipboard, clock, or HTTP port at the existing seam |
| Window, tray, visual state, content protection | Manual run of the app with recorded evidence (what was done, expected, observed); automated smoke test when it exists |
| Performance claim | JMH or the loopback latency harness, reported with machine spec and JDK, never a claimed target |

Test data must be fake but format-valid. Never commit a real credential, and never paste one into a terminal command, issue, or log while testing.

For changed UI, run `npm run dev`, exercise the changed states, and record the setup, action, expected result, and observed result. If the app cannot run, report that gap and do not call the UI verified. Core-only and prose-only changes do not require an app run.

## Check Tinted risks

Apply only the checks affected by the change. Consult the owning skill or doc rather than inventing new rules:

- `leak-safety`: no raw input or secret value in logs, exceptions, `toString()`, audit, SSE, HTTP errors, IPC, the renderer, CLI output, or test output.
- `local-daemon-security`: loopback bind, bearer token with constant-time compare, `Host` and `Origin` checks, size limit, timeout, `0600` files.
- `secret-detection`: RE2/J only, keyword prefilter, entropy on the secret group, fixtures and manifest, deterministic placeholders.
- `electron-best-practices`: `contextIsolation`, `sandbox`, no `nodeIntegration`, strict CSP, whitelisted IPC, renderer receives metadata only.
- `docs/IMPLEMENTATION_PLAN.md` §11: keep the README limitations and `docs/threat-model.md` honest when behavior changes what Tinted does or does not protect against.

## Review and finish

Update the docs the phase touches (`README.md`, `docs/*.md`, `THIRD_PARTY_NOTICES.md` when rules are vendored). Avoid a second document repeating the implementation summary.

Use `code-review` against the final change, including uncommitted and newly created files. Fix material findings and repeat the affected checks after corrections.

At the end of a phase: run all checks, run the phase AC, list what was done and any deviations from the plan, then stop and wait for the user's review. Do not start the next phase without the user's explicit approval.

Report the delivered behavior, reused patterns, deviations, checks and results, and remaining evidence gaps. Distinguish implemented locally, reviewed, committed, manually verified on macOS, and packaged.

Follow the user's authorized delivery boundary. Prefer small commits with one logical change each when the user has asked for commits. Do not infer permission to commit, push, open pull requests, tag releases, or publish builds from this skill.
