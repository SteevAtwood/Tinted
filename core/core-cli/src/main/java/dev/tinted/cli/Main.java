package dev.tinted.cli;

import dev.tinted.engine.AppDirs;
import dev.tinted.engine.DefaultGuardEngine;
import dev.tinted.engine.GuardEngine;
import dev.tinted.engine.InputTooLargeException;
import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.detection.RuleSetException;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Decision;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.model.GuardInput;
import dev.tinted.engine.model.Source;
import dev.tinted.engine.policy.Policy;
import dev.tinted.engine.policy.PolicyException;
import dev.tinted.engine.policy.PolicyLoader;
import dev.tinted.engine.redaction.SaltStore;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Command-line entry point. Output holds metadata only, never scanned text. */
public final class Main {
  static final int EXIT_CLEAN = 0;
  static final int EXIT_FINDINGS = 1;
  static final int EXIT_ERROR = 2;

  private static final String USAGE =
      """
      usage: tinted scan [--redact] [--policy file] < file
        Prints each finding's rule, severity, line:col, length, and fingerprint, never the value.
        line:col are 1-based and count UTF-16 code units.
        --redact prints the text with secrets replaced by placeholders instead.
        Exit code: 0 no findings, 1 findings, 2 error.
      usage: tinted policy validate file
        Checks a policy file and reports every problem with its JSON path.
      usage: tinted eval manifest.json [--json report.json]
        Scores detection over the fixture corpus: precision and recall per rule, the false-positive
        rate over benign files, and whether each adversarial case is caught or missed as recorded.
      usage: tinted rules import [rules-dir]
        Regenerates tinted-rules.json and import-report.txt from gitleaks.toml, tinted-curated.json,
        and tinted-rule-meta.json. rules-dir defaults to ./rules.\
      """;

  private Main() {}

  public static void main(String[] args) {
    System.exit(run(args, System.in, System.out, System.err, null));
  }

  static int run(String[] args, InputStream in, PrintStream out, PrintStream err, Path saltFile) {
    List<String> arguments = List.of(args);
    try {
      if (arguments.size() >= 2
          && arguments.size() <= 3
          && arguments.subList(0, 2).equals(List.of("rules", "import"))) {
        return importRules(arguments.size() == 3 ? arguments.get(2) : "rules", out, err);
      }
      if (arguments.size() == 3 && arguments.subList(0, 2).equals(List.of("policy", "validate"))) {
        return validatePolicy(Path.of(arguments.get(2)), out, err);
      }
      if (!arguments.isEmpty() && arguments.get(0).equals("eval")) {
        return eval(arguments.subList(1, arguments.size()), out, err);
      }
      if (!arguments.isEmpty() && arguments.get(0).equals("scan")) {
        return scan(arguments.subList(1, arguments.size()), in, out, err, saltFile);
      }
      err.println(USAGE);
      return EXIT_ERROR;
    } catch (RuntimeException | OutOfMemoryError | StackOverflowError e) {
      // Exit 1 means findings, so nothing unexpected may fall through to the JVM default. The
      // class name is enough: these messages were not written with scanned text in mind.
      err.println("failed: " + e.getClass().getSimpleName());
      return EXIT_ERROR;
    }
  }

  private static int scan(
      List<String> options, InputStream in, PrintStream out, PrintStream err, Path saltFile) {
    boolean redact = false;
    Path policyFile = null;
    for (int i = 0; i < options.size(); i++) {
      if (options.get(i).equals("--redact")) {
        redact = true;
      } else if (options.get(i).equals("--policy") && i + 1 < options.size()) {
        policyFile = Path.of(options.get(++i));
      } else {
        err.println(USAGE);
        return EXIT_ERROR;
      }
    }
    try {
      Policy policy;
      try {
        policy = policyFile != null ? loadPolicy(policyFile) : PolicyLoader.bundled();
      } catch (IOException e) {
        err.println("cannot read policy " + policyFile);
        return EXIT_ERROR;
      }
      byte[] bytes = in.readNBytes(policy.maxInputBytes() + 1);
      if (bytes.length > policy.maxInputBytes()) {
        err.println("input is larger than " + policy.maxInputBytes() + " bytes");
        return EXIT_ERROR;
      }
      String text = decode(bytes);
      Path salt = saltFile != null ? saltFile : AppDirs.dataDir().resolve("salt");
      GuardEngine engine =
          new DefaultGuardEngine(RuleSet.bundled(), policy, SaltStore.loadOrCreate(salt));
      Decision decision = engine.evaluate(new GuardInput(text, Source.CLI, policy.id()));
      if (redact) {
        return printRedacted(decision, policy, text, out, err);
      }
      printTable(decision, text, out);
      return decision.findings().isEmpty() ? EXIT_CLEAN : EXIT_FINDINGS;
    } catch (CharacterCodingException e) {
      err.println("input is not UTF-8 text");
      return EXIT_ERROR;
    } catch (IOException e) {
      err.println("cannot read input");
      return EXIT_ERROR;
    } catch (PolicyException e) {
      e.errors().forEach(err::println);
      return EXIT_ERROR;
    } catch (RuleSetException | SaltStore.SaltException | InputTooLargeException e) {
      // These messages are written to name a rule, a path, or a limit, never content.
      err.println(e.getMessage());
      return EXIT_ERROR;
    }
  }

