import { describe, expect, it } from 'vitest';
import { localDay } from '../shared/day';
import type { FeedRow, Snapshot } from '../shared/ipc';
import {
  announcement,
  footerToday,
  formatAge,
  formatPaused,
  panelSubheader,
  pillView,
  rowView,
  toastView,
} from './view';

const NOW = 1_000_000_000;

const SNAPSHOT: Snapshot = {
  protection: { kind: 'on' },
  hidden: 0,
  hotkeyHint: '⌘⇧E',
  policyId: 'default',
  ruleCount: 218,
  feed: [],
  today: { day: localDay(NOW), hidden: 0, warnings: 0 },
  expanded: false,
  pulse: null,
  toast: null,
};

const ROW: FeedRow = {
  id: 'row-1',
  ruleName: 'AWS access key',
  count: 2,
  action: 'REDACT',
  source: 'clipboard',
  at: NOW - 120_000,
  status: 'found',
  placeholder: null,
  canClean: true,
  canUndo: false,
  allowed: false,
};

describe('pill words', () => {
  it('reads Protected with the count once something is hidden', () => {
    expect(pillView(SNAPSHOT, NOW)).toMatchObject({
      state: 'on',
      label: 'Protected',
      meta: '',
      hint: '⌘⇧E',
      showRetry: false,
    });
    expect(pillView({ ...SNAPSHOT, hidden: 3 }, NOW).meta).toBe('3 hidden');
  });

  it('reads Paused with how long', () => {
    const paused = { kind: 'off', pausedSince: NOW - 12 * 60_000 } as const;

    expect(pillView({ ...SNAPSHOT, protection: paused }, NOW)).toMatchObject({
      label: 'Paused',
      meta: '12 min',
      toggleLabel: 'Resume',
    });
  });

  it('reads Not protected with the reason and offers Retry instead of the hotkey', () => {
    const offline = pillView(
      { ...SNAPSHOT, protection: { kind: 'error', reason: 'offline' } },
      NOW,
    );
    const timeout = pillView(
      { ...SNAPSHOT, protection: { kind: 'error', reason: 'timeout' } },
      NOW,
    );

    expect(offline).toMatchObject({ label: 'Not protected', meta: 'core offline', hint: '' });
    expect(offline.showRetry).toBe(true);
    expect(timeout.meta).toBe('core not responding');
    expect(
      pillView({ ...SNAPSHOT, protection: { kind: 'error', reason: 'clipboard' } }, NOW).meta,
    ).toBe('cannot read clipboard');
  });
});

describe('durations', () => {
  it('formats the paused time', () => {
    expect(formatPaused(5000)).toBe('<1 min');
    expect(formatPaused(60_000)).toBe('1 min');
    expect(formatPaused(2 * 3_600_000)).toBe('2 h');
  });

  it('formats the age of a row', () => {
    expect(formatAge(1000)).toBe('now');
    expect(formatAge(120_000)).toBe('2m');
    expect(formatAge(3_600_000)).toBe('1h');
    expect(formatAge(2 * 86_400_000)).toBe('2d');
  });
});

describe('panel words', () => {
  it('names the policy, rules, and sensor once known', () => {
    expect(panelSubheader(SNAPSHOT)).toBe('Policy: default · 218 rules · clipboard');
    expect(panelSubheader({ ...SNAPSHOT, policyId: null, ruleCount: null })).toBe('');
  });

  it('counts warnings in the right number', () => {
    const today = { day: localDay(NOW), hidden: 4, warnings: 1 };

    expect(footerToday({ ...SNAPSHOT, today }, NOW)).toBe('Today: 4 hidden · 1 warning');
    expect(footerToday(SNAPSHOT, NOW)).toBe('Today: 0 hidden · 0 warnings');
  });

  it('starts at zero after midnight, before any new finding arrives', () => {
    const today = { day: localDay(NOW), hidden: 4, warnings: 1 };

    expect(footerToday({ ...SNAPSHOT, today }, NOW + 2 * 86_400_000)).toBe(
      'Today: 0 hidden · 0 warnings',
    );
  });

  it('describes a row and does not claim a clean that has not happened', () => {
    expect(rowView(ROW, NOW)).toEqual({
      id: 'row-1',
      action: 'redact',
      title: 'AWS access key',
      count: '×2',
      source: 'clipboard',
      age: '2m',
      outcome: 'Not changed',
      placeholder: null,
      canClean: true,
      canUndo: false,
      canAllow: true,
    });
    expect(rowView({ ...ROW, action: 'WARN' }, NOW).action).toBe('warn');
    expect(rowView({ ...ROW, action: 'BLOCK' }, NOW).action).toBe('block');
  });

  it('says so for an allowed secret, and offers nothing more for it', () => {
    const view = rowView({ ...ROW, allowed: true, canClean: false }, NOW);

    expect(view.outcome).toBe('Allowed · will not be reported again');
    expect(view.canAllow).toBe(false);
    expect(view.canClean).toBe(false);
  });

  it('offers Allow this only while the secret is still reported', () => {
    expect(rowView({ ...ROW, canClean: false }, NOW).canAllow).toBe(false);
    expect(rowView({ ...ROW, action: 'BLOCK' }, NOW).canAllow).toBe(false);
  });

  it('shows the placeholder of a secret the user cleaned', () => {
    const placeholder = '[[TINT:AWS_ACCESS_KEY_ID:abcdef]]';
    const view = rowView({ ...ROW, status: 'cleaned', placeholder, canClean: false }, NOW);

    expect(view).toMatchObject({ outcome: 'Cleaned · ', placeholder, canClean: false });
  });

  it('says so when a secret was cleaned automatically', () => {
    const view = rowView({ ...ROW, status: 'autoCleaned', canClean: false, canUndo: true }, NOW);

    expect(view).toMatchObject({
      outcome: 'Clipboard cleaned automatically',
      placeholder: null,
      canUndo: true,
    });
  });
});

describe('toast', () => {
  const toast = (kind: 'found' | 'hidden', count = 1): Snapshot => ({
    ...SNAPSHOT,
    toast: { seq: 4, kind, ruleName: 'AWS access key', count },
  });

  it('is absent without a toast', () => {
    expect(toastView(SNAPSHOT)).toBeNull();
    expect(announcement(SNAPSHOT)).toBe('');
  });

  it('offers Clean for a secret in the clipboard', () => {
    expect(toastView(toast('found'))).toEqual({
      seq: 4,
      text: 'AWS access key found',
      action: 'clean',
      actionLabel: 'Clean',
    });
  });

  it('offers Undo after a clean', () => {
    expect(toastView(toast('hidden'))).toMatchObject({
      text: 'AWS access key hidden',
      action: 'undo',
      actionLabel: 'Undo',
    });
  });

  it('counts when there are several', () => {
    expect(toastView(toast('found', 3))?.text).toBe('3 secrets found');
    expect(toastView(toast('hidden', 3))?.text).toBe('3 secrets hidden');
  });

  it('is what VoiceOver says', () => {
    expect(announcement(toast('hidden'))).toBe('AWS access key hidden');
  });
});
