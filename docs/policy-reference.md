# Policy reference

A policy decides what happens to each finding. Detectors only report. `policies/default.json` is the shipped policy. Check a file with `tinted policy validate <file>`.

## File format

| Key | Required | Meaning |
| --- | --- | --- |
| `id` | yes | Lowercase id of at most 64 letters, digits, `-`, or `_`. |
| `version` | yes | Must be `1`. |
| `defaultAction` | yes | Action for a finding no rule matches: `ALLOW`, `WARN`, `REDACT`, or `BLOCK`. |
| `maxInputBytes` | yes | Largest input in UTF-8 bytes, from 1 to 16777216. |
| `rules` | yes | Ordered list of `{ "match": {...}, "action": "..." }`. May be empty. |
| `allowlist` | no | `fingerprints`, `regexes`, and `ruleIds`. Each is optional. |

A `match` sets at least one of `severity`, `category`, and `ruleId`, each an array. A rule matches when every key it sets matches, and a key matches when the finding's value is in its array.

Unknown keys, duplicate keys, and wrong types are errors. Validation reports every problem with its JSON path and never echoes a value, because allowlist regexes may be sensitive.

## How a decision is made

1. **Size.** Input over `maxInputBytes` is rejected before any regex runs.
2. **Detect.** Rules report findings. Text that is already a placeholder is never a finding. This is built into the engine, so no policy can turn it off.
3. **Allowlist.** A finding is dropped when its rule id or fingerprint is listed, or when a regex matches its secret value. Regexes see the secret group only, not the surrounding line.
4. **Policy.** Each finding takes the action of the first matching rule, else `defaultAction`. Order matters: a broad rule placed early hides narrower ones after it.
5. **Overlaps.** See below.
6. **Decide.** The decision's action is the highest of its findings by `BLOCK > REDACT > WARN > ALLOW`, or `ALLOW` with no findings.
7. **Redact.** Only when the decision is `REDACT`.

Allowlists inside rules (`rules/tinted-rules.json`) are part of what a rule means, and run during detection. The policy allowlist is the user's own layer on top.

## Overlapping findings

Several rules can report the same text, so each overlapping group leaves one finding.

- Stronger actions go first, and a weaker finding that touches one is dropped. A `WARN` rule can never hide a `REDACT` one, even when its match is longer.
- Findings with the same action that overlap merge. The strongest names the result, by severity, then length, then rule id, and the result covers the union of their spans. No part of either secret stays visible.

This differs from "keep the longest match" on purpose. Keeping a longer `MEDIUM` match over a `CRITICAL` key inside it would leave the key in the text.

## Actions

| Action | `redactedText` | What it means |
| --- | --- | --- |
| `ALLOW` | absent | Nothing to do. Findings may still be listed. |
| `WARN` | absent | Show the finding. The text is unchanged. |
| `REDACT` | present | Findings with action `REDACT` are replaced. Findings with action `WARN` in the same text stay as they are. |
| `BLOCK` | absent | The text must not be used. `tinted scan --redact` prints nothing. |

## Placeholders

```
[[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]
[[TINT:AWS_ACCESS_KEY_ID:7f3a9c-2]]
```

The rule id is upper-cased with `-` mapped to `_`. The 6 hex characters are the start of `HMAC-SHA256(salt, secret)`. The same secret gets the same placeholder within an input and across runs with the same salt.

A `-2` suffix marks a different secret with the same rule and the same 6 characters, in order of first appearance. The suffix is stable for a given input but not across inputs.

`Finding.fingerprint` is the first 16 hex characters, and that is what `allowlist.fingerprints` takes. Six characters are too few to allowlist by: about 1 in 16 million other secrets would match.

## Exit codes of `tinted scan`

`0` no findings, `1` findings, `2` error. With `--redact`, the text goes to stdout and everything else goes to stderr, so the output can be piped.
