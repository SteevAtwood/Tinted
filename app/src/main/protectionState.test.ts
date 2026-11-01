import { describe, expect, it } from 'vitest';
import {
  initialState,
  toSnapshot,
  transition,
  type AppState,
  type AuditEvent,
} from './protectionState';

const T0 = new Date(2026, 10, 1, 12, 0, 0).getTime();

const up = (mode: 'ON' | 'OFF' = 'ON'): AppState =>
  transition(initialState(mode, T0), { type: 'core-up' });

function audit(
  action: AuditEvent['action'],
  fingerprints: string[] = ['fp-a'],
  ruleId = 'aws-access-key-id',
): AuditEvent {
  return {
    id: 1,
    timestamp: '2026-11-01T12:00:00Z',
    source: 'CLIPBOARD',
    action,
    findings: fingerprints.map((fingerprint) => ({ ruleId, fingerprint, action })),
  };
}

const view = (state: AppState) => toSnapshot(state, '⌘⇧E');

describe('protection state', () => {
  it('stays unsettled until the first start of the core ends either way', () => {
    const start = initialState('ON', T0);

    expect(start.settled).toBe(false);
    expect(transition(start, { type: 'core-up' }).settled).toBe(true);
    expect(transition(start, { type: 'core-lost', reason: 'offline' }).settled).toBe(true);
  });

  it('shows the mode the user chose once the core is up', () => {
    expect(view(up('ON')).protection).toEqual({ kind: 'on' });
    expect(view(up('OFF')).protection).toEqual({ kind: 'off', pausedSince: T0 });
  });

  it('shows ERROR with the reason when the core is lost, in either mode', () => {
    for (const mode of ['ON', 'OFF'] as const) {
      const lost = transition(up(mode), { type: 'core-lost', reason: 'timeout' });

      expect(view(lost).protection).toEqual({ kind: 'error', reason: 'timeout' });
    }
  });

  it('returns to the chosen mode when the core recovers', () => {
    const lost = transition(up('OFF'), { type: 'core-lost', reason: 'offline' });

    expect(view(transition(lost, { type: 'core-up' })).protection.kind).toBe('off');
  });

  it('resets the paused time only when the mode really changes', () => {
    const later = T0 + 5000;
    const off = transition(up('ON'), { type: 'mode-changed', mode: 'OFF', at: later });

    expect(view(off).protection).toEqual({ kind: 'off', pausedSince: later });
    expect(transition(off, { type: 'mode-changed', mode: 'OFF', at: later + 9 })).toBe(off);
  });
});

describe('feed', () => {
  it('adds a row for a REDACT finding with the short rule name, and no count yet', () => {
    const named = transition(up(), { type: 'rules', names: { 'aws-access-key-id': 'AWS key' } });

    const state = transition(named, { type: 'audit', event: audit('REDACT'), at: T0 });

    expect(view(state).feed).toEqual([
      {
        id: 'row-1',
        ruleName: 'AWS key',
        count: 1,
        action: 'REDACT',
        source: 'clipboard',
        at: T0,
        status: 'found',
        placeholder: null,
        canClean: false,
        canUndo: false,
      },
    ]);
    expect(view(state).hidden).toBe(0);
    expect(view(state).pulse).toEqual({ seq: 1, level: 'finding' });
  });

  it('shows the rule id until the name table arrives, then the name', () => {
    const state = transition(up(), { type: 'audit', event: audit('REDACT'), at: T0 });
    expect(view(state).feed[0]?.ruleName).toBe('aws-access-key-id');

    const named = transition(state, { type: 'rules', names: { 'aws-access-key-id': 'AWS key' } });

    expect(view(named).feed[0]?.ruleName).toBe('AWS key');
  });

  it('ignores ALLOW findings and events without findings', () => {
    const start = up();

    expect(transition(start, { type: 'audit', event: audit('ALLOW'), at: T0 })).toBe(start);
    expect(transition(start, { type: 'audit', event: audit('REDACT', []), at: T0 })).toBe(start);
  });

  it('gives each finding of a mixed text its own action', () => {
    const event: AuditEvent = {
      ...audit('REDACT'),
      findings: [
        { ruleId: 'key', fingerprint: 'a', action: 'REDACT' },
        { ruleId: 'password', fingerprint: 'b', action: 'WARN' },
        { ruleId: 'low', fingerprint: 'c', action: 'ALLOW' },
      ],
    };

    const state = transition(up(), { type: 'audit', event, at: T0 });

    expect(view(state).feed.map((row) => row.action)).toEqual(['WARN', 'REDACT']);
    expect(view(state).today).toMatchObject({ hidden: 0, warnings: 1 });
    expect(view(state).pulse?.level).toBe('finding');
  });

  it('counts WARN as a warning, with its own pulse', () => {
    const state = transition(up(), { type: 'audit', event: audit('WARN'), at: T0 });

    expect(view(state).today).toMatchObject({ hidden: 0, warnings: 1 });
    expect(view(state).pulse?.level).toBe('warn');
  });

  it('groups the same fingerprint within 60 s into one row and moves it to the top', () => {
    let state = transition(up(), { type: 'audit', event: audit('REDACT', ['a']), at: T0 });
    state = transition(state, { type: 'audit', event: audit('REDACT', ['b']), at: T0 + 1000 });
    state = transition(state, { type: 'audit', event: audit('REDACT', ['a']), at: T0 + 60_000 });

    const feed = view(state).feed;
    expect(feed).toHaveLength(2);
    expect(feed[0]).toMatchObject({ id: 'row-1', count: 2, at: T0 + 60_000 });
  });

  it('starts a new row after the 60 s window', () => {
    let state = transition(up(), { type: 'audit', event: audit('REDACT', ['a']), at: T0 });
    state = transition(state, { type: 'audit', event: audit('REDACT', ['a']), at: T0 + 60_001 });

    expect(view(state).feed).toHaveLength(2);
  });

  it('groups repeats inside one event', () => {
    const state = transition(up(), { type: 'audit', event: audit('REDACT', ['a', 'a']), at: T0 });

    expect(view(state).feed).toHaveLength(1);
    expect(view(state).feed[0]?.count).toBe(2);
  });

  it('keeps at most 50 rows, newest first', () => {
    let state = up();
    for (let i = 0; i < 60; i++) {
      state = transition(state, { type: 'audit', event: audit('REDACT', [`fp${i}`]), at: T0 + i });
    }

    expect(view(state).feed).toHaveLength(50);
    expect(view(state).feed[0]?.at).toBe(T0 + 59);
  });
});

