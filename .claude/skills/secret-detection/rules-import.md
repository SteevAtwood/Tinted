# Importing gitleaks rules

Tinted reuses the open gitleaks rule set (MIT) instead of writing regexes from scratch. The import is a build-time conversion: `rules/gitleaks.toml` (vendored, pinned) goes through `core-cli rules import` and produces `rules/tinted-rules.json`, the only file the engine loads.

## Vendoring

1. Take `config/gitleaks.toml` from the gitleaks repository at a specific commit. Never track a branch.
2. Store it unmodified as `rules/gitleaks.toml`. Local changes go into the curated mapping file or the converter, so the next upgrade is a clean replace.
3. Record in `THIRD_PARTY_NOTICES.md`: project name, repository URL, commit SHA, date vendored, and the full MIT license text with the copyright line from that commit.
4. Upgrading means repeating steps 1 to 3, rerunning the import, and reviewing the diff of `rules/tinted-rules.json` plus the eval report. A rule that changes behaviour needs its fixtures rechecked.

## Fields to convert

Gitleaks `[[rules]]` entries carry (verify names against the pinned commit, the schema has evolved):

| gitleaks | tinted-rules.json | Notes |
| --- | --- | --- |
| `id` | `id` | Keep as is. Placeholders use it upper-cased with `-` mapped to `_`. |
| `description` | `description` | Also the source for the short UI name. |
| `regex` | `regex` | Must compile in RE2/J or the rule is skipped. |
| `secretGroup` | `secretGroup` | Check how the pinned gitleaks picks a group when this is unset (full match or first non-empty group) and replicate that exactly. |
| `entropy` | `entropy` | Shannon threshold on the secret group. |
| `keywords` | `keywords` | Lowercase on import. |
| `path` | none | Path-only rules are irrelevant for clipboard text. Skip rules that have `path` and no `regex`; for rules with both, keep the regex and drop the path condition, and list them in the report. |
| `tags` | none | Informational only. |
| allowlists | see below | |
| none | `category`, `severity` | Not in gitleaks. Comes from the mapping file. |

## Regex compatibility

Gitleaks runs on Go's `regexp`, which uses RE2 syntax, so most rules compile unchanged in RE2/J. Do not assume all of them do. The converter compiles every regex with `com.google.re2j.Pattern.compile` and on failure skips the rule and records `id` plus the exception class and a short reason (never a sample input). Named group syntax is a known difference to check: RE2/J supports `(?P<name>...)`; verify whether the pinned RE2/J also accepts `(?<name>...)` if any rule uses it.

The import prints a summary: total rules, imported, skipped by reason (path-only, regex did not compile, explicitly excluded). Commit that summary or regenerate it in CI so a silent drop in imported rules is visible.

## Category and severity

Gitleaks gives no category or severity, and the default policy keys on both. This needs a curated file, for example `rules/tinted-rule-meta.json`:

```json
{
  "defaults": { "category": "api-token", "severity": "HIGH" },
  "rules": {
    "aws-access-token":   { "category": "cloud-credential", "severity": "CRITICAL", "name": "AWS access key" },
    "private-key":        { "category": "private-key",      "severity": "CRITICAL", "name": "Private key" },
    "generic-api-key":    { "category": "generic",          "severity": "MEDIUM",   "name": "Possible API key" }
  }
}
```

The default values and the generic-rule severity are a maintainer decision because they change what gets redacted versus warned. Propose a mapping, explain the effect on the default policy (§6), and wait for approval before committing it. Add a test that fails when an imported rule has no explicit entry and falls back to defaults, if the maintainer wants every rule reviewed.

## Allowlists

Gitleaks has a global allowlist and per-rule allowlists (older configs use a single `[rules.allowlist]`, newer ones `[[rules.allowlists]]`; check the pinned file). Fields include `regexes` with a `regexTarget` (`secret` by default, also `match` or `line`), `stopwords`, `paths`, and `commits`.

- Per-rule `regexes` and `stopwords` matter for clipboard text. Convert them into the rule itself (for example `allowRegexes`, `stopwords` on the rule entry) and apply them inside the detector before a `RawMatch` is emitted. They are part of what the rule means, so they do not belong in the user's policy file.
- `paths` and `commits` do not apply. Drop them.
- The global gitleaks allowlist is mostly path-based. Convert only regex entries, and list them in the import report.
- Tinted's policy allowlist (§6) stays the user's layer: fingerprints, ruleIds, regexes.

Note that gitleaks' AWS rule has historically allowlisted values ending in `EXAMPLE` (verify in the pinned file). If so, `AKIAIOSFODNN7EXAMPLE` is not a usable true-positive fixture even before Tinted's own default allowlist.

## Curated and imported rules covering the same secret

The Phase 1 starter set uses ids such as `aws-access-key-id`, while gitleaks calls the same format `aws-access-token`. Loading both produces two findings on one span and two possible placeholders. Choose per pair: either the curated rule replaces the imported one (add the gitleaks id to an `exclude` list in the mapping file, reported as "excluded" in the import summary), or the curated rule is dropped once the import lands. Placeholders contain the rule id, so this choice is visible to users; settle it before Phase 2 ships.

## UI names

The pill and feed show a human rule name of at most 24 characters (DESIGN.md §10). Gitleaks descriptions are long sentences. Take the name from the mapping file when present; otherwise derive it from the description and truncate on a word boundary. Add a test that every imported rule has a name of 24 characters or fewer.

## Done when

- `rules/tinted-rules.json` regenerates byte-identically from the same inputs.
- The skip report lists every skipped rule with a reason.
- `THIRD_PARTY_NOTICES.md` names the pinned commit.
- Curated hand-written rules (Phase 1 starter set) live in the same JSON with a `source: "tinted"` marker so an import never overwrites them.
