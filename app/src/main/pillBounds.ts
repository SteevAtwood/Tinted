export interface Rect {
  x: number;
  y: number;
  width: number;
  height: number;
}

/**
 * Tight windows, per docs/DESIGN.md §9: each is larger than what it shows only so the ring, glow, and
 * shadow are not clipped, and the pill's has room for the toast below it. The content sits 12 px below the top of the work area; the renderer applies
 * that offset. The panel is 360 x at most 440 px.
 */
export const PILL_WINDOW_SIZE = { width: 392, height: 124 } as const;
export const PANEL_WINDOW_SIZE = { width: 392, height: 476 } as const;

interface Size {
  width: number;
  height: number;
}

/** How far a window can move from the center and stay on the display. */
export function clampOffset(workArea: Rect, size: Size, offset: number): number {
  const limit = Math.max(0, Math.floor((workArea.width - size.width) / 2));
  return Math.min(limit, Math.max(-limit, Math.round(offset)));
}

/** Top-center of the display's work area, moved sideways by the user's drag. */
export function pillBounds(workArea: Rect, size: Size = PILL_WINDOW_SIZE, offset = 0): Rect {
  return {
    x:
      Math.round(workArea.x + (workArea.width - size.width) / 2) +
      clampOffset(workArea, size, offset),
    y: workArea.y,
    width: size.width,
    height: size.height,
  };
}
