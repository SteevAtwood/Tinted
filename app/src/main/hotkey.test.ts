import { describe, expect, it } from 'vitest';
import { hotkeyLabel } from './hotkey';

describe('hotkeyLabel', () => {
  it('uses symbols on macOS', () => {
    expect(hotkeyLabel('CommandOrControl+Shift+E', 'darwin')).toBe('⌘⇧E');
    expect(hotkeyLabel('Alt+Control+p', 'darwin')).toBe('⌥⌃P');
  });

  it('uses words elsewhere', () => {
    expect(hotkeyLabel('CommandOrControl+Shift+E', 'linux')).toBe('Ctrl+Shift+E');
  });
});
