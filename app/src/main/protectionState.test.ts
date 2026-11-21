import { describe, expect, it } from 'vitest';
import {
  initialState,
  toSnapshot,
  transition,
  type AppState,
  type AuditEvent,
  type NewClipboardFinding,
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
    source: 'CLI',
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
        source: 'cli',
        at: T0,
        status: 'found',
        placeholder: null,
        canClean: false,
        canUndo: false,
        allowed: false,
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
  const NEW: NewClipboardFinding = { ...FINDING, action: 'REDACT' };
  const WARNED: NewClipboardFinding = {
    ruleId: 'generic-api-key',
    fingerprint: '0011223344556677',
    action: 'WARN',
  };
  const found = (state = up(), findings: NewClipboardFinding[] = [NEW], at = T0) =>
    transition(state, { type: 'clipboard-findings', findings, at });
  const cleaned = (state = found(), auto = false) =>
    transition(state, {
      type: 'clipboard-cleaned',
      findings: [FINDING],
      remaining: [],
      auto,
      at: T0,
    });

  it('adds a row of its own, offers Clean, and shows a toast', () => {
    const snapshot = view(found());

    expect(snapshot.feed).toHaveLength(1);
    expect(snapshot.feed[0]).toMatchObject({
      source: 'clipboard',
      action: 'REDACT',
      canClean: true,
      canUndo: false,
      status: 'found',
    });
    expect(snapshot.toast).toMatchObject({ kind: 'found', count: 1 });
    expect(snapshot.pulse?.level).toBe('finding');
    expect(snapshot.hidden).toBe(0);
  });

  it('does not count the event for the same clipboard check a second time', () => {
    const state = found();

    const next = transition(state, {
      type: 'audit',
      event: { id: 1, timestamp: 't', source: 'CLIPBOARD', action: 'REDACT', findings: [NEW] },
      at: T0,
    });

    expect(next).toBe(state);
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

  it('never calls a warning hidden when auto-clean leaves it in the clipboard', () => {
    const state = transition(found(up(), [NEW, WARNED]), {
      type: 'clipboard-cleaned',
      findings: [FINDING],
      remaining: [{ ruleId: WARNED.ruleId, fingerprint: WARNED.fingerprint }],
      auto: true,
      at: T0,
    });

    const snapshot = view(state);
    expect(snapshot.hidden).toBe(1);
    const warned = snapshot.feed.find((row) => row.action === 'WARN');
    expect(warned).toMatchObject({ status: 'found', canClean: true, canUndo: false });
    const key = snapshot.feed.find((row) => row.action === 'REDACT');
    expect(key).toMatchObject({ status: 'autoCleaned', canUndo: true });
  });

  it('after undo: back to found, uncounted by what was cleaned, and Clean again', () => {
    const remaining = [{ ruleId: WARNED.ruleId, fingerprint: WARNED.fingerprint }];
    const state = transition(found(up(), [NEW, WARNED]), {
      type: 'clipboard-cleaned',
      findings: [FINDING],
      remaining,
      auto: true,
      at: T0,
    });

    const snapshot = view(
      transition(state, { type: 'clipboard-undone', findings: [FINDING, ...remaining] }),
    );

    expect(snapshot.hidden).toBe(0);
    expect(snapshot.feed.every((row) => row.canClean && row.status === 'found')).toBe(true);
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
    expect(snapshot.feed[0]?.count).toBe(2);
  });

  it('keeps toast numbers rising, so a later toast is never taken for a dismissed one', () => {
    const first = found();
    const settled = transition(first, { type: 'clipboard-settled' });
    const second = found(settled);

    expect(settled.toast).toBeNull();
    expect(second.toast?.seq).toBeGreaterThan(first.toast?.seq ?? 0);
  });

  it('leaves what happened on an old row alone when the same secret comes back later', () => {
    const later = T0 + 120_000;
    const state = found(cleaned(), [NEW], later);

    const [newest, older] = view(state).feed;
    expect(newest).toMatchObject({ status: 'found', canClean: true });
    expect(older).toMatchObject({ status: 'cleaned', canClean: false, canUndo: false });
    expect(older?.placeholder).toContain('[[TINT:');
  });

  it('does not mark an old kept row as cleaned when the secret is cleaned later', () => {
    const later = T0 + 120_000;
    const kept = transition(found(), { type: 'clipboard-settled' });
    const state = transition(found(kept, [NEW], later), {
      type: 'clipboard-cleaned',
      findings: [FINDING],
      remaining: [],
      auto: false,
      at: later,
    });

    const [newest, older] = view(state).feed;
    expect(newest?.status).toBe('cleaned');
    expect(older?.status).toBe('found');
  });

  it('an allowed secret: marked, no longer cleanable, and the toast goes when nothing is left', () => {
    const state = transition(found(), {
      type: 'allowed',
      fingerprint: FINDING.fingerprint,
      remaining: [],
    });

    const snapshot = view(state);
    expect(snapshot.feed[0]).toMatchObject({ allowed: true, canClean: false, canUndo: false });
    expect(snapshot.toast).toBeNull();
    expect(snapshot.hidden).toBe(0);
  });

  it('allowing one secret keeps the toast and Clean for the others', () => {
    const remaining = [{ ruleId: WARNED.ruleId, fingerprint: WARNED.fingerprint }];
    const state = transition(found(up(), [NEW, WARNED]), {
      type: 'allowed',
      fingerprint: FINDING.fingerprint,
      remaining,
    });

    const snapshot = view(state);
    expect(snapshot.toast?.kind).toBe('found');
    expect(snapshot.feed.find((row) => row.action === 'WARN')?.canClean).toBe(true);
    expect(snapshot.feed.find((row) => row.action === 'REDACT')).toMatchObject({
      allowed: true,
      canClean: false,
    });
  });

  it('names how many secrets a toast is about', () => {
    const named = transition(up(), { type: 'rules', names: { r: 'Short name' } });

    const state = found(named, [
      { ruleId: 'r', fingerprint: 'a', action: 'REDACT' },
      { ruleId: 'r', fingerprint: 'b', action: 'REDACT' },
    ]);

    expect(view(state).toast).toMatchObject({ ruleName: 'Short name', count: 2 });
  });

  it('starts the totals of a new day at zero but keeps the session count', () => {
    const nextDay = new Date(2026, 10, 2, 9, 0, 0).getTime();
    const state = transition(cleaned(), {
      type: 'clipboard-cleaned',
      findings: [{ ...FINDING, fingerprint: 'other' }],
      remaining: [],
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
      'allowed',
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
