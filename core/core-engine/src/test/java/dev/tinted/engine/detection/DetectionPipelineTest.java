package dev.tinted.engine.detection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.tinted.engine.model.Finding;
import dev.tinted.engine.redaction.Fingerprinter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class DetectionPipelineTest {
  private static final String AWS_KEY = "AKIATINTEDFAKE234567";
  private final DetectionPipeline pipeline =
      new DetectionPipeline(RuleSet.bundled(), new Fingerprinter(new byte[32]));

  @Test
  void anInterruptAfterDetectionStopsFingerprinting() {
    Detector interruptsWhenDone =
        new Detector() {
          @Override
          public String id() {
            return "interrupts";
          }

          @Override
          public List<RawMatch> detect(CharSequence text) {
            Thread.currentThread().interrupt();
            return List.of(new RawMatch("aws-access-key-id", 0, 4, 0, 4));
          }
        };
    DetectionPipeline interrupted =
        new DetectionPipeline(
            RuleSet.bundled(), interruptsWhenDone, new Fingerprinter(new byte[32]));

    try {
      assertThatThrownBy(() -> interrupted.scan("text"))
          .isInstanceOf(ScanInterruptedException.class);
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void offsetsCountUtf16UnitsAfterAnEmoji() {
    String prefix = "🔑 key: ";

    List<Finding> findings = pipeline.scan(prefix + AWS_KEY);

    assertThat(findings).hasSize(1);
    assertThat(findings.get(0).start()).isEqualTo(prefix.length());
    assertThat(findings.get(0).length()).isEqualTo(AWS_KEY.length());
  }

  @Test
  void offsetsStayCorrectWhenLowercasingChangesTheLength() {
    String prefix = "İİİİ ";

    assertThat(pipeline.scan(prefix + AWS_KEY).get(0).start()).isEqualTo(prefix.length());
  }

  @Test
  void onlyTheSecretGroupIsCovered() {
    String text = "AWS_ACCESS_KEY_ID=" + AWS_KEY;

    Finding finding = pipeline.scan(text).get(0);

    assertThat(finding.start()).isEqualTo("AWS_ACCESS_KEY_ID=".length());
  }

  @Test
  void keywordCaseDoesNotHideARule() {
    String lowerKeyword = "password = \"q7TINTEDfake!Pw#92xZ\"";

    assertThat(pipeline.scan(lowerKeyword.toUpperCase(Locale.ROOT)))
        .extracting(Finding::ruleId)
        .contains("generic-password-literal");
  }

  @Test
  void lowEntropyValueProducesNoFinding() {
    assertThat(pipeline.scan("password = \"aaaaaaaaaaaaaaaa\"")).isEmpty();
  }

  @Test
  void sameSecretTwiceGivesTheSameFingerprint() {
    List<Finding> findings = pipeline.scan(AWS_KEY + " and " + AWS_KEY);

    assertThat(findings).hasSize(2);
    assertThat(findings.get(0).fingerprint()).isEqualTo(findings.get(1).fingerprint());
  }

  @Test
  void findingsAreSortedAndRepeatable() {
    String text = "GITHUB_TOKEN=ghp_TINTEDFAKE0123456789abcdefghijklmnop\n" + AWS_KEY;

    List<Finding> first = pipeline.scan(text);

    assertThat(first).isEqualTo(pipeline.scan(text));
    assertThat(first)
        .isSortedAccordingTo(
            java.util.Comparator.comparingInt(Finding::start).thenComparing(Finding::ruleId));
  }

  @Test
  void anInterruptedScanFailsInsteadOfLookingClean() {
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> pipeline.scan(AWS_KEY)).isInstanceOf(ScanInterruptedException.class);
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void crlfLineEndingsDoNotChangeTheSpan() {
    String prefix = "first line\r\nAWS_ACCESS_KEY_ID=";

    Finding finding = pipeline.scan(prefix + AWS_KEY + "\r\nnext\r\n").get(0);

    assertThat(finding.start()).isEqualTo(prefix.length());
    assertThat(finding.length()).isEqualTo(AWS_KEY.length());
  }

  @Test
  void aBlankValueDoesNotCaptureTheNextLine() {
    assertThat(pipeline.scan("DB_PASSWORD=\r\nDB_HOST=localhost\r\n")).isEmpty();
  }

  @Test
  void aSecretRightAfterAnEscapeOrPercentEncodingIsFound() {
    assertThat(pipeline.scan("\"line\\n" + AWS_KEY + "\\n\"")).hasSize(1);
    assertThat(pipeline.scan("key%3D" + AWS_KEY)).hasSize(1);
  }

  @Test
  void engineAndCliSourcesAvoidJavaUtilRegex() throws IOException {
    try (var files =
        Stream.concat(
            Files.walk(Path.of("src/main/java/dev/tinted/engine")),
            Files.walk(Path.of("../core-cli/src/main/java")))) {
      List<String> offenders =
          files
              .filter(path -> path.toString().endsWith(".java"))
              .filter(DetectionPipelineTest::mentionsJavaRegex)
              .map(Path::toString)
              .toList();
      assertThat(offenders).isEmpty();
    }
  }

  private static boolean mentionsJavaRegex(Path path) {
    try {
      String source = Files.readString(path);
      // String.matches is not listed: RE2/J's Pattern.matches has the same name.
      return Stream.of("java.util.regex", ".split(", ".replaceAll(", ".replaceFirst(")
          .anyMatch(source::contains);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
