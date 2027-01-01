# Release checklist

How a dmg gets built and checked before anyone downloads it. Every release candidate gets a filled copy of the clean-machine section, with the date, the macOS version, the chip, the commit, and the dmg checksum. A row that was not checked stays "not run".

## Build

The dmg holds the app, the daemon jar, and a Java runtime trimmed to the three modules the daemon needs. Each architecture gets its own runtime, linked on a machine of that architecture, so a build is per machine:

```bash
# the daemon jar, from the core build
cd core && mvn -B verify

# the runtime for this machine, proved by a daemon run through every endpoint
cd ../app && npm ci && npm run jre

# the dmg for this machine, in app/dist/
npm run package
```

CI does the same on an Apple silicon runner for every pull request and every push to `main` that touches the app or the core, and keeps the arm64 dmg as a workflow artifact for 14 days, so an Intel machine can still produce the Apple silicon build. The Intel dmg comes from an Intel machine.

`npm run package` refuses to start without the runtime and the jar, since electron-builder would otherwise only warn and ship a dmg whose pill stays red, and it ends with `scripts/checkBundle.cjs` on the result.

`npm run package` also flips Electron's fuses on the packed binary (`app/scripts/afterPack.cjs`): no running as Node, no `NODE_OPTIONS`, no inspector flags, code loaded only from the asar, with its integrity checked. Flipping edits the binary, so the hook signs it ad hoc afterwards; Apple silicon refuses a binary without at least that.

## What to check on the build machine

- [ ] `app/dist/Tinted-<version>-<arch>.dmg` exists, and `shasum -a 256` of it is written down.
- [ ] The website gives the size of the new dmg: the line under the download button in `site/public/index.html`. The version and the file name there are held to the app by `site/site.test.mjs`.
- [ ] The release is published soon after the new version reaches `main`. That merge publishes the website again, and until the release is out the page names a dmg that its download button, which leads to the latest release, does not have yet.
- [ ] `Tinted.app/Contents/Resources/jre/bin/java` is executable and `-version` says 21.
- [ ] `Tinted.app/Contents/Resources/core/core-daemon.jar` is there.
- [ ] `Contents/Info.plist` has `LSUIElement` true, so no Dock icon.
- [ ] `codesign --verify --deep --strict --verbose=2 Tinted.app` passes (ad hoc signature).
- [ ] `node scripts/checkBundle.cjs` passes: it reads the fuses back, lists the asar, and runs `codesign --verify`. `npm run package` ends with it.
- [ ] Launching the built app with no Java on `PATH` turns the pill blue, and `ps` shows the daemon running from `Contents/Resources/jre/bin/java`.

## Clean machine

A fresh macOS user account, or a VM, with no Java installed: `/usr/libexec/java_home` must report none. This is the Phase 7 acceptance check, and it can only be done by a person.

| #   | Step                                                                                  | Expected                                                                                   | Result  |
| --- | ------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------ | ------- |
| 1   | Download the dmg through a browser, so it carries the quarantine flag, and install it | Dragging works; the first open is blocked by Gatekeeper                                    | not run |
| 2   | Open System Settings, Privacy & Security, Open Anyway                                 | Tinted opens after the confirmation. Write down the exact wording and where the button was | not run |
| 3   | Watch the pill                                                                        | Blue within 5 s, a blue shield in the menu bar, no Dock icon                               | not run |
| 4   | `pgrep -fl core-daemon` in Terminal                                                   | One Java process, and its path is inside `Tinted.app/Contents/Resources/jre`               | not run |
| 5   | Press the hotkey twice                                                                | Paused, then Protected                                                                     | not run |
| 6   | Copy the sample from `docs/manual-checks.md`, press Clean on the toast, paste         | Placeholders, no key                                                                       | not run |
| 7   | `pkill -9 -f core-daemon.jar`                                                         | Red within 3 s, blue again by itself                                                       | not run |
| 8   | Quit Tinted from the shield's menu, then `pgrep -fl core-daemon`                      | Nothing                                                                                    | not run |
| 9   | `stat -f %Lp ~/Library/Application\ Support/Tinted/salt`                              | `600`                                                                                      | not run |
| 10  | Record macOS version, chip, dmg SHA-256, and build commit here                        |                                                                                            | not run |

## Signing and notarization, when there is an account

Not automated, and not done for v1. The steps, so nothing has to be rediscovered:

1. A Developer ID Application certificate in the keychain of the build machine.
2. Hardened runtime with entitlements. The bundled JVM needs `com.apple.security.cs.allow-jit` and most likely `com.apple.security.cs.allow-unsigned-executable-memory` and `com.apple.security.cs.disable-library-validation`; find the exact set by signing, launching, and reading the crash log, and write down why each one stayed.
3. Sign every Mach-O file in `Contents/Resources/jre` inside out, then the app. electron-builder does this when `mac.identity` names the certificate and `hardenedRuntime` is true; it needs the entitlements file named in `mac.entitlements`.
4. `xcrun notarytool submit Tinted-<version>-<arch>.dmg --keychain-profile <profile> --wait`, then `xcrun stapler staple` the dmg.
5. Install on a clean machine through a browser download: no Gatekeeper dialog at all.
