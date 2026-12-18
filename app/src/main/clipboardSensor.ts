import { createHmac, randomBytes } from 'node:crypto';
import type { ErrorReason, RowAction } from '../shared/ipc';
import type { CheckResult, CoreClient } from './coreClient';
import { CoreRequestError } from './coreClient';
import { errorName, logEvent } from './log';
import type { ClipboardFinding, NewClipboardFinding } from './protectionState';

const POLL_MS = 500;
const UNDO_WINDOW_MS = 30_000;
/** A text the core keeps refusing is left alone, or it would turn the pill red forever. */
const MAX_CHECK_ATTEMPTS = 3;
const READ_TIMEOUT_MS = 2000;
const WRITE_TIMEOUT_MS = 2000;
const READ_FAILURES_BEFORE_ERROR = 3;
const TOO_LARGE = 413;

/** The system clipboard in production, an in-memory one in tests. */
export interface ClipboardPort {
  readText(): Promise<string>;
  writeText(text: string): Promise<void>;
  clear(): void;
}

export interface SensorEvents {
  /** The clipboard holds these secrets now. */
  onFindings(findings: NewClipboardFinding[]): void;
  /** The clipboard no longer holds anything to clean. */
  onSettled(): void;
  /**
   * @param cleaned what left the clipboard
   * @param remaining what is still there: auto-clean follows the policy, which may only warn
   */
  onCleaned(cleaned: ClipboardFinding[], auto: boolean, remaining: ClipboardFinding[]): void;
  /** @param findings everything back in the clipboard */
  onUndone(findings: ClipboardFinding[]): void;
  onUndoExpired(): void;
  /** @param remaining what still waits in the clipboard after this one was allowed */
  onAllowed(fingerprint: string, remaining: ClipboardFinding[]): void;
  onCheckFailed(reason: ErrorReason): void;
  /** The clipboard cannot be read, so "Protected" would be a lie until this turns false. */
  onReadFailing(failing: boolean): void;
}

export interface SensorDeps {
  clipboard: ClipboardPort;
  /** Null while the core is down. */
  client(): Pick<CoreClient, 'check' | 'redact' | 'allow'> | null;
  /** False while paused, so a paused sensor reads nothing and sends nothing. */
  isActive(): boolean;
  maxInputBytes(): number | null;
  autoClean(): boolean;
  events: SensorEvents;
}

/** The clipboard did not take our text. It is not the core's failure, and is not shown as one. */
class ClipboardWriteError extends Error {}

function bounded<T>(work: Promise<T>, ms: number, message: string): Promise<T> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  return Promise.race([
    work,
    new Promise<T>((_resolve, reject) => {
      timer = setTimeout(() => reject(new Error(message)), ms);
    }),
  ]).finally(() => clearTimeout(timer));
}

interface Pending {
  hash: string;
  findings: ClipboardFinding[];
}

/**
 * Watches the clipboard and cleans it on request. Between a check and a Clean it holds a keyed hash
 * and metadata, and the text stays in the clipboard. The only text it keeps is the original during
 * the Undo window. JavaScript strings cannot be erased, so "kept" means one reference that gets
 * dropped, and a copy may stay in the heap until it is collected.
 */
export class ClipboardSensor {
  /** Per run and never stored, so the hashes cannot be brute-forced back into a short password. */
  private readonly hashKey = randomBytes(32);
  private timer: ReturnType<typeof setTimeout> | null = null;
  private running = false;
  private acting = false;
  private lastSeen: string | null = null;
  /** Bumped by every write of ours, so a read or check that started before it is thrown away. */
  private writes = 0;
  private failedHash: string | null = null;
  private failures = 0;
  private readFailures = 0;
  private readFailing = false;
  private pending: Pending | null = null;
  private undo: {
    original: string;
    cleanedHash: string;
    previous: Pending;
    timer: ReturnType<typeof setTimeout>;
  } | null = null;

  constructor(private readonly deps: SensorDeps) {}

  start(): void {
    this.running = true;
    this.schedule();
  }

