import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { EdgeCommand, Snapshot } from '../shared/ipc';
import { AppController } from './appController';
import type { CoreClient, Health, Status } from './coreClient';
import { CoreRequestError } from './coreClient';
import type { AuditEvent } from './protectionState';
import { DEFAULT_SETTINGS, type Settings } from './settings';

vi.mock('./log', () => ({ logEvent: vi.fn(), errorName: () => 'Error' }));

const T0 = new Date(2026, 10, 1, 12, 0, 0).getTime();
const STATUS: Status = {
  mode: 'ON',
  policyId: 'default',
  ruleCount: 218,
  maxInputBytes: 1048576,
  allowlistSize: 0,
};
const health = (mode: 'ON' | 'OFF'): Health => ({ mode, version: '1' });

const EVENT: AuditEvent = {
  id: 1,
  timestamp: '2026-11-01T12:00:00Z',
  source: 'CLI',
  action: 'REDACT',
  findings: [{ ruleId: 'aws-access-key-id', fingerprint: 'fp', action: 'REDACT' }],
};

function setup(settings: Partial<Settings> = {}, readSettings: () => Settings | null = () => null) {
  const snapshots: Snapshot[] = [];
  const edges: EdgeCommand[] = [];
  const saved: Settings[] = [];
  const controller = new AppController({
    settings: { ...DEFAULT_SETTINGS, ...settings },
    readSettings,
    saveSettings: (s) => saved.push(s),
    hotkeyHint: '⌘⇧E',
    render: (_state, snapshot) => snapshots.push(snapshot),
    playEdge: (command) => edges.push(command),
    now: () => Date.now(),
  });
  let emit: (event: AuditEvent) => void = () => undefined;
  const setMode = vi.fn((mode: 'ON' | 'OFF') => Promise.resolve({ ...STATUS, mode }));
  const streamEvents = vi.fn(
    (signal: AbortSignal, onEvent: (event: AuditEvent) => void) =>
      new Promise<void>((resolve) => {
        emit = onEvent;
        signal.addEventListener('abort', () => resolve());
      }),
  );
  const ruleNames = vi.fn(() => Promise.resolve({ 'aws-access-key-id': 'AWS access key' }));
  const client = {
    health: vi.fn(),
    status: vi.fn(() => Promise.resolve(STATUS)),
    ruleNames,
    setMode,
    shutdown: vi.fn(),
    streamEvents,
  } as unknown as CoreClient;
  const last = () => snapshots[snapshots.length - 1];
  return {
    controller,
    client,
    setMode,
    ruleNames,
    streamEvents,
    snapshots,
    edges,
    saved,
    last,
    emit: (event: AuditEvent) => emit(event),
  };
}

beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(T0);
});

afterEach(() => {
  vi.useRealTimers();
});

