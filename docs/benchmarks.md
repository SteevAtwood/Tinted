# Benchmarks and detection metrics

Measured numbers, with enough context to repeat them and to judge them. Nothing here is rounded in Tinted's favor.

## Machine

- MacBook Pro 16-inch 2019 (`MacBookPro16,1`), Intel Core i9-9980HK at 2.4 GHz, 8 cores and 16 threads, 32 GB. Not Apple silicon: the plan's target names an M-series Mac, which has not been measured.
- macOS 26.6.2, on AC power, with other heavy apps closed.
- Temurin JDK 21.0.12+8-LTS, JMH 1.37, default JVM flags.
- 2026-11-21, branch `sprint-7-quality`, after the runtime allowlist was added to the engine.

## `GuardEngine.evaluate()` under JMH

```bash
cd core && mvn -pl core-bench -am package -DskipTests -DskipITs
java -jar core/core-bench/target/benchmarks.jar EvaluateBench -rf json -rff evaluate.json
```

Sample time, 2 forks, 5 warm-up and 10 measured iterations of 1 s each. The input is code-like text generated at run time from a fixed seed: identifiers, assignments, comments, braces. `none` holds no secret, `sparse` one fake AWS key in the middle, `dense` one on every tenth line. The policy redacts everything and has no allowlist.

| Input | Secrets | p50 ms | p95 ms | p99 ms |
| --- | --- | --- | --- | --- |
| 1 KB | none | 0.13 | 0.13 | 0.17 |
| 1 KB | sparse | 0.97 | 1.12 | 1.82 |
| 1 KB | dense | 1.18 | 1.27 | 1.34 |
| 10 KB | none | 1.18 | 1.25 | 1.35 |
| 10 KB | sparse | 8.33 | 9.78 | 14.27 |
| 10 KB | dense | 12.68 | 12.98 | 13.16 |
| 100 KB | none | 11.81 | 12.11 | 12.53 |
| 100 KB | sparse | 80.41 | 90.83 | 93.57 |
| 100 KB | dense | 126.88 | 128.19 | 129.54 |
| 1 MB | none | 122.03 | 123.67 | 461.85 |
| 1 MB | sparse | 1241.51 | 1267.73 | 1268.78 |
| 1 MB | dense | 1622.15 | 1669.12 | 1669.33 |

### What the table says

**The cost follows the words in the text, not the number of secrets.** One key in 10 KB costs seven times as much as none, and a key on every tenth line only half as much again. The reason is the keyword prefilter: a rule's regex runs only when one of its keywords occurs in the text. The `none` text hits no keyword of any rule, so no regex runs at all: it is the floor. The line `AWS_ACCESS_KEY_ID=...` brings the keywords `aws`, `akia`, and `access_key`, which switch on three rules, `aws-access-key-id`, `aws-secret-access-key`, and `generic-api-key`, over the whole input. Three patterns with case-insensitive, lazy prefixes cost about 7 ms per 10 KB between them. Ordinary code and config hit keywords all the time: a rough check, not JMH, with the words `password`, `token`, `secret`, and `api_key` on every fiftieth line of 1 MB took 829 ms against 936 ms for `sparse` and 121 ms for `none`, since those words switch on three other rules. So `sparse` is the honest typical case.

**The plan's target**, P95 under 10 ms for 10 KB, on an M-series Mac: on this Intel machine it is met for `none` (1.25 ms) and for `sparse` (9.78 ms, by a fifth of a millisecond), and missed for `dense` (12.98 ms, by three). An M-series Mac would likely do better and has not been measured.

**Time grows linearly with size**, as RE2/J promises: 10 KB to 1 MB is about 100 times the input and 100 to 150 times the time.

**The 1 MB tail**: the `none` p99 of 462 ms against a p95 of 124 ms is a few slow samples, most likely garbage collection on a 1 MB string. Everything else has a tight tail.

**The daemon's deadline.** `/v1/check` allows 200 ms plus 1 ms per 1024 chars, so 1224 ms for 1 MB. 1 MB with one key and ordinary words takes 1241 ms at p50 here, so a text that large gets `503` about half the time, and `dense` always. The plan's earlier figure of 350 ms for 1 MB came from text with no keyword hits. Open for the user: raise the slope to 2 ms per 1024 chars, or accept that texts near the limit can miss. A clipboard of 1 MB is rare; a 100 KB one takes 90 ms against a 300 ms deadline.

