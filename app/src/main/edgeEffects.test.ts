import { describe, expect, it } from 'vitest';
import { edgeForChange, edgeForFinding, edgeForSetting } from './edgeEffects';

describe('edge glow', () => {
  it('sweeps when protection turns on, and fades out in flash mode', () => {
    expect(edgeForChange(null, 'on', 'flash')).toEqual({ state: 'on', effect: 'sweep', rest: 0 });
    expect(edgeForChange('off', 'on', 'flash')?.effect).toBe('sweep');
    expect(edgeForChange('error', 'on', 'flash')?.effect).toBe('sweep');
  });

  it('settles at 0.45 in persistent mode', () => {
    expect(edgeForChange('off', 'on', 'persistent')?.rest).toBe(0.45);
  });

  it('keeps a red glow on error in flash and persistent modes, and nothing when off', () => {
    for (const glow of ['flash', 'persistent'] as const) {
      expect(edgeForChange('on', 'error', glow)).toEqual({
        state: 'error',
        effect: 'steady',
        rest: 0.8,
      });
    }
    expect(edgeForChange('on', 'error', 'off')).toBeNull();
  });

  it('goes dark when paused', () => {
    expect(edgeForChange('on', 'off', 'persistent')).toEqual({
      state: 'on',
      effect: 'steady',
      rest: 0,
    });
  });

  it('changes nothing when the state stays the same', () => {
    expect(edgeForChange('on', 'on', 'flash')).toBeNull();
  });

  it('flashes for a finding while protected, not for a warning or while paused', () => {
    expect(edgeForFinding('on', 'finding', 'flash')).toEqual({
      state: 'on',
      effect: 'flash',
      rest: 0,
    });
    expect(edgeForFinding('on', 'finding', 'persistent')?.rest).toBe(0.45);
    expect(edgeForFinding('on', 'warn', 'flash')).toBeNull();
    expect(edgeForFinding('off', 'finding', 'flash')).toBeNull();
    expect(edgeForFinding('on', 'finding', 'off')).toBeNull();
  });

  it('applies a changed setting without playing an effect', () => {
    expect(edgeForSetting('on', 'persistent')).toEqual({
      state: 'on',
      effect: 'steady',
      rest: 0.45,
    });
    expect(edgeForSetting('error', 'off').rest).toBe(0);
  });
});
