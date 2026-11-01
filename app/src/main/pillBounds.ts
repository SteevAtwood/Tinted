export interface Rect {
  x: number;
  y: number;
  width: number;
  height: number;
}

/**
 * The pill window is a transparent strip under the menu bar. It is larger than the pill itself
 * (max 320 x 36 px, docs/DESIGN.md §4) so the ring, glow, and shadow are not clipped. The pill
 * sits 12 px below the top of the work area; the renderer applies that offset.
 */
export const PILL_WINDOW_SIZE = { width: 368, height: 76 } as const;

/** Top-center of the given display's work area. */
export function pillBounds(
  workArea: Rect,
  size: { width: number; height: number } = PILL_WINDOW_SIZE,
): Rect {
  return {
    x: Math.round(workArea.x + (workArea.width - size.width) / 2),
    y: workArea.y,
    width: size.width,
    height: size.height,
  };
}
