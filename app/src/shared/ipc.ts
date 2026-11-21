// The contract between main, preload, and the renderer. Payloads hold metadata only: a field named
// text, value, raw, or content here is a bug. Types only, plus channel names.

export const Channel = {
  snapshot: 'tinted:snapshot',
  edge: 'tinted:edge',
  toggleMode: 'tinted:toggle-mode',
  retry: 'tinted:retry',
  setExpanded: 'tinted:set-expanded',
  pointer: 'tinted:pointer',
  openAuditLog: 'tinted:open-audit-log',
  drag: 'tinted:drag',
  dragEnd: 'tinted:drag-end',
  clean: 'tinted:clean',
  keep: 'tinted:keep',
  undo: 'tinted:undo',
  allow: 'tinted:allow',
} as const;

/** Why the core could not help. */
export type ErrorReason = 'offline' | 'timeout';

/** Why the pill is red: the core, or a clipboard Tinted cannot read. */
export type ProtectionErrorReason = ErrorReason | 'clipboard';

export type ProtectionView =
  | { kind: 'on' }
  | { kind: 'off'; pausedSince: number }
  | { kind: 'error'; reason: ProtectionErrorReason };

export type RowAction = 'REDACT' | 'WARN' | 'BLOCK';

export interface FeedRow {
  id: string;
  ruleName: string;
  count: number;
  action: RowAction;
  source: string;
  at: number;
  status: RowStatus;
  /** Built from the rule id and fingerprint, so it is safe to show. Null until cleaned. */
  placeholder: string | null;
  canClean: boolean;
  canUndo: boolean;
  /** The user allowed this secret, so the core will not report it again. */
  allowed: boolean;
}

export type RowStatus = 'found' | 'cleaned' | 'autoCleaned';

export type PulseLevel = 'finding' | 'warn' | 'reminder';

export interface Pulse {
  seq: number;
  level: PulseLevel;
}

export interface Toast {
  seq: number;
  kind: 'found' | 'hidden';
  ruleName: string;
  count: number;
}

export interface Snapshot {
  protection: ProtectionView;
  hidden: number;
  hotkeyHint: string;
  policyId: string | null;
  ruleCount: number | null;
  feed: FeedRow[];
  today: { day: string; hidden: number; warnings: number };
  expanded: boolean;
  pulse: Pulse | null;
  toast: Toast | null;
}

export type EdgeState = 'on' | 'error';
export type EdgeEffect = 'sweep' | 'flash' | 'steady';

/** What one edge window plays. {@code rest} is the opacity it settles at when the effect ends. */
export interface EdgeCommand {
  state: EdgeState;
  effect: EdgeEffect;
  rest: number;
}

export interface TintedApi {
  toggleMode(): void;
  retry(): void;
  setExpanded(expanded: boolean): void;
  setPointerInside(inside: boolean): void;
  openAuditLog(): void;
  drag(deltaX: number): void;
  dragEnd(): void;
  clean(): void;
  keep(): void;
  undo(): void;
  /** Allow the secret of this row from now on. The renderer names the row, main knows the secret. */
  allow(rowId: string): void;
  onSnapshot(listener: (snapshot: Snapshot) => void): () => void;
  onEdge(listener: (command: EdgeCommand) => void): () => void;
}
