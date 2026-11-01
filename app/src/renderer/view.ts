import { assertNever } from '../shared/assertNever';
import { localDay } from '../shared/day';
import { t } from '../shared/i18n';
import type { FeedRow, Snapshot } from '../shared/ipc';

// Turns a snapshot into the words on screen. No DOM, so it runs in plain tests.

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

export function formatPaused(ms: number): string {
  if (ms < MINUTE) {
    return t('duration.underMinute');
  }
  if (ms < HOUR) {
    return t('duration.minutes', { n: Math.floor(ms / MINUTE) });
  }
  return t('duration.hours', { n: Math.floor(ms / HOUR) });
}

export function formatAge(ms: number): string {
  if (ms < MINUTE) {
    return t('time.now');
  }
  if (ms < HOUR) {
    return t('time.minutes', { n: Math.floor(ms / MINUTE) });
  }
  if (ms < DAY) {
    return t('time.hours', { n: Math.floor(ms / HOUR) });
  }
  return t('time.days', { n: Math.floor(ms / DAY) });
}

export interface PillView {
  state: Snapshot['protection']['kind'];
  label: string;
  meta: string;
  hint: string;
  showRetry: boolean;
  /** Spoken by VoiceOver and shown on the panel's Pause button. */
  toggleLabel: string;
}

export function pillView(snapshot: Snapshot, now: number): PillView {
  const { protection, hidden, hotkeyHint } = snapshot;
  switch (protection.kind) {
    case 'on':
      return {
        state: 'on',
        label: t('state.on'),
        meta: hidden > 0 ? t('meta.hidden', { n: hidden }) : '',
        hint: hotkeyHint,
        showRetry: false,
        toggleLabel: t('action.pause'),
      };
    case 'off':
      return {
        state: 'off',
        label: t('state.off'),
        meta: t('meta.paused', { duration: formatPaused(now - protection.pausedSince) }),
        hint: hotkeyHint,
        showRetry: false,
        toggleLabel: t('action.resume'),
      };
    case 'error':
      return {
        state: 'error',
        label: t('state.error'),
        meta: t(protection.reason === 'timeout' ? 'error.timeout' : 'error.offline'),
        hint: '',
        showRetry: true,
        toggleLabel: t('action.pause'),
      };
    default:
      return assertNever(protection);
  }
}

export function panelSubheader(snapshot: Snapshot): string {
  return snapshot.policyId !== null && snapshot.ruleCount !== null
    ? t('panel.subheader', { policy: snapshot.policyId, rules: snapshot.ruleCount })
    : '';
}

/** Checks the day here, because nothing in main changes at midnight until the next finding. */
export function footerToday(snapshot: Snapshot, now: number): string {
  const current = snapshot.today.day === localDay(now);
  const hidden = current ? snapshot.today.hidden : 0;
  const warnings = current ? snapshot.today.warnings : 0;
  return t('footer.today', {
    hidden,
    warnings: t(warnings === 1 ? 'footer.warning' : 'footer.warnings', { n: warnings }),
  });
}

export interface RowView {
  id: string;
  action: 'redact' | 'warn' | 'block';
  title: string;
  count: string;
  source: string;
  age: string;
  outcome: string;
}

export function rowView(row: FeedRow, now: number): RowView {
  return {
    id: row.id,
    action: row.action === 'WARN' ? 'warn' : row.action === 'BLOCK' ? 'block' : 'redact',
    title: row.ruleName,
    count: `×${row.count}`,
    source: row.source,
    age: formatAge(now - row.at),
    // Nothing cleans the clipboard before the sensor arrives, so nothing else would be true yet.
    outcome: t('row.warnOnly'),
  };
}

/** What VoiceOver says for the newest finding, and the words it may use. */
export function announcement(snapshot: Snapshot): string {
  const newest = snapshot.feed[0];
  return newest ? t('announce.finding', { ruleName: newest.ruleName }) : '';
}