describe('mode', () => {
  it('toggles through the core and persists after it answers', async () => {
    const t = setup();
    t.controller.onCoreUp(t.client);

    t.controller.toggleMode();
    expect(t.saved).toEqual([]);
    await vi.advanceTimersByTimeAsync(0);

    expect(t.setMode).toHaveBeenCalledWith('OFF');
    expect(t.last()?.protection.kind).toBe('off');
    expect(t.saved[t.saved.length - 1]?.mode).toBe('OFF');
  });

  it('shows ERROR and changes nothing when toggled while the core is down', async () => {
    const t = setup();
    t.controller.onCoreLost('offline');

    t.controller.toggleMode();
    await vi.advanceTimersByTimeAsync(0);

    expect(t.setMode).not.toHaveBeenCalled();
    expect(t.last()?.protection.kind).toBe('error');
    expect(t.saved).toEqual([]);
  });

  it('shows ERROR when the core fails the toggle, and keeps the old mode', async () => {
    const t = setup();
    t.controller.onCoreUp(t.client);
    t.setMode.mockRejectedValueOnce(new CoreRequestError('/v1/mode', 'timeout', 'timed out'));

    t.controller.toggleMode();
    await vi.advanceTimersByTimeAsync(0);

    expect(t.last()?.protection).toEqual({ kind: 'error', reason: 'timeout' });
    expect(t.saved).toEqual([]);

    t.controller.onCoreHealthy(t.client, health('ON'));
    expect(t.last()?.protection.kind).toBe('on');
  });

  it('ignores a second toggle while the first is on its way', async () => {
    const t = setup();
    t.controller.onCoreUp(t.client);

    t.controller.toggleMode();
    t.controller.toggleMode();
    await vi.advanceTimersByTimeAsync(0);

    expect(t.setMode).toHaveBeenCalledTimes(1);
  });

  it('restores a paused mode on a core that started ON, without touching the settings', async () => {
    const t = setup({ mode: 'OFF' });
    t.controller.onCoreUp(t.client);

    t.controller.onCoreHealthy(t.client, health('ON'));
    await vi.advanceTimersByTimeAsync(0);

    expect(t.setMode).toHaveBeenCalledWith('OFF');
    expect(t.last()?.protection.kind).toBe('off');
    expect(t.saved).toEqual([]);
  });

  it('tells a restarted core about the mode after a crash', async () => {
    const t = setup();
    t.controller.onCoreUp(t.client);
    t.controller.toggleMode();
    await vi.advanceTimersByTimeAsync(0);
    t.setMode.mockClear();

    t.controller.onCoreLost('offline');
    expect(t.last()?.protection.kind).toBe('error');
    t.controller.onCoreUp(t.client);
    t.controller.onCoreHealthy(t.client, health('ON'));
    await vi.advanceTimersByTimeAsync(0);

    expect(t.setMode).toHaveBeenCalledWith('OFF');
    expect(t.last()?.protection.kind).toBe('off');
  });

  it('sends nothing when the core already has the right mode', async () => {
    const t = setup();
    t.controller.onCoreUp(t.client);

    t.controller.onCoreHealthy(t.client, health('ON'));
    await vi.advanceTimersByTimeAsync(0);

    expect(t.setMode).not.toHaveBeenCalled();
  });
});

describe('core info and events', () => {
  it('loads the policy and rule names when the core comes up', async () => {
    const t = setup();

    t.controller.onCoreUp(t.client);
    await vi.advanceTimersByTimeAsync(0);

    expect(t.last()).toMatchObject({ policyId: 'default', ruleCount: 218 });
  });

  it('turns stream events into feed rows and stops the stream when the core is lost', async () => {
    const t = setup();
    t.controller.onCoreUp(t.client);
    await vi.advanceTimersByTimeAsync(0);

    t.emit(EVENT);

    expect(t.last()?.feed[0]?.ruleName).toBe('AWS access key');
    const signal = t.streamEvents.mock.calls[0]?.[0];
    expect(signal?.aborted).toBe(false);
    t.controller.onCoreLost('offline');
    expect(signal?.aborted).toBe(true);
  });

  it('reconnects a stream that ended while the core is fine', async () => {
    const t = setup();
    t.streamEvents.mockImplementationOnce(() => Promise.reject(new Error('reset')));
    t.controller.onCoreUp(t.client);

    await vi.advanceTimersByTimeAsync(1000);

    expect(t.streamEvents).toHaveBeenCalledTimes(2);
    t.controller.dispose();
  });
});

describe('edge glow', () => {
  it('sweeps when the core first comes up, red when it fails first', () => {
    const up = setup();
    up.controller.onCoreUp(up.client);
    expect(up.edges[0]?.effect).toBe('sweep');

    const down = setup();
    down.controller.onCoreLost('offline');
    expect(down.edges[0]).toMatchObject({ state: 'error', effect: 'steady' });
  });

  it('flashes on a finding, and the setting is saved and applied at once', async () => {
    const t = setup();
    t.controller.onCoreUp(t.client);
    await vi.advanceTimersByTimeAsync(0);

    t.emit(EVENT);
    expect(t.edges[t.edges.length - 1]?.effect).toBe('flash');

    t.controller.setEdgeGlow('persistent');
    expect(t.edges[t.edges.length - 1]).toEqual({ state: 'on', effect: 'steady', rest: 0.45 });
    expect(t.saved[t.saved.length - 1]?.edgeGlow).toBe('persistent');
  });
});

