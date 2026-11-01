import { EventEmitter } from 'node:events';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { CoreClient, Health } from './coreClient';
import { CoreRequestError } from './coreClient';
import { backoffDelay, CoreProcess, type CoreChild } from './coreProcess';
import type { DaemonInfo } from './daemonFile';
import { logEvent } from './log';

vi.mock('./log', () => ({
  logEvent: vi.fn(),
  errorName: () => 'Error',
}));

class FakeChild extends EventEmitter implements CoreChild {
  readonly signals: string[] = [];

  constructor(readonly pid: number | undefined) {
    super();
  }

  kill(signal: NodeJS.Signals): void {
    this.signals.push(signal);
    if (signal === 'SIGKILL') {
      queueMicrotask(() => this.emit('exit', null));
    }
  }
}

const HEALTH: Health = { mode: 'ON', version: '1' };
const TOKEN = 'TOKEN-CANARY';

function setup() {
  const children: FakeChild[] = [];
  const health = vi.fn<() => Promise<Health>>().mockResolvedValue(HEALTH);
  const shutdownRequest = vi.fn<() => Promise<void>>().mockResolvedValue();
  const client = { health, shutdown: shutdownRequest } as unknown as CoreClient;
  const readDaemonFile = vi.fn<(pid: number) => Promise<DaemonInfo | null>>((pid) =>
    Promise.resolve({ port: 1, token: TOKEN, pid, version: '1' }),
  );
  const onUp = vi.fn();
  const onHealthy = vi.fn();
  const onLost = vi.fn();
  const spawn = vi.fn(() => {
    const child = new FakeChild(1000 + children.length);
    children.push(child);
    return child;
  });
  const core = new CoreProcess(
    { spawn, readDaemonFile, createClient: () => client },
    { onUp, onHealthy, onLost },
  );
  return {
    core,
    children,
    health,
    shutdownRequest,
    readDaemonFile,
    onUp,
    onHealthy,
    onLost,
    spawn,
  };
}

const child = (children: FakeChild[], index: number): FakeChild => {
  const found = children[index];
  if (!found) {
    throw new Error(`no child ${index}`);
  }
  return found;
};

beforeEach(() => {
  vi.useFakeTimers();
});

afterEach(() => {
  vi.useRealTimers();
  vi.mocked(logEvent).mockClear();
});

describe('backoffDelay', () => {
  it('waits 1, 2, and 5 s, then every 30 s', () => {
    expect([0, 1, 2, 3, 9].map(backoffDelay)).toEqual([1000, 2000, 5000, 30_000, 30_000]);
  });
});

