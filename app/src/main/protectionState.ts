import { assertNever } from '../shared/assertNever';
import { localDay } from '../shared/day';
import type {
  ErrorReason,
  FeedRow,
  Pulse,
  RowAction,
  RowStatus,
  Snapshot,
  Toast,
} from '../shared/ipc';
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

/** One finding as it first shows up, with what the policy says about it. */
export interface NewClipboardFinding extends ClipboardFinding {
  action: RowAction;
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
  'ruleName' | 'status' | 'placeholder' | 'canClean' | 'canUndo' | 'allowed'
> {
  fingerprint: string;
  ruleId: string;
  /** Set when a newer row takes over this secret, so this one keeps what happened back then. */
  finalStatus: RowStatus | null;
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
  /** Secrets the user allowed this session, by fingerprint. The core keeps them across restarts. */
  allowed: Record<string, true>;
  /** What Undo would bring back, while it still can. */
  undoable: ClipboardFinding[];
  toast: Toast | null;
  toastCount: number;
  /** True while the clipboard cannot be read, when "Protected" would not be true. */
  clipboardFailing: boolean;
}

export type AppEvent =
  | { type: 'core-up' }
  | { type: 'core-lost'; reason: ErrorReason }
  | { type: 'mode-changed'; mode: Mode; at: number }
  | { type: 'policy'; policyId: string; ruleCount: number; maxInputBytes: number }
  | { type: 'clipboard-findings'; findings: NewClipboardFinding[]; at: number }
  | { type: 'clipboard-failing'; failing: boolean }
  | { type: 'clipboard-settled' }
  | {
      type: 'clipboard-cleaned';
      findings: ClipboardFinding[];
      remaining: ClipboardFinding[];
      auto: boolean;
      at: number;
    }
  | { type: 'clipboard-undone'; findings: ClipboardFinding[] }
  | { type: 'undo-expired' }
  | { type: 'allowed'; fingerprint: string; remaining: ClipboardFinding[] }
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
    allowed: {},
    undoable: [],
    toast: null,
    toastCount: 0,
    clipboardFailing: false,
  };
}

function nextPulse(state: AppState, level: Pulse['level']): Pulse {
  return { seq: (state.pulse?.seq ?? 0) + 1, level };
}

function statusOf(state: AppState, fingerprint: string): RowStatus {
  const cleaned = state.cleaned[fingerprint];
  return cleaned === 'auto' ? 'autoCleaned' : cleaned === 'manual' ? 'cleaned' : 'found';
}