  stop(): void {
    this.running = false;
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = null;
    }
    this.forgetUndo();
    this.pending = null;
  }

  /** Chained and not an interval, so a slow check can never overlap the next tick. */
  private schedule(): void {
    this.timer = setTimeout(() => void this.tick(), POLL_MS);
  }

  private async tick(): Promise<void> {
    try {
      if (!this.acting && this.deps.isActive()) {
        await this.look();
      }
    } catch (error) {
      logEvent('sensor_tick_failed', { error: errorName(error) });
    }
    if (this.running) {
      this.schedule();
    }
  }

  private hash(text: string): string {
    return createHmac('sha256', this.hashKey).update(text, 'utf8').digest('hex');
  }

  /** Bounded, because a read that never answers would stop the sensor for good. */
  private read(): Promise<string> {
    return bounded(this.deps.clipboard.readText(), READ_TIMEOUT_MS, 'clipboard read timed out');
  }

  private async readForWatching(): Promise<string | null> {
    try {
      const text = await this.read();
      this.readFailures = 0;
      if (this.readFailing) {
        this.readFailing = false;
        this.deps.events.onReadFailing(false);
      }
      return text;
    } catch (error) {
      this.readFailures += 1;
      logEvent('sensor_read_failed', { error: errorName(error), attempts: this.readFailures });
      if (this.readFailures >= READ_FAILURES_BEFORE_ERROR && !this.readFailing) {
        this.readFailing = true;
        this.deps.events.onReadFailing(true);
      }
      return null;
    }
  }

  private async look(): Promise<void> {
    const client = this.deps.client();
    const limit = this.deps.maxInputBytes();
    if (!client || limit === null) {
      return;
    }
    const writes = this.writes;
    const text = await this.readForWatching();
    if (text === null || writes !== this.writes) {
      return;
    }
    const hash = this.hash(text);
    if (hash === this.lastSeen) {
      return;
    }
    // Something else is in the clipboard now, so Undo has nothing left to put back over.
    if (this.undo) {
      this.forgetUndo();
      this.deps.events.onUndoExpired();
    }
    if (text.length === 0 || Buffer.byteLength(text, 'utf8') > limit) {
      this.lastSeen = hash;
      this.settle();
      return;
    }
    await this.check(client, text, hash);
  }

  private async check(
    client: Pick<CoreClient, 'check'>,
    text: string,
    hash: string,
  ): Promise<void> {
    const writes = this.writes;
    let result: CheckResult;
    try {
      result = await client.check(text);
    } catch (error) {
      this.onCheckError(error, hash);
      return;
    }
    // The core was already paused, so it scanned nothing. On resume this text still needs a look.
    if (result.skipped || writes !== this.writes) {
      return;
    }
    this.lastSeen = hash;
    this.failedHash = null;
    this.failures = 0;
    const findings = result.findings.filter((finding) => finding.action !== 'ALLOW');
    if (findings.length === 0) {
      this.settle();
      return;
    }
    const pending = findings.map(toFinding);
    this.pending = { hash, findings: pending };
    this.deps.events.onFindings(
      findings.map((finding) => ({ ...toFinding(finding), action: finding.action as RowAction })),
    );
    if (
      this.deps.autoClean() &&
      this.deps.isActive() &&
      result.action === 'REDACT' &&
      result.redactedText !== null
    ) {
      const replaced = findings.filter((finding) => finding.action === 'REDACT').map(toFinding);
      const remaining = findings.filter((finding) => finding.action !== 'REDACT').map(toFinding);
      await this.replace(text, hash, result.redactedText, true, replaced, remaining);
    }
  }

  private onCheckError(error: unknown, hash: string): void {
    const status = error instanceof CoreRequestError ? error.status : null;
    if (status === TOO_LARGE) {
      this.lastSeen = hash;
      this.settle();
      return;
    }
    this.failures = this.failedHash === hash ? this.failures + 1 : 1;
    this.failedHash = hash;
    logEvent('sensor_check_failed', { error: errorName(error), attempts: this.failures });
    if (this.failures >= MAX_CHECK_ATTEMPTS) {
      this.lastSeen = hash;
      this.settle();
    }
    this.deps.events.onCheckFailed(error instanceof CoreRequestError ? error.reason : 'offline');
  }

  private settle(): void {
    this.pending = null;
    this.deps.events.onSettled();
  }

  /** The user chose to leave this text as it is. */
  keep(): void {
    if (this.pending) {
      this.settle();
    }
  }

  /**
   * The user allowed this secret for good. The core forgets it from the next check on, and the
   * clipboard stays as it is. Other secrets in the same text still wait for a decision.
   */
  async allow(fingerprint: string): Promise<void> {
    const client = this.deps.client();
    if (!client) {
      return;
    }
    try {
      await client.allow(fingerprint);
    } catch (error) {
      logEvent('sensor_allow_failed', { error: errorName(error) });
      this.deps.events.onCheckFailed(error instanceof CoreRequestError ? error.reason : 'offline');
      return;
    }
    if (this.pending) {
      const left = this.pending.findings.filter((finding) => finding.fingerprint !== fingerprint);
      this.pending = left.length > 0 ? { ...this.pending, findings: left } : null;
    }
    this.deps.events.onAllowed(fingerprint, this.pending?.findings ?? []);
  }

  /** Replaces every secret in the clipboard, if it still holds what was checked. */
  async clean(): Promise<void> {
    const pending = this.pending;
    const client = this.deps.client();
    if (!pending || !client || this.acting) {
      return;
    }
    this.acting = true;
    try {
      const text = await this.read();
      if (this.hash(text) !== pending.hash) {
        // Something newer was copied. It is not ours to overwrite, and the next tick checks it.
        this.settle();
        return;
      }
      const result = await client.redact(text);
      if (result.redactedText !== null) {
        await this.replace(text, pending.hash, result.redactedText, false, pending.findings, []);
      }
    } catch (error) {
      logEvent('sensor_clean_failed', { error: errorName(error) });
      if (error instanceof ClipboardWriteError) {
        // Nothing is known about the clipboard now, so there is nothing left to offer a Clean for.
        this.settle();
      } else {
        this.deps.events.onCheckFailed(
          error instanceof CoreRequestError ? error.reason : 'offline',
        );
      }
    } finally {
      this.acting = false;
    }
  }

  private async replace(
    original: string,
    originalHash: string,
    redacted: string,
    auto: boolean,
    cleaned: ClipboardFinding[],
    remaining: ClipboardFinding[],
  ): Promise<void> {
    const pending = this.pending;
    if (!pending || this.hash(await this.read()) !== originalHash) {
      return;
    }
    const cleanedHash = await this.write(redacted);
    this.pending = remaining.length > 0 ? { hash: cleanedHash, findings: remaining } : null;
    this.forgetUndo();
    this.undo = {
      original,
      cleanedHash,
      previous: pending,
      timer: setTimeout(() => {
        this.forgetUndo();
        this.deps.events.onUndoExpired();
      }, UNDO_WINDOW_MS),
    };
    this.deps.events.onCleaned(cleaned, auto, remaining);
  }

  /** Puts the original back, if the clipboard still holds what Clean left there. */
  async restore(): Promise<void> {
    const undo = this.undo;
    if (!undo || this.acting) {
      return;
    }
    this.acting = true;
    try {
      const current = this.hash(await this.read());
      if (this.undo !== undo) {
        // The window closed, or the tick saw other text, while the read was out.
        return;
      }
      if (current !== undo.cleanedHash) {
        this.forgetUndo();
        this.deps.events.onUndoExpired();
        return;
      }
      await this.write(undo.original);
      this.pending = undo.previous;
      this.forgetUndo();
      this.deps.events.onUndone(this.pending.findings);
    } catch (error) {
      logEvent('sensor_undo_failed', { error: errorName(error) });
    } finally {
      this.acting = false;
    }
  }

  /**
   * Clears first, or the HTML copy of the secret stays there for a paste into a rich field. What we
   * wrote counts as seen from here on, so the secret coming back is a change and gets checked.
   * Bounded like a read, because a write that never answers would hold every later Clean and tick.
   */
  private async write(text: string): Promise<string> {
    const hash = this.hash(text);
    this.writes += 1;
    this.lastSeen = hash;
    this.deps.clipboard.clear();
    try {
      await bounded(
        this.deps.clipboard.writeText(text),
        WRITE_TIMEOUT_MS,
        'clipboard write timed out',
      );
    } catch (error) {
      // The clipboard may be empty, or the write may still land. Either way the next tick has to
      // look at what is really there.
      this.writes += 1;
      this.lastSeen = null;
      throw new ClipboardWriteError(errorName(error));
    }
    return hash;
  }

  private forgetUndo(): void {
    if (this.undo) {
      clearTimeout(this.undo.timer);
      this.undo = null;
    }
  }
}

function toFinding(finding: CheckResult['findings'][number]): ClipboardFinding {
  return { ruleId: finding.ruleId, fingerprint: finding.fingerprint };
}
