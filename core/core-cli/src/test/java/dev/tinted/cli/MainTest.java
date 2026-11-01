package dev.tinted.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {
  private static final String AWS_KEY = "AKIATINTEDFAKE234567";

  @TempDir Path dir;
  private final ByteArrayOutputStream out = new ByteArrayOutputStream();
  private final ByteArrayOutputStream err = new ByteArrayOutputStream();
  private Path salt;

  @BeforeEach
  void setUp() {
    salt = dir.resolve("salt");
  }

  private int run(byte[] input, String... args) {
    return Main.run(
        args,
        new ByteArrayInputStream(input),
        new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8),
        salt);
  }

  private int scan(String input) {
    return run(input.getBytes(StandardCharsets.UTF_8), "scan");
  }

  private String stdout() {
    return out.toString(StandardCharsets.UTF_8);
  }

  private String stderr() {
    return err.toString(StandardCharsets.UTF_8);
  }

  @Test
  void printsMetadataAndNeverTheValue() {
    int code = scan("# staging\nAWS_ACCESS_KEY_ID=" + AWS_KEY + "\n");

    assertThat(code).isEqualTo(Main.EXIT_FINDINGS);
    assertThat(stdout()).contains("aws-access-key-id", "CRITICAL", "2:19", "20");
    assertThat(stdout().contains(AWS_KEY)).as("stdout holds the value").isFalse();
    assertThat(stderr().contains(AWS_KEY)).as("stderr holds the value").isFalse();
  }

  @Test
  void cleanInputExitsZero() {
    assertThat(scan("const answer = 42;\n")).isEqualTo(Main.EXIT_CLEAN);
  }

  @Test
  void fingerprintIsStableAcrossRunsWithTheSameSalt() {
    scan(AWS_KEY);
    String first = stdout();
    out.reset();
    scan(AWS_KEY);

    assertThat(stdout()).isEqualTo(first);
    assertThat(Files.exists(salt)).isTrue();
  }

  @Test
  void oversizeInputIsAnErrorThatEchoesNothing() {
    byte[] input = (AWS_KEY + " ".repeat(1_048_576)).getBytes(StandardCharsets.UTF_8);

    assertThat(run(input, "scan")).isEqualTo(Main.EXIT_ERROR);
    assertThat((stdout() + stderr()).contains(AWS_KEY)).as("output holds the value").isFalse();
  }

  @Test
  void utf16InputIsAnErrorRatherThanClean() {
    assertThat(run(AWS_KEY.getBytes(StandardCharsets.UTF_16), "scan")).isEqualTo(Main.EXIT_ERROR);
    out.reset();
    err.reset();
    assertThat(run(AWS_KEY.getBytes(StandardCharsets.UTF_16LE), "scan")).isEqualTo(Main.EXIT_ERROR);
    assertThat(stderr()).contains("not UTF-8");
  }

  @Test
  void unusableSaltIsAnErrorThatNamesOnlyThePath() throws Exception {
    scan(AWS_KEY);
    out.reset();
    err.reset();
    Files.write(salt, new byte[4]);

    assertThat(scan(AWS_KEY)).isEqualTo(Main.EXIT_ERROR);
    assertThat(stderr()).contains("wrong size");
    assertThat(stderr().contains(AWS_KEY)).as("stderr holds the value").isFalse();
  }

  @Test
  void redactPrintsTheTextWithPlaceholdersOnStdout() {
    int code =
        run(("KEY=" + AWS_KEY + "\nrest\n").getBytes(StandardCharsets.UTF_8), "scan", "--redact");

    assertThat(code).isEqualTo(Main.EXIT_FINDINGS);
    assertThat(stdout()).matches("KEY=\\[\\[TINT:AWS_ACCESS_KEY_ID:[0-9a-f]{6}]]\nrest\n");
    assertThat((stdout() + stderr()).contains(AWS_KEY)).as("output holds the value").isFalse();
    assertThat(stderr()).contains("REDACT");
  }

  @Test
  void redactWritesUtf8WhateverTheStreamEncoding() {
    String text = "\uFEFFé 🔑 nothing here\n";
    int code =
        Main.run(
            new String[] {"scan", "--redact"},
            new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)),
            new PrintStream(out, true, StandardCharsets.ISO_8859_1),
            new PrintStream(err, true, StandardCharsets.UTF_8),
            salt);

    assertThat(code).isEqualTo(Main.EXIT_CLEAN);
    assertThat(out.toByteArray()).isEqualTo(text.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void redactSaysHowManyFindingsStayInTheText() {
    run("DB_PASSWORD=Xk9.mQ2vLp7Rt4z\n".getBytes(StandardCharsets.UTF_8), "scan", "--redact");

    assertThat(stderr()).contains("1 finding(s) left");
  }

  @Test
  void aMissingPolicyFileIsReportedAsThePolicy() {
    assertThat(run(new byte[0], "scan", "--policy", dir.resolve("none.json").toString()))
        .isEqualTo(Main.EXIT_ERROR);
    assertThat(stderr()).contains("cannot read policy");
  }

  @Test
  void aFailedWriteIsAnError() {
    PrintStream broken =
        new PrintStream(
            new java.io.OutputStream() {
              @Override
              public void write(int b) throws java.io.IOException {
                throw new java.io.IOException("closed");
              }
            });
    int code =
        Main.run(
            new String[] {"scan", "--redact"},
            new ByteArrayInputStream("clean\n".getBytes(StandardCharsets.UTF_8)),
            broken,
            new PrintStream(err, true, StandardCharsets.UTF_8),
            salt);

    assertThat(code).isEqualTo(Main.EXIT_ERROR);
  }

  @Test
  void redactPrintsCleanTextUnchanged() {
    assertThat(run("nothing here\n".getBytes(StandardCharsets.UTF_8), "scan", "--redact"))
        .isEqualTo(Main.EXIT_CLEAN);
    assertThat(stdout()).isEqualTo("nothing here\n");
  }

  @Test
  void aBlockingPolicyPrintsNothing() throws Exception {
    Path policy = dir.resolve("block.json");
    Files.writeString(
        policy,
        """
        {"id":"b","version":1,"defaultAction":"ALLOW","maxInputBytes":1024,
         "rules":[{"match":{"severity":["CRITICAL"]},"action":"BLOCK"}]}
        """);

    int code =
        run(
            AWS_KEY.getBytes(StandardCharsets.UTF_8),
            "scan",
            "--redact",
            "--policy",
            policy.toString());

    assertThat(code).isEqualTo(Main.EXIT_FINDINGS);
    assertThat(stdout()).isEmpty();
  }

  @Test
  void policyValidateAcceptsAGoodFile() throws Exception {
    Path policy = dir.resolve("good.json");
    Files.writeString(
        policy,
        "{\"id\":\"g\",\"version\":1,\"defaultAction\":\"ALLOW\",\"maxInputBytes\":10,\"rules\":[]}");

    assertThat(run(new byte[0], "policy", "validate", policy.toString()))
        .isEqualTo(Main.EXIT_CLEAN);
    assertThat(stdout()).contains("valid: g");
  }

  @Test
  void policyValidateReportsPathsAndNoValues() throws Exception {
    Path policy = dir.resolve("bad.json");
    Files.writeString(policy, "{\"id\":\"CANARYVALUE\",\"version\":1,\"rules\":[]}");

    assertThat(run(new byte[0], "policy", "validate", policy.toString()))
        .isEqualTo(Main.EXIT_ERROR);
    assertThat(stderr()).contains("/id:", "/defaultAction:", "/maxInputBytes:");
    assertThat(stderr().contains("CANARYVALUE")).as("stderr echoes a value").isFalse();
  }

  @Test
  void unknownCommandPrintsUsage() {
    assertThat(run(new byte[0], "nope")).isEqualTo(Main.EXIT_ERROR);
    assertThat(stderr()).contains("usage: tinted scan");
  }
}