/** Adds findings to the feed: into a recent row of the same secret, else as a new row. */
function addRows(
  state: AppState,
  findings: { ruleId: string; fingerprint: string; action: RowAction }[],
  source: string,
  at: number,
): AppState {
  let rows = state.rows;
  let nextRowId = state.nextRowId;
  let warnings = 0;
  for (const finding of findings) {
    if (finding.action === 'WARN') {
      warnings += 1;
    }
    const existing = rows.find(
      (row) => row.fingerprint === finding.fingerprint && at - row.at <= GROUP_WINDOW_MS,
    );
    if (existing) {
      const grouped: Row = { ...existing, count: existing.count + 1, at };
      rows = [grouped, ...rows.filter((row) => row !== existing)];
    } else {
      const status = statusOf(state, finding.fingerprint);
      const older = rows.map((row) =>
        row.fingerprint === finding.fingerprint && row.finalStatus === null
          ? { ...row, finalStatus: status }
          : row,
      );
      const row: Row = {
        id: `row-${nextRowId}`,
        fingerprint: finding.fingerprint,
        ruleId: finding.ruleId,
        count: 1,
        action: finding.action,
        source,
        at,
        finalStatus: null,
      };
      nextRowId += 1;
      rows = [row, ...older];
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

function applyAudit(state: AppState, event: AuditEvent, at: number): AppState {
  // The sensor reports what it checked itself, and adds those rows. Counting the event as well would
  // show each secret twice. ALLOW is the policy saying this needs no attention.
  const findings = event.findings.filter(
    (finding): finding is AuditFinding & { action: RowAction } => finding.action !== 'ALLOW',
  );
  if (event.source === 'CLIPBOARD' || findings.length === 0) {
    return state;
  }
  return addRows(state, findings, event.source.toLowerCase(), at);
}

function freshToday(state: AppState, at: number): AppState['today'] {
  const day = localDay(at);
  return day === state.today.day ? state.today : { day, hidden: 0, warnings: 0 };
}

function withToast(state: AppState, kind: Toast['kind'], findings: ClipboardFinding[]): AppState {
  const first = findings[0];
  if (!first) {
    return { ...state, toast: null };
  }
  const seq = state.toastCount + 1;
  return {
    ...state,
    toastCount: seq,
    toast: {
      seq,
      kind,
      ruleName: state.ruleNames[first.ruleId] ?? first.ruleId,
      count: findings.length,
    },
  };
}

function applyFindings(state: AppState, findings: NewClipboardFinding[], at: number): AppState {
  const withRows = addRows(state, findings, 'clipboard', at);
  // A secret copied again is back in the clipboard, whatever happened to it before.
  const cleaned = { ...withRows.cleaned };
  for (const finding of findings) {
    delete cleaned[finding.fingerprint];
  }
  return withToast(
    {
      ...withRows,
      pending: findings.map(({ ruleId, fingerprint }) => ({ ruleId, fingerprint })),
      cleaned,
      undoable: [],
    },
    'found',
    findings,
  );
}

function applyCleaned(
  state: AppState,
  findings: ClipboardFinding[],
  remaining: ClipboardFinding[],
  auto: boolean,
  at: number,
): AppState {
  const today = freshToday(state, at);
  const cleaned = { ...state.cleaned };
  for (const finding of findings) {
    cleaned[finding.fingerprint] = auto ? 'auto' : 'manual';
  }
  return withToast(
    {
      ...state,
      pending: remaining,
      cleaned,
      undoable: findings,
      hidden: state.hidden + findings.length,
      today: { ...today, hidden: today.hidden + findings.length },
    },
    'hidden',
    findings,
  );
}

function applyUndone(state: AppState, findings: ClipboardFinding[]): AppState {
  const cleaned = { ...state.cleaned };
  for (const finding of state.undoable) {
    delete cleaned[finding.fingerprint];
  }
  const count = state.undoable.length;
  return withToast(
    {
      ...state,
      pending: findings,
      cleaned,
      undoable: [],
      hidden: Math.max(0, state.hidden - count),
      today: { ...state.today, hidden: Math.max(0, state.today.hidden - count) },
    },
    'found',
    findings,
  );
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
    case 'clipboard-findings':
      return applyFindings(state, event.findings, event.at);
    case 'clipboard-failing':
      return { ...state, clipboardFailing: event.failing };
    case 'clipboard-settled':
      return state.pending.length === 0 && state.toast?.kind !== 'found'
        ? state
        : { ...state, pending: [], toast: state.toast?.kind === 'found' ? null : state.toast };
    case 'clipboard-cleaned':
      return applyCleaned(state, event.findings, event.remaining, event.auto, event.at);
    case 'clipboard-undone':
      return applyUndone(state, event.findings);
    case 'allowed':
      return {
        ...state,
        allowed: { ...state.allowed, [event.fingerprint]: true },
        pending: event.remaining,
        undoable: state.undoable.filter((finding) => finding.fingerprint !== event.fingerprint),
        toast: event.remaining.length === 0 && state.toast?.kind === 'found' ? null : state.toast,
      };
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
      : state.mode === 'OFF'
        ? { kind: 'off', pausedSince: state.pausedSince }
        : state.clipboardFailing
          ? { kind: 'error', reason: 'clipboard' }
          : { kind: 'on' },
    hidden: state.hidden,
    hotkeyHint,
    policyId: state.policyId,
    ruleCount: state.ruleCount,
    feed: state.rows.map((row) => {
      const status = row.finalStatus ?? statusOf(state, row.fingerprint);
      const current = row.finalStatus === null;
      return {
        id: row.id,
        // Looked up here, so a row added before the name table arrived still gets its name.
        ruleName: state.ruleNames[row.ruleId] ?? row.ruleId,
        count: row.count,
        action: row.action,
        source: row.source,
        at: row.at,
        status,
        placeholder: status === 'found' ? null : placeholderFor(row.ruleId, row.fingerprint),
        canClean:
          current && state.pending.some((finding) => finding.fingerprint === row.fingerprint),
        canUndo:
          current && state.undoable.some((finding) => finding.fingerprint === row.fingerprint),
        allowed: state.allowed[row.fingerprint] === true,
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
