---
name: secret-detection
description: "Use when writing or reviewing Tinted detectors, rules, gitleaks import, policy evaluation, allowlists, redaction, placeholders, fixtures, or detection metrics."
---

# Secret detection

The engine is the product. A missed secret is a silent failure and a false positive trains the user to turn protection off, so every detection change ships with evidence for both.

Read first: `CLAUDE.md` (hard rules), `docs/IMPLEMENTATION_PLAN.md` §2 core design rules, §5 contracts, §6 policy format, and the phase you are in (Phase 1 detection, Phase 2 policy and redaction, Phase 6 metrics). Apply `leak-safety` to every line that touches input text.

## The pipeline

`GuardEngine.evaluate(GuardInput)` runs one fixed sequence. Keep each stage's job inside that stage.

1. **Bound.** Reject input over `maxInputBytes` before any regex runs. The limit is UTF-8 bytes, not `String.length()`.
2. **Detect.** Each `Detector` returns `RawMatch` values: ruleId, match span, secret group span. Detectors report. They never choose an action, never look at `Source`, never read policy.
3. **Allowlist.** Drop findings whose fingerprint, ruleId, or allowlist regex matches. Dropped findings still count in metrics and never reach the UI.
4. **Policy.** Each remaining finding takes the action of the first matching policy rule, else `defaultAction`. The decision action is the highest by precedence `BLOCK > REDACT > WARN > ALLOW`.
5. **Redact.** Only when the decision is `REDACT`. See [redaction.md](redaction.md).
6. **Decide.** Return `Decision` with findings sorted by `start`, then `end`, then `ruleId`, so output is deterministic.

The engine never learns where text came from beyond the `Source` enum, and it makes no network or file calls during `evaluate` (rules and policy load once at startup).

## Detector rules

- **RE2/J only.** Compile every rule with `com.google.re2j.Pattern`. Linear time is the ReDoS defence. `java.util.regex` is allowed only for code that never sees rule patterns or user input.
- **Keyword prefilter is the main performance lever.** Lowercase the input once with `Locale.ROOT`, then run a rule's regex only if one of its keywords occurs. A rule with no keywords always runs; the prefilter may skip work, never findings.
- **Use the lowered copy only for containment checks.** Lowercasing can change string length (for example `İ` becomes two chars), so every offset comes from the original text.
- **Entropy applies to the secret group only**, never to the whole match or line. A rule without a threshold skips the check.
- **Secret group defines what is replaced.** In `AWS_SECRET=abc...` the finding offsets cover the value, the key name stays.
- **Bounded work.** No per-input regex compilation, no unbounded loops over matches of zero length, and a per-request deadline enforced by the caller (§7: 200 ms for `/v1/check`).

```java
String lower = text.toLowerCase(Locale.ROOT);           // containment only, never offsets
for (CompiledRule rule : rules) {
    if (!rule.keywords().isEmpty() && rule.keywords().stream().noneMatch(lower::contains)) {
        continue;
    }
    Matcher m = rule.pattern().matcher(text);
    while (m.find()) {
        int g = rule.secretGroup();
        int s = m.start(g), e = m.end(g);
        if (s < 0) continue;                                  // optional group did not participate
        if (rule.entropy() > 0 && shannon(text, s, e) < rule.entropy()) continue;
        out.add(new RawMatch(rule.id(), m.start(), m.end(), s, e));
    }
}
```

Add a test that puts a non-BMP character (an emoji) before a secret and asserts the reported offsets. Java and JavaScript both index strings in UTF-16 code units, so correct offsets transfer to the app unchanged.

## Policy rules

- First matching rule wins. A broad rule placed early shadows narrower ones later: with the default policy, if `generic-api-key` is rated `HIGH`, the `REDACT` severity rule catches it and the `WARN` rule for that ruleId never fires. Surface shadowed rules to the maintainer instead of reordering silently. A `tinted policy validate` warning for unreachable rules is a reasonable Phase 2 addition; propose it rather than adding it unasked.
- Allowlist runs before policy. The plan does not say whether an allowlist regex matches the secret group or the surrounding line. Gitleaks defaults to the secret. This is a decision for the maintainer; until it is made, match the secret group and document it in `docs/policy-reference.md`.
- Invalid policy stops the daemon with an error that names the JSON path and the problem, never the offending value (allowlist regexes may themselves be sensitive, §11).

## Adding or changing a detector

Done means all of these hold:

1. The rule is in `rules/tinted-rules.json` (imported or curated) with id, description, regex, secretGroup, keywords, entropy, category, severity, and a short UI name of at most 24 characters.
2. At least 2 true-positive and 2 false-positive fixtures exist, with `fixtures/manifest.json` entries. See [fixtures.md](fixtures.md).
3. Manifest-driven tests are green with the policy the tests declare.
4. Redacting a true positive and re-scanning yields zero findings for that rule.
5. If the rule has no keywords and `core-bench` already has benchmarks (Phase 6 onward), a JMH run shows the cost on the 100 KB input (see `java-best-practices`). Before that, note the missing keywords in the change description.
6. `docs/policy-reference.md` or the rules notes mention anything surprising about the rule.

## Determinism

Same input, policy, and salt produce the same `Decision` and byte-identical redacted text. Avoid iteration over `HashMap`/`HashSet` where order reaches output, sort findings, and inject the salt and clock into the engine so tests control them.

## Open decisions to surface, not settle

Raise these with the maintainer when your change depends on them:

- Category and severity for imported rules (gitleaks has neither). See [rules-import.md](rules-import.md).
- Allowlist regex target: secret group or line.
- The default allowlist `(?i)example|dummy|changeme|xxxx` drops AWS's documented example key, which the plan also suggests for fixtures. See [fixtures.md](fixtures.md).
- What `redactedText` means for `WARN` findings (the UI offers **Clean** on WARN rows, but §5 only returns redacted text for `REDACT`) and what `BLOCK` does to clipboard text.
- Fingerprint length for allowlisting. `fp6` is 24 bits; see [redaction.md](redaction.md).

## References

- Importing or updating gitleaks rules, mapping categories and severities: [rules-import.md](rules-import.md)
- Writing fixtures, manifest entries, or the known-real guard: [fixtures.md](fixtures.md)
- Placeholders, overlaps, salt, idempotence, offsets: [redaction.md](redaction.md)
- Precision and recall, `core-cli eval`, adversarial inputs, honest reporting: [metrics-and-adversarial.md](metrics-and-adversarial.md)
