// The edge glow, docs/DESIGN.md §6 and §7. Each effect runs once and ends, so nothing repaints at
// idle, and main hides the window when no glow rests on it.
import './styles/tokens.css';
import './styles/edge.css';
import { assertNever } from '../shared/assertNever';
import type { EdgeCommand } from '../shared/ipc';

const SWEEP_PEAK = 0.7;
const FLASH_PEAK = 0.6;

const edge = document.querySelector<HTMLElement>('.edge');
const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)');

let running: Animation | null = null;
let opacity = 0;

function frames(command: EdgeCommand): { keyframes: Keyframe[]; duration: number } {
  switch (command.effect) {
    case 'sweep':
      return {
        duration: 1100,
        keyframes: [
          { opacity, easing: 'cubic-bezier(0.16, 1, 0.3, 1)' },
          { opacity: SWEEP_PEAK, offset: 300 / 1100 },
          { opacity: SWEEP_PEAK, offset: 500 / 1100, easing: 'cubic-bezier(0.65, 0, 0.35, 1)' },
          { opacity: command.rest },
        ],
      };
    case 'flash':
      return {
        duration: 1000,
        keyframes: [
          { opacity: FLASH_PEAK },
          { opacity: FLASH_PEAK, offset: 0.4, easing: 'cubic-bezier(0.65, 0, 0.35, 1)' },
          { opacity: command.rest },
        ],
      };
    case 'steady':
      return { duration: 600, keyframes: [{ opacity }, { opacity: command.rest }] };
    default:
      return assertNever(command.effect);
  }
}

function play(command: EdgeCommand): void {
  if (!edge) {
    return;
  }
  edge.dataset['state'] = command.state;
  running?.cancel();
  running = null;
  if (!reducedMotion.matches) {
    const { keyframes, duration } = frames(command);
    running = edge.animate(keyframes, { duration });
  }
  opacity = command.rest;
  edge.style.setProperty('--edge-opacity', String(command.rest));
}

window.tinted.onEdge(play);
