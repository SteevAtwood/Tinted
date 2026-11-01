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
    findings: fingerprints.map((fingerprint) => ({ ruleId, fingerprint })),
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
  it('adds a row for a REDACT event with the short rule name', () => {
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
      },
    ]);
    expect(view(state).hidden).toBe(1);
    expect(view(state).pulse).toEqual({ seq: 1, level: 'finding' });
  });

  it('shows the rule id until the name table arrives, then the name', () => {
    const state = transition(up(), { type: 'audit', event: audit('REDACT'), at: T0 });
    expect(view(state).feed[0]?.ruleName).toBe('aws-access-key-id');

    const named = transition(state, { type: 'rules', names: { 'aws-access-key-id': 'AWS key' } });

    expect(view(named).feed[0]?.ruleName).toBe('AWS key');
  });

  it('ignores ALLOW events and events without findings', () => {
    const start = up();

    expect(transition(start, { type: 'audit', event: audit('ALLOW'), at: T0 })).toBe(start);
    expect(transition(start, { type: 'audit', event: audit('REDACT', []), at: T0 })).toBe(start);
  });

  it('counts WARN as a warning, with its own pulse, and not as hidden', () => {
    const state = transition(up(), { type: 'audit', event: audit('WARN'), at: T0 });

    expect(view(state).hidden).toBe(0);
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
    expect(view(state).hidden).toBe(3);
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

  it('starts the totals of a new day at zero but keeps the session count', () => {
    const nextDay = new Date(2026, 10, 2, 9, 0, 0).getTime();
    let state = transition(up(), { type: 'audit', event: audit('REDACT', ['a']), at: T0 });
    state = transition(state, { type: 'audit', event: audit('REDACT', ['b']), at: nextDay });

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
      'today',
    ]);
    expect(Object.keys(snapshot.feed[0] ?? {}).sort()).toEqual([
      'action',
      'at',
      'count',
      'id',
      'ruleName',
      'source',
    ]);
  });
});