describe('core process', () => {
  it('reports up once the file and health check pass', async () => {
    const t = setup();

    t.core.start();
    await vi.advanceTimersByTimeAsync(0);

    expect(t.readDaemonFile).toHaveBeenCalledWith(1000);
    expect(t.onUp).toHaveBeenCalledTimes(1);
    expect(t.onLost).not.toHaveBeenCalled();
  });

  it('waits for the file of this child and polls for it', async () => {
    const t = setup();
    t.readDaemonFile.mockResolvedValueOnce(null).mockResolvedValueOnce(null);

    t.core.start();
    await vi.advanceTimersByTimeAsync(150);
    expect(t.onUp).not.toHaveBeenCalled();

    await vi.advanceTimersByTimeAsync(100);
    expect(t.onUp).toHaveBeenCalledTimes(1);
  });

  it('gives up after the budget, reports not responding, and kills the child', async () => {
    const t = setup();
    t.readDaemonFile.mockResolvedValue(null);

    t.core.start();
    await vi.advanceTimersByTimeAsync(5200);

    expect(t.onLost).toHaveBeenCalledWith('timeout');
    expect(child(t.children, 0).signals).toContain('SIGKILL');
  });

  it('checks health every 2 s', async () => {
    const t = setup();
    t.core.start();
    await vi.advanceTimersByTimeAsync(0);
    t.health.mockClear();

    await vi.advanceTimersByTimeAsync(6000);

    expect(t.health).toHaveBeenCalledTimes(3);
  });

  it('reports lost at once when the child exits, and restarts after the backoff', async () => {
    const t = setup();
    t.core.start();
    await vi.advanceTimersByTimeAsync(0);

    child(t.children, 0).emit('exit', 137);

    expect(t.onLost).toHaveBeenCalledWith('offline');
    expect(t.spawn).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(999);
    expect(t.spawn).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);
    expect(t.spawn).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(0);
    expect(t.onUp).toHaveBeenCalledTimes(2);
  });

  it('lengthens the backoff across failed starts and resets it after a good one', async () => {
    const t = setup();
    t.readDaemonFile.mockResolvedValue(null);
    t.core.start();

    child(t.children, 0).emit('exit', 1);
    await vi.advanceTimersByTimeAsync(1000);
    expect(t.spawn).toHaveBeenCalledTimes(2);

    child(t.children, 1).emit('exit', 1);
    await vi.advanceTimersByTimeAsync(1999);
    expect(t.spawn).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(1);
    expect(t.spawn).toHaveBeenCalledTimes(3);

    t.readDaemonFile.mockImplementation((pid) =>
      Promise.resolve({ port: 1, token: TOKEN, pid, version: '1' }),
    );
    await vi.advanceTimersByTimeAsync(100);
    child(t.children, 2).emit('exit', 137);
    await vi.advanceTimersByTimeAsync(1000);
    expect(t.spawn).toHaveBeenCalledTimes(4);
  });

  it('treats a spawn error as a lost core', async () => {
    const t = setup();
    t.spawn.mockImplementationOnce(() => {
      const failed = new FakeChild(undefined);
      queueMicrotask(() => failed.emit('error', new Error('spawn java ENOENT')));
      t.children.push(failed);
      return failed;
    });

    t.core.start();
    await vi.advanceTimersByTimeAsync(0);

    expect(t.onLost).toHaveBeenCalledWith('offline');
    await vi.advanceTimersByTimeAsync(1000);
    expect(t.spawn).toHaveBeenCalledTimes(2);
  });

  it('reports the reason of a failed health check and recovers when it passes', async () => {
    const t = setup();
    t.core.start();
    await vi.advanceTimersByTimeAsync(0);

    t.health.mockRejectedValueOnce(new CoreRequestError('/v1/health', 'timeout', 'timed out'));
    await vi.advanceTimersByTimeAsync(2000);
    expect(t.onLost).toHaveBeenLastCalledWith('timeout');

    await vi.advanceTimersByTimeAsync(2000);
    expect(t.onUp).toHaveBeenCalledTimes(2);
    expect(child(t.children, 0).signals).toEqual([]);
  });

  it('kills a child that stays alive but stops answering', async () => {
    const t = setup();
    t.core.start();
    await vi.advanceTimersByTimeAsync(0);
    t.health.mockRejectedValue(new CoreRequestError('/v1/health', 'timeout', 'timed out'));

    await vi.advanceTimersByTimeAsync(6000);

    expect(child(t.children, 0).signals).toEqual(['SIGKILL']);
  });

  it('retries at once and resets the backoff', async () => {
    const t = setup();
    t.readDaemonFile.mockResolvedValue(null);
    t.core.start();
    child(t.children, 0).emit('exit', 1);
    await vi.advanceTimersByTimeAsync(1000);
    child(t.children, 1).emit('exit', 1);
    expect(t.spawn).toHaveBeenCalledTimes(2);

    t.core.retryNow();

    expect(t.spawn).toHaveBeenCalledTimes(3);
    child(t.children, 2).emit('exit', 1);
    await vi.advanceTimersByTimeAsync(1000);
    expect(t.spawn).toHaveBeenCalledTimes(4);
  });

  it('retry kills a running child and starts the next one without waiting', async () => {
    const t = setup();
    t.core.start();
    await vi.advanceTimersByTimeAsync(0);

    t.core.retryNow();
    await vi.advanceTimersByTimeAsync(0);

    expect(child(t.children, 0).signals).toEqual(['SIGKILL']);
    expect(t.spawn).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(0);
    expect(t.onUp).toHaveBeenCalledTimes(2);
  });

  it('still restarts when a listener throws on the lost event', async () => {
    const t = setup();
    t.onLost.mockImplementation(() => {
      throw new Error('window destroyed');
    });
    t.core.start();
    await vi.advanceTimersByTimeAsync(0);

    expect(() => child(t.children, 0).emit('exit', 137)).toThrow('window destroyed');
    await vi.advanceTimersByTimeAsync(1000);

    expect(t.spawn).toHaveBeenCalledTimes(2);
  });

  it('ignores a health check that fails after its child has gone', async () => {
    const t = setup();
    let failHealth: (error: Error) => void = () => undefined;
    t.health.mockImplementationOnce(
      () => new Promise<Health>((_resolve, reject) => (failHealth = reject)),
    );
    t.core.start();
    await vi.advanceTimersByTimeAsync(0);

    child(t.children, 0).emit('exit', 137);
    failHealth(new Error('reset'));
    await vi.advanceTimersByTimeAsync(0);
    t.core.retryNow();
    await vi.advanceTimersByTimeAsync(60_000);

    // One restart from retry. The stale check must not have left a second timer behind.
    expect(t.spawn).toHaveBeenCalledTimes(2);
  });

  it('shuts down by request and does not restart', async () => {
    const t = setup();
    t.core.start();
    await vi.advanceTimersByTimeAsync(0);
    t.shutdownRequest.mockImplementation(() => {
      queueMicrotask(() => child(t.children, 0).emit('exit', 0));
      return Promise.resolve();
    });

    const stopped = t.core.shutdown();
    await vi.advanceTimersByTimeAsync(0);
    await stopped;
    await vi.advanceTimersByTimeAsync(60_000);

    expect(t.shutdownRequest).toHaveBeenCalled();
    expect(child(t.children, 0).signals).toEqual([]);
    expect(t.spawn).toHaveBeenCalledTimes(1);
    expect(t.onLost).not.toHaveBeenCalled();
  });

  it('escalates to SIGTERM and then SIGKILL when the core ignores the request', async () => {
    const t = setup();
    t.core.start();
    await vi.advanceTimersByTimeAsync(0);
    const stubborn = child(t.children, 0);
    stubborn.kill = (signal) => stubborn.signals.push(signal) as unknown as void;

    const stopped = t.core.shutdown();
    await vi.advanceTimersByTimeAsync(2000);
    expect(stubborn.signals).toEqual(['SIGTERM']);
    await vi.advanceTimersByTimeAsync(500);
    await stopped;

    expect(stubborn.signals).toEqual(['SIGTERM', 'SIGKILL']);
  });

  it('keeps the token out of the log on every failure path', async () => {
    const t = setup();
    t.core.start();
    await vi.advanceTimersByTimeAsync(0);
    t.health.mockRejectedValue(new Error(`failed with ${TOKEN}`));
    await vi.advanceTimersByTimeAsync(6000);
    child(t.children, 0).emit('exit', 1);
    await vi.advanceTimersByTimeAsync(1000);

    const logged = JSON.stringify(vi.mocked(logEvent).mock.calls);
    expect(logged).toContain('core_exited');
    expect(logged.includes(TOKEN)).toBe(false);
  });
});
