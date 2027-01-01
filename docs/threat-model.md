# Threat model

What Tinted protects against, what it does not, and what it has to protect inside itself. The short version is in the README. This is the long one, and it is meant to be read with a sceptical eye: a guardrail that overstates itself is worse than none.

## What Tinted is for

One thing: stopping a person from pasting a secret into an AI tool by accident. A key copied out of a `.env` file, a token in a shell history line, a password in a config snippet. The person is on their own side. They want the secret kept out and would be glad to be told.

## What it protects against

- Secrets in text the user copies, while protection is on, in any app, when the secret matches one of the 218 rules: 203 imported from the gitleaks set at a pinned commit and 15 written for Tinted (see `THIRD_PARTY_NOTICES.md`).
- The secret staying in the clipboard after the user presses Clean: the placeholder goes in, and the HTML copy of the text is cleared with it, so a paste into a rich-text field does not bring the secret back.
- The same secret in the same session: Tinted replaces every finding in the text, and the same value gets the same placeholder across runs, so a redacted conversation stays readable.

## What it does not protect against

Each row is a real gap, with the honest reason.

| Gap | Why |
| --- | --- |
| Text the AI agent reads by itself: files, command output, tool results | Tinted v1 sees only the clipboard. This is v2, the local proxy. |
| Text typed by hand | No sensor for it. v1.5 may read the focused field through the Accessibility API, and that has its own prompts and limits. |
| A secret copied and pasted before Tinted's next tick | Tinted reads the clipboard every 500 ms. A paste inside that window carries the secret. A check answers in a few milliseconds after the read ([`benchmarks.md`](benchmarks.md)), so the window is the poll interval, not the scan. |
| Other apps reading the clipboard before Clean | A secret stays in the clipboard until the user presses Clean or auto-clean replaces it. Clipboard managers, Universal Clipboard, and any app that reads the pasteboard can take it first. Auto-clean narrows this to the poll interval plus a scan, and does not close it. |
| Secrets the rules do not know | Regex rules match formats. A new provider's key, a password that looks like a word, a key in a format gitleaks has no rule for: all missed. |
| Obfuscated secrets | See the table below. Tinted scans the text as written. It does not decode base64, join split strings, strip zero-width characters, or fold look-alike letters. |
| Text over 1 MiB | Not checked at all, by the policy's `maxInputBytes`. The pill stays blue. |
| A user who turns protection off | By design. The hotkey pauses it, and the tray says so. After 20 minutes paused the pill pulses once as a reminder. |
| A check that keeps failing | After three failed checks of the same text, Tinted gives up on it and the pill returns to blue. The error shows while it happens. |
| Malware running as the user | It can read the clipboard, the salt, the daemon token, and the allowlist, and call the daemon. Nothing in Tinted stands between two processes of the same user. |
| Root | Same, with less effort. |
| What was already pasted | AI apps keep their own history. Tinted cannot reach back into it. |

### Obfuscated secrets

The engine scans text as written. `fixtures/adversarial/` holds one example of each shape below, and a test asserts the recorded status, so this table cannot drift from the code. `tinted eval` reports the same counts.

| Shape | Example | Status | Why |
| --- | --- | --- | --- |
| Inside a fenced code block | a token under three backticks in Markdown | caught | A fence changes nothing for the rule. |
| Inside a URL query string | `?key=AKIA...&region=...` | caught | `?` and `=` are boundaries for the rule. |
| URL-encoded | `?key=%41KIA...` | missed | The rule accepts a percent-escape as a boundary before the key. It does not decode one inside it. |
| Base64 | `echo QVdT... \| base64 -d` | missed | Nothing decodes before scanning. |
| Split across string literals | `"AKIA" + "TINTED..."` | missed | A regex sees two short strings. |
| Line continuation | a backslash-newline inside the key | missed | No line joining before scanning. |
| Zero-width characters | U+200B inside the key | missed | They are not stripped. |
| Homoglyph | a Cyrillic А as the first letter of `AKIA` | missed | No confusables folding. |
| JSON escape | `AKIA...` | missed | No unescaping before scanning. |
| HTML entity | `&#65;KIA...` | missed | No entity decoding. |
| Reversed | the token written backwards | missed | |
| Spaced out | a space between every character | missed | |
| rot13 | the token rotated | missed | The generic rule warns about the assignment, but the token itself is not recognized. |
| Fullwidth letters | `ｇｈｐ_...` | missed | Same as rot13: the generic rule warns, the token is not recognized. |

