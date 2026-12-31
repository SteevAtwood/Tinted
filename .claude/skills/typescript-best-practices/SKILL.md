---
name: typescript-best-practices
description: "Use when writing or reviewing TypeScript in Tinted's app: tsconfig, types at trust boundaries, state unions, async and timeouts, IPC types, lint rules, Vitest, or npm dependencies."
---

# TypeScript in Tinted

Covers TypeScript in `app/` (main, preload, renderer, shared). Electron-specific rules live in `electron-best-practices`; what may never be logged lives in `leak-safety`.

## Start from what exists

Read `app/package.json`, the tsconfig files, and the ESLint config before writing. Follow established choices; this skill fills gaps and settles disputes.

The plan does not choose a renderer framework. Follow whatever `app/src/renderer` already uses. Adding React, Vue, Svelte, Lit, or any UI framework is the user's decision; the pill and panel are small enough that the choice needs a stated reason.

## Compiler settings

```jsonc
// tsconfig.base.json
{
  "compilerOptions": {
    "target": "ES2022",
    "strict": true,
    "noUncheckedIndexedAccess": true,
    "noImplicitOverride": true,
    "noFallthroughCasesInSwitch": true,
    "isolatedModules": true,
    "skipLibCheck": true,
    "noEmit": true
  }
}
```

Vite bundles; `tsc` only typechecks. `exactOptionalPropertyTypes` is a judgement call: it separates "missing" from "explicitly `undefined`", which suits contracts like `redactedText` (present only for REDACT), but some library typings fight it. Decide once early (Phase 0) and record the choice; enabling it later costs churn.

## One tsconfig per process

| Config | Includes | Types and libs |
| --- | --- | --- |
| `tsconfig.main.json` | `src/main`, `src/shared` | Node types, no DOM |
| `tsconfig.preload.json` | `src/preload`, `src/shared` | DOM; the sandboxed preload has no general Node access |
| `tsconfig.renderer.json` | `src/renderer`, `src/shared` | DOM only |

`npm run typecheck` checks all three. `src/shared` holds types and pure code usable everywhere: no `electron`, no `node:*`, no DOM. Back the split with `no-restricted-imports`: the renderer may not import `electron` or `node:*`; the preload may not import `node:*`.

## Types at trust boundaries

Everything arriving from outside the current process is `unknown` until narrowed: core HTTP responses, SSE frames, `daemon.json`, `settings.json`, IPC arguments in main, and IPC payloads in the renderer.

```ts
type Health = { status: 'ok'; version: string; mode: 'ON' | 'OFF' };

function parseHealth(value: unknown): Health {
  if (typeof value !== 'object' || value === null) throw new CoreProtocolError('health: not an object');
  const v = value as Record<string, unknown>;
  if (v.status !== 'ok' || typeof v.version !== 'string' || (v.mode !== 'ON' && v.mode !== 'OFF')) {
    throw new CoreProtocolError('health: unexpected shape');
  }
  return { status: 'ok', version: v.version, mode: v.mode };
}

const body: unknown = await res.json(); // json() is typed any; take it as unknown
```

- `any` is a lint error. `as` to a domain type appears only right after the check that justifies it.
- Error messages describe the shape problem, never the received value: a value can contain clipboard text.

## State as a discriminated union

```ts
type Protection =
  | { kind: 'on'; hidden: number }
  | { kind: 'off'; pausedSince: number }
  | { kind: 'error'; reason: 'offline' | 'timeout' };

function labelKey(state: Protection): 'state.on' | 'state.off' | 'state.error' {
  switch (state.kind) {
    case 'on': return 'state.on';
    case 'off': return 'state.off';
    case 'error': return 'state.error';
    default: return assertNever(state);
  }
}

function assertNever(_value: never): never {
  throw new Error('unhandled variant');
}
```

Labels come from `i18n/en.json` keys (DESIGN.md §10), not literals. A finding is an event that triggers a pulse, not a fourth state, so the three modes stay mutually exclusive. Enable `@typescript-eslint/switch-exhaustiveness-check`.

## Async discipline

- Every promise is awaited, returned, or deliberately `void`-ed. Enforce `@typescript-eslint/no-floating-promises` and `@typescript-eslint/no-misused-promises` (async callbacks passed to `ipcMain.on`, timers, event emitters).
- Every call to the core has a timeout: `AbortSignal.timeout(ms)`. To combine with a lifecycle signal, use `AbortSignal.any([...])` after checking the pinned Electron's Node version supports it.
- Polling uses chained `setTimeout`, never overlapping work. Keep timer handles and clear them on stop.
- `catch (error: unknown)`. Log `error.name` and a code, not the error object, which may carry request data.

## IPC contract

Keep channel names and payload types in one module under `src/shared/` and import them in all three processes.

```ts
export const Channel = {
  toggleMode: 'tinted:toggle-mode',
  clean: 'tinted:clean',
  snapshot: 'tinted:snapshot',
} as const;

export type FeedRow = {
  id: string;
  ruleName: string;
  count: number;
  action: 'REDACT' | 'WARN' | 'BLOCK';
  placeholder?: string;
  at: number;
};

export interface TintedApi {
  toggleMode(): Promise<void>;
  clean(rowId: string): Promise<void>;
  onSnapshot(listener: (snapshot: Snapshot) => void): () => void;
}
```

Payload types carry metadata only. A field named `text`, `value`, `raw`, or `content` in an IPC type is a review finding. Declare `window.tinted: TintedApi` in a renderer `.d.ts`.

## Modules

- Import from the owning module. No barrel `index.ts` re-exports: they hide cycles and can drag main-only code into the renderer bundle.
- Use `import type` for type-only imports (`@typescript-eslint/consistent-type-imports`).
- Prefer named exports, unless the codebase already settled otherwise.

## Lint and format

- ESLint flat config with typescript-eslint `recommendedTypeChecked`, plus the rules named above, `@typescript-eslint/no-explicit-any`, and per-process `no-restricted-imports`.
- `no-console` in main and preload, with an exception only for the metadata logger module.
- Prettier formats; `eslint-config-prettier` turns off conflicting stylistic rules.
- Lint runs with `--max-warnings 0` in CI if the repo adopts it; propose it in Phase 0.

## Dependencies

- Exact versions only (`"electron": "x.y.z"`, no `^` or `~`). Add `save-exact=true` to `app/.npmrc`. Commit `package-lock.json`; CI runs `npm ci`.
- Prefer Node and Electron built-ins (`node:crypto`, `fetch`, `node:child_process`) over packages. Every new dependency needs a stated reason in the handoff.

## Tests

- Vitest, `*.test.ts`, placed beside the module under test.
- Logic modules do not import `electron`, so tests run in the Node environment. A DOM environment for renderer tests is a dependency decision; add it only when renderer logic warrants tests.
- Assert behaviour and the serialized IPC payloads, not internal calls. Details: `electron-best-practices/testing.md`.

## Checks

```bash
cd app && npm run lint && npm run typecheck && npm test
```
