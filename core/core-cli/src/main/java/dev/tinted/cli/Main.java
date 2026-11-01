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
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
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
        Exit code: 0 no findings, 1 findings, 2 error.
      usage: tinted rules import [rules-dir]
        Regenerates tinted-rules.json and import-report.txt from gitleaks.toml, tinted-curated.json,
        and tinted-rule-meta.json. rules-dir defaults to ./rules.\
      """;

  private Main() {}

  public static void main(String[] args) {
    System.exit(run(args, System.in, System.out, System.err, null));
  }

  static int run(String[] args, InputStream in, PrintStream out, PrintStream err, Path saltFile) {
    if (args.length >= 2
        && args.length <= 3
        && args[0].equals("rules")
        && args[1].equals("import")) {
      return importRules(args.length == 3 ? args[2] : "rules", out, err);
    }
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
      String text = decode(bytes);
      Path salt = saltFile != null ? saltFile : AppDirs.dataDir().resolve("salt");
      Fingerprinter fingerprinter = new Fingerprinter(SaltStore.loadOrCreate(salt));
      List<Finding> findings = new DetectionPipeline(RuleSet.bundled(), fingerprinter).scan(text);
      print(findings, text, out);
      return findings.isEmpty() ? EXIT_CLEAN : EXIT_FINDINGS;
    } catch (CharacterCodingException e) {
      err.println("input is not UTF-8 text");
      return EXIT_ERROR;
    } catch (IOException e) {
      err.println("cannot read input");
      return EXIT_ERROR;
    } catch (RuleSetException | SaltStore.SaltException e) {
      // These messages are written to name a rule or a path, never content.
      err.println(e.getMessage());
      return EXIT_ERROR;
    } catch (RuntimeException | OutOfMemoryError | StackOverflowError e) {
      // Exit 1 means findings, so nothing unexpected may fall through to the JVM default. The
      // class name is enough: these messages were not written with scanned text in mind.
      err.println("scan failed: " + e.getClass().getSimpleName());
      return EXIT_ERROR;
    }
  }

  private static int importRules(String dir, PrintStream out, PrintStream err) {
    try {
      RulesImport.Summary summary = RulesImport.run(Path.of(dir));
      out.println(summary);
      return EXIT_CLEAN;
    } catch (RulesImport.ImportException e) {
      err.println(e.getMessage());
      return EXIT_ERROR;
    }
  }

  /**
   * Lossy decoding would turn UTF-16 or binary input into text that scans clean, and BOM-less
   * UTF-16 is even valid UTF-8, so malformed input and NUL bytes are errors instead.
   */
  private static String decode(byte[] bytes) throws CharacterCodingException {
    String text =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString();
    if (text.indexOf('\0') >= 0) {
      throw new java.nio.charset.MalformedInputException(1);
    }
    return text;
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
