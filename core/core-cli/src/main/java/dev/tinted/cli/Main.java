package dev.tinted.cli;

import dev.tinted.engine.AppDirs;
import dev.tinted.engine.detection.DetectionPipeline;
import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.detection.RuleSetException;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.redaction.Fingerprinter;
import dev.tinted.engine.redaction.SaltStore;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

/** Command-line entry point. Output holds metadata only, never scanned text. */
public final class Main {
  static final int EXIT_CLEAN = 0;
  static final int EXIT_FINDINGS = 1;
  static final int EXIT_ERROR = 2;

  /** Same as the default policy's {@code maxInputBytes}. */
  static final int MAX_INPUT_BYTES = 1_048_576;

  private static final String USAGE =
      """
      usage: tinted scan < file
        Prints each finding's rule, severity, line:col, length, and fingerprint, never the value.
        line:col are 1-based and count UTF-16 code units.
        Exit code: 0 no findings, 1 findings, 2 error.\
      """;

  private Main() {}

  public static void main(String[] args) {
    Path salt = AppDirs.dataDir().resolve("salt");
    System.exit(run(args, System.in, System.out, System.err, salt));
  }

  static int run(String[] args, InputStream in, PrintStream out, PrintStream err, Path saltFile) {
    if (args.length != 1 || !args[0].equals("scan")) {
      err.println(USAGE);
      return EXIT_ERROR;
    }
    try {
      byte[] bytes = in.readNBytes(MAX_INPUT_BYTES + 1);
      if (bytes.length > MAX_INPUT_BYTES) {
        err.println("input is larger than " + MAX_INPUT_BYTES + " bytes");
        return EXIT_ERROR;
      }
      String text = new String(bytes, StandardCharsets.UTF_8);
      Fingerprinter fingerprinter = new Fingerprinter(SaltStore.loadOrCreate(saltFile));
      List<Finding> findings = new DetectionPipeline(RuleSet.bundled(), fingerprinter).scan(text);
      print(findings, text, out);
      return findings.isEmpty() ? EXIT_CLEAN : EXIT_FINDINGS;
    } catch (IOException e) {
      err.println("cannot read input");
      return EXIT_ERROR;
    } catch (RuleSetException | SaltStore.SaltException e) {
      // These messages are written to name a rule or a path, never content.
      err.println(e.getMessage());
      return EXIT_ERROR;
    }
  }

  private static void print(List<Finding> findings, String text, PrintStream out) {
    out.printf(
        "%-28s %-9s %-10s %-7s %s%n", "RULE", "SEVERITY", "LINE:COL", "LENGTH", "FINGERPRINT");
    for (Finding finding : findings) {
      out.printf(
          "%-28s %-9s %-10s %-7d %s%n",
          finding.ruleId(),
          finding.severity(),
          position(text, finding.start()),
          finding.length(),
          finding.fingerprint());
    }
  }

  private static String position(String text, int offset) {
    int line = 1;
    int lineStart = 0;
    for (int i = text.indexOf('\n'); i >= 0 && i < offset; i = text.indexOf('\n', i + 1)) {
      line++;
      lineStart = i + 1;
    }
    return line + ":" + (offset - lineStart + 1);
  }
}
