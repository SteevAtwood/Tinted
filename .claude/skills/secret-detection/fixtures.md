# Fixtures and the manifest

Fixtures are the contract for detection quality. Tests, `core-cli eval`, and the Phase 5 manual clipboard checks all read the same files.

## Layout

```
fixtures/
├── manifest.json
├── true-positives/      one or more secrets the engine must find
├── false-positives/     benign text that looks secret-ish, must produce no finding
├── adversarial/         split, encoded, or obfuscated secrets, caught or documented as missed
└── .known-real          SHA-256 hashes of credentials known to be real; stays empty
```

Name files after the rule and case: `true-positives/aws-access-token-env-file.env`, `false-positives/aws-access-token-uuid-like.ts`. Realistic context matters more than volume: a `.env` block, a shell history line, a JSON config, a code snippet a user would paste into a chat.

## Manifest shape

The plan leaves the format open. A suggestion that keeps tests stable when fixtures are edited:

```json
{
  "version": 1,
  "policy": "policies/default.json",
  "cases": [
    {
      "file": "true-positives/aws-access-token-env-file.env",
      "label": "TP",
      "expect": [
        { "ruleId": "aws-access-token", "line": 2, "length": 20 }
      ]
    },
    { "file": "false-positives/aws-access-token-uuid-like.ts", "label": "FP", "expect": [] },
    {
      "file": "adversarial/aws-access-token-split-lines.txt",
      "label": "ADV",
      "expect": [],
      "status": "missed",
      "note": "key split across two string literals"
    }
  ]
}
```

- `ruleId` and `line` are required; `start`/`end` are optional and brittle. `length` catches a wrong secret group without hard-coding offsets.
- `policy` names the policy the expectations assume. A case may override it.
- `status` on adversarial cases is `caught` or `missed`, and it is honest. A test asserts the recorded status, so a change that starts catching a case forces an update.
- Parameterized JUnit tests read the manifest. Every rule id in `tinted-rules.json` that is marked curated must appear in at least two TP and two FP cases; a test enforces the count.

## Fake but format-valid values

Every value must be fake and still pass the rule's regex, keywords, and entropy threshold, or the TP fixture proves nothing.

- Build values around a visible marker such as `TINTEDFAKE`, so a reader and the leak grep test can recognise them. Respect the rule's alphabet: gitleaks' AWS key id pattern uses `[A-Z2-7]`, so digits 0, 1, 8, 9 do not match.
- Check each value against the rule and the entropy threshold with a unit test, not by eye.
- Vendor documentation keys are allowed only when they survive the active allowlists (see the conflict below).
- Private key blocks: generate a throwaway key locally, paste only the PEM block, and add a comment line saying it was generated for tests. Never reuse a key from any real system.

## Conflict: the default allowlist swallows example keys

The default policy allowlists `(?i)example|dummy|changeme|xxxx`. AWS's documented key `AKIAIOSFODNN7EXAMPLE` contains `EXAMPLE`, so with the default policy it produces no finding, and the Phase 5 acceptance check ("copy a fixture with an AWS key, feed row appears") would fail. Gitleaks itself may also allowlist it (see [rules-import.md](rules-import.md)).

Pick one and state it in the test, do not leave it implicit:

1. TP fixtures use marker-based fake values that no allowlist matches (preferred, works with the real default policy and with the manual clipboard check).
2. Tests run with a declared test policy without the regex allowlist, and a separate test proves the default allowlist drops `AKIAIOSFODNN7EXAMPLE`.

Raise the choice with the maintainer if it changes `policies/default.json`.

## The known-real guard

`fixtures/.known-real` exists so CI can fail if a fixture ever contains a credential found to be real. Store SHA-256 hex digests of the values, one per line, never the values themselves, because the file is committed. The CI step hashes every candidate secret span found in `fixtures/` and fails on a match. With an empty file the step still runs, so the wiring stays tested.

## Hard guardrails

- Never commit a real credential, including expired or revoked ones. A revoked key still identifies an account.
- Never copy a value from a bug report, log, or issue into a fixture. Reproduce the format with a fresh fake.
- Fixture secrets count as secrets for `leak-safety`: they must never appear in logs, audit, SSE, or error bodies during tests.
