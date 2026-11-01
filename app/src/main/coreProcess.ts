import type { ErrorReason } from '../shared/ipc';
import type { CoreClient, Health } from './coreClient';
import { CoreRequestError } from './coreClient';
import type { DaemonInfo } from './daemonFile';
import { errorName, logEvent } from './log';

const READY_BUDGET_MS = 5000;
const READY_POLL_MS = 100;
const HEALTH_INTERVAL_MS = 2000;
const FAILED_HEALTHS_BEFORE_KILL = 3;
const BACKOFF_MS = [1000, 2000, 5000];
const BACKOFF_LONG_MS = 30_000;
const SHUTDOWN_WAIT_MS = 2000;
const TERM_WAIT_MS = 500;

/** The part of a child process this class needs, so tests can use a stand-in. */
export interface CoreChild {
  readonly pid: number | undefined;
  on(event: 'exit', listener: (code: number | null) => void): void;
  on(event: 'error', listener: (error: Error) => void): void;
  kill(signal: NodeJS.Signals): void;
}

export interface CoreProcessDeps {
  spawn(): CoreChild;
  readDaemonFile(pid: number): Promise<DaemonInfo | null>;
  createClient(info: DaemonInfo): CoreClient;
}

export interface CoreProcessEvents {
  /** The core answers, after a start or after failed health checks. */
  onUp(client: CoreClient, health: Health): void;
  /** Every health check that succeeds, for reconciling the mode. */
  onHealthy(client: CoreClient, health: Health): void;
  onLost(reason: ErrorReason): void;
}

export function backoffDelay(attempt: number): number {
  return BACKOFF_MS[attempt] ?? BACKOFF_LONG_MS;
}

function reasonOf(error: unknown): ErrorReason {
  return error instanceof CoreRequestError ? error.reason : 'offline';
}

/** Keeps one core running: spawns it, waits for it, watches it, and restarts it with backoff. */
export class CoreProcess {
  private child: CoreChild | null = null;
  private client: CoreClient | null = null;
  private timer: ReturnType<typeof setTimeout> | null = null;
  private attempt = 0;
  private failedHealths = 0;
  private up = false;
  private stopping = false;
  private retryPending = false;
  /** Bumped per child, so work started for an old child cannot act on a new one. */
  private generation = 0;

  constructor(
    private readonly deps: CoreProcessDeps,
    private readonly events: CoreProcessEvents,
  ) {}

  start(): void {
    this.launch();
  }

  /** The Retry button: try again now, whatever the backoff says. */
  retryNow(): void {
    if (this.stopping) {
      return;
    }
    this.attempt = 0;
    this.clearTimer();
    if (this.child) {
      // The old JVM holds the daemon lock until it is gone, so the next one starts on its exit.
      this.retryPending = true;
      this.child.kill('SIGKILL');
    } else {
      this.launch();
    }
  }

  private launch(): void {
    if (this.stopping) {
      return;
    }
    const generation = ++this.generation;
    let child: CoreChild;
    try {
      child = this.deps.spawn();
    } catch (error) {
      logEvent('core_spawn_failed', { error: errorName(error) });
      this.onChildGone(generation);
      return;
    }
    this.child = child;
    child.on('error', (error) => {
      logEvent('core_process_error', { error: errorName(error) });
      this.onChildGone(generation);
    });
    child.on('exit', (code) => {
      logEvent('core_exited', { code: code ?? -1 });
      this.onChildGone(generation);
    });
    if (child.pid !== undefined) {
      void this.waitUntilReady(child.pid, generation, Date.now() + READY_BUDGET_MS);
    }
  }

  private async waitUntilReady(pid: number, generation: number, deadline: number): Promise<void> {
    if (generation !== this.generation || this.stopping) {
      return;
    }
    const info = await this.deps.readDaemonFile(pid);
    if (generation !== this.generation || this.stopping) {
      return;
    }
    if (info) {
      const client = this.deps.createClient(info);
      try {
        const health = await client.health();
        if (generation === this.generation && !this.stopping) {
          this.client = client;
          this.attempt = 0;
          this.markUp(client, health);
          this.scheduleHealth(generation);
        }
        return;
      } catch {
        // The port is open a moment after the file appears, or the core is in trouble. The budget
        // below decides which.
      }
      // The child can have gone while the health check was out. Its timer is no longer ours to set.
      if (generation !== this.generation || this.stopping) {
        return;
      }
    }
    if (Date.now() >= deadline) {
      logEvent('core_not_ready');
      this.up = false;
      this.child?.kill('SIGKILL');
      this.events.onLost('timeout');
      return;
    }
    this.timer = setTimeout(
      () => void this.waitUntilReady(pid, generation, deadline),
      READY_POLL_MS,
    );
  }

  private markUp(client: CoreClient, health: Health): void {
    this.failedHealths = 0;
    if (!this.up) {
      this.up = true;
      this.events.onUp(client, health);
    }
    this.events.onHealthy(client, health);
  }

  private scheduleHealth(generation: number): void {
    this.timer = setTimeout(() => void this.checkHealth(generation), HEALTH_INTERVAL_MS);
  }

  private async checkHealth(generation: number): Promise<void> {
    const client = this.client;
    if (generation !== this.generation || this.stopping || !client) {
      return;
    }
    try {
      const health = await client.health();
      if (generation === this.generation && !this.stopping) {
        this.markUp(client, health);
      }
    } catch (error) {
      if (generation !== this.generation || this.stopping) {
        return;
      }
      this.up = false;
      this.failedHealths += 1;
      if (this.failedHealths >= FAILED_HEALTHS_BEFORE_KILL) {
        // Alive but not answering. Killing it leads to the same restart path as a crash.
        logEvent('core_unresponsive');
        this.child?.kill('SIGKILL');
      } else {
        this.scheduleHealth(generation);
      }
      this.events.onLost(reasonOf(error));
      return;
    }
    if (generation === this.generation && !this.stopping) {
      this.scheduleHealth(generation);
    }
  }

  private onChildGone(generation: number): void {
    if (generation !== this.generation) {
      return;
    }
    this.generation += 1;
    this.child = null;
    this.client = null;
    this.up = false;
    this.clearTimer();
    if (this.stopping) {
      return;
    }
    const delay = this.retryPending ? 0 : backoffDelay(this.attempt);
    this.retryPending = false;
    this.attempt += 1;
    // Armed first: whatever a listener does with the news, the core still comes back.
    this.timer = setTimeout(() => this.launch(), delay);
    this.events.onLost('offline');
  }

  private clearTimer(): void {
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = null;
    }
  }

  /** Asks the core to stop, then stops it harder. No Java process outlives this. */
  async shutdown(): Promise<void> {
    this.stopping = true;
    this.clearTimer();
    const child = this.child;
    if (!child) {
      return;
    }
    const exited = new Promise<void>((resolve) => {
      child.on('exit', () => resolve());
    });
    const within = (ms: number) =>
      Promise.race([
        exited.then(() => true),
        new Promise<boolean>((resolve) => setTimeout(() => resolve(false), ms)),
      ]);
    try {
      await this.client?.shutdown();
    } catch (error) {
      logEvent('core_shutdown_request_failed', { error: errorName(error) });
    }
    if (await within(SHUTDOWN_WAIT_MS)) {
      return;
    }
    child.kill('SIGTERM');
    if (!(await within(TERM_WAIT_MS))) {
      child.kill('SIGKILL');
    }
  }
}
