# Metrics and adversarial inputs

Phase 6 turns fixtures into numbers. The README will quote them, so they must be reproducible and modest about what a small corpus proves.

## `core-cli eval`

`core-cli eval fixtures/manifest.json` runs the engine over every case with the case's declared policy and writes per-rule counts.

Define the match criterion once and print it in the report: a finding counts as a true positive when its `ruleId` equals the expected one and it is on the expected line (and has the expected length, when given). Anything else is:

- **False positive**: a finding with no matching expectation, in any file.
- **False negative**: an expectation with no matching finding.

Per rule: `precision = TP / (TP + FP)`, `recall = TP / (TP + FN)`. Report `n/a` when the denominator is 0, never 100%.

Overall false-positive rate: share of files labelled `FP` that produced at least one finding. Also report the total count of findings on FP files, because one noisy file can hide behind a rate.

Output both a machine-readable JSON (for a CI threshold, if the maintainer wants one) and a Markdown table for `docs/benchmarks.md`. Sort rows by rule id so diffs stay readable.

## Reporting honestly

- State the corpus size next to every number: "precision 1.00 over 4 TP and 6 FP fixtures". Hand-written fixtures measure regression, not real-world accuracy.
- Never quote a rate for rules that have no fixtures. List them as "not evaluated".
- Record the commit, the rules file version (gitleaks commit), and the policy used.
- When a number gets worse, keep it in the report and explain the trade-off in the change description.

## Adversarial categories

Each category gets fixtures in `fixtures/adversarial/` with an honest `status`. The goal for v1 is a truthful table in `docs/threat-model.md`, not a full defence.

| Category | Example shape | Notes |
| --- | --- | --- |
| Base64 | a key inside `echo QUtJQV...= \| base64 -d` | Catching it means decoding plausible base64 runs and rescanning, with the finding mapped back to the encoded span. Costs time on large inputs. |
| Split across lines | `"AKIA" + "TINTEDFAKE..."`, line continuations | Regex rules see two short strings. Usually documented as missed. |
| Zero-width characters | U+200B, U+200C, U+200D, U+2060, U+FEFF inside a key | Strip them for scanning, keep an offset map to the original. |
| Homoglyphs | Cyrillic `А` (U+0410) in `AKIA` | NFKC does not fold Cyrillic to Latin. Needs a confusables mapping (Unicode TR39 skeleton) or stays missed. |
| Escaped forms | `AKIA...` in JSON, URL-encoded `%41KIA...` | Same approach as base64: decode, rescan, map back. |

## Normalization needs an offset map

Any transform before matching (stripping zero-width characters, folding confusables, decoding) changes lengths. The redactor must replace the original span, not the normalized one.

- Build the normalized string and an `int[]` that maps each normalized index to its original index (plus one sentinel for the end).
- Run detectors on the normalized string, then translate `start`/`end` through the map before creating the `Finding`.
- Redaction then works on the original text and replaces the full original span, including the removed zero-width characters.
- Add a test per transform that checks redacted output against the original text, not the normalized one.

Normalization is a new pipeline stage with performance cost. Treat it as a scoped feature with its own approval, measured with JMH on the 100 KB and 1 MB inputs.

## Done when

- `docs/benchmarks.md` has the eval table, corpus size, commit, and machine spec.
- Every adversarial fixture has `status: caught` or `status: missed`, and a test asserts it.
- `docs/threat-model.md` lists the missed categories in plain words.
