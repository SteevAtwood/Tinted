# Tinted — Design Specification

> Visual and interaction spec for the Electron app. Implement exactly this;
> `design/mockup.html` is the visual reference for every state (open it in a browser).
> If something here is technically impossible, say so and propose the closest alternative.

---

## 1. Concept

**A screen protector you can see.** The name says it: tinted glass — you look through it, but what sits behind the tint stays hidden. Inspired by the "floating glass bar" pattern of overlay
assistants (e.g. Cluely): a small, translucent, always-on-top pill at the top of the screen,
toggled by a hotkey. The meaning is different — it does not *help you answer*, it *protects
what you send*.

Three ideas carry the whole design:

1. **Glass** — the pill is frosted, semi-transparent, and lets the desktop show through.
   It feels like a layer *over* the screen, not an app window.
2. **Color = state** — blue means protected, grey means paused, red means *not protected
   although you might think you are*. State is always visible at a glance.
3. **Calm by default** — nothing moves unless something happens. One pulse per real event.
   A security tool that flashes constantly gets turned off within a week.

### Design principles
- Never show a secret value. Only type, count, and where it came from.
- Color is never the only signal: every state also has an icon and a word.
- The pill must never steal focus or block clicks to the app beneath it.
- Respect `prefers-reduced-motion`: replace all pulses/sweeps with instant changes.

---

## 2. Surfaces

