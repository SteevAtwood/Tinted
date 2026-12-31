---
name: frontend-design
description: "Use when implementing or reviewing the Tinted pill, panel, toast, edge glow, tray icons, UI copy, states, or motion."
---

# Match the Tinted design

`docs/DESIGN.md` is the specification and `design/mockup.html` is the visual reference for every state. The goal is a UI that matches them exactly: a calm glass pill whose color, icon, and word always tell the user whether they are protected. The task is not a chance to invent a separate aesthetic.

## Start with evidence

Before writing UI code:

1. Read the requested behavior and the matching sections of `docs/DESIGN.md`: surfaces (§2), tokens (§3), pill (§4), panel (§5), edge glow (§6), states and motion (§7), tray (§8), window mechanics (§9), copy (§10), accessibility (§11).
2. Open `design/mockup.html` in a browser and find the exact state you are building. The mockup shows ON, OFF, ERROR, FINDING with toast, and the expanded panel.
3. Read the existing renderer code, `app/src/renderer/styles/tokens.css`, and `app/src/renderer/i18n/en.json` to learn what is already built.
4. For window behavior (transparency, focus, click-through, always-on-top, content protection), read `electron-best-practices`.

Do not design from memory when the spec or mockup covers the case. If `DESIGN.md` and the mockup disagree, `DESIGN.md` wins; mention the conflict. If the spec is technically impossible in Electron, say so and propose the closest alternative, as `DESIGN.md` asks.

## Build from the tokens

- Use the `--tint-*` custom properties from `DESIGN.md` §3 for every color, radius, gap, font, size, easing, and duration. Add a new token only when the spec needs a value it does not define, and add it to `tokens.css` rather than inline.
- State colors stay the same in light and dark appearance; glass and text tokens switch with `prefers-color-scheme`.
- Drive state through attributes such as `data-state="on|off|error"` on the pill, panel, and edge glow, as in the spec's CSS. Keep one source of state in the main process and render it; the renderer does not invent state.
- Ship the shield icons as inline SVG as in the mockup.
- Every visible string comes from `i18n/en.json` using the keys in `DESIGN.md` §10. Human rule names come from the rule set's short description (24 characters or fewer).

## States and copy

Every state shows color, icon, and word together:

| State | Pill | Meta | Right side |
| --- | --- | --- | --- |
| ON | blue ring and soft glow, breathing dot | `{n} hidden`, hidden when 0 | hotkey hint |
| OFF | grey, no glow | time paused | hotkey hint |
| ERROR | red ring and glow | `core offline` or `core not responding` | `Retry` |
| FINDING | one 600 ms pulse in `--tint-finding` (WARN: `--tint-warn`, half intensity) | updated count | toast slides out |

The panel feed shows rule name, `×N`, source chip, relative time, outcome text, and the placeholder in monospace. It never shows a secret value or any raw clipboard text, in rows, toasts, tooltips, titles, or accessibility labels. The renderer only ever receives metadata.

## Motion

- Nothing moves at idle except the ON dot's breathing glow.
- One pulse per real event. The blue sweep plays on app start, OFF to ON, and core recovery.
- Under `prefers-reduced-motion: reduce`, all pulses, sweeps, and the breathing dot are disabled and state changes are instant.
- The edge-glow window must not repaint at idle: no infinite animations there.
- Use the spec's durations and easings (`--tint-dur-*`, `--tint-ease-*`).

## Restraint

Keep custom CSS small and inside the spec's visual language. Do not add a new font, palette, gradient, shadow system, animation style, or layout motif. Do not add a UI framework, component library, or CSS framework without the user's decision; follow what `app/` already uses.

Do not redesign surfaces the request did not touch. Preserve labels, positions, and density from the spec unless the requested behavior requires a change. When the spec cannot meet a concrete usability or accessibility need, state the problem and make the smallest correction, then note it for `DESIGN.md`.

## Accessibility

- Text contrast at least 4.5:1 against the glass over both white and black wallpapers. Raise glass opacity if needed.
- The pill has `role="status"` and `aria-live="polite"` and announces state changes and findings in words (for example "AWS access key hidden from clipboard").
- When the panel is expanded: Tab order header, rows, footer; `Esc` collapses. The collapsed pill never takes focus.

## Verify the result

Before calling the work complete:

1. Run `cd app && npm run dev` and compare each changed state side by side with `design/mockup.html`: size, padding, radius, ring, glow, typography, spacing, and copy.
2. Check dark and light appearance, a light and a dark wallpaper behind the glass, and reduced motion on.
3. Check that the pill does not steal focus or block clicks outside its shape, and that the panel collapses on `Esc` and click-outside.
4. Run the renderer and main-process tests that cover the changed state logic.
5. Record what you checked. Screenshots need content protection disabled through the dev flag `TINTED_DEV_ALLOW_CAPTURE=1`; say that you used it.

Native vibrancy, content protection, and real desktop blur cannot be proven by tests or by screenshots of a browser mockup. Report them as manual checks with their result, or as gaps.

In the handoff, name the `DESIGN.md` sections and mockup states the implementation follows, and call out any deliberate deviation and why.
