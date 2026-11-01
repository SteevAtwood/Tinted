import { describe, expect, it } from 'vitest';
import { clampOffset, PANEL_WINDOW_SIZE, PILL_WINDOW_SIZE, pillBounds } from './pillBounds';

describe('pillBounds', () => {
  it('centers the pill window horizontally just under the menu bar', () => {
    const bounds = pillBounds({ x: 0, y: 25, width: 1512, height: 957 });

    expect(bounds).toEqual({ x: 560, y: 25, ...PILL_WINDOW_SIZE });
  });

  it('places the window on a secondary display with a negative origin', () => {
    const bounds = pillBounds({ x: -1920, y: 0, width: 1920, height: 1080 });

    expect(bounds.x).toBe(-1920 + (1920 - PILL_WINDOW_SIZE.width) / 2);
    expect(bounds.y).toBe(0);
  });

  it('rounds to whole pixels on odd widths', () => {
    const bounds = pillBounds({ x: 0, y: 0, width: 1001, height: 600 });

    expect(Number.isInteger(bounds.x)).toBe(true);
  });

  it('moves by the drag offset and keeps the pill on the display', () => {
    const workArea = { x: 0, y: 25, width: 1000, height: 700 };

    expect(pillBounds(workArea, PILL_WINDOW_SIZE, 40).x).toBe(304 + 40);
    expect(pillBounds(workArea, PILL_WINDOW_SIZE, 9999).x).toBe(608);
    expect(pillBounds(workArea, PILL_WINDOW_SIZE, -9999).x).toBe(0);
  });

  it('keeps a wider panel on the display at the same offset', () => {
    const workArea = { x: 0, y: 0, width: 1000, height: 700 };

    expect(clampOffset(workArea, PANEL_WINDOW_SIZE, 400)).toBe(304);
    expect(clampOffset({ ...workArea, width: 200 }, PANEL_WINDOW_SIZE, 50)).toBe(0);
  });
});
