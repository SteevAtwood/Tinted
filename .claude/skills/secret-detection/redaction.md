# Redaction and placeholders

Redaction replaces each secret group with a deterministic placeholder. Determinism is a product requirement: v2's proxy depends on prompt caching, and tests depend on byte-identical output.

## Placeholder format

```
[[TINT:<RULE_ID_UPPER>:<fp6>]]        [[TINT:AWS_ACCESS_KEY_ID:7f3a9c]]
[[TINT:<RULE_ID_UPPER>:<fp6>-<n>]]    second distinct secret with the same fp6 in one input
```

- `RULE_ID_UPPER` is the rule id upper-cased with `-` replaced by `_`, using `Locale.ROOT`.
- `fp6` is the first 6 lowercase hex chars of `HMAC-SHA256(salt, secretValue)`, where `secretValue` is the secret group encoded as UTF-8.
- The same secret always gets the same placeholder, within one input and across runs with the same salt.

```java
static String fingerprint(byte[] salt, String secret) throws GeneralSecurityException {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(salt, "HmacSHA256"));
    byte[] h = mac.doFinal(secret.getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(h, 0, 3);           // 6 hex chars
}
```

`Mac` is not thread-safe. Create one per call or per thread, never a shared instance across virtual threads.

## Collisions

`fp6` is 24 bits. Within one input, if two different secrets share `fp6`, the first keeps the bare placeholder and later ones get `-2`, `-3` in order of first appearance. That suffix is stable for a given input but not across inputs, so document it in `docs/policy-reference.md`.

For allowlisting by fingerprint, 24 bits means roughly a 1 in 16 million chance that allowlisting one secret also allowlists another. Consider a longer `Finding.fingerprint` (for example 16 hex chars) used for allowlists and dedup, with `fp6` taken from its prefix for placeholders. That is a contract change in §5, so propose it rather than doing it silently.

## What gets replaced

- Only the secret group span. Surrounding text, including the key name, stays byte-identical.
- Only findings that survived the allowlist and whose policy action is `REDACT`, unless the maintainer settles the open WARN/BLOCK question differently (see `SKILL.md`).
- Overlapping findings: see `docs/policy-reference.md`. Findings above `ALLOW` merge into the strongest by action, severity, length, then ruleId, and the result covers the union of their spans. Never apply two replacements to one span, and never replace inside a placeholder.

Build the output in one forward pass over sorted, non-overlapping spans:

```java
StringBuilder out = new StringBuilder(text.length());
int cursor = 0;
for (Span s : spans) {                     // sorted by start, non-overlapping
    out.append(text, cursor, s.start());
    out.append(s.placeholder());
    cursor = s.end();
}
out.append(text, cursor, text.length());
```

Replacing from the end towards the start also works. Mixing the two, or mutating while iterating, shifts offsets.

## Idempotence

Re-scanning redacted output must yield zero findings for the redacted rules (Phase 2 AC). Placeholders are long, mixed-case, and sit inside `key = "..."` contexts, so generic assignment rules will match them unless excluded. Add a built-in exclusion, applied in the detector stage before policy, that drops any match whose secret group lies inside a placeholder naming a known rule:

```
\[\[TINT:([A-Z0-9_]+):[0-9a-f]{6}(?:-[0-9]{1,4})?\]\]
```

This exclusion is part of the engine, not the user's policy, so a user cannot turn it off by editing `default.json`.

## Salt

- 32 bytes from `SecureRandom`, generated on first run, stored at the platform app-support path (macOS: `~/Library/Application Support/Tinted/salt`).
- Create the file with `0600` from the start (`Files.createFile(path, PosixFilePermissions.asFileAttribute(...))`), not by `chmod` after writing. Refuse to start if an existing file is readable by group or others, with a message that names the path only.
- Never log the salt, its length is fine. Never include it in the daemon status.
- The engine takes the salt as a constructor argument, so tests pass a fixed salt and production passes the loaded one.

## Offsets and sizes

- Java `String` and JavaScript strings both index UTF-16 code units, so offsets from the daemon are valid in the Electron app without conversion. Confirm with a test that has an emoji before the secret.
- `maxInputBytes` counts UTF-8 bytes: `text.getBytes(UTF_8).length` in Java, `Buffer.byteLength(text, "utf8")` in the app. A string of 600 000 Cyrillic characters is about 1.2 MB.
- The CLI's `line:col` is 1-based and derived from the UTF-16 offsets. Say so in its help text.

## Required tests

1. Same input and salt twice: byte-identical `redactedText`.
2. Different salt: different placeholders, same structure.
3. Re-scan of redacted output: no findings for the redacted rules.
4. Two identical secrets in one input: one placeholder used twice.
5. Overlapping matches from two rules: one replacement, chosen by the rule above.
6. Text around the secret group, including line endings (`\r\n`), is unchanged.
