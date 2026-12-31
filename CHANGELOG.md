# Changelog

## 0.1.0 (2026-12-31)

The first release. This is Tinted v1 as the plan describes it: a menu-bar app that watches the clipboard, and a local daemon that finds secrets and replaces them with placeholders.

### What is in it

- Detection with 218 rules, 203 imported from gitleaks v8.30.1 and 15 written for Tinted. They run on RE2/J, so a scan takes linear time.
- Clean, Keep, Undo within 30 s, and Allow this for one value. Auto-clean is there and off by default.
- A pill, a panel, and an edge glow that stay out of screen recordings and screen sharing.
- `⌘⇧E` pauses and resumes protection. `⌘\` hides and shows the pill.
- An audit log with metadata only. No text and no secret value is written anywhere.
- A dmg for Apple silicon with a trimmed Java 21 runtime inside, so no Java has to be installed.

### Known issues

- The app is not signed or notarized. The first launch needs **Open Anyway** in System Settings, see [`docs/install.md`](docs/install.md).
- The panel stayed open once after a click in another app, on macOS 26.7.2. It did not happen again in later tries. `Esc` or the close button closes it.
- One check that fails or times out turns the pill red, with `Not protected`, though the daemon is healthy. It goes back to blue at the next health check, and Retry restarts a daemon that did not need it.
- The panel cannot take back an Allow. [`docs/policy-reference.md`](docs/policy-reference.md) has the way to do it by hand.
- There is no Intel build. It has to be built on an Intel Mac.

### Not checked

- An install on a fresh macOS account with no Java, from a dmg downloaded through a browser. This is the table in [`docs/release-checklist.md`](docs/release-checklist.md).
- A real logout or restart with Tinted running. The quit request macOS sends at logout was answered without an error on the dev build.
- A copy from a password manager, and a second display.

Everything that was checked by hand is in [`docs/manual-checks.md`](docs/manual-checks.md).
