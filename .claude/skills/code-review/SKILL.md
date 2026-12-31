---
name: code-review
description: "Use when reviewing a Tinted PR, branch, commit range, or uncommitted changes, or checking a finished phase or implementation before handoff."
---

# Code review

Review the requested change and its affected behavior. Report defects introduced or exposed by it, not a repository-wide improvement list.

## Establish the comparison

Use the user's supplied commit, branch, or pull request. Resolve the exact comparison before reviewing. For a branch, use its merge base with the repository's default branch when no base was supplied and that branch is available. Ask only if the intended boundary remains ambiguous.

For committed changes, inspect `git diff <base>...HEAD` and the relevant commits. For local work, also inspect staged and unstaged changes and read relevant untracked files. A diff ending at `HEAD` alone does not include uncommitted work. State which changes the review covers.

Read:

- `CLAUDE.md` (hard security rules, commands, conventions) and the applicable local skills;
- `docs/IMPLEMENTATION_PLAN.md`: the phase this change belongs to, its tasks and acceptance criteria (AC), the core design rules in §2, and the out-of-scope and "Later" lists;
- `docs/DESIGN.md` and `design/mockup.html` when anything under `app/` changes;
- the originating request or issue, and the owning docs (`docs/architecture.md`, `docs/threat-model.md`, `docs/policy-reference.md`, `docs/benchmarks.md`) when they exist;
- complete changed classes, functions, or modules, their callers, nearby comparable implementations, relevant tests, and `fixtures/manifest.json` when detection changes;
- recorded check output and manual evidence (screenshots, recordings, notes) for the changed behavior.

Use the configured GitHub remote and available GitHub tools to read linked issues and pull requests when they exist. If no issue exists, use the user's request and the plan, and state that limitation. Do not infer intended behavior solely from the implementation.

## Assign focused reviewers

For substantial changes, assign one independent sub-agent to each applicable role below. A change is substantial when it completes a phase, adds a sensor or endpoint, changes a shared contract (model records, policy format, placeholder format, daemon API, IPC channels), or needs several distinct areas of investigation. Use scope and risk, not file count alone.

1. Requirements and phase scope.
2. Existing patterns and simplicity.
3. Security and leak safety. Always applicable to Tinted code changes; skip only for prose-only changes that contain no secret-like examples.
4. Detection quality and determinism. Skip only when detectors, rules, policy, allowlists, redaction, fingerprints, or fixtures are untouched.
5. App behavior and design. Skip only when nothing under `app/` or the user-visible copy changes.

Add a sixth reviewer, Verification and regression, for consequential handoffs or meaningful uncertainty: a phase-completion claim, changes to core process lifecycle or restart logic, concurrency in the daemon, clipboard race handling, or tests that mock away an important boundary.

Add a performance specialist only for a concrete risk, such as a change to the keyword prefilter, a new regex family, input size limits, the `/v1/check` timeout, or JMH numbers being reported. State its unique question and avoid repeating another reviewer's assignment.

Run independent reviewers in parallel within available capacity. If there are fewer slots than roles, run batches and retain every applicable role. Do not let reviewers spawn additional agents. For a tiny, bounded change, the main agent may apply the relevant checklists directly. State which roles ran, which were inapplicable, and any tool limitation.

## Requirements and phase scope

Check against the request, issue, and the owning phase in `docs/IMPLEMENTATION_PLAN.md`:

- phase tasks or AC that are missing, partial, or incorrect;
- work from a later phase, the non-goals list, or §12 "Later" pulled into this change (proxy, Accessibility, browser extension, OCR, auto-update, signing automation, team features);
- required states and failure paths: core down, unauthorized, timeout, oversize input, mode OFF, invalid policy;
- unintended changes to contracts other parts rely on: model records, policy JSON, placeholder format, `daemon.json`, `/v1/*` endpoints and payloads, SSE event shape, IPC channels, `settings.json` keys;
- docs the phase must update (README, `docs/*.md`) that were not updated;
- completion or AC claims beyond the evidence.

Follow complete affected flows and callers rather than reading changed lines alone. Cite the plan section, AC, or established behavior for each finding. Keep optional improvements outside required scope. When the plan itself is ambiguous or wrong, report that as a plan finding instead of judging the code against a guess.

## Existing patterns and simplicity

Use `file-organization`. Identify the closest existing implementation and check whether the change reuses its sound behavior and ownership.

Check for:

- a violation of the core design rules: the engine learning about a specific source, a detector choosing an action, I/O inside `core-engine` beyond reading policy and rules, non-deterministic output;
- a new module, interface, wrapper, dependency, cache, or configuration option without a concrete need (one adapter is a hypothetical seam);
- an unpinned dependency version, a version range, Lombok, Spring, or another framework the plan excludes;
- a parallel implementation of existing detection, policy evaluation, redaction, HTTP handling, or state logic;
- unrelated refactoring or flexibility for an unspecified future feature;
- a departure from an existing pattern without a demonstrated correctness, security, or maintenance benefit.

Similarity, file length, repeated conditions, or use of primitive types is not a finding by itself. Explain the actual failure or maintenance cost. Suggest extraction only when the shared behavior has real consumers and extraction reduces what maintainers must understand. Prefer the smallest durable correction.

## Security and leak safety

Read `leak-safety`. When the daemon API changes, also read `local-daemon-security`. When Electron windows, preload, IPC, or process spawning change, also read `electron-best-practices`.

Check every new or changed path that touches text or secrets:

- raw input or secret values reaching logs, exception messages, `toString()`, audit JSONL, SSE events, HTTP error bodies, IPC payloads, the renderer, CLI output, test output, or temp files;
- records or wrappers whose generated `toString()` would print text, and whether the model `toString()` leak test covers new records;
- detection regexes compiled with `java.util.regex` instead of RE2/J;
- network calls from the core, or any bind address other than loopback;
- token handling: generation, constant-time comparison, storage in `daemon.json` with `0600`, and absence from logs;
- `Host` and `Origin` checks, body size limits enforced while reading, and the `/v1/check` timeout;
- Electron flags (`contextIsolation`, `sandbox`, `nodeIntegration`), CSP, navigation and window-open handling, IPC sender validation, and preload exposing only whitelisted functions;
- raw clipboard text kept longer than the check (or the 30 s Undo window after a Clean), or sent anywhere but the core;
- salt and fingerprints: salt file permissions, salt never logged, fingerprints never reversible to the value;
- fixtures or docs containing anything other than fake, format-valid secrets.

A single leak path is at least High severity. A leak of a real secret value to a persisted or shared channel (audit file, logs, SSE, a GitHub issue) is Critical.

## Detection quality and determinism

Read `secret-detection`. Check:

- each new or changed rule has at least two true-positive and two false-positive fixtures and a `fixtures/manifest.json` entry, and the fixtures still pass under the default policy and allowlist they claim to use;
- the keyword prefilter cannot silently skip a rule that should run;
- entropy is computed on the secret group only;
- only the secret group is replaced; overlapping matches are resolved without double redaction;
- the same input, policy, and salt produce byte-identical decisions and redacted text; a different salt changes placeholders;
- redacted output re-scanned yields no findings for redacted rules;
- policy precedence (BLOCK > REDACT > WARN > ALLOW), first-matching-rule semantics, and allowlist order match `docs/IMPLEMENTATION_PLAN.md` §6, including rules that shadow later rules;
- regexes stay linear-time and inputs stay bounded.

## App behavior and design

Read `frontend-design`. When Electron mechanics change, also read `electron-best-practices`. Check:

- states ON, OFF, ERROR, and FINDING match `docs/DESIGN.md` §4 to §7, and each state is shown by color, icon, and word;
- the ERROR state appears when the core is down, unauthorized, or times out, and the hotkey never shows OFF while the core is down;
- the pill never steals focus or blocks clicks outside its rounded rect; the panel is focusable only while expanded; `Esc` and click-outside collapse it;
- `prefers-reduced-motion` disables pulses, sweeps, and the breathing dot; the edge-glow window has no idle animation;
- copy comes from `app/src/renderer/i18n/en.json` with the keys in `docs/DESIGN.md` §10; no secret value or raw text appears in any row, toast, tooltip, or accessibility label;
- feed grouping by fingerprint within 60 s, the 50-row cap, toast timing, and Undo availability follow the spec;
- tray menu items and settings keys match `docs/DESIGN.md` §8 and the plan;
- `role="status"` and `aria-live="polite"` announcements, keyboard order, and contrast over light and dark wallpapers.

Inspect the running app when it can run. Visual properties that tests cannot prove (vibrancy, content protection, glow) need manual evidence; missing evidence is a verification gap, not an invented visual defect.

## Verification and regression

Independently follow the changed flow across its parts: clipboard sensor, core client, daemon, engine, and back to the pill. Identify where evidence stops or a mocked boundary hides the claimed behavior.

- Map each AC of the phase to the check that actually establishes it.
- Check that integration tests use real loopback HTTP where the AC says so, and that the fake clipboard or clock does not hide the behavior being claimed.
- Check the grep-for-secrets test and the `toString` test still cover new outputs and records.
- Check manual AC (kill the Java process, hotkey survives restart, pill invisible in screen recording) have recorded evidence for the reviewed revision.
- Check that benchmark numbers state machine, JDK, and input sizes, and that targets are reported as measured, not claimed.
- Distinguish local correctness, manual macOS verification, packaging, and clean-machine install.

## Coordinator instructions

Give each reviewer the exact comparison, the phase and its AC, the relevant doc and source paths, its complete role checklist, and available check output or manual evidence. Tell it to find comparable implementations when references are not already known. Reviewer tasks are read-only; any execution must use safe local targets (fixtures, temp directories, a dev daemon) and stay within user authorization.

Require each reviewer to return actionable findings, verification gaps, and the areas or references checked. Validate findings against surrounding code, reconcile contradictions, and combine duplicate reports of the same defect. Preserve distinct failures even when they share a file.

Skip formatting, lint, and type findings already reported by tools (Spotless or Checkstyle, ESLint, `tsc`) unless they expose a separate design problem. Repeat the affected review after material corrections rather than restarting unrelated reviews.

## Findings and report

Validate findings against surrounding code before reporting them. Every actionable finding needs:

- severity and owning reviewer role;
- a file and tight line range;
- the concrete failing scenario or demonstrated maintenance cost;
- the relevant AC, plan section, design section, hard rule, or existing pattern;
- the smallest durable correction.

Order findings by risk. Critical findings concern a secret leaking to a persisted or shared channel, the core binding beyond loopback or making network calls, or protection silently off while the UI shows ON. High findings concern a leak path, a missed detection class the change claims to cover, broken determinism, or a common flow that fails. Medium findings concern limited failures or material maintenance costs. Low findings require a concrete narrow impact. Complexity alone does not set severity.

Present findings under the actual reviewer roles, with the most serious affected role first and findings ordered by severity within it. Count each defect once and cross-reference other affected roles when useful. Distinguish actionable findings, verification gaps, and optional suggestions. Do not pad the review with refactoring preferences.

If there are no actionable findings, say so. End with counts by reviewer, roles run or skipped, the main code, test, and doc references checked, and remaining verification gaps. A clean review does not establish that a phase is accepted; the user decides that.