## `/v1/check` over loopback

```bash
java -cp core/core-bench/target/benchmarks.jar dev.tinted.bench.LoopbackLatency 2000 10240
```

A daemon started in-process in a temp directory, the JDK `HttpClient` on one kept-alive HTTP/1.1 connection, 3000 warm-up requests, then 2000 timed ones. The same generated text as above.

| Payload | Secrets | p50 ms | p95 ms | p99 ms |
| --- | --- | --- | --- | --- |
| 1 KB | none | 0.46 | 0.61 | 0.75 |
| 1 KB | dense | 1.54 | 1.72 | 1.95 |
| 10 KB | none | 1.68 | 1.96 | 2.36 |
| 10 KB | dense | 14.64 | 15.20 | 15.88 |

The trip through HTTP, JSON, and the daemon's thread pool adds about half a millisecond at 1 KB and two at 10 KB over the engine alone. The app polls the clipboard every 500 ms, so the poll interval, not the scan, is what a user waits on.

## Detection quality over the fixtures

```bash
java -jar core/core-cli/target/core-cli.jar eval fixtures/manifest.json
```

A finding counts as a true positive when its rule and line match an expectation in `fixtures/manifest.json`, and its length when given. Any other finding is a false positive, any unmatched expectation a false negative. Adversarial files are scored by their recorded status alone.

**Read this table for what it is.** The fixtures are hand-written: 45 true-positive files, 37 false-positive files, 14 adversarial. They cover 18 of the 218 rules. A 1.00 means the rule does what its own fixtures ask, which guards against regression. It says nothing about precision on real clipboards, where the misses are the shapes in the adversarial list and the secrets no rule knows. The other 200 rules are not evaluated.

| Rule | Precision | Recall | TP | FP | FN | Fixture files |
| --- | --- | --- | --- | --- | --- | --- |
| anthropic-api-key | 1.00 | 1.00 | 2 | 0 | 0 | 2 TP, 2 FP |
| authorization-header | 1.00 | 1.00 | 5 | 0 | 0 | 5 TP, 3 FP |
| aws-access-key-id | 1.00 | 1.00 | 2 | 0 | 0 | 2 TP, 2 FP |
| aws-secret-access-key | 1.00 | 1.00 | 4 | 0 | 0 | 4 TP, 2 FP |
| connection-string-password | 1.00 | 1.00 | 4 | 0 | 0 | 4 TP, 2 FP |
| curl-auth-header | 1.00 | 1.00 | 2 | 0 | 0 | 2 TP, 0 FP |
| generic-api-key | 1.00 | 1.00 | 11 | 0 | 0 | 11 TP, 4 FP |
| generic-env-secret | 1.00 | 1.00 | 6 | 0 | 0 | 6 TP, 2 FP |
| generic-password-literal | 1.00 | 1.00 | 3 | 0 | 0 | 3 TP, 2 FP |
| github-fine-grained-pat | 1.00 | 1.00 | 2 | 0 | 0 | 2 TP, 2 FP |
| github-pat | 1.00 | 1.00 | 3 | 0 | 0 | 3 TP, 2 FP |
| jwt | 1.00 | 1.00 | 2 | 0 | 0 | 2 TP, 2 FP |
| jwt-base64 | 1.00 | 1.00 | 2 | 0 | 0 | 2 TP, 2 FP |
| microsoft-teams-webhook | 1.00 | 1.00 | 2 | 0 | 0 | 2 TP, 2 FP |
| openai-api-key | 1.00 | 1.00 | 2 | 0 | 0 | 2 TP, 2 FP |
| private-key | 1.00 | 1.00 | 3 | 0 | 0 | 3 TP, 2 FP |
| slack-token | 1.00 | 1.00 | 2 | 0 | 0 | 2 TP, 2 FP |
| stripe-access-token | 1.00 | 1.00 | 2 | 0 | 0 | 2 TP, 2 FP |

0 of 37 false-positive files produced findings, 0 findings in all.
adversarial: 2 caught, 12 missed.

Rules used: `rules/tinted-rules.json` generated from gitleaks v8.30.1 at `83d9cd684c87d95d656c1458ef04895a7f1cbd8e` plus the 15 curated rules. No policy and no allowlist: `eval` runs the detection pipeline alone, so it scores the rules and not what a policy does with them.

The adversarial shapes, with why each is caught or missed, are in [`threat-model.md`](threat-model.md).
