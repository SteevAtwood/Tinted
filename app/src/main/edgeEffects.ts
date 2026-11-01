import type { EdgeCommand, ProtectionView } from '../shared/ipc';
import type { EdgeGlow } from './settings';

// When the edge glow shows and what it plays, docs/DESIGN.md §6 and §7.

const PERSISTENT_ON_OPACITY = 0.45;
const ERROR_OPACITY = 0.8;

function restingOpacity(glow: EdgeGlow, kind: ProtectionView['kind']): number {
  if (glow === 'off' || kind === 'off') {
    return 0;
  }
  if (kind === 'error') {
    return ERROR_OPACITY;
  }
  return glow === 'persistent' ? PERSISTENT_ON_OPACITY : 0;
}

/** Null when the glow should not change. ERROR stays on in every mode except {@code off}. */
export function edgeForChange(
  previous: ProtectionView['kind'] | null,
  next: ProtectionView['kind'],
  glow: EdgeGlow,
): EdgeCommand | null {
  if (previous === next) {
    return null;
  }
  const rest = restingOpacity(glow, next);
  if (next === 'error') {
    return glow === 'off' ? null : { state: 'error', effect: 'steady', rest };
  }
  if (next === 'on') {
    return glow === 'off' ? null : { state: 'on', effect: 'sweep', rest };
  }
  return glow === 'off' ? null : { state: 'on', effect: 'steady', rest: 0 };
}

/** Only a real hit while protected flashes the edges. WARN pulses the pill and nothing else. */
export function edgeForFinding(
  kind: ProtectionView['kind'],
  level: 'finding' | 'warn',
  glow: EdgeGlow,
): EdgeCommand | null {
  if (level !== 'finding' || kind !== 'on' || glow === 'off') {
    return null;
  }
  return { state: 'on', effect: 'flash', rest: restingOpacity(glow, kind) };
}

/** The steady look for the current state, after the setting changes. */
export function edgeForSetting(kind: ProtectionView['kind'], glow: EdgeGlow): EdgeCommand {
  return {
    state: kind === 'error' ? 'error' : 'on',
    effect: 'steady',
    rest: restingOpacity(glow, kind),
  };
}