  /**
   * Redacted text goes to stdout as UTF-8 whatever the locale, so bytes around the secrets never
   * change. Everything else goes to stderr. A warning-level finding stays in the text, so stderr
   * says how many did.
   */
  private static int printRedacted(
      Decision decision, Policy policy, String text, PrintStream out, PrintStream err) {
    err.println("decision: " + decision.action() + ", findings: " + decision.findings().size());
    if (decision.action() == Action.BLOCK) {
      err.println("the policy blocks this text, nothing was printed");
      return EXIT_FINDINGS;
    }
    long left =
        decision.findings().stream().filter(f -> policy.actionFor(f) != Action.REDACT).count();
    if (left > 0) {
      err.println("warning: " + left + " finding(s) left in the text");
    }
    byte[] bytes = decision.redactedText().orElse(text).getBytes(StandardCharsets.UTF_8);
    out.write(bytes, 0, bytes.length);
    out.flush();
    if (out.checkError()) {
      err.println("cannot write output");
      return EXIT_ERROR;
    }
    return decision.findings().isEmpty() ? EXIT_CLEAN : EXIT_FINDINGS;
  }

  private static Policy loadPolicy(Path file) throws IOException {
    try (InputStream in = Files.newInputStream(file)) {
      return PolicyLoader.load(in);
    }
  }

  private static int validatePolicy(Path file, PrintStream out, PrintStream err) {
    try {
      Policy policy = loadPolicy(file);
      out.println("valid: " + policy.id());
      return EXIT_CLEAN;
    } catch (PolicyException e) {
      e.errors().forEach(err::println);
      return EXIT_ERROR;
    } catch (IOException e) {
      err.println("cannot read " + file);
      return EXIT_ERROR;
    }
  }

  private static int eval(List<String> options, PrintStream out, PrintStream err) {
    Path manifest = null;
    Path json = null;
    for (int i = 0; i < options.size(); i++) {
      if (options.get(i).equals("--json") && i + 1 < options.size()) {
        json = Path.of(options.get(++i));
      } else if (manifest == null) {
        manifest = Path.of(options.get(i));
      } else {
        err.println(USAGE);
        return EXIT_ERROR;
      }
    }
    if (manifest == null) {
      err.println(USAGE);
      return EXIT_ERROR;
    }
    try {
      Eval.Report report = Eval.run(manifest);
      if (json != null) {
        Eval.writeJson(report, json);
      }
      Eval.printMarkdown(report, out);
      return EXIT_CLEAN;
    } catch (Eval.StatusException e) {
      // File names and the two words caught and missed, never fixture text.
      err.println("adversarial status out of date:");
      err.println(e.getMessage());
      return EXIT_ERROR;
    } catch (IOException e) {
      err.println("cannot read " + manifest);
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

  private static void printTable(Decision decision, String text, PrintStream out) {
    List<Finding> findings = decision.findings();
    out.printf(
        "%-28s %-9s %-10s %-7s %s%n", "RULE", "SEVERITY", "LINE:COL", "LENGTH", "FINGERPRINT");
    // Findings are sorted, so one forward pass over the text finds every line.
    int line = 1;
    int lineStart = 0;
    int cursor = 0;
    for (Finding finding : findings) {
      for (int i = text.indexOf('\n', cursor);
          i >= 0 && i < finding.start();
          i = text.indexOf('\n', i + 1)) {
        line++;
        lineStart = i + 1;
      }
      cursor = lineStart;
      out.printf(
          "%-28s %-9s %-10s %-7d %s%n",
          finding.ruleId(),
          finding.severity(),
          line + ":" + (finding.start() - lineStart + 1),
          finding.length(),
          finding.fingerprint());
    }
    out.println("decision: " + decision.action());
  }
}
