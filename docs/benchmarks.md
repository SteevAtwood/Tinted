# Benchmarks and detection metrics

Measured numbers, with enough context to repeat them and to judge them. Nothing here is rounded in Tinted's favor.

## Machine

- MacBook Pro (`Mac17,9`), Apple M5 Pro, 15 cores, 48 GB.
- macOS 26.7.2, on battery in the normal power mode, with the usual desktop apps open.
- Temurin JDK 21.0.12+8-LTS, JMH 1.37, default JVM flags.
- 2027-01-01, the core as released in 0.1.0.

## `GuardEngine.evaluate()` under JMH

```bash
cd core && mvn -pl core-bench -am package -DskipTests -DskipITs
java -jar core/core-bench/target/benchmarks.jar EvaluateBench -rf json -rff evaluate.json
```

Sample time, 2 forks, 5 warm-up and 10 measured iterations of 1 s each. The input is code-like text generated at run time from a fixed seed: identifiers, assignments, comments, braces. `none` holds no secret, `sparse` one fake AWS key in the middle, `dense` one on every tenth line. The policy redacts everything and has no allowlist.

| Input | Secrets | p50 ms | p95 ms | p99 ms |
| --- | --- | --- | --- | --- |
| 1 KB | none | 0.12 | 0.13 | 0.14 |
| 1 KB | sparse | 0.31 | 0.35 | 0.43 |
| 1 KB | dense | 0.36 | 0.39 | 0.50 |
| 10 KB | none | 1.18 | 1.24 | 1.31 |
| 10 KB | sparse | 2.85 | 3.11 | 3.41 |
| 10 KB | dense | 3.77 | 3.95 | 4.30 |
| 100 KB | none | 12.47 | 12.78 | 13.30 |
| 100 KB | sparse | 30.64 | 32.28 | 35.16 |
| 100 KB | dense | 41.42 | 49.32 | 56.10 |
| 1 MB | none | 130.15 | 132.37 | 135.92 |
| 1 MB | sparse | 318.24 | 399.51 | 404.75 |
| 1 MB | dense | 516.42 | 581.44 | 603.98 |

### What the table says

**The cost follows the words in the text, not the number of secrets.** At 10 KB one key costs two and a half times as much as none, and a key on every tenth line only a third more than one key. The reason is the keyword prefilter: a rule's regex runs only when one of its keywords occurs in the text. The `none` text switches on a single rule, `vault-service-token`, whose keyword `s.` occurs in `options.` and `status.`, so it is the floor: the keyword scan and one pattern. The line `AWS_ACCESS_KEY_ID=...` brings the keywords `aws`, `akia`, and `access_key`, which switch on three more rules, `aws-access-key-id`, `aws-secret-access-key`, and `generic-api-key`, over the whole input. Those three patterns, one of them with a lazy prefix of up to 50 characters, cost about 1.7 ms per 10 KB between them. Ordinary code and config hit keywords all the time: the words `password`, `token`, `secret`, and `api_key` switch on `generic-api-key`, `generic-env-secret`, and `generic-password-literal` the same way. So `sparse`, not `none`, is the honest typical case, and a text whose words switch on more rules costs more than these rows show.

**The plan's target**, P95 under 10 ms for 10 KB, on an M-series Mac, is met for all three texts: 1.24 ms for `none`, 3.11 ms for `sparse`, and 3.95 ms for `dense`.

**Time grows linearly with size** when the same rules run, as RE2/J promises: from 10 KB to 1 MB the input grows 102 times, and the median time about 110 times for `none` and for `sparse`. For `dense` it grows 137 times, because the longer text switches on more rules: four at 10 KB, five at 100 KB, and nine at 1 MB. The random characters of its fake keys hit short keywords of other rules, such as `sk`, `xox`, and `eyj`. That is also why a key on every tenth line costs 1.6 times one key at 1 MB, and not a third more.

**The tails are short.** In every row p99 is at most 1.4 times the median. At 1 MB the samples are few, 160 for `none`, 75 for `sparse`, and 41 for `dense`, so the upper percentiles there rest on a handful of runs.

**The daemon's deadline.** `/v1/check` allows 200 ms plus 1 ms per 1024 chars, so 1224 ms for 1 MB. On this machine the slowest 1 MB text, `dense`, takes 604 ms at p99, half of the deadline, and a 100 KB one takes 56 ms against 300 ms. That margin belongs to this machine. Older Apple silicon has not been measured, and a JVM that has just started is slower than these warm numbers, so the plan's open question stands: raise the slope to 2 ms per 1024 chars, or accept that a text near the limit can get `503` on a slower Mac. A clipboard of 1 MB is rare.

## `/v1/check` over loopback

```bash
java -cp core/core-bench/target/benchmarks.jar dev.tinted.bench.LoopbackLatency 2000 10240
```

A daemon started in-process in a temp directory, the JDK `HttpClient` on one kept-alive HTTP/1.1 connection, 3000 warm-up requests, then 2000 timed ones. The text comes from the same generator, with another seed. Each payload was run three times, and the table gives the slowest of the three runs, judged by the p95 of `dense`.

| Payload | Secrets | p50 ms | p95 ms | p99 ms |
| --- | --- | --- | --- | --- |
| 1 KB | none | 0.23 | 0.37 | 0.47 |
| 1 KB | dense | 0.47 | 0.60 | 0.68 |
| 10 KB | none | 1.25 | 1.56 | 1.89 |
| 10 KB | dense | 4.23 | 4.50 | 5.04 |

Over the engine alone, the trip through HTTP, JSON, and the daemon's thread pool adds, at the median, about a tenth of a millisecond at 1 KB and up to half a millisecond at 10 KB. At p95 it adds between 0.2 and 0.55 ms. The app polls the clipboard every 500 ms, so the poll interval, not the scan, is what a user waits on.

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
