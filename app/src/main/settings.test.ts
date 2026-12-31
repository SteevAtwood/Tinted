import { mkdtempSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  DEFAULT_SETTINGS,
  loadSettings,
  parseSettings,
  readSettings,
  saveSettings,
} from './settings';

const tempFile = () => join(mkdtempSync(join(tmpdir(), 'tinted-settings-')), 'nested', 's.json');

describe('settings', () => {
  it('uses the defaults when the file is missing', () => {
    expect(loadSettings(tempFile())).toEqual(DEFAULT_SETTINGS);
  });

  it('uses the defaults when the file is not JSON', () => {
    const file = join(mkdtempSync(join(tmpdir(), 'tinted-settings-')), 's.json');
    writeFileSync(file, '{ not json');

    expect(loadSettings(file)).toEqual(DEFAULT_SETTINGS);
  });

  it('reads nothing from a missing or broken file, so a save cannot wipe a half-done edit', () => {
    const file = join(mkdtempSync(join(tmpdir(), 'tinted-settings-')), 's.json');
    expect(readSettings(file)).toBeNull();

    writeFileSync(file, '{ not json');
    expect(readSettings(file)).toBeNull();

    writeFileSync(file, '{"hotkey":"Alt+T"}');
    expect(readSettings(file)?.hotkey).toBe('Alt+T');
  });

  it('keeps valid fields when another one is invalid', () => {
    const settings = parseSettings({ mode: 'OFF', edgeGlow: 'purple', hotkey: 5, showPill: 'no' });

    expect(settings.mode).toBe('OFF');
    expect(settings.edgeGlow).toBe(DEFAULT_SETTINGS.edgeGlow);
    expect(settings.hotkey).toBe(DEFAULT_SETTINGS.hotkey);
    expect(settings.showPill).toBe(true);
  });

  it('reads the shortcut for the pill, and falls back when it is not a usable string', () => {
    expect(parseSettings({ pillHotkey: 'Alt+P' }).pillHotkey).toBe('Alt+P');
    expect(parseSettings({ pillHotkey: '' }).pillHotkey).toBe(DEFAULT_SETTINGS.pillHotkey);
    expect(parseSettings({ pillHotkey: 'x'.repeat(65) }).pillHotkey).toBe(
      DEFAULT_SETTINGS.pillHotkey,
    );
    expect(parseSettings({}).pillHotkey).toBe('CommandOrControl+\\');
  });

  it('drops offsets that are not numbers', () => {
    const settings = parseSettings({ pillOffsets: { '1': 40, '2': 'x', '3': Infinity } });

    expect(settings.pillOffsets).toEqual({ '1': 40 });
  });

  it('refuses an absurdly long hotkey', () => {
    expect(parseSettings({ hotkey: 'x'.repeat(65) }).hotkey).toBe(DEFAULT_SETTINGS.hotkey);
  });

  it('saves to an owner-only file and reads it back', () => {
    const file = tempFile();

    saveSettings(file, { ...DEFAULT_SETTINGS, mode: 'OFF' });

    expect(loadSettings(file).mode).toBe('OFF');
    expect(statSync(file).mode & 0o777).toBe(0o600);
    expect(readFileSync(file, 'utf8').endsWith('\n')).toBe(true);
  });
});
