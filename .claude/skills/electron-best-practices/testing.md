# Testing the app

Read when adding or changing tests in `app/`, or when recording manual verification. Commands come from `app/package.json` (`npm test` runs Vitest).

## Pick the layer by claim

| Claim | Layer |
| --- | --- |
| State transitions (ON, OFF, ERROR, finding grouping, paused reminder) | Vitest, pure reducer or state machine |
| Clipboard sensor logic | Vitest with fake clipboard, fake core, fake timers |
| `CoreClient` parsing, timeouts, SSE framing | Vitest against a tiny `node:http` server on `127.0.0.1:0` (real HTTP) |
| `CoreProcess` backoff and readiness | Vitest with fake timers and a stub child (a small Node script that exits or serves health) |
| App launches, core spawns, pill shows ON | Playwright `_electron` smoke test |
| Content protection, vibrancy, glow look, Gatekeeper, macOS prompts | Manual, with recorded evidence |

## Keep Electron at the edges

Logic modules import nothing from `electron`. They take small ports, and only the adapters touch Electron APIs. Then Vitest runs in plain Node without mocking `electron`.

```ts
export interface ClipboardPort {
  readText(): string;
  writeText(text: string): void;
  clear(): void;
}

export const electronClipboard: ClipboardPort = {
  readText: () => clipboard.readText(),
  writeText: (text) => clipboard.writeText(text),
  clear: () => clipboard.clear(),
};
```

This seam is real: two adapters, Electron's clipboard in production and an in-memory fake in tests. The sensor depends on `check(input): Promise<Decision>`, faked in sensor tests; `CoreClient` gets its own tests over real HTTP. For time, use `vi.useFakeTimers()` instead of inventing a clock interface, and restore real timers in `afterEach`.

## State machine tests

Test the rows of DESIGN.md §7 that contain logic, through the public transition function:

```ts
it('shows ERROR, not OFF, when the hotkey is pressed while the core is down', () => {
  const down = transition(initialState, { type: 'core-lost', reason: 'offline' });
  expect(transition(down, { type: 'hotkey' }).kind).toBe('error');
});
```

Also: core recovered returns to the previous mode; repeated fingerprint within 60 s increments a counter instead of adding a row; the OFF reminder fires once after 20 min.

## Sensor tests

- REDACT emits a row and leaves the clipboard unchanged until Clean.
- Clean writes the redacted text; the next tick does not re-check it.
- Clipboard changed between check and Clean: nothing is overwritten, row marked stale.
- Mode OFF: zero clipboard reads, zero core calls.
- Empty and oversize text are skipped.
- Leak check: serialize every payload sent toward the renderer and assert it does not contain the fixture secret value.

Use fake but format-valid values from `fixtures/`, built the way the `secret-detection` skill's `fixtures.md` describes (AWS's documented example key is dropped by the default allowlist, so it is a poor choice for end-to-end checks). Never a real credential.

## Playwright smoke test

```ts
import { _electron as electron, expect, test } from '@playwright/test';

test('starts the core and shows Protected', async () => {
  const app = await electron.launch({ args: ['.'], env: { ...process.env, TINTED_E2E: '1' } });
  const pill = await findPillWindow(app); // pick by URL or title; edge-glow windows also exist
  await expect(pill.getByRole('status')).toContainText('Protected', { timeout: 10_000 });
  await app.close();
});
```

- Needs a built core jar and Java 21 on the runner, so it runs on macOS CI.
- Isolate state: the test must not touch the developer's real `~/Library/Application Support/Tinted` (salt, settings, `daemon.json`). Point the app and the daemon at a temporary directory through an environment variable; the daemon side needs matching support, so coordinate with the core.
- `firstWindow()` may return an edge-glow window. Select the pill explicitly.

## Manual evidence

Some claims cannot be automated: invisibility in screen capture, native vibrancy, edge-glow appearance, hotkey conflicts, macOS clipboard prompts, Gatekeeper behaviour. Record each manual check in the docs file the plan names for it (Phase 4 says "note in docs"), with:

- date, macOS version, chip, build commit;
- setup, action, expected result, observed result;
- path to a screenshot or recording (captured with `TINTED_DEV_ALLOW_CAPTURE=1` when the pill must be visible).

A manual check that was not run is reported as a gap, not as passed.
