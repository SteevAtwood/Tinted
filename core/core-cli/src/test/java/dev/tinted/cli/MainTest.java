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
    byte[] input = (AWS_KEY + " ".repeat(Main.MAX_INPUT_BYTES)).getBytes(StandardCharsets.UTF_8);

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
  void unknownCommandPrintsUsage() {
    assertThat(run(new byte[0], "nope")).isEqualTo(Main.EXIT_ERROR);
    assertThat(stderr()).contains("usage: tinted scan");
  }
}
