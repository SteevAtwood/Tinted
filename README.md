# Tinted

A local screen protector for AI tools. Tinted watches what you copy, and when the clipboard holds an API key, token, password, or private key, it offers to replace each secret with a placeholder such as `[[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]` before you paste it into Claude, ChatGPT, Cursor, or any other AI app.

Everything runs on your machine. Tinted sends nothing anywhere: no servers, no accounts, no telemetry.

> **Status: 0.1.0, the first release.** The menu-bar app watches what you copy. When the clipboard holds a secret, the pill shows it and offers to replace it with a placeholder. The release is an unsigned Apple silicon dmg with its own Java runtime inside, so installing takes one trip through System Settings, see [`docs/install.md`](docs/install.md). What changed and what is known to be wrong is in [`CHANGELOG.md`](CHANGELOG.md), and what was checked by hand is in [`docs/manual-checks.md`](docs/manual-checks.md). See [`docs/IMPLEMENTATION_PLAN.md`](docs/IMPLEMENTATION_PLAN.md) for the roadmap.

## How it works

- A macOS menu-bar app (Electron, TypeScript) shows a small glass pill at the top of the screen. Blue means protected, grey means paused, red means not protected.
- A local Java 21 daemon detects secrets with rules based on the open gitleaks rule set and redacts them with deterministic placeholders. It listens on `127.0.0.1` only.
- A global hotkey, `⌘⇧E`, turns protection on and off. A second one, `⌘\`, hides and shows the pill.

Design: [`docs/DESIGN.md`](docs/DESIGN.md), visual reference [`design/mockup.html`](design/mockup.html). How the pieces fit: [`docs/architecture.md`](docs/architecture.md).

## Limitations

Tinted v1 only sees what you copy. It does not see files or command output an AI agent reads by itself (planned for v2 as a local proxy), text you type by hand, or secrets its rules do not recognize. It is a guardrail you can switch off, not enforcement.

By default it offers to clean and does not do it unasked, so a secret stays in the clipboard until you press Clean, or turn on auto-clean in the menu-bar icon's menu. Other apps and clipboard managers can read it before that. Text over 1 MiB is not checked at all. After a Clean, the original stays in Tinted's memory for 30 s for Undo.

The rules match secrets as written. A key inside base64, split across two strings, or spelled with look-alike letters gets through: 2 of the 14 shapes in `fixtures/adversarial/` are caught. The full list, and everything else Tinted does not protect against, is in [`docs/threat-model.md`](docs/threat-model.md). How fast it is, and how well the rules do on the fixture corpus, is in [`docs/benchmarks.md`](docs/benchmarks.md).

## How it was built

Tinted is built with an AI coding agent, Claude Code, and the way the agent is directed is part of the repository:

- [`docs/IMPLEMENTATION_PLAN.md`](docs/IMPLEMENTATION_PLAN.md) is the plan the agent works from, one phase at a time. A phase ends with its checks, a list of what was done and what deviated, and a stop for review.
- [`CLAUDE.md`](CLAUDE.md) holds the standing instructions: the security rules that may not be broken, the commands that must pass, and the conventions.
- [`.claude/skills`](.claude/skills) holds what the agent has to know about this codebase: detection rules and fixtures, leak safety, the local daemon, the Electron shell, and Java and TypeScript practice.

The agent does not get the last word. Each phase is one pull request, and only a person merges it. What a test cannot prove is checked by hand and recorded in [`docs/manual-checks.md`](docs/manual-checks.md), with the checks that did not run marked as such.

## Install

Download the dmg from the [latest release](../../releases/latest), or build it, then open it and drag Tinted to Applications. The first launch is blocked by Gatekeeper because the app is unsigned; [`docs/install.md`](docs/install.md) has the steps past that, and what the app does and does not touch. No Java has to be installed: a trimmed runtime is inside the app.

## Development

Building, testing, and running from source: [`docs/development.md`](docs/development.md).

## License

[Apache License 2.0](LICENSE). Third-party notices: [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
