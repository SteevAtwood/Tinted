import type { EdgeCommand, ErrorReason, Snapshot } from '../shared/ipc';
import type { SensorEvents } from './clipboardSensor';
import type { CoreClient, Health } from './coreClient';
import { CoreRequestError } from './coreClient';
import { edgeForChange, edgeForFinding, edgeForSetting } from './edgeEffects';
import { errorName, logEvent } from './log';
import {
  initialState,
  toSnapshot,
  transition,
  type AppEvent,
  type AppState,
} from './protectionState';
import type { EdgeGlow, Mode, Settings } from './settings';

const STREAM_RETRY_MS = 1000;
const PAUSED_REMINDER_MS = 20 * 60_000;

export interface AppControllerDeps {
  settings: Settings;
  /** The file as it is now. Preferences opens it in an editor, so it can change while we run. */
  readSettings(): Settings | null;
  saveSettings(settings: Settings): void;
  hotkeyHint: string;
  /** Every change of state. The caller draws the windows and the tray from it. */
  render(state: AppState, snapshot: Snapshot): void;
  playEdge(command: EdgeCommand): void;
  now(): number;
}

/**
 * Joins the core, the user's choices, and what the windows show. It imports no Electron, so these
 * rules run in plain tests: the mode the user chose survives everything, the core is told about it,
 * and a toggle while the core is down changes nothing.
 */
export class AppController {
  private state: AppState;
  private settings: Settings;
  private client: CoreClient | null = null;
  private stream: AbortController | null = null;
  private modeRequest = false;
  private coreInfoLoaded = false;
  private coreInfoLoading = false;
  private reminder: ReturnType<typeof setTimeout> | null = null;

  constructor(private readonly deps: AppControllerDeps) {
    this.settings = deps.settings;
    this.state = initialState(deps.settings.mode, deps.now());
    this.armReminder();
  }

  get current(): AppState {
    return this.state;
  }

  get currentSettings(): Settings {
    return this.settings;
  }

  snapshot(): Snapshot {
    return toSnapshot(this.state, this.deps.hotkeyHint);
  }

  private dispatch(event: AppEvent): void {
    const previous = this.state;
    this.state = transition(previous, event);
    if (this.state === previous) {
      return;
    }
    const before = toSnapshot(previous, '').protection.kind;
    const after = toSnapshot(this.state, '').protection.kind;
    if (this.state.settled) {
      const command = edgeForChange(
        previous.settled ? before : null,
        after,
        this.settings.edgeGlow,
      );
      if (command) {
        this.deps.playEdge(command);
      }
    }
    if (
      (event.type === 'audit' || event.type === 'clipboard-findings') &&
      this.state.pulse !== previous.pulse &&
      this.state.pulse
    ) {
      const level = this.state.pulse.level === 'warn' ? 'warn' : 'finding';
      const command = edgeForFinding(after, level, this.settings.edgeGlow);
      if (command) {
        this.deps.playEdge(command);
      }
    }
    this.deps.render(this.state, this.snapshot());
  }

  onCoreUp(client: CoreClient): void {
    this.client = client;
    this.dispatch({ type: 'core-up' });
    this.coreInfoLoaded = false;
    void this.loadCoreInfo(client);
    this.startStream(client);
  }

  /** Runs on every health check, so a restarted core gets the user's mode within one tick. */
  onCoreHealthy(client: CoreClient, health: Health): void {
    this.client = client;
    this.dispatch({ type: 'core-up' });
    if (!this.coreInfoLoaded && !this.coreInfoLoading) {
      void this.loadCoreInfo(client);
    }
    if (health.mode !== this.state.mode && !this.modeRequest) {
      void this.sendMode(client, this.state.mode);
    }
  }

  onCoreLost(reason: ErrorReason): void {
    this.stream?.abort();
    this.stream = null;
    this.client = null;
    this.dispatch({ type: 'core-lost', reason });
  }

  private async loadCoreInfo(client: CoreClient): Promise<void> {
    this.coreInfoLoading = true;
    try {
      const [status, names] = await Promise.all([client.status(), client.ruleNames()]);
      this.dispatch({
        type: 'policy',
        policyId: status.policyId,
        ruleCount: status.ruleCount,
        maxInputBytes: status.maxInputBytes,
      });
      this.dispatch({ type: 'rules', names });
      this.coreInfoLoaded = true;
    } catch (error) {
      logEvent('core_info_failed', { error: errorName(error) });
    } finally {
      this.coreInfoLoading = false;
    }
  }

  private startStream(client: CoreClient): void {
    this.stream?.abort();
    const stream = new AbortController();
    this.stream = stream;
    void this.runStream(client, stream.signal);
  }