describe('clipboard', () => {
  const FINDING = { ruleId: 'aws-access-key-id', fingerprint: 'abcdef0123456789' };
  const withRow = () =>
    transition(up(), {
      type: 'audit',
      event: audit('REDACT', [FINDING.fingerprint]),
      at: T0,
    });
  const found = (state = withRow()) =>
    transition(state, { type: 'clipboard-findings', findings: [FINDING] });
  const cleaned = (state = found(), auto = false) =>
    transition(state, { type: 'clipboard-cleaned', findings: [FINDING], auto, at: T0 });

  it('offers Clean on the row of a secret in the clipboard, with a toast', () => {
    const snapshot = view(found());

    expect(snapshot.feed[0]).toMatchObject({ canClean: true, canUndo: false, status: 'found' });
    expect(snapshot.toast).toMatchObject({ kind: 'found', count: 1 });
  });

  it('marks the row whichever arrives first, the event or the finding', () => {
    const findingFirst = transition(up(), { type: 'clipboard-findings', findings: [FINDING] });
    const state = transition(findingFirst, {
      type: 'audit',
      event: audit('REDACT', [FINDING.fingerprint]),
      at: T0,
    });

    expect(view(state).feed[0]?.canClean).toBe(true);
  });

  it('stops offering Clean once the clipboard moved on, and drops the toast', () => {
    const snapshot = view(transition(found(), { type: 'clipboard-settled' }));

    expect(snapshot.feed[0]?.canClean).toBe(false);
    expect(snapshot.toast).toBeNull();
  });

  it('after a clean: counts it, shows the placeholder, and offers Undo', () => {
    const snapshot = view(cleaned());

    expect(snapshot.hidden).toBe(1);
    expect(snapshot.today).toMatchObject({ hidden: 1 });
    expect(snapshot.feed[0]).toMatchObject({
      status: 'cleaned',
      placeholder: '[[TINT:AWS_ACCESS_KEY_ID:abcdef]]',
      canClean: false,
      canUndo: true,
    });
    expect(snapshot.toast).toMatchObject({ kind: 'hidden' });
  });

  it('tells a clean done automatically apart', () => {
    expect(view(cleaned(found(), true)).feed[0]?.status).toBe('autoCleaned');
  });

  it('after undo: back to found, uncounted, and Clean again', () => {
    const snapshot = view(transition(cleaned(), { type: 'clipboard-undone', findings: [FINDING] }));

    expect(snapshot.hidden).toBe(0);
    expect(snapshot.feed[0]).toMatchObject({
      status: 'found',
      placeholder: null,
      canClean: true,
      canUndo: false,
    });
  });

  it('stops offering Undo when the window ends, and keeps the count', () => {
    const snapshot = view(transition(cleaned(), { type: 'undo-expired' }));

    expect(snapshot.feed[0]?.canUndo).toBe(false);
    expect(snapshot.hidden).toBe(1);
    expect(snapshot.toast).toBeNull();
  });

  it('a secret copied again is found again, not still cleaned', () => {
    const snapshot = view(found(cleaned()));

    expect(snapshot.feed[0]).toMatchObject({ status: 'found', canClean: true, canUndo: false });
  });

  it('names how many secrets a toast is about', () => {
    const named = transition(up(), { type: 'rules', names: { r: 'Short name' } });

    const state = transition(named, {
      type: 'clipboard-findings',
      findings: [
        { ruleId: 'r', fingerprint: 'a' },
        { ruleId: 'r', fingerprint: 'b' },
      ],
    });

    expect(view(state).toast).toMatchObject({ ruleName: 'Short name', count: 2 });
  });

  it('starts the totals of a new day at zero but keeps the session count', () => {
    const nextDay = new Date(2026, 10, 2, 9, 0, 0).getTime();
    let state = cleaned();
    state = transition(state, {
      type: 'clipboard-cleaned',
      findings: [{ ...FINDING, fingerprint: 'other' }],
      auto: false,
      at: nextDay,
    });

    expect(view(state).today).toMatchObject({ hidden: 1, warnings: 0 });
    expect(view(state).hidden).toBe(2);
  });
});

describe('snapshot', () => {
  it('carries exactly the agreed keys, so the renderer gets metadata only', () => {
    const state = transition(up(), { type: 'audit', event: audit('REDACT'), at: T0 });
    const snapshot = view(state);

    expect(Object.keys(snapshot).sort()).toEqual([
      'expanded',
      'feed',
      'hidden',
      'hotkeyHint',
      'policyId',
      'protection',
      'pulse',
      'ruleCount',
      'toast',
      'today',
    ]);
    expect(Object.keys(snapshot.feed[0] ?? {}).sort()).toEqual([
      'action',
      'at',
      'canClean',
      'canUndo',
      'count',
      'id',
      'placeholder',
      'ruleName',
      'source',
      'status',
    ]);
  });
});
