# Installing Tinted

Tinted ships as a `.dmg` with everything inside: the app, the daemon, and a trimmed Java runtime. Nothing else has to be installed, and no system Java is used even if one is present.

## Which file

| Mac                          | File                         |
| ---------------------------- | ---------------------------- |
| Apple silicon (M1 and later) | `Tinted-<version>-arm64.dmg` |
| Intel                        | `Tinted-<version>-x64.dmg`   |

Apple menu, About This Mac, says which chip you have. The Intel build also runs on Apple silicon through Rosetta, which macOS offers to install, only slower. The Apple silicon build does not run on an Intel Mac.

Release 0.1.0 has the Apple silicon file only. The Intel one has to be built on an Intel Mac, with the commands in [`development.md`](development.md).

## Install

1. Open the dmg and drag Tinted to Applications.
2. Open Tinted from Applications. The first launch is where macOS steps in, see below.
3. A shield appears in the menu bar and a pill at the top of the screen. Blue means protected. There is no Dock icon and no window to find: the pill and the menu-bar shield are the whole app.

To quit, use Quit Tinted in the shield's menu.

## The first launch is blocked, on purpose

Tinted v1 is not signed with an Apple Developer certificate and not notarized. macOS refuses to open an unsigned app downloaded from the internet. On macOS 26 the dialog is titled “Tinted” Not Opened and says: Apple could not verify “Tinted” is free of malware that may harm your Mac or compromise your privacy. It offers Move to Trash and Done. Press **Done**. That is Gatekeeper doing its job, and the way past it changed in recent macOS versions:

- **macOS 15 Sequoia and later, including 26:** after the dialog, open System Settings, Privacy & Security, scroll down to the Security section, and press **Open Anyway** next to the note about Tinted. Confirm, and enter your password or Touch ID. macOS asks once; after that Tinted opens like any app.
- **macOS 14 and earlier:** right-click Tinted in Applications, choose Open, then press Open in the dialog.

If no Open Anyway button appears, the dmg was not downloaded through a browser and carries no quarantine flag, so macOS did not block it, or the attempt to open was more than a few minutes ago. Try opening Tinted again, then look in Privacy & Security right away.

The dialog above is quoted from macOS 26.7.2, where release 0.1.0 was installed from a browser download; `docs/manual-checks.md` has that check. The wording in Privacy & Security was not written down, and nothing has been checked on a fresh account yet. The clean-machine table in `docs/release-checklist.md` records what was seen once that is done; if the steps here do not match what you see, that table wins.

Why unsigned: signing and notarization need a paid Apple Developer account. The steps to do it are in `docs/release-checklist.md`, for when there is one.

## Permissions

Tinted asks for nothing. It reads the clipboard the way every app can, and writes to it only when you press Clean, Undo, or turn on auto-clean. On macOS 26.6.2 and 26.7.2 a background process reads the clipboard without any blocking prompt, and in the manual check on 26.7.2 macOS showed no banner or paste warning either. If yours shows one, say what it said in an issue.

Tinted writes its own files under `~/Library/Application Support/Tinted` and `~/Library/Logs/Tinted`, readable by your user only. `docs/architecture.md` lists them.

## Uninstall

Quit Tinted, drag it from Applications to the Bin, and delete the two folders above if you want nothing left. macOS also keeps a small preferences file for every app, `~/Library/Preferences/dev.tinted.app.plist`; delete that too for a clean slate. Nothing is installed anywhere else.

## Checking the download

Each release lists the SHA-256 of its dmg files. To compare:

```bash
shasum -a 256 ~/Downloads/Tinted-*.dmg
```