  /** Events missed between attempts are lost. The feed is best effort, as the plan says. */
  private async runStream(client: CoreClient, signal: AbortSignal): Promise<void> {
    while (!signal.aborted) {
      try {
        await client.streamEvents(signal, (event) => {
          this.dispatch({ type: 'audit', event, at: this.deps.now() });
        });
      } catch (error) {
        if (!signal.aborted) {
          logEvent('core_stream_failed', { error: errorName(error) });
        }
      }
      if (!signal.aborted) {
        await new Promise((resolve) => setTimeout(resolve, STREAM_RETRY_MS));
      }
    }
  }

  /** The hotkey, the Pause button, and the tray. While the core is down the pill stays red. */
  toggleMode(): void {
    if (!this.state.core.up || !this.client || this.modeRequest) {
      return;
    }
    void this.sendMode(this.client, this.state.mode === 'ON' ? 'OFF' : 'ON');
  }

  private async sendMode(client: CoreClient, mode: Mode): Promise<void> {
    this.modeRequest = true;
    try {
      await client.setMode(mode);
      this.setMode(mode);
    } catch (error) {
      logEvent('core_mode_failed', { error: errorName(error) });
      this.dispatch({
        type: 'core-lost',
        reason: error instanceof CoreRequestError ? error.reason : 'offline',
      });
    } finally {
      this.modeRequest = false;
    }
  }

  private setMode(mode: Mode): void {
    this.dispatch({ type: 'mode-changed', mode, at: this.deps.now() });
    if (this.settings.mode !== mode) {
      this.updateSettings({ mode });
    }
    this.armReminder();
  }

  private armReminder(): void {
    if (this.reminder) {
      clearTimeout(this.reminder);
      this.reminder = null;
    }
    if (this.state.mode === 'OFF' && this.settings.pausedReminder) {
      this.reminder = setTimeout(() => this.dispatch({ type: 'reminder' }), PAUSED_REMINDER_MS);
    }
  }

  /** What the clipboard sensor asks of the rest of the app. */
  get coreClient(): CoreClient | null {
    return this.client;
  }

  get sensorActive(): boolean {
    return this.state.core.up && this.state.mode === 'ON';
  }

  /** The sensor's news, turned into state. */
  readonly sensorEvents: SensorEvents = {
    onFindings: (findings) =>
      this.dispatch({ type: 'clipboard-findings', findings, at: this.deps.now() }),
    onSettled: () => this.dispatch({ type: 'clipboard-settled' }),
    onCleaned: (findings, auto, remaining) =>
      this.dispatch({ type: 'clipboard-cleaned', findings, remaining, auto, at: this.deps.now() }),
    onUndone: (findings) => this.dispatch({ type: 'clipboard-undone', findings }),
    onUndoExpired: () => this.dispatch({ type: 'undo-expired' }),
    onAllowed: (fingerprint, remaining) =>
      this.dispatch({ type: 'allowed', fingerprint, remaining }),
    onCheckFailed: (reason) => this.dispatch({ type: 'core-lost', reason }),
    onReadFailing: (failing) => this.dispatch({ type: 'clipboard-failing', failing }),
  };

  /**
   * The fingerprint behind a row, for Allow this. Null unless that secret is in the clipboard now
   * and the policy does not block it, so a renderer cannot allow more than the panel offers.
   */
  fingerprintOf(rowId: string): string | null {
    const row = this.state.rows.find((r) => r.id === rowId);
    if (!row || row.action === 'BLOCK') {
      return null;
    }
    const pending = this.state.pending.some((finding) => finding.fingerprint === row.fingerprint);
    return pending ? row.fingerprint : null;
  }

  setAutoClean(autoClean: boolean): void {
    this.updateSettings({ autoClean });
    this.deps.render(this.state, this.snapshot());
  }

  setExpanded(expanded: boolean): void {
    this.dispatch({ type: 'set-expanded', expanded });
  }

  setEdgeGlow(edgeGlow: EdgeGlow): void {
    this.updateSettings({ edgeGlow });
    const kind = toSnapshot(this.state, '').protection.kind;
    this.deps.playEdge(edgeForSetting(kind, edgeGlow));
    this.deps.render(this.state, this.snapshot());
  }

  setShowPill(showPill: boolean): void {
    this.updateSettings({ showPill });
    this.deps.render(this.state, this.snapshot());
  }

  setPillOffset(displayId: string, offset: number): void {
    this.updateSettings({ pillOffsets: { ...this.settings.pillOffsets, [displayId]: offset } });
  }

  /** Writes one change over what the file holds now, so a hand edit is not lost to a toggle. */
  private updateSettings(change: Partial<Settings>): void {
    this.settings = { ...(this.deps.readSettings() ?? this.settings), ...change };
    this.deps.saveSettings(this.settings);
  }

  /** Ends the timers and the stream, so nothing keeps the process alive during quit. */
  dispose(): void {
    this.stream?.abort();
    if (this.reminder) {
      clearTimeout(this.reminder);
    }
  }
}