describe('paused reminder', () => {
  it('pulses once after 20 minutes paused', async () => {
    const t = setup();
    t.controller.onCoreUp(t.client);
    t.controller.toggleMode();
    await vi.advanceTimersByTimeAsync(20 * 60_000 - 1);
    expect(t.last()?.pulse).toBeNull();

    await vi.advanceTimersByTimeAsync(1);
    expect(t.last()?.pulse?.level).toBe('reminder');

    const seq = t.last()?.pulse?.seq;
    await vi.advanceTimersByTimeAsync(60 * 60_000);
    expect(t.last()?.pulse?.seq).toBe(seq);
  });

  it('does not fire after resuming, or when the setting is off', async () => {
    const resumed = setup();
    resumed.controller.onCoreUp(resumed.client);
    resumed.controller.toggleMode();
    await vi.advanceTimersByTimeAsync(0);
    resumed.controller.toggleMode();
    await vi.advanceTimersByTimeAsync(30 * 60_000);
    expect(resumed.last()?.pulse).toBeNull();

    const off = setup({ pausedReminder: false, mode: 'OFF' });
    off.controller.onCoreUp(off.client);
    await vi.advanceTimersByTimeAsync(30 * 60_000);
    expect(off.last()?.pulse).toBeNull();
  });
});

describe('core info retry', () => {
  it('loads the rule names again on a later health check when the first try failed', async () => {
    const t = setup();
    t.ruleNames.mockRejectedValueOnce(new Error('reset'));
    t.controller.onCoreUp(t.client);
    await vi.advanceTimersByTimeAsync(0);
    expect(t.last()?.policyId).toBeNull();

    t.controller.onCoreHealthy(t.client, health('ON'));
    await vi.advanceTimersByTimeAsync(0);

    expect(t.last()?.policyId).toBe('default');
    t.controller.onCoreHealthy(t.client, health('ON'));
    await vi.advanceTimersByTimeAsync(0);
    expect(t.ruleNames).toHaveBeenCalledTimes(2);
    t.controller.dispose();
  });
});

