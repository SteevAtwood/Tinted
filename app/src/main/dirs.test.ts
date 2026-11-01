import { describe, expect, it } from 'vitest';
import { dataDir, logDir } from './dirs';

describe('app directories', () => {
  it('uses the macOS library folders', () => {
    expect(dataDir('/Users/a', 'darwin', {})).toBe('/Users/a/Library/Application Support/Tinted');
    expect(logDir('/Users/a', 'darwin', {})).toBe('/Users/a/Library/Logs/Tinted');
  });

  it('uses XDG folders on Linux and ignores relative values', () => {
    expect(dataDir('/h', 'linux', { XDG_DATA_HOME: '/x' })).toBe('/x/tinted');
    expect(dataDir('/h', 'linux', { XDG_DATA_HOME: 'rel' })).toBe('/h/.local/share/tinted');
    expect(logDir('/h', 'linux', {})).toBe('/h/.local/state/tinted');
    expect(logDir('/h', 'linux', { XDG_STATE_HOME: '/s' })).toBe('/s/tinted');
  });
});
