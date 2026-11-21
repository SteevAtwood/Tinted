package dev.tinted.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvalTest {
  private static final Path FIXTURES = Path.of(System.getProperty("tinted.fixtures"));
  private static final String AWS_KEY = "AKIATINTEDFAKE234567";

  @TempDir Path dir;
  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();

  private int run(String... args) {
    return Main.run(
        args,
        new ByteArrayInputStream(new byte[0]),
        new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8),
        dir.resolve("salt"));
  }

  private String stdout() {
    return out.toString(StandardCharsets.UTF_8);
  }

  /**
   * A small corpus with one of everything: a hit, a miss, a false alarm, and an adversarial case.
   */
  private Path corpus() throws Exception {
    Path root = dir.resolve("fixtures");
    Files.createDirectories(root.resolve("true-positives"));
    Files.createDirectories(root.resolve("false-positives"));
    Files.createDirectories(root.resolve("adversarial"));
    Files.writeString(
        root.resolve("true-positives/hit.env"), "AWS_ACCESS_KEY_ID=" + AWS_KEY + "\n");
    Files.writeString(root.resolve("true-positives/miss.txt"), "nothing here\n");
    Files.writeString(root.resolve("false-positives/alarm.env"), "ID=" + AWS_KEY + "\n");
    Files.writeString(root.resolve("false-positives/quiet.txt"), "const answer = 42;\n");
    Files.writeString(root.resolve("adversarial/split.txt"), "AKIA\" + \"TINTEDFAKE234567\n");
    Files.writeString(
        root.resolve("manifest.json"),
        """
        {"version":1,"cases":[
          {"file":"true-positives/hit.env","rule":"aws-access-key-id","label":"TP",
           "expect":[{"ruleId":"aws-access-key-id","line":1,"length":20}]},
          {"file":"true-positives/miss.txt","rule":"aws-access-key-id","label":"TP",
           "expect":[{"ruleId":"aws-access-key-id","line":1,"length":20}]},
          {"file":"false-positives/alarm.env","rule":"aws-access-key-id","label":"FP","expect":[]},
          {"file":"false-positives/quiet.txt","rule":"github-pat","label":"FP","expect":[]},
          {"file":"adversarial/split.txt","rule":"aws-access-key-id","label":"ADV",
           "status":"missed","expect":[]}
        ]}
        """);
    return root;
  }

  @Test
  void countsHitsMissesAndFalseAlarmsPerRule() throws Exception {
    Path root = corpus();

    int code =
        run(
            "eval",
            root.resolve("manifest.json").toString(),
            "--json",
            dir.resolve("eval.json").toString());

    assertThat(code).isEqualTo(Main.EXIT_CLEAN);
    JsonNode report = JsonMapper.builder().build().readTree(dir.resolve("eval.json").toFile());
    JsonNode aws = report.get("rules").get("aws-access-key-id");
    assertThat(aws.get("tp").asInt()).isEqualTo(1);
    assertThat(aws.get("fn").asInt()).isEqualTo(1);
    assertThat(aws.get("fp").asInt()).isEqualTo(1);
    assertThat(aws.get("precision").asDouble()).isEqualTo(0.5);
    assertThat(aws.get("recall").asDouble()).isEqualTo(0.5);
    assertThat(aws.get("tpFiles").asInt()).isEqualTo(2);
    assertThat(aws.get("fpFiles").asInt()).isEqualTo(1);
    assertThat(report.get("rules").get("github-pat").get("precision").isNull()).isTrue();
    assertThat(report.get("falsePositiveFiles").asInt()).isEqualTo(2);
    assertThat(report.get("noisyFalsePositiveFiles").asInt()).isEqualTo(1);
    assertThat(report.get("falsePositiveFindings").asInt()).isEqualTo(1);
    assertThat(report.get("adversarial").get("missed").asInt()).isEqualTo(1);
    assertThat(report.get("adversarial").get("caught").asInt()).isZero();
  }

  @Test
  void printsAMarkdownTableSortedByRuleWithTheCorpusSize() throws Exception {
    Path root = corpus();

    run("eval", root.resolve("manifest.json").toString());

    List<String> lines = stdout().lines().toList();
    int aws =
        lines.indexOf(
            lines.stream().filter(l -> l.startsWith("| aws-access-key-id")).findFirst().orElse(""));
    int github =
        lines.indexOf(
            lines.stream().filter(l -> l.startsWith("| github-pat")).findFirst().orElse(""));
    assertThat(aws).isPositive();
    assertThat(github).isGreaterThan(aws);
    assertThat(lines.get(aws)).contains("| 0.50 |", "| 0.50 |", "2 TP, 1 FP");
    // github-pat has one benign file and no findings at all, so these are files, not findings.
    assertThat(lines.get(github)).contains("| n/a |", "0 TP, 1 FP");
    assertThat(stdout()).contains("5 cases", "1 of 2 false-positive files produced findings");
    assertThat(stdout())
        .doesNotContain("| aws-access-key-id | 0.50 | 0.50 | 1 | 1 | 1 | 2 TP, 1 FP |\n| aws");
    assertThat(stdout()).contains("adversarial: 0 caught, 1 missed");
  }

  @Test
  void neverPrintsAFixtureValue() throws Exception {
    Path root = corpus();

    run(
        "eval",
        root.resolve("manifest.json").toString(),
        "--json",
        dir.resolve("e.json").toString());

    assertThat(stdout().contains(AWS_KEY)).isFalse();
    assertThat(Files.readString(dir.resolve("e.json")).contains(AWS_KEY)).isFalse();
  }

  @Test
  void failsWhenAnAdversarialStatusIsWrong() throws Exception {
    Path root = corpus();
    Path manifest = root.resolve("manifest.json");
    Files.writeString(manifest, Files.readString(manifest).replace("\"missed\"", "\"caught\""));

    int code = run("eval", manifest.toString());

    assertThat(code).isEqualTo(Main.EXIT_ERROR);
    assertThat(err.toString(StandardCharsets.UTF_8)).contains("adversarial/split.txt", "missed");
  }

  @Test
  void reportsAMissingManifest() {
    int code = run("eval", dir.resolve("nope.json").toString());

    assertThat(code).isEqualTo(Main.EXIT_ERROR);
    assertThat(err.toString(StandardCharsets.UTF_8)).contains("cannot read");
  }

  @Test
  void theRealCorpusEvaluatesCleanly() throws Exception {
    int code =
        run(
            "eval",
            FIXTURES.resolve("manifest.json").toString(),
            "--json",
            dir.resolve("real.json").toString());

    assertThat(code).isEqualTo(Main.EXIT_CLEAN);
    JsonNode report = JsonMapper.builder().build().readTree(dir.resolve("real.json").toFile());
    assertThat(report.get("falsePositiveFindings").asInt()).isZero();
    assertThat(report.get("rules").size()).isGreaterThanOrEqualTo(15);
  }
}
