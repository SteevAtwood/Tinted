# Manual checks

What tests cannot prove, because it depends on macOS and on what a person sees. Each row records the date, machine, commit, and result. A check that has not run stays "not run".

Run the app with `cd app && mise exec -- npm run dev`, after building the daemon jar.

## Phase 4

| # | Check | Expected | Result |
| --- | --- | --- | --- |
| 1 | Record the screen with `Cmd+Shift+5`, and with QuickTime | Pill, panel, and edge glow are not in the recording | not run |
| 2 | Share the screen in one video-call app | Pill and glow are not visible to the other side | not run |
| 3 | Press the hotkey `⌘⇧E` with another app in front | The pill toggles between Protected and Paused, and that app keeps focus | not run |
| 4 | Press `⌘⇧E` with VS Code in front | Tinted wins and VS Code's Explorer shortcut stops working. Decide whether that default stays | not run |
| 5 | Click the pill once while typing in another app | The first click opens the panel. After `Esc`, typing continues in that app without clicking it | not run |
| 6 | With the panel open, click another app | The panel collapses and the click reaches that app | not run |
| 7 | Move the pointer over the empty area beside the pill and click | The click reaches the app underneath | not run |
| 8 | Drag the pill sideways, then quit and start the app | It stays where you left it, and a short press still opens the panel | not run |
| 9 | Look at the pill over a white and a dark wallpaper, in light and dark appearance | Text stays readable, with no square around the pill | not run |
| 10 | Turn on Reduce motion in System Settings and toggle | No pulse, sweep, or breathing dot | not run |
| 11 | Toggle, then kill Java with `pkill -9 -f core-daemon.jar` | Red pill, red tray icon, and a red edge glow within 3 s, blue again after the restart | not run |
| 12 | Open the tray menu | Every item works, and the icon has the right color in each state | not run |
| 13 | Use the app on a second display, if there is one | The hotkey brings the pill to the display under the pointer, and each display gets a glow | not run |

Automated in `app/e2e/smoke.spec.ts`, which CI runs on macOS: Java killed or hung turns the pill red within the limit and recovers, a chosen pause survives a core crash and an app restart, quitting or crashing the app leaves no Java process, and the feed holds metadata only. The pill also shows `Protected` under the strict CSP.
