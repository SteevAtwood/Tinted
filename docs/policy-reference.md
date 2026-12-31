# Policy reference

A policy decides what happens to each finding. Detectors only report. `policies/default.json` is the shipped policy. Check a file with `tinted policy validate <file>`.

## File format

| Key | Required | Meaning |
| --- | --- | --- |
| `id` | yes | Lowercase id of at most 64 letters, digits, `-`, or `_`, starting with a letter or digit. |
| `version` | yes | Must be `1`. |
| `defaultAction` | yes | Action for a finding no rule matches: `ALLOW`, `WARN`, `REDACT`, or `BLOCK`. |
| `maxInputBytes` | yes | Largest input in UTF-8 bytes, from 1 to 16777216. |
| `rules` | yes | Ordered list of `{ "match": {...}, "action": "..." }`. May be empty. |
| `allowlist` | no | `fingerprints`, `regexes`, and `ruleIds`. Each is optional. |

A `match` sets at least one of `severity`, `category`, and `ruleId`, each an array. A rule matches when every key it sets matches, and a key matches when the finding's value is in its array.

Unknown keys, duplicate keys, and wrong types are errors. Validation reports every problem it can reach with its JSON path, or the line and column for broken JSON. It never echoes a value, because allowlist regexes may be sensitive. A regex that matches empty text is an error, because it would allowlist every secret.

## How a decision is made

1. **Size.** Input over `maxInputBytes` is rejected before any regex runs. See "Size limits".
2. **Detect.** Rules report findings. A span inside a real placeholder, one naming a rule the engine knows, is never a finding. This is built into the engine, so no policy can turn it off.
3. **Allowlist.** A finding is dropped when its rule id or fingerprint is listed, or when a regex matches its secret value. Regexes see the secret group only, not the surrounding line, and search anywhere in it, so anchor them. An unanchored `xxxx` would drop any private key that happens to hold those letters.
4. **Policy.** Each finding takes the action of the first matching rule, else `defaultAction`. Order matters: a broad rule placed early hides narrower ones after it.
5. **Overlaps.** See below.
6. **Decide.** The decision's action is the highest of its findings by `BLOCK > REDACT > WARN > ALLOW`, or `ALLOW` with no findings.
7. **Redact.** Only when the decision is `REDACT`.

Allowlists inside rules (`rules/tinted-rules.json`) are part of what a rule means, and run during detection. The policy allowlist is the user's own layer on top.

## Allow this

The panel's `Allow this` button adds the finding's fingerprint to a runtime allowlist, through `POST /v1/allowlist`. The daemon keeps it in `allowlist.json` beside the salt, so it survives restarts, and reads it on every scan, so the next check already honors it. The policy file is never changed: it stays the user's own document.

A fingerprint names one value, not a rule. Allowing a key once does not allow other keys of the same kind. The allowlist holds fingerprints only, which say nothing about the value without the salt.

The panel cannot take an allowance back. To do that, quit Tinted, delete `~/Library/Application Support/Tinted/allowlist.json`, and start it again. That removes every allowance, since a fingerprint does not say which value it stands for.

## Size limits

`maxInputBytes` counts the UTF-8 bytes of the decoded text. The daemon's body limit is a different number, because a JSON body is larger than the text it carries. Its limit on `/v1/check` is `6 × maxInputBytes + 1 KiB`: `\u0001` turns one byte into six, and the extra KiB holds the rest of the JSON. So text that fits `maxInputBytes` never gets rejected for how the client escaped it.

Over either limit the daemon answers `413`, and the client treats the text as `BLOCK`. It was not scanned, so it must not be pasted as if it were clean. `tinted scan` exits with `2` instead.

## Overlapping findings

Several rules can report the same text, so each overlapping group leaves one finding.

- Findings with an action above `ALLOW` that overlap merge into one. The strongest names it, by action, then severity, then length, then rule id. It takes that action and covers the union of their spans, and its fingerprint describes that whole span when the merge widened it.
- An `ALLOW` finding that touches one of those is dropped.

So a `WARN` rule can never hide a `REDACT` one, and no part of either value stays visible. This differs from "keep the longest match" on purpose: keeping a longer `MEDIUM` match over a `CRITICAL` key inside it would leave the key in the text. The cost is that a value around a key is replaced too, and two `REDACT` secrets bridged by one `WARN` match become a single placeholder.

## Actions

| Action | `redactedText` | What it means |
| --- | --- | --- |
| `ALLOW` | absent | Nothing to do. Findings may still be listed. |
| `WARN` | absent | Show the finding. The text is unchanged. |
| `REDACT` | present | Findings with action `REDACT` are replaced. Findings with action `WARN` in the same text stay as they are. |
| `BLOCK` | absent | The text must not be used. `tinted scan --redact` prints nothing. |

The policy decides what happens unasked. When the user presses Clean, the daemon's `/v1/redact` replaces everything above `ALLOW` in that text, including `WARN` and `BLOCK` findings, because that is the user's choice for this one text.

## Placeholders

```
[[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]
[[TINT:AWS_ACCESS_KEY_ID:7f3a9c-2]]
```

The rule id is upper-cased with `-` mapped to `_`. The 6 hex characters are the start of `HMAC-SHA256(salt, secret)`. The same secret gets the same placeholder within an input and across runs with the same salt.

A `-2` suffix marks a different secret with the same rule and the same 6 characters, in order of first appearance. The suffix is stable for a given input but not across inputs.

`Finding.fingerprint` is the first 16 hex characters, and that is what `allowlist.fingerprints` takes. Six characters are too few to allowlist by: about 1 in 16 million other secrets would match.

## Exit codes of `tinted scan`

`0` no findings, `1` findings, `2` error.

With `--redact`, the text goes to stdout as UTF-8 and everything else goes to stderr, so the output can be piped. **Findings with action `WARN` stay in that text**, and stderr says how many did.
