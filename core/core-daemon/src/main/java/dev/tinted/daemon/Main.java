package dev.tinted.daemon;

import dev.tinted.engine.AppDirs;
import dev.tinted.engine.DefaultGuardEngine;
import dev.tinted.engine.detection.RuleSet;
import dev.tinted.engine.detection.RuleSetException;
import dev.tinted.engine.policy.Policy;
import dev.tinted.engine.policy.PolicyException;
import dev.tinted.engine.policy.PolicyLoader;
import dev.tinted.engine.policy.RuntimeAllowlist;
import dev.tinted.engine.redaction.SaltStore;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Starts the daemon and runs until it stops. */
public final class Main {
  static final int EXIT_OK = 0;
  static final int EXIT_ERROR = 2;
  static final int EXIT_ALREADY_RUNNING = 3;

  private static final String USAGE =
      """
      usage: core-daemon [--policy file] [--exit-on-stdin-eof]
        Serves the API on 127.0.0.1 and writes the port and token to daemon.json.
        --policy uses that file instead of the bundled default policy.
        --exit-on-stdin-eof stops when stdin closes. The app spawns the daemon with a pipe it never
        writes to, so a crashed app leaves no daemon behind.\
      """;

  private Main() {}

  public static void main(String[] args) {
    System.exit(run(List.of(args), System.in, System.err));
  }

  static int run(List<String> args, InputStream stdin, PrintStream err) {
    boolean exitOnStdinEof = false;
    Path policyFile = null;
    for (int i = 0; i < args.size(); i++) {
      if (args.get(i).equals("--exit-on-stdin-eof")) {
        exitOnStdinEof = true;
      } else if (args.get(i).equals("--policy") && i + 1 < args.size()) {
        policyFile = Path.of(args.get(++i));
      } else {
        err.println(USAGE);
        return EXIT_ERROR;
      }
    }
    try {
      Daemon daemon = start(policyFile);
      Runtime.getRuntime().addShutdownHook(new Thread(daemon::stop, "tinted-shutdown"));
      if (exitOnStdinEof) {
        watchStdin(stdin, daemon);
      }
      daemon.publish();
      daemon.awaitStopped();
      return EXIT_OK;
    } catch (AlreadyRunningException e) {
      err.println(e.getMessage());
      return EXIT_ALREADY_RUNNING;
    } catch (PolicyException e) {
      e.errors().forEach(err::println);
      return EXIT_ERROR;
    } catch (RuleSetException | SaltStore.SaltException e) {
      // These messages are written to name a rule or a path, never content.
      err.println(e.getMessage());
      return EXIT_ERROR;
    } catch (IOException | RuntimeException e) {
      err.println("cannot start: " + e.getClass().getSimpleName());
      return EXIT_ERROR;
    }
  }

  private static Daemon start(Path policyFile) throws IOException, AlreadyRunningException {
    Policy policy = policyFile != null ? loadPolicy(policyFile) : PolicyLoader.bundled();
    RuleSet rules = RuleSet.bundled();
    Path dataDir = AppDirs.dataDir();
    byte[] salt = SaltStore.loadOrCreate(dataDir.resolve("salt"));
    RuntimeAllowlist allowlist = new AllowlistFile(dataDir).load();
    return Daemon.start(
        new Daemon.Config(
            dataDir,
            AppDirs.logDir(),
            new DefaultGuardEngine(rules, policy, allowlist, salt),
            policy.id(),
            rules.rules(),
            policy.maxInputBytes(),
            Daemon.CHECK_TIMEOUT,
            policy::actionFor,
            allowlist));
  }

  private static Policy loadPolicy(Path file) throws IOException {
    try (InputStream in = Files.newInputStream(file)) {
      return PolicyLoader.load(in);
    }
  }

  private static void watchStdin(InputStream stdin, Daemon daemon) {
    Thread.ofPlatform()
        .daemon()
        .name("tinted-stdin")
        .start(
            () -> {
              try {
                stdin.transferTo(OutputStream.nullOutputStream());
              } catch (IOException e) {
                // A broken pipe means the same as EOF: the parent is gone.
              }
              daemon.stop();
            });
  }
}
