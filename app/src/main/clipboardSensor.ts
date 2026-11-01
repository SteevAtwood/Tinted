import { createHmac, randomBytes } from 'node:crypto';
import type { ErrorReason } from '../shared/ipc';
import type { CheckResult, CoreClient } from './coreClient';
import { CoreRequestError } from './coreClient';
import { errorName, logEvent } from './log';
import type { ClipboardFinding } from './protectionState';

const POLL_MS = 500;
const UNDO_WINDOW_MS = 30_000;
/** A text the core keeps refusing is left alone, or it would turn the pill red forever. */
const MAX_CHECK_ATTEMPTS = 3;
const TOO_LARGE = 413;

/** The system clipboard in production, an in-memory one in tests. */
export interface ClipboardPort {
  readText(): Promise<string>;
  writeText(text: string): Promise<void>;
  clear(): void;
}

export interface SensorEvents {
  /** The clipboard holds these secrets now. */
  onFindings(findings: ClipboardFinding[]): void;
  /** The clipboard no longer holds anything to clean. */
  onSettled(): void;
  onCleaned(findings: ClipboardFinding[], auto: boolean): void;
  onUndone(findings: ClipboardFinding[]): void;
  onUndoExpired(): void;
  onCheckFailed(reason: ErrorReason): void;
}

export interface SensorDeps {
  clipboard: ClipboardPort;
  /** Null while the core is down. */
  client(): Pick<CoreClient, 'check' | 'redact'> | null;
  /** False while paused, so a paused sensor reads nothing and sends nothing. */
  isActive(): boolean;
  maxInputBytes(): number | null;
  autoClean(): boolean;
  events: SensorEvents;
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
  private lastOwnWrite: string | null = null;
  private failedHash: string | null = null;
  private failures = 0;
  private pending: { hash: string; findings: ClipboardFinding[] } | null = null;
  private undo: {
    original: string;
    cleanedHash: string;
    previous: { hash: string; findings: ClipboardFinding[] };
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

  private async look(): Promise<void> {
    const client = this.deps.client();
    const limit = this.deps.maxInputBytes();
    if (!client || limit === null) {
      return;
    }
    const text = await this.deps.clipboard.readText();
    const hash = this.hash(text);
    if (hash === this.lastSeen) {
      return;
    }
    if (hash === this.lastOwnWrite) {
      this.lastSeen = hash;
      return;
    }
    this.lastOwnWrite = null;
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
    let result: CheckResult;
    try {
      result = await client.check(text);
    } catch (error) {
      this.onCheckError(error, hash);
      return;
    }
    this.lastSeen = hash;
    this.failedHash = null;
    this.failures = 0;
    const findings = metadataOf(result);
    if (findings.length === 0) {
      this.settle();
      return;
    }
    this.pending = { hash, findings };
    this.deps.events.onFindings(findings);
    if (this.deps.autoClean() && result.action === 'REDACT' && result.redactedText !== null) {
      await this.replace(text, hash, result.redactedText, true);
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

  /** Replaces every secret in the clipboard, if it still holds what was checked. */
  async clean(): Promise<void> {
    const pending = this.pending;
    const client = this.deps.client();
    if (!pending || !client || this.acting) {
      return;
    }
    this.acting = true;
    try {
      const text = await this.deps.clipboard.readText();
      if (this.hash(text) !== pending.hash) {
        // Something newer was copied. It is not ours to overwrite, and the next tick checks it.
        this.settle();
        return;
      }
      const result = await client.redact(text);
      if (result.redactedText !== null) {
        await this.replace(text, pending.hash, result.redactedText, false);
      }
    } catch (error) {
      logEvent('sensor_clean_failed', { error: errorName(error) });
      this.deps.events.onCheckFailed(error instanceof CoreRequestError ? error.reason : 'offline');
    } finally {
      this.acting = false;
    }
  }

  private async replace(
    original: string,
    originalHash: string,
    redacted: string,
    auto: boolean,
  ): Promise<void> {
    const pending = this.pending;
    if (!pending || this.hash(await this.deps.clipboard.readText()) !== originalHash) {
      return;
    }
    const cleanedHash = await this.write(redacted);
    this.pending = null;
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
    this.deps.events.onCleaned(pending.findings, auto);
  }

  /** Puts the original back, if the clipboard still holds what Clean left there. */
  async restore(): Promise<void> {
    const undo = this.undo;
    if (!undo || this.acting) {
      return;
    }
    this.acting = true;
    try {
      if (this.hash(await this.deps.clipboard.readText()) !== undo.cleanedHash) {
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

  /** Clears first, or the HTML copy of the secret stays there for a paste into a rich field. */
  private async write(text: string): Promise<string> {
    const hash = this.hash(text);
    this.lastOwnWrite = hash;
    this.deps.clipboard.clear();
    await this.deps.clipboard.writeText(text);
    return hash;
  }

  private forgetUndo(): void {
    if (this.undo) {
      clearTimeout(this.undo.timer);
      this.undo = null;
    }
  }
}

function metadataOf(result: CheckResult): ClipboardFinding[] {
  return result.findings
    .filter((finding) => finding.action !== 'ALLOW')
    .map((finding) => ({ ruleId: finding.ruleId, fingerprint: finding.fingerprint }));
}