describe('clipboard sensor', () => {
  const FINDING = { ruleId: 'aws-access-key-id', fingerprint: 'fp' };
  const NEW_FINDING = { ...FINDING, action: 'REDACT' } as const;

  it('is active only while protected with the core up', async () => {
    const t = setup();
    expect(t.controller.sensorActive).toBe(false);

    t.controller.onCoreUp(t.client);
    expect(t.controller.sensorActive).toBe(true);

    t.controller.toggleMode();
    await vi.advanceTimersByTimeAsync(0);
    expect(t.controller.sensorActive).toBe(false);

    t.controller.toggleMode();
    await vi.advanceTimersByTimeAsync(0);
    t.controller.onCoreLost('offline');
    expect(t.controller.sensorActive).toBe(false);
    t.controller.dispose();
  });

  it('passes the limit from the core on to the sensor', async () => {
    const t = setup();
    t.controller.onCoreUp(t.client);
    await vi.advanceTimersByTimeAsync(0);

    expect(t.controller.current.maxInputBytes).toBe(1048576);
    t.controller.dispose();
  });

  it('counts a secret as hidden only once it is cleaned, and uncounts it on undo', () => {
    const t = setup();
    t.controller.onCoreUp(t.client);

    t.controller.sensorEvents.onFindings([NEW_FINDING]);
    expect(t.last()?.hidden).toBe(0);
    expect(t.last()?.toast).toMatchObject({ kind: 'found', count: 1 });

    t.controller.sensorEvents.onCleaned([FINDING], false, []);
    expect(t.last()?.hidden).toBe(1);
    expect(t.last()?.toast?.kind).toBe('hidden');

    t.controller.sensorEvents.onUndone([FINDING]);
    expect(t.last()?.hidden).toBe(0);
    expect(t.last()?.toast?.kind).toBe('found');
    t.controller.dispose();
  });

  it('flashes the edges for a finding in the clipboard', () => {
    const t = setup();
    t.controller.onCoreUp(t.client);

    t.controller.sensorEvents.onFindings([NEW_FINDING]);

    expect(t.edges[t.edges.length - 1]?.effect).toBe('flash');
    t.controller.dispose();
  });

  it('shows ERROR while the clipboard cannot be read, even with a healthy core', () => {
    const t = setup();
    t.controller.onCoreUp(t.client);

    t.controller.sensorEvents.onReadFailing(true);
    t.controller.onCoreHealthy(t.client, health('ON'));
    expect(t.last()?.protection).toEqual({ kind: 'error', reason: 'clipboard' });
    expect(t.edges[t.edges.length - 1]?.state).toBe('error');

    t.controller.sensorEvents.onReadFailing(false);
    expect(t.last()?.protection.kind).toBe('on');
    t.controller.dispose();
  });

  it('shows ERROR when a check fails, and recovers on the next health check', () => {
    const t = setup();
    t.controller.onCoreUp(t.client);

    t.controller.sensorEvents.onCheckFailed('timeout');
    expect(t.last()?.protection).toEqual({ kind: 'error', reason: 'timeout' });

    t.controller.onCoreHealthy(t.client, health('ON'));
    expect(t.last()?.protection.kind).toBe('on');
    t.controller.dispose();
  });

  it('looks a fingerprint up by row id, only while that secret is pending and not blocked', () => {
    const t = setup();
    t.controller.onCoreUp(t.client);
    t.controller.sensorEvents.onFindings([NEW_FINDING]);
    const rowId = t.last()?.feed[0]?.id ?? '';
    expect(t.controller.fingerprintOf(rowId)).toBe(FINDING.fingerprint);
    expect(t.controller.fingerprintOf('row-999')).toBeNull();

    t.controller.sensorEvents.onSettled();
    expect(t.controller.fingerprintOf(rowId)).toBeNull();

    t.controller.sensorEvents.onFindings([
      { ...NEW_FINDING, fingerprint: 'fp-block', action: 'BLOCK' },
    ]);
    const blocked = t.last()?.feed[0]?.id ?? '';
    expect(t.controller.fingerprintOf(blocked)).toBeNull();
    t.controller.dispose();
  });

  it('saves the auto-clean choice', () => {
    const t = setup();

    t.controller.setAutoClean(true);

    expect(t.saved[t.saved.length - 1]?.autoClean).toBe(true);
    t.controller.dispose();
  });
});

describe('settings', () => {
  it('keeps what the user edited in the file by hand when it saves a toggle', async () => {
    const onDisk: Settings = { ...DEFAULT_SETTINGS, hotkey: 'Alt+T', pausedReminder: false };
    const t = setup({}, () => onDisk);
    t.controller.onCoreUp(t.client);

    t.controller.toggleMode();
    await vi.advanceTimersByTimeAsync(0);

    expect(t.saved[t.saved.length - 1]).toMatchObject({
      mode: 'OFF',
      hotkey: 'Alt+T',
      pausedReminder: false,
    });
  });

  it('saves from memory when the file is missing or half edited', () => {
    const t = setup({ hotkey: 'Alt+T' }, () => null);

    t.controller.setShowPill(false);

    expect(t.saved[0]).toMatchObject({ hotkey: 'Alt+T', showPill: false });
  });

  it('saves the pill offset per display and the show-pill choice', () => {
    const t = setup();

    t.controller.setPillOffset('7', 40);
    t.controller.setShowPill(false);

    expect(t.saved[t.saved.length - 1]).toMatchObject({
      pillOffsets: { '7': 40 },
      showPill: false,
    });
  });
});