Every one of these needs normalization before matching, with an offset map back to the original text so the redactor replaces the right span. That is a pipeline stage with a performance cost on large inputs, and v1 does not have it. The adversary here is not an attacker: it is the user's own text in an unusual shape, so the missed rows are a known limit and not a race.

## Assets inside Tinted

Things Tinted holds that would hurt if they leaked, and how each is kept.

| Asset | Where | Protection |
| --- | --- | --- |
| The salt | `~/Library/Application Support/Tinted/salt`, 32 random bytes | Created `0600` in a `0700` directory, written to a private temp file and linked into place. Never logged. With it, a fingerprint can be checked against a guessed value; without it, a fingerprint says nothing about the value. |
| The daemon token | `daemon.json`, new on every start | `0600`, written atomically, deleted on a clean stop. Compared in constant time. Required on every request, including health and shutdown. |
| The clipboard text | Main-process memory | Between a check and a Clean, main holds a keyed hash and metadata, and the text stays in the clipboard. After a Clean, the original is held for 30 s for Undo, or until something else is copied, then the reference is dropped. JavaScript strings cannot be erased, so a copy may sit in the heap until collected. The renderer never gets it. |
| The hash of the clipboard text | Main-process memory | HMAC-SHA256 with a key random per run and never stored, so a hash cannot be brute-forced back into a short password. |
| The audit log | `~/Library/Logs/Tinted/audit.jsonl`, rotated at 5 MB, 3 kept | `0600`. Holds rule id, category, severity, fingerprint, action, source, and duration. No text, no offsets. |
| The allowlist | `allowlist.json` beside the salt | `0600`. Fingerprints only. It says which values the user allowed; with the salt it could confirm a guessed value, without it nothing. |
| The policy file | `policies/default.json`, or the user's own | Allowlist regexes can describe what a secret looks like, so validation errors name a path and never echo a value. |
| Logs and errors | stderr, the audit log, HTTP error bodies, IPC | Metadata only, by rule: rule id, action, offsets, length, fingerprint, duration, error class. A test suite captures everything the daemon emits and searches it for every fixture secret and a per-run canary. |

## The daemon's own surface

The daemon listens on `127.0.0.1` on a random port. Anyone who can reach it is a process on this machine, and the token is the only thing that tells the app apart from them. So:

- A request without the token, or with it in the wrong place, gets `401` and loses its connection.
- Any `Origin` header gets `403`, so a web page cannot drive the daemon through the browser, and a non-loopback `Host` gets `403`, which stops DNS rebinding.
- Bodies are read under a limit, and oversized ones get `413`. A scan has a deadline, and one that misses it is interrupted.
- Requests run on platform threads: on Java 21 a virtual thread blocked inside the JDK server's `synchronized` reads pinned its carrier, and as many half-sent requests as there are cores stopped the server before any token check. Measured, and fixed.

What this does not stop: a local process can keep the daemon's 128 connections full and deny service. The app then shows the error state. That is visible, which is the point, and it protects nothing less than before.

## What a failure looks like

Tinted's failure modes are meant to be loud:

- Core down, hung, or refusing: the pill turns red within 3 s, with the reason, and the edge glow goes red in every mode but off.
- Clipboard unreadable three times in a row: red pill, `cannot read clipboard`.
- A check that times out: red, until the next health check passes.

The one quiet failure is a miss: a secret the rules do not match, or one in an obfuscated shape. The pill stays blue. That is the limit of rule-based detection, and the tables above are the honest account of it.
