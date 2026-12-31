# Manual checks

What tests cannot prove, because it depends on macOS and on what a person sees. Each row records the date, machine, commit, and result. A check that has not run stays "not run".

Run the app with `cd app && mise exec -- npm run dev`, after building the daemon jar.

The 2026-12-31 results are from the packaged arm64 app, installed from the dmg built at `96e616d`, on a MacBook Pro (`Mac17,9`, Apple M5 Pro) with macOS 26.7.2. On the same machine the e2e suite passed against the dev build, 25 tests with the CI-only one skipped. A row it covers says so and still counts as not run by hand.

## Phase 7

The clean-machine install, on a fresh macOS user account with no Java, is the table in `docs/release-checklist.md`. It is the Phase 7 acceptance check and has not run.

## Phase 6

| # | Check | Expected | Result |
| --- | --- | --- | --- |
| 1 | Copy the sample from Phase 5, open the panel, press `Allow this` on the key's row | The button turns into `Allow for good?` and nothing changes yet | not run by hand; the e2e suite covers it |
| 2 | Press `Allow for good?` | The row says `Allowed`, the toast goes, and the clipboard is unchanged | not run by hand; the e2e suite covers it |
| 3 | Quit the app, start it, copy the same sample again | No toast and no row for the key; the password still gets a row | not run by hand; the e2e suite covers it |

## Phase 5

| # | Check | Expected | Result |
| --- | --- | --- | --- |
| 1 | Run the app for a few minutes on macOS 26 and copy text in other apps | No macOS prompt, banner, or paste warning about Tinted or Electron reading the clipboard | pass, 2026-12-31 |
| 2 | Copy the sample below in any app | Within 1 s the pill pulses and a toast says `2 secrets found` with `Clean` | pass, 2026-12-31 |
| 3 | Press `Clean` on the toast, then paste into a text editor | The placeholders are there, and neither value | pass, 2026-12-31 |
| 4 | Copy a key from a web page, press `Clean`, and paste into a rich-text field such as a chat input | Only the placeholder, with no formatted copy of the key | pass, 2026-12-31 |
| 5 | After a Clean, press `Undo` within 30 s, then paste | The original text is back | not run by hand; the e2e suite covers it |
| 6 | Copy a key, then copy something else, then open the panel | No `Clean` on the old row, and the newer text stays untouched | pass, 2026-12-31 |
| 7 | Copy ordinary code | No toast and no new row | not run by hand; the e2e suite covers it |
| 8 | Pause, copy a key | Nothing happens. On resume, the toast appears | not run by hand; the e2e suite covers it |
| 9 | Turn on `Auto-clean clipboard` in the tray menu, copy the sample below, paste | The key is a placeholder without pressing anything. The password is still there, and the panel still offers to clean it | not run by hand; the e2e suite covers it |
| 10 | Copy something from a password manager | Note what happens. It is scanned like any other text | not run |

Sample to copy, all fake:

```
AWS_ACCESS_KEY_ID=AKIATINTEDFAKE234567
password = "q7TINTEDfake!Pw#92xZ"
```

## Phase 4

| # | Check | Expected | Result |
| --- | --- | --- | --- |
| 1 | Record the screen with `Cmd+Shift+5`, and with QuickTime | Pill, panel, and edge glow are not in the recording | pass with `Cmd+Shift+5`, 2026-12-31; QuickTime not run |
| 2 | Share the screen in one video-call app | Pill and glow are not visible to the other side | pass, 2026-12-31 |
| 3 | Press the hotkey `⌘⇧E` with another app in front | The pill toggles between Protected and Paused, and that app keeps focus | pass, 2026-12-31 |
| 4 | Press `⌘⇧E` with VS Code in front | Tinted toggles between Protected and Paused | pass, 2026-12-31. The default stays for v1 |
| 5 | Click the pill once while typing in another app | The first click opens the panel. After `Esc`, typing continues in that app without clicking it | pass, 2026-12-31 |
| 6 | With the panel open, click another app | The panel collapses and the click reaches that app | not run |
| 7 | Move the pointer over the empty area beside the pill and click | The click reaches the app underneath | pass, 2026-12-31 |
| 8 | Drag the pill sideways, then quit and start the app | It stays where you left it, and a short press still opens the panel | pass, 2026-12-31 |
| 9 | Look at the pill over a white and a dark wallpaper, in light and dark appearance | Text stays readable, with no square around the pill | pass, 2026-12-31 |
| 10 | Turn on Reduce motion in System Settings and toggle | No pulse, sweep, or breathing dot | pass, 2026-12-31. In the default `Flash` mode the edges do not show at all: with no animation the glow goes straight to its resting opacity, which is 0 |
| 11 | Toggle, then kill Java with `pkill -9 -f core-daemon.jar` | Red pill, red tray icon, and a red edge glow within 3 s, blue again after the restart | not run by hand; the e2e suite covers it |
| 12 | Open the tray menu | Every item works, and the icon has the right color in each state | pass, 2026-12-31 |
| 13 | Use the app on a second display, if there is one | The hotkey brings the pill to the display under the pointer, and each display gets a glow | not run |
| 14 | Press `⌘\` twice | The pill hides and comes back. The tray icon stays, and protection stays on | pass, 2026-12-31 |
| 15 | After a toast has gone, click where it was without moving the pointer | The click reaches the app underneath | pass, 2026-12-31 |
| 16 | Send the quit request macOS sends at logout: `osascript -e 'tell application "Tinted" to quit'` | It is answered without an error, and the app and its Java process are gone within 2 s | pass on the dev build, 2026-12-31: answered in 0.1 s, gone in 0.8 s. A real logout has not been tried |

Automated in `app/e2e/smoke.spec.ts`, which CI runs on macOS: Java killed or hung turns the pill red within the limit and recovers, a chosen pause survives a core crash and an app restart, quitting or crashing the app leaves no Java process, and the feed holds metadata only. The pill also shows `Protected` under the strict CSP.
