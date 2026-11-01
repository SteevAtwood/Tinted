import { assertNever } from '../shared/assertNever';
import { localDay } from '../shared/day';
import type { ErrorReason, FeedRow, Pulse, RowAction, Snapshot, Toast } from '../shared/ipc';
import type { Mode } from './settings';

// One state in main, changed only by transition(). Windows and the tray render what it produces.
// Pure, so every rule of docs/DESIGN.md §7 with logic in it can be tested without Electron.

const MAX_ROWS = 50;
const GROUP_WINDOW_MS = 60_000;

export interface AuditFinding {
  ruleId: string;
  fingerprint: string;
  action: 'ALLOW' | RowAction;
}

/** A secret in what the clipboard holds right now. Metadata only. */
export interface ClipboardFinding {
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

interface Row extends Omit<
  FeedRow,
  'ruleName' | 'status' | 'placeholder' | 'canClean' | 'canUndo'
> {
  fingerprint: string;
  ruleId: string;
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
  maxInputBytes: number | null;
  /** Secrets in the clipboard now, which Clean would replace. */
  pending: ClipboardFinding[];
  /** How each cleaned secret left the clipboard, by fingerprint. */
  cleaned: Record<string, 'manual' | 'auto'>;
  /** What Undo would bring back, while it still can. */
  undoable: ClipboardFinding[];
  toast: Toast | null;
}

export type AppEvent =
  | { type: 'core-up' }
  | { type: 'core-lost'; reason: ErrorReason }
  | { type: 'mode-changed'; mode: Mode; at: number }
  | { type: 'policy'; policyId: string; ruleCount: number; maxInputBytes: number }
  | { type: 'clipboard-findings'; findings: ClipboardFinding[] }
  | { type: 'clipboard-settled' }
  | { type: 'clipboard-cleaned'; findings: ClipboardFinding[]; auto: boolean; at: number }
  | { type: 'clipboard-undone'; findings: ClipboardFinding[] }
  | { type: 'undo-expired' }
  | { type: 'rules'; names: Record<string, string> }
  | { type: 'audit'; event: AuditEvent; at: number }
  | { type: 'reminder' }
  | { type: 'set-expanded'; expanded: boolean };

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
    maxInputBytes: null,
    pending: [],
    cleaned: {},
    undoable: [],
    toast: null,
  };
}

function nextPulse(state: AppState, level: Pulse['level']): Pulse {
  return { seq: (state.pulse?.seq ?? 0) + 1, level };
}

function applyAudit(state: AppState, event: AuditEvent, at: number): AppState {
  // ALLOW is the policy saying this needs no attention, so it stays out of the feed and the count.
  const findings = event.findings.filter((finding) => finding.action !== 'ALLOW');
  if (findings.length === 0) {
    return state;
  }
  let rows = state.rows;
  let nextRowId = state.nextRowId;
  let warnings = 0;
  for (const finding of findings) {
    const action = finding.action as RowAction;
    if (action === 'WARN') {
      warnings += 1;
    }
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
        ruleId: finding.ruleId,
        count: 1,
        action,
        source: event.source.toLowerCase(),
        at,
      };
      nextRowId += 1;
      rows = [row, ...rows];
    }
  }
  const today = freshToday(state, at);
  return {
    ...state,
    rows: rows.slice(0, MAX_ROWS),
    nextRowId,
    today: { ...today, warnings: today.warnings + warnings },
    pulse: nextPulse(state, warnings === findings.length ? 'warn' : 'finding'),
  };
}

function freshToday(state: AppState, at: number): AppState['today'] {
  const day = localDay(at);
  return day === state.today.day ? state.today : { day, hidden: 0, warnings: 0 };
}

function makeToast(
  state: AppState,
  kind: Toast['kind'],
  findings: ClipboardFinding[],
): Toast | null {
  const first = findings[0];
  if (!first) {
    return null;
  }
  return {
    seq: (state.toast?.seq ?? 0) + 1,
    kind,
    ruleName: state.ruleNames[first.ruleId] ?? first.ruleId,
    count: findings.length,
  };
}

function applyCleaned(
  state: AppState,
  findings: ClipboardFinding[],
  auto: boolean,
  at: number,
): AppState {
  const today = freshToday(state, at);
  const cleaned = { ...state.cleaned };
  for (const finding of findings) {
    cleaned[finding.fingerprint] = auto ? 'auto' : 'manual';
  }
  return {
    ...state,
    pending: [],
    cleaned,
    undoable: findings,
    hidden: state.hidden + findings.length,
    today: { ...today, hidden: today.hidden + findings.length },
    toast: makeToast(state, 'hidden', findings),
  };
}

function applyUndone(state: AppState, findings: ClipboardFinding[]): AppState {
  const cleaned = { ...state.cleaned };
  for (const finding of findings) {
    delete cleaned[finding.fingerprint];
  }
  return {
    ...state,
    pending: findings,
    cleaned,
    undoable: [],
    hidden: Math.max(0, state.hidden - findings.length),
    today: { ...state.today, hidden: Math.max(0, state.today.hidden - findings.length) },
    toast: makeToast(state, 'found', findings),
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
      return {
        ...state,
        policyId: event.policyId,
        ruleCount: event.ruleCount,
        maxInputBytes: event.maxInputBytes,
      };
    case 'clipboard-findings': {
      // A secret copied again is back in the clipboard, whatever happened to it before.
      const cleaned = { ...state.cleaned };
      for (const finding of event.findings) {
        delete cleaned[finding.fingerprint];
      }
      return {
        ...state,
        pending: event.findings,
        cleaned,
        undoable: [],
        toast: makeToast(state, 'found', event.findings),
      };
    }
    case 'clipboard-settled':
      return state.pending.length === 0 && state.toast?.kind !== 'found'
        ? state
        : { ...state, pending: [], toast: state.toast?.kind === 'found' ? null : state.toast };
    case 'clipboard-cleaned':
      return applyCleaned(state, event.findings, event.auto, event.at);
    case 'clipboard-undone':
      return applyUndone(state, event.findings);
    case 'undo-expired':
      return { ...state, undoable: [], toast: state.toast?.kind === 'hidden' ? null : state.toast };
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
    feed: state.rows.map((row) => {
      const cleaned = state.cleaned[row.fingerprint];
      return {
        id: row.id,
        // Looked up here, so a row added before the name table arrived still gets its name.
        ruleName: state.ruleNames[row.ruleId] ?? row.ruleId,
        count: row.count,
        action: row.action,
        source: row.source,
        at: row.at,
        status: cleaned === 'auto' ? 'autoCleaned' : cleaned === 'manual' ? 'cleaned' : 'found',
        placeholder: cleaned ? placeholderFor(row.ruleId, row.fingerprint) : null,
        canClean: state.pending.some((finding) => finding.fingerprint === row.fingerprint),
        canUndo: state.undoable.some((finding) => finding.fingerprint === row.fingerprint),
      };
    }),
    today: { day: state.today.day, hidden: state.today.hidden, warnings: state.today.warnings },
    expanded: state.expanded,
    pulse: state.pulse,
    toast: state.toast,
  };
}

/** The placeholder the core writes, docs/IMPLEMENTATION_PLAN.md §5. No part of it is the secret. */
function placeholderFor(ruleId: string, fingerprint: string): string {
  return `[[TINT:${ruleId.toUpperCase().replaceAll('-', '_')}:${fingerprint.slice(0, 6)}]]`;
}
