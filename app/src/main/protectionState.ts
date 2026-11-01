import type { ErrorReason, FeedRow, Pulse, RowAction, Snapshot } from '../shared/ipc';
import type { Mode } from './settings';

// One state in main, changed only by transition(). Windows and the tray render what it produces.
// Pure, so every rule of docs/DESIGN.md §7 with logic in it can be tested without Electron.

const MAX_ROWS = 50;
const GROUP_WINDOW_MS = 60_000;

export interface AuditFinding {
  ruleId: string;
  fingerprint: string;
}

export interface AuditEvent {
  id: number;
  timestamp: string;
  source: string;
  action: 'ALLOW' | RowAction;
  findings: AuditFinding[];
}

interface Row extends FeedRow {
  fingerprint: string;
}

export interface AppState {
  /** What the user asked for. Survives the core going down and a restart of the app. */
  mode: Mode;
  pausedSince: number;
  core: { up: true } | { up: false; reason: ErrorReason };
  /** False until the first start of the core has succeeded or failed. */
  settled: boolean;
  policyId: string | null;
  ruleNames: Record<string, string>;
  ruleCount: number | null;
  hidden: number;
  today: { day: string; hidden: number; warnings: number };
  rows: Row[];
  nextRowId: number;
  pulse: Pulse | null;
  expanded: boolean;
}

export type AppEvent =
  | { type: 'core-up' }
  | { type: 'core-lost'; reason: ErrorReason }
  | { type: 'mode-changed'; mode: Mode; at: number }
  | { type: 'policy'; policyId: string; ruleCount: number }
  | { type: 'rules'; names: Record<string, string> }
  | { type: 'audit'; event: AuditEvent; at: number }
  | { type: 'reminder' }
  | { type: 'set-expanded'; expanded: boolean };

function localDay(at: number): string {
  const date = new Date(at);
  return `${date.getFullYear()}-${date.getMonth() + 1}-${date.getDate()}`;
}

export function initialState(mode: Mode, at: number): AppState {
  return {
    mode,
    pausedSince: at,
    core: { up: false, reason: 'offline' },
    settled: false,
    policyId: null,
    ruleNames: {},
    ruleCount: null,
    hidden: 0,
    today: { day: localDay(at), hidden: 0, warnings: 0 },
    rows: [],
    nextRowId: 1,
    pulse: null,
    expanded: false,
  };
}

function nextPulse(state: AppState, level: Pulse['level']): Pulse {
  return { seq: (state.pulse?.seq ?? 0) + 1, level };
}

function applyAudit(state: AppState, event: AuditEvent, at: number): AppState {
  // ALLOW is the policy saying this needs no attention, so it stays out of the feed and the count.
  if (event.action === 'ALLOW' || event.findings.length === 0) {
    return state;
  }
  const action = event.action;
  let rows = state.rows;
  let nextRowId = state.nextRowId;
  for (const finding of event.findings) {
    const existing = rows.find(
      (row) => row.fingerprint === finding.fingerprint && at - row.at <= GROUP_WINDOW_MS,
    );
    if (existing) {
      const grouped: Row = { ...existing, count: existing.count + 1, at };
      rows = [grouped, ...rows.filter((row) => row !== existing)];
    } else {
      const row: Row = {
        id: `row-${nextRowId}`,
        fingerprint: finding.fingerprint,
        ruleName: state.ruleNames[finding.ruleId] ?? finding.ruleId,
        count: 1,
        action,
        source: event.source.toLowerCase(),
        at,
      };
      nextRowId += 1;
      rows = [row, ...rows];
    }
  }
  const day = localDay(at);
  const today = day === state.today.day ? state.today : { day, hidden: 0, warnings: 0 };
  const count = event.findings.length;
  const warn = action === 'WARN';
  return {
    ...state,
    rows: rows.slice(0, MAX_ROWS),
    nextRowId,
    hidden: warn ? state.hidden : state.hidden + count,
    today: {
      day,
      hidden: warn ? today.hidden : today.hidden + count,
      warnings: warn ? today.warnings + count : today.warnings,
    },
    pulse: nextPulse(state, warn ? 'warn' : 'finding'),
  };
}

export function transition(state: AppState, event: AppEvent): AppState {
  switch (event.type) {
    case 'core-up':
      return state.core.up ? state : { ...state, core: { up: true }, settled: true };
    case 'core-lost':
      return { ...state, core: { up: false, reason: event.reason }, settled: true };
    case 'mode-changed':
      return event.mode === state.mode
        ? state
        : { ...state, mode: event.mode, pausedSince: event.at };
    case 'policy':
      return { ...state, policyId: event.policyId, ruleCount: event.ruleCount };
    case 'rules':
      return { ...state, ruleNames: event.names };
    case 'audit':
      return applyAudit(state, event.event, event.at);
    case 'reminder':
      return { ...state, pulse: nextPulse(state, 'reminder') };
    case 'set-expanded':
      return { ...state, expanded: event.expanded };
    default:
      return assertNever(event);
  }
}

function assertNever(_value: never): never {
  throw new Error('unhandled app event');
}

/** The renderer's view of the state. Picks fields one by one, so nothing extra can cross IPC. */
export function toSnapshot(state: AppState, hotkeyHint: string): Snapshot {
  return {
    protection: !state.core.up
      ? { kind: 'error', reason: state.core.reason }
      : state.mode === 'ON'
        ? { kind: 'on' }
        : { kind: 'off', pausedSince: state.pausedSince },
    hidden: state.hidden,
    hotkeyHint,
    policyId: state.policyId,
    ruleCount: state.ruleCount,
    feed: state.rows.map((row) => ({
      id: row.id,
      ruleName: row.ruleName,
      count: row.count,
      action: row.action,
      source: row.source,
      at: row.at,
    })),
    today: { hidden: state.today.hidden, warnings: state.today.warnings },
    expanded: state.expanded,
    pulse: state.pulse,
  };
}
