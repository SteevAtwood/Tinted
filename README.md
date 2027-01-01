# Tinted

A local screen protector for AI tools. Tinted watches what you copy, and when the clipboard holds an API key, a token, a password, or a private key, it offers to swap the secret for a placeholder before you paste it into Claude, ChatGPT, Cursor, or any other AI app.

![Tinted's pill at the top of a screen says one AWS access key was hidden. In the chat below, the pasted config holds a placeholder where the key was.](docs/images/hero.png)

Everything runs on your Mac. Tinted sends nothing anywhere: no servers, no accounts, no telemetry.

**[Download for macOS](../../releases/latest)** · [Install guide](docs/install.md) · [What changed](CHANGELOG.md) · [Website](https://steevatwood.github.io/Tinted/)

## What it does

- **Finds secrets in what you copy.** 218 rules know the shapes that leak most: AWS, GitHub, OpenAI, Anthropic, Stripe and Slack keys, JWTs, private keys, and passwords in connection strings and config files.
- **Cleans on one click.** Clean swaps each secret for a placeholder such as `[[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]`, so the text still makes sense to whoever reads it. Undo brings the original back for 30 seconds, Keep leaves the text as it is, and Allow this stops Tinted asking about that one value. Auto-clean does it without asking, and is off by default.
- **Always says where it stands.** The pill is blue when Tinted is protecting, grey when you paused it, and red when its checker has stopped and nothing is being checked. `Command + Shift + E` pauses and resumes, `Command + \` hides and shows the pill.
- **Stays out of your screen sharing.** The pill, the panel and the edge glow do not show in screen recordings or on video calls.
- **Remembers kinds, not values.** The history and the audit log hold what kind of secret was found and what was done with it. Tinted never writes the secret itself to disk or to a log.

## How it looks

![The pill in its three states: blue Protected, grey Paused, red Not protected.](docs/images/states.png)

The pill floats at the top of the screen. A shield in the menu bar shows the same state and holds the settings.

![A toast under the pill offers to clean an AWS access key. After Clean it says the key is hidden and offers Undo. The open panel lists three findings and what was done with each.](docs/images/clean.png)

Copy text with a key in it and a toast offers to clean it. A click on the pill opens the panel: what was found, and what happened to each.

How these pictures were made: Tinted asks macOS to keep its windows out of screen capture, so they were not taken with a screenshot tool. The pill, the toast, the panel and the edge glow are the app's own windows, drawn by the app in a test run that copies fake keys, and set on a drawn desktop. The edge glow is shown in its Always mode; by default it only flashes when something changes. `npm run readme-images` in `app/` makes the pictures again.

## Install

1. Download `Tinted-0.1.0-arm64.dmg` from the [latest release](../../releases/latest). Release 0.1.0 is for Apple silicon Macs, M1 and later.
2. Open the dmg and drag Tinted to Applications.
3. Open Tinted. macOS blocks the first launch, because the app is not signed with an Apple Developer certificate: open System Settings, Privacy & Security, and press **Open Anyway**.

A blue pill at the top of the screen and a shield in the menu bar mean it is running. Nothing else has to be installed: the Java runtime Tinted needs is inside the app. [`docs/install.md`](docs/install.md) has the first launch in detail, what Tinted touches on your Mac, and how to remove it.

## Limitations

Tinted v1 only sees what you copy. It does not see files or command output an AI agent reads by itself (planned for v2 as a local proxy), text you type by hand, or secrets its rules do not recognize. It is a guardrail you can switch off, not enforcement.

By default it offers to clean and does not do it unasked, so a secret stays in the clipboard until you press Clean, or turn on auto-clean in the menu-bar icon's menu. Other apps and clipboard managers can read it before that. Text over 1 MiB is not checked at all. After a Clean, the original stays in Tinted's memory for 30 s for Undo.

The rules match secrets as written. A key inside base64, split across two strings, or spelled with look-alike letters gets through: 2 of the 14 shapes in `fixtures/adversarial/` are caught. The full list, and everything else Tinted does not protect against, is in [`docs/threat-model.md`](docs/threat-model.md). How fast it is, and how well the rules do on the fixture corpus, is in [`docs/benchmarks.md`](docs/benchmarks.md).

## Under the hood

Tinted is two local processes. The app (Electron, TypeScript) owns the pill, the menu-bar shield, the shortcuts, and the clipboard watch. The core (Java 21, no framework) is a daemon that finds and replaces secrets. The app starts it, talks to it over HTTP on `127.0.0.1` with a token kept in a file only your user can read, and restarts it when it dies.

```mermaid
flowchart LR
  clipboard([Clipboard]) -- "read every 500 ms" --> app["App<br/>Electron, TypeScript"]
  app -- "text, over 127.0.0.1" --> core["Core daemon<br/>Java 21, RE2/J rules"]
  core -- "findings, cleaned text" --> app
  app -- "kind and count, never text" --> ui["Pill, toast, panel"]
```

- **Scans take linear time.** The rules run on RE2/J, which does not backtrack, so no text can make a scan hang. The daemon answers 10 KB of code in under 2 ms with no secret in it and in under 5 ms with an AWS key on every tenth line (p95 over loopback). The cost follows the rules that the words of a text switch on, so other text can take longer.
- **Secrets stay where they were found.** Logs, errors, events, and the audit file carry rule names, positions, and fingerprints, never text. A test captures everything the daemon emits and searches it for every fixture secret. The app's renderer is sandboxed and never receives clipboard text.
- **The rules are measured, misses included.** 203 rules come from gitleaks and 15 were written for Tinted. They are scored against files that must match, files that must not, and 14 shapes made to slip past, of which Tinted catches 2.
- **It is tested as a whole.** About 750 automated tests. The end-to-end ones start the real app with the real daemon, copy fake keys, kill the daemon, and check that the pill turns red and recovers. CI runs all of it on every pull request that touches the app or the core.
- **It ships as one file.** The dmg carries its own Java runtime, trimmed to the three modules the daemon needs.

More, for those who want it:

- [`docs/architecture.md`](docs/architecture.md): how the pieces fit, and why they are cut where they are.
- [`docs/threat-model.md`](docs/threat-model.md): what Tinted protects against, and everything it does not.
- [`docs/benchmarks.md`](docs/benchmarks.md): speed and detection numbers, with the machine and the method.
- [`docs/policy-reference.md`](docs/policy-reference.md): how a policy decides what happens to a finding.
- [`docs/DESIGN.md`](docs/DESIGN.md): the visual spec, with the mockup in [`design/mockup.html`](design/mockup.html).
- [`docs/manual-checks.md`](docs/manual-checks.md): what was checked by hand on a real Mac, and what was not.
- [`docs/IMPLEMENTATION_PLAN.md`](docs/IMPLEMENTATION_PLAN.md): the plan the project was built from, phase by phase.

## How it was built

Tinted is built with an AI coding agent, Claude Code, and the way the agent is directed is part of the repository:

- [`docs/IMPLEMENTATION_PLAN.md`](docs/IMPLEMENTATION_PLAN.md) is the plan the agent works from, one phase at a time. A phase ends with its checks, a list of what was done and what deviated, and a stop for review.
- [`CLAUDE.md`](CLAUDE.md) holds the standing instructions: the security rules that may not be broken, the commands that must pass, and the conventions.
- [`.claude/skills`](.claude/skills) holds what the agent has to know about this codebase: detection rules and fixtures, leak safety, the local daemon, the Electron shell, the UI spec, where files go, and Java and TypeScript practice.
- Two of those skills say how the agent has to work. [`implement`](.claude/skills/implement/SKILL.md) covers what to read before a change, how small the change has to stay, and what evidence each kind of change needs. [`code-review`](.claude/skills/code-review/SKILL.md) splits a review into roles, among them phase scope, leak safety, and detection quality, and asks every finding for a file, a failing scenario, and the rule or plan section it breaks.

The agent does not get the last word. Each phase is one pull request, and only a person merges it. What a test cannot prove is checked by hand and recorded in [`docs/manual-checks.md`](docs/manual-checks.md), with the checks that did not run marked as such.

## Development

Building, testing, and running from source: [`docs/development.md`](docs/development.md).

## License

[Apache License 2.0](LICENSE). Third-party notices: [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
