---
name: electron-best-practices
description: "Use when writing or reviewing Tinted's Electron app: main process, preload, IPC, windows, tray, hotkey, clipboard sensor, core process, packaging, or app tests."
---

# Electron in Tinted

Tinted's app is a menu-bar Electron app in `app/` (TypeScript, Vite, electron-builder). It owns every privileged action on the user's machine: reading the clipboard, spawning the Java core, talking to it over loopback, and drawing always-on-top windows. Treat the main process as the security boundary and the renderer as untrusted display code.

## Read first

1. `CLAUDE.md` hard rules. They apply to every line in `app/`.
2. `docs/IMPLEMENTATION_PLAN.md` §8 for behaviour (windows, states, hotkey, clipboard sensor, core lifecycle) and the acceptance criteria of the current phase.
3. `docs/DESIGN.md` for anything visible. DESIGN.md wins on visuals. This skill covers mechanics only.
4. The current `app/package.json` scripts, the pinned Electron version, and the nearest existing module that does the same kind of work.

When the plan and DESIGN.md disagree on behaviour (for example how long Undo keeps the original text), stop and raise it. Pick neither silently.

## Process model

| Process | Owns | Never has |
| --- | --- | --- |
| Main | clipboard reads and writes, `CoreProcess`, `CoreClient`, protection state machine, tray, global shortcut, settings file, window creation and bounds | nothing to hide from: it is the trusted side |
| Preload | a narrow `contextBridge` API: one function per user intent, one subscription for state snapshots | `ipcRenderer` exposed as-is, Node modules, generic `send(channel, ...)` |
| Renderer | rendering snapshots, reporting clicks, keys, pointer enter/leave | clipboard text, redacted text, the core token or port, network access |

What crosses into the renderer is metadata only: event id, human rule name, count, action, severity, source, relative time, and placeholder strings such as `[[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]`. A placeholder is built from rule id and fingerprint, so it is safe. `Decision.redactedText` is not: it carries the non-secret rest of the clipboard. It stays in main.

The renderer sends intents that reference ids held in main (`clean(rowId)`, `undo(rowId)`, `allow(rowId)`), never text.

## Hard guardrails

These come from `CLAUDE.md` and the Electron security checklist. A change that weakens one needs the user's explicit decision.

- Every `BrowserWindow` uses `contextIsolation: true`, `nodeIntegration: false`, `sandbox: true`, set explicitly.
- Strict CSP; the renderer loads only bundled local content; navigation and new windows are denied.
- Every `ipcMain` handler checks the sender and validates its arguments.
- No clipboard text, request body, or `redactedText` in `console.*`, logs, thrown error messages, IPC payloads, crash reports, or test output. Log metadata: rule id, action, duration, state.
- No telemetry and no network except loopback to the core. Auto-update is out of scope for v1.
- Exact dependency versions in `package.json`; `npm ci` in CI.

Details and code: [security.md](security.md).

## State lives in main

One state machine in main owns protection state: `ON`, `OFF`, `ERROR` (with a reason). A finding is an event that triggers a pulse and a feed row, not a fourth mode. `CoreProcess`, `CoreClient`, the hotkey, and the tray emit events into the state machine; windows and the tray render its snapshots.

Rules from the plan worth repeating because they are easy to get wrong:

- Hotkey while the core is down shows `ERROR`, never `OFF`.
- Mode `OFF` means the clipboard is not read and nothing is sent to the core.
- Mode survives app restart (settings file), and the core is told via `POST /v1/mode`.
- Group repeated findings with the same fingerprint within 60 s into one feed row with a counter.

## Where to look next

Read the reference that matches the change. Each one is self-contained.

| Change | Read |
| --- | --- |
| `webPreferences`, CSP, preload API, IPC handlers, protocol, navigation, permissions, fuses, Electron upgrade | [security.md](security.md) |
| Pill, panel, toast, edge glow, tray, displays, focus, click-through, global shortcut, content protection | [windows-macos.md](windows-macos.md) |
| Clipboard sensor, Clean, Keep, Allow, Undo, `autoClean` | [clipboard.md](clipboard.md) |
| Spawning the core, readiness, health, restart, shutdown, `CoreClient`, SSE | [core-process.md](core-process.md) |
| electron-builder, bundled JRE, dmg, signing and notarization docs | [packaging.md](packaging.md) |
| Any app test, manual verification evidence | [testing.md](testing.md) |

For TypeScript rules (tsconfig, boundary types, async, lint) use `typescript-best-practices`. For daemon-side API rules use `local-daemon-security`. For what may never be logged or emitted use `leak-safety`.

## Pinned version discipline

Online Electron docs describe the latest release. Before using an API, confirm it exists and behaves the same in the pinned version (its docs or `node_modules/electron/electron.d.ts`). When bumping Electron, read the breaking-changes page for every major crossed, re-run the full app checks and the manual window checks, and pin the new exact version.

## Verify

Run while working and before handoff:

```bash
cd app && npm run lint && npm run typecheck && npm test
cd app && npm run dev        # spawns the core with system Java 21
```

Choose evidence by claim:

| Claim | Evidence |
| --- | --- |
| State transitions, sensor logic, client parsing | Vitest (see testing.md) |
| App launches, core spawns, pill shows `Protected` | Playwright `_electron` smoke test |
| Kill core, pill turns red within 3 s, recovers | Manual run of `npm run dev` plus `kill <java pid>`, recorded |
| Invisible in screen capture, vibrancy, edge glow look | Manual, recorded with macOS version (see testing.md) |
| Clipboard flow end to end | Manual: copy fixture, Clean, paste into a plain and a rich-text field |

Report what was verified manually versus automatically, and name any check that could not run.