| Surface | What it is | Always visible? |
|---|---|---|
| **Pill** | Collapsed glass bar, top-center of the active display | Yes (can be hidden via tray or `⌘\`) |
| **Panel** | Pill expanded on click: status, event feed, quick actions | On demand |
| **Edge glow** | Thin colored light along the screen edges, click-through | Setting (default: `flash`) |
| **Tray icon** | Shield in the macOS menu bar, 3 colors | Yes |
| **Toast row** | Finding notice that slides out of the pill | On event, 6 s |

---

## 3. Design tokens

Implement as CSS custom properties in `app/src/renderer/styles/tokens.css`.

```css
:root {
  /* glass */
  --tint-glass-bg:            rgba(22, 24, 30, 0.85);
  --tint-glass-bg-expanded:   rgba(22, 24, 30, 0.90);
  --tint-glass-border:        rgba(255, 255, 255, 0.14);
  --tint-glass-highlight:     rgba(255, 255, 255, 0.08);   /* top inner highlight */
  --tint-glass-blur:          24px;
  --tint-glass-saturate:      160%;
  --tint-shadow:              0 8px 32px rgba(0, 0, 0, 0.35);

  /* text */
  --tint-text:                rgba(255, 255, 255, 0.92);
  --tint-text-muted:          rgba(255, 255, 255, 0.58);
  --tint-text-faint:          rgba(255, 255, 255, 0.54);
  --tint-link:                #93C5FD;
  --tint-error-text:          #FCA5A5;
  --tint-row-bg:              rgba(255, 255, 255, 0.045);
  --tint-divider:             rgba(255, 255, 255, 0.07);

  /* state: ON (protected) */
  --tint-on:                  #3B82F6;
  --tint-on-strong:           #60A5FA;
  --tint-on-glow:             rgba(59, 130, 246, 0.55);
  --tint-on-glow-soft:        rgba(59, 130, 246, 0.22);

  /* state: OFF (paused) */
  --tint-off:                 #8B8F98;
  --tint-off-glow:            rgba(139, 143, 152, 0.0);     /* no glow when paused */

  /* state: ERROR (not protected) */
  --tint-error:               #EF4444;
  --tint-error-strong:        #F87171;
  --tint-error-glow:          rgba(239, 68, 68, 0.60);
  --tint-error-glow-soft:     rgba(239, 68, 68, 0.25);

  /* finding accent (used for the pulse + toast) */
  --tint-finding:             #93C5FD;                       /* lighter blue flash */
  --tint-warn:                #F59E0B;                       /* WARN-level rows */

  /* geometry */
  --tint-radius-pill:         18px;
  --tint-radius-panel:        16px;
  --tint-radius-row:          10px;
  --tint-gap:                 8px;

  /* type */
  --tint-font: -apple-system, BlinkMacSystemFont, "SF Pro Text", "Inter", system-ui, sans-serif;
  --tint-font-mono: "SF Mono", ui-monospace, "JetBrains Mono", Menlo, monospace;
  --tint-fs-xs: 11px;  --tint-fs-sm: 12px;  --tint-fs-md: 13px;  --tint-fs-lg: 15px;

  /* motion */
  --tint-ease-out:    cubic-bezier(0.16, 1, 0.3, 1);
  --tint-ease-inout:  cubic-bezier(0.65, 0, 0.35, 1);
  --tint-dur-fast:    140ms;
  --tint-dur-med:     240ms;
  --tint-dur-slow:    600ms;
}

@media (prefers-color-scheme: light) {
  :root {
    --tint-glass-bg:          rgba(248, 249, 252, 0.85);
    --tint-glass-bg-expanded: rgba(248, 249, 252, 0.92);
    --tint-glass-border:      rgba(0, 0, 0, 0.10);
    --tint-glass-highlight:   rgba(255, 255, 255, 0.60);
    --tint-text:              rgba(10, 12, 16, 0.90);
    --tint-text-muted:        rgba(10, 12, 16, 0.68);
    --tint-text-faint:        rgba(10, 12, 16, 0.62);
    --tint-link:              #1D4ED8;
    --tint-error-text:        #991B1B;
    --tint-row-bg:            rgba(0, 0, 0, 0.045);
    --tint-divider:           rgba(0, 0, 0, 0.08);
    --tint-shadow:            0 8px 28px rgba(0, 0, 0, 0.14);
  }
}
```

The pill follows the system appearance (dark/light). State colors stay the same in both.

---

## 4. The pill (collapsed)

```
          ╭──────────────────────────────────────────╮
          │  ◉🛡  Protected   ·  3 hidden    ⌘⇧E      │   ← ON (blue ring + soft blue glow)
          ╰──────────────────────────────────────────╯
          ╭──────────────────────────────────────────╮
          │  ○🛡  Paused      ·  12 min      ⌘⇧E      │   ← OFF (grey, no glow)
          ╰──────────────────────────────────────────╯
          ╭──────────────────────────────────────────╮
          │  ⚠🛡  Not protected · core offline  Retry │   ← ERROR (red ring + red glow)
          ╰──────────────────────────────────────────╯
```

- Size: height **36 px**, width **auto, min 200 / max 320 px** (356 px in ERROR, so
  `core not responding` fits in full), padding `0 14px`.
- Position: top-center of the display containing the mouse cursor, **12 px** below the menu
  bar (`workArea.y + 12`). Draggable horizontally along the top edge; position remembered
  per display.
- Contents (left → right):
  1. **State dot** 8 px, with 2 px ring in state color. ON: dot has a slow "breathing" glow
     (opacity 0.6 → 1.0, 3 s, infinite) — *the only idle animation*, disabled under
     reduced motion.
  2. **Shield icon** 14 px (SF-Symbol-like line icon; ship as inline SVG).
  3. **State label** `--tint-fs-md`, weight 600: `Protected` / `Paused` / `Not protected`.
  4. **Meta** `--tint-fs-sm`, `--tint-text-muted`, separated by `·`:
     ON → `N hidden` (secrets cleaned this session, hidden if 0);
     OFF → time paused (`12 min`);
     ERROR → reason (`core offline` / `core not responding`).
  5. **Hotkey hint** `--tint-fs-xs`, `--tint-text-faint`, monospace, e.g. `⌘⇧E`.
     ERROR replaces it with a **Retry** text button.
- Glass styling:
  ```css
  .pill {
    background: var(--tint-glass-bg);
    border: 1px solid var(--tint-glass-border);
    border-radius: var(--tint-radius-pill);
    box-shadow:
      inset 0 1px 0 var(--tint-glass-highlight),
      var(--tint-shadow),
      0 0 0 1px var(--state-ring, transparent),
      0 0 18px var(--state-glow, transparent);
    backdrop-filter: blur(var(--tint-glass-blur)) saturate(var(--tint-glass-saturate));
    color: var(--tint-text);
    font-family: var(--tint-font);
    transition: box-shadow var(--tint-dur-med) var(--tint-ease-out),
                background var(--tint-dur-med) var(--tint-ease-out);
  }
  .pill[data-state="on"]    { --state-ring: var(--tint-on-glow);    --state-glow: var(--tint-on-glow-soft); }
  .pill[data-state="off"]   { --state-ring: transparent;          --state-glow: transparent; }
  .pill[data-state="error"] { --state-ring: var(--tint-error-glow); --state-glow: var(--tint-error-glow-soft); }
  ```
- **Real desktop blur**: CSS `backdrop-filter` inside a transparent Electron window does NOT
  blur the desktop behind it. On macOS use native vibrancy on the window
  (`vibrancy: 'hud'`, `visualEffectState: 'active'`) and keep the CSS background slightly
  translucent on top of it. On other OSes fall back to the solid-ish `--tint-glass-bg`
  (no blur). Document this in `architecture.md`.
  **As built:** no vibrancy on any OS for v1. Native vibrancy fills the whole window rectangle, and
  its corner radius cannot match the 18 px pill, so a square of blur would show around it. Glass
  opacity went up instead (§3), which is what keeps text at 4.5:1 over any wallpaper without a blur.
- Hover: background → `--tint-glass-bg-expanded`, cursor pointer. Click → expand to Panel.
- The window is click-through **outside** the pill's rounded rect (see §9).

---

## 5. The panel (expanded)

```
╭──────────────────────────────────────────────╮
│ ◉🛡 Protected                    ⏸ Pause   ✕ │  header
│ Policy: default · 214 rules · clipboard      │  subheader (muted)
├──────────────────────────────────────────────┤
│ ● AWS access key ×1           clipboard  now │  REDACT row (blue bar left)
│   Cleaned · [[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]   │
│                         [Undo]  [Allow this] │
│ ● GitHub token ×2             clipboard  2m  │
│   Clipboard cleaned automatically            │
│ ● Possible password ×1        clipboard  5m  │  WARN row (amber bar left)
│   Not changed            [Clean clipboard]   │
├──────────────────────────────────────────────┤
│ Today: 4 hidden · 1 warning   Open audit log │  footer
╰──────────────────────────────────────────────╯
```

- Size **360 × auto (max 440 px)**, radius `--tint-radius-panel`, background
  `--tint-glass-bg-expanded`, same border/highlight/shadow as the pill. Grows downward from
  the pill's position with a `--tint-dur-med` `--tint-ease-out` height + opacity transition.
- Header: state dot + label (as pill), **Pause / Resume** button (same as hotkey),
  close `✕` (collapses back to pill; `Esc` does the same).
- Subheader: active policy id, loaded rule count, active sensors (`clipboard`, later `proxy`).
- **Feed**: newest first, max 50 rows kept in memory, scrollable, rows grouped by
  fingerprint within 60 s (`×N` counter increments instead of new row).
  - Row height ~56 px, radius `--tint-radius-row`, background `rgba(255,255,255,0.04)`,
    left 3 px bar in action color (REDACT → `--tint-on`, WARN → `--tint-warn`,
    BLOCK → `--tint-error`).
  - Line 1: human rule name + `×N` (weight 600) · source chip · relative time.
  - Line 2 (muted): outcome text; placeholder shown in `--tint-font-mono` — **never the value**.
  - Actions (text buttons, `--tint-fs-sm`): `Clean clipboard`, `Keep`, `Undo` (restores the previous
    clipboard; available 30 s; original kept only in main-process memory for that window, then the
    reference is dropped, since JavaScript strings cannot be erased), `Allow this` (allowlist by
    fingerprint, confirm inline).
- Empty state: shield icon 28 px faint + `Nothing caught yet. Copy away.`
- Footer: today's totals, `Open audit log` (opens `audit.jsonl` folder in Finder).
- The panel window becomes `focusable: true` only while expanded (so buttons and `Esc` work),
  and returns to non-focusable when collapsed. Click outside → collapse.

---

## 6. Edge glow (the "blue screen protector" effect)

A thin light along all four edges of the screen that tells you the protective layer is on —
like a tempered-glass protector catching the light.

- Implementation: one **separate** transparent window per display, covering the full display
  bounds: `frame:false, transparent:true, focusable:false, alwaysOnTop:'screen-saver',
  hasShadow:false, setIgnoreMouseEvents(true), setVisibleOnAllWorkspaces(true,{visibleOnFullScreen:true}),
  setContentProtection(true)`. It renders only a CSS inset glow; it can never receive clicks.
- Rendering:
  ```css
  .edge {
    position: fixed; inset: 0; pointer-events: none;
    border-radius: 10px;                           /* match display corner roundness */
    box-shadow:
      inset 0 0 0 1.5px var(--edge-line),
      inset 0 0 28px 2px var(--edge-glow);
    opacity: var(--edge-opacity, 0);
    transition: opacity var(--tint-dur-slow) var(--tint-ease-inout);
  }
  .edge[data-state="on"]    { --edge-line: rgba(96,165,250,.55); --edge-glow: rgba(59,130,246,.28); }
  .edge[data-state="error"] { --edge-line: rgba(248,113,113,.70); --edge-glow: rgba(239,68,68,.35); }
  ```
- Setting `edgeGlow`: `"persistent" | "flash" | "off"`, default **`"flash"`**.
  - `persistent`: ON keeps the glow at `--edge-opacity: 0.45`; ERROR at `0.8`.
  - `flash`: glow appears only on transitions and events (see §7), then fades to 0.
  - ERROR **always** shows a persistent red glow regardless of setting (except `off`) —
    being unprotected must be impossible to miss.
- Performance: the edge window must not repaint when idle (no infinite CSS animations on it).

---

## 7. States, transitions, motion

| Event | Pill | Edge glow (`flash`) | Tray |
|---|---|---|---|
| App start → core healthy | fade in 240 ms, state ON | blue sweep (below) | blue |
| Hotkey ON → OFF | ring/glow fade to grey 240 ms, label `Paused` | none | grey |
| Hotkey OFF → ON | ring blooms from dot outward 240 ms | blue sweep | blue |
| Finding (REDACT/BLOCK) | pulse: glow 18 px → 32 px → 18 px, color `--tint-finding`, 600 ms, once; toast row slides out | edges flash to 0.6 for 400 ms, fade 600 ms | unchanged |
| Finding (WARN) | same pulse in `--tint-warn`, half intensity | none | unchanged |
| Core lost | instant red; label `Not protected`; Retry | persistent red (0.8) | red |
| Core recovered | red → blue 240 ms | blue sweep | blue |
| OFF > 20 min (setting) | one grey pulse + meta `Paused · 20 min` | none | grey |

**Blue sweep** (the "protector clicks on" moment): edge glow opacity 0 → 0.7 over 300 ms
with `--tint-ease-out`, holds 200 ms, fades to 0 (flash) or to 0.45 (persistent) over 600 ms.
Optional refinement: animate a light gradient travelling around the border once
(conic-gradient mask rotating 0→360° in 900 ms). Skip under reduced motion.

**Toast row**: a mini row (32 px) slides down from under the pill
(translateY −8 → 0, opacity 0 → 1, 240 ms), auto-dismiss 6 s, hover pauses the timer. It reads
`AWS access key found · Clean` while the secret is in the clipboard, so one click cleans it, then
`AWS access key hidden · Undo`. Clicking its text opens the Panel.

All motion: disable under `prefers-reduced-motion: reduce` → state changes are instant,
no pulses, edge glow just appears/disappears.

---

## 8. Tray (menu bar)

- Template-style 18×18 shield icon; colored variants for ON (blue), OFF (grey, template so
  macOS tints it), ERROR (red with small `!`). Provide @1x/@2x PNGs generated from one SVG.
- Menu:
  ```
  ● Protected                 (disabled header, shows state)
  Pause protection     ⌘⇧E    (or "Resume protection")
  ─────────────
  Show pill            ✓  ⌘\   (hides and shows the pill; `pillHotkey` in settings.json)
  Edge glow           ▸ Flash / Always / Off
  Auto-clean clipboard ✓/✗
  ─────────────
  Open audit log…
  Preferences…        (v1: opens settings.json in default editor)
  ─────────────
  Quit Tinted
  ```

---

## 9. Window mechanics (Electron)

```ts
// Pill window
const pill = new BrowserWindow({
  width: 320, height: 36 + 440 + 16,      // room for the panel; content decides visible area
  frame: false, transparent: true, resizable: false, movable: false,
  hasShadow: false, focusable: false, skipTaskbar: true, show: false,
  alwaysOnTop: true, fullscreenable: false,
  vibrancy: process.platform === 'darwin' ? 'hud' : undefined,   // see §4 note
  visualEffectState: 'active',
  webPreferences: { preload, contextIsolation: true, nodeIntegration: false, sandbox: true },
});
pill.setAlwaysOnTop(true, 'screen-saver');
pill.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
pill.setContentProtection(true);                 // invisible in screenshots / screen sharing
pill.setIgnoreMouseEvents(true, { forward: true });
// Renderer reports pointerenter/pointerleave on the pill/panel element via IPC:
//   enter → pill.setIgnoreMouseEvents(false); leave → setIgnoreMouseEvents(true, {forward:true})
app.dock?.hide();                                // menu-bar app, no Dock icon
```

Note: native vibrancy applies to the whole window rect. If vibrancy makes the transparent
area around the pill visible, size the window tightly to the pill and resize it when the
panel expands (animate content, then `setBounds`). Prefer the tight-window approach if in
doubt, and report the choice.

Multi-display: pill follows the display with the cursor when the hotkey is pressed;
one edge-glow window per display, recreated on `screen` `display-added/removed/metrics-changed`.

---

## 10. Copy (UI text)

UI language: English for v1 (strings in `app/src/renderer/i18n/en.json`, ready for `ru`).

| Key | Text |
|---|---|
| state.on | Protected |
| state.off | Paused |
| state.error | Not protected |
| meta.hidden | {n} hidden |
| meta.paused | {duration} |
| error.offline | core offline |
| error.timeout | core not responding |
| action.retry | Retry |
| action.clean | Clean clipboard |
| action.cleanShort | Clean |
| action.keep | Keep |
| action.undo | Undo |
| action.allow | Allow this |
| action.pause | Pause |
| action.resume | Resume |
| row.cleaned | Cleaned · (the placeholder follows, in `--tint-font-mono`) |
| row.autoCleaned | Clipboard cleaned automatically |
| row.warnOnly | Not changed |
| toast.found | {ruleName} found |
| toast.foundMany | {n} secrets found |
| toast.hidden | {ruleName} hidden |
| toast.hiddenMany | {n} secrets hidden |
| error.clipboard | cannot read clipboard |
| empty.feed | Nothing caught yet. Copy away. |
| footer.today | Today: {hidden} hidden · {warnings} warnings |
| reminder.paused | Protection paused for {duration} |

Human rule names come from the rule set (`description` field, shortened ≤ 24 chars),
e.g. `AWS access key`, `GitHub token`, `Private key`, `Possible password`.

---

## 11. Accessibility

- Contrast: text ≥ 4.5:1 against the glass in both appearances (test over white and black
  wallpapers — glass contrast depends on what's behind it; bump bg opacity if needed).
- State always = color + icon + word.
- Full keyboard use when the panel is expanded: Tab order header → rows → footer, `Esc` closes.
- VoiceOver: pill has `role="status"` and `aria-live="polite"` announcing state changes and
  findings (`"AWS access key hidden from clipboard"`).

---

## 12. Assets to produce
- `app/assets/icons/shield.svg` (line icon) + tray PNGs (on/off/error, @1x/@2x).
- App icon 1024×1024 (blue glass shield on dark rounded square), `.icns` via electron-builder.
- README GIF: copy an `.env` snippet → pill pulses → Clean → paste shows placeholders
  (record with the pill's content protection temporarily disabled via a dev flag
  `TINTED_DEV_ALLOW_CAPTURE=1`).
