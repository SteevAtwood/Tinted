import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { errorName, logEvent } from './log';

export type Mode = 'ON' | 'OFF';
export type EdgeGlow = 'persistent' | 'flash' | 'off';

export interface Settings {
  mode: Mode;
  hotkey: string;
  /** Hides and shows the pill. The tray icon and the edge glow stay. */
  pillHotkey: string;
  edgeGlow: EdgeGlow;
  showPill: boolean;
  pausedReminder: boolean;
  /** Replace secrets without asking. Off by default: Tinted offers, and the user chooses. */
  autoClean: boolean;
  /** Horizontal offset from the centered position, by display id. */
  pillOffsets: Record<string, number>;
}

export const DEFAULT_SETTINGS: Settings = {
  mode: 'ON',
  hotkey: 'CommandOrControl+Shift+E',
  pillHotkey: 'CommandOrControl+\\',
  edgeGlow: 'flash',
  showPill: true,
  pausedReminder: true,
  autoClean: false,
  pillOffsets: {},
};

const MAX_HOTKEY_LENGTH = 64;

function parseHotkey(value: unknown, fallback: string): string {
  return typeof value === 'string' && value && value.length <= MAX_HOTKEY_LENGTH ? value : fallback;
}

function parseOffsets(value: unknown): Record<string, number> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    return {};
  }
  const offsets: Record<string, number> = {};
  for (const [display, offset] of Object.entries(value)) {
    if (typeof offset === 'number' && Number.isFinite(offset)) {
      offsets[display] = offset;
    }
  }
  return offsets;
}

/** Each field falls back on its own, so one bad value does not reset the user's other choices. */
export function parseSettings(value: unknown): Settings {
  if (typeof value !== 'object' || value === null) {
    return { ...DEFAULT_SETTINGS };
  }
  const v = value as Record<string, unknown>;
  return {
    mode: v['mode'] === 'OFF' || v['mode'] === 'ON' ? v['mode'] : DEFAULT_SETTINGS.mode,
    hotkey: parseHotkey(v['hotkey'], DEFAULT_SETTINGS.hotkey),
    pillHotkey: parseHotkey(v['pillHotkey'], DEFAULT_SETTINGS.pillHotkey),
    edgeGlow:
      v['edgeGlow'] === 'persistent' || v['edgeGlow'] === 'flash' || v['edgeGlow'] === 'off'
        ? v['edgeGlow']
        : DEFAULT_SETTINGS.edgeGlow,
    showPill: typeof v['showPill'] === 'boolean' ? v['showPill'] : DEFAULT_SETTINGS.showPill,
    pausedReminder:
      typeof v['pausedReminder'] === 'boolean'
        ? v['pausedReminder']
        : DEFAULT_SETTINGS.pausedReminder,
    autoClean: typeof v['autoClean'] === 'boolean' ? v['autoClean'] : DEFAULT_SETTINGS.autoClean,
    pillOffsets: parseOffsets(v['pillOffsets']),
  };
}

/** Null when the file is missing or broken, which can also mean the user is halfway through an edit. */
export function readSettings(file: string): Settings | null {
  let raw: string;
  try {
    raw = readFileSync(file, 'utf8');
  } catch {
    return null;
  }
  try {
    return parseSettings(JSON.parse(raw) as unknown);
  } catch (error) {
    logEvent('settings_invalid', { error: errorName(error) });
    return null;
  }
}

export function loadSettings(file: string): Settings {
  return readSettings(file) ?? { ...DEFAULT_SETTINGS };
}

/** Atomic and owner-only. A failure costs the user's choice for this run, not protection. */
export function saveSettings(file: string, settings: Settings): void {
  const temp = join(dirname(file), `.settings-${process.pid}.tmp`);
  try {
    mkdirSync(dirname(file), { recursive: true, mode: 0o700 });
    writeFileSync(temp, JSON.stringify(settings, null, 2) + '\n', { mode: 0o600 });
    renameSync(temp, file);
  } catch (error) {
    logEvent('settings_write_failed', { error: errorName(error) });
  }
}
