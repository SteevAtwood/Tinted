package dev.tinted.daemon;

import com.sun.net.httpserver.HttpServer;
import dev.tinted.engine.GuardEngine;
import dev.tinted.engine.audit.AuditSink;
import dev.tinted.engine.detection.Rule;
import dev.tinted.engine.model.Action;
import dev.tinted.engine.model.Finding;
import dev.tinted.engine.policy.RuntimeAllowlist;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/** One running daemon: lock, server, audit log, and {@code daemon.json}. */
public final class Daemon {
  public static final Duration CHECK_TIMEOUT = Duration.ofMillis(200);

  private static final System.Logger LOG = System.getLogger(Daemon.class.getName());
  private static final Duration PING_INTERVAL = Duration.ofSeconds(5);
  private static final String LOCK_NAME = "daemon.lock";
  private static final String AUDIT_NAME = "audit.jsonl";

  /** A strong reference, because the logging system only keeps weak ones to its loggers. */
  private static final Logger JDK_SERVER_LOG = Logger.getLogger("com.sun.net.httpserver");

  static {
    // At FINE the server logs every request line, which holds whatever a client put in the URL.
    // Turning up logging for a diagnosis must not change what the daemon writes about requests.
    JDK_SERVER_LOG.setLevel(Level.OFF);

    // The server reads these once, when it first loads. Without nodelay, small writes wait on
    // Nagle's algorithm and the delayed ACK, which alone can break the event stream's target.
    System.setProperty("sun.net.httpserver.nodelay", "true");
    // Reading a request blocks a thread, so these limit how long a connection can stay open before
    // it has shown a token, and the threads that can cost. clockTick is how often the server looks
    // for silent connections. A local process can still fill the cap again and again, which shows
    // up as the error state. A response has no limit, because the event stream never ends.
    System.setProperty("sun.net.httpserver.maxReqTime", "5");
    System.setProperty("sun.net.httpserver.clockTick", "1000");
    System.setProperty("jdk.httpserver.maxConnections", "128");
  }

  /** What to run, and where. The caller loads the policy and salt, so tests can inject both. */
  public record Config(
      Path dataDir,
      Path logDir,
      GuardEngine engine,
      String policyId,
      List<Rule> rules,
      int maxInputBytes,
      Duration checkTimeout,
      Function<Finding, Action> actionFor,
      RuntimeAllowlist allowlist) {}

  private final Path dataDir;
  private final RuntimeAllowlist allowlist;
  private final AllowlistFile allowlistFile;
  private final Object allowLock = new Object();
  private final FileChannel lockChannel;
  private final FileLock lock;
  private final AuditLog audit;
  private final EventBus events;
  private final Checker checker;
  private final ExecutorService requests;
  private final HttpServer server;
  private final DaemonFile.Contents contents;
  private final Object daemonFileLock = new Object();
  private final AtomicBoolean stopping = new AtomicBoolean();
  private final CountDownLatch stopped = new CountDownLatch(1);

  private Daemon(Config config, FileChannel lockChannel, FileLock lock) throws IOException {
    this.dataDir = config.dataDir();
    this.allowlist = config.allowlist();
    this.allowlistFile = new AllowlistFile(dataDir);
    this.lockChannel = lockChannel;
    this.lock = lock;
    Counters counters = new Counters();
    PrivateFiles.createDirectories(config.logDir());
    this.audit = new AuditLog(config.logDir().resolve(AUDIT_NAME), AuditLog.MAX_BYTES);
    this.events = new EventBus(PING_INTERVAL, counters);
    this.checker =
        new Checker(
            config.engine(),
            config.policyId(),
            config.checkTimeout(),
            counters,
            List.<AuditSink>of(audit, events),
            config.actionFor());
    // Platform threads on purpose. The JDK server blocks inside synchronized methods, so in Java 21
    // a virtual thread reading a request pins its carrier, and as many half-sent requests as there
    // are cores stop the whole server before any token check. Connections are capped above.
    this.requests =
        Executors.newCachedThreadPool(
            Thread.ofPlatform().daemon().name("tinted-http-", 0).factory());
    this.server =
        HttpServer.create(
            new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0), 0);
    this.server.setExecutor(requests);

    String token = newToken();
    int port = server.getAddress().getPort();
    String version = version();
    ApiHandler handler =
        new ApiHandler(
            port,
            token,
            new ApiHandler.Info(
                version,
                config.policyId(),
                config.rules().stream().map(r -> new ApiTypes.RuleBody(r.id(), r.name())).toList(),
                config.maxInputBytes(),
                config.actionFor(),
                allowlist::size),
            counters,
            checker,
            events,
            () -> Thread.ofPlatform().daemon().name("tinted-stop").start(this::stop),
            this::allow);
    // The root context, so every path goes through the pipeline and not the server's default 404.
    this.server.createContext("/", handler);
    this.server.start();
    this.contents = new DaemonFile.Contents(port, token, ProcessHandle.current().pid(), version);
    LOG.log(System.Logger.Level.INFO, "listening on port " + port);
  }

  /**
   * @throws AlreadyRunningException when another daemon holds this data directory
   */
  public static Daemon start(Config config) throws IOException, AlreadyRunningException {
    PrivateFiles.createDirectories(config.dataDir());
    // The OS drops the lock with the process, so a killed daemon cannot lock out the next one. The
    // daemon.json it left is stale once the lock is held, and gets replaced.
    Path lockFile = config.dataDir().resolve(LOCK_NAME);
    FileChannel channel =
        FileChannel.open(
            lockFile,
            Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE),
            PrivateFiles.fileAttributes(config.dataDir()));
    FileLock lock = null;
    try {
      lock = channel.tryLock();
      if (lock == null) {
        throw new AlreadyRunningException();
      }
      return new Daemon(config, channel, lock);
    } catch (OverlappingFileLockException e) {
      channel.close();
      throw new AlreadyRunningException();
    } catch (AlreadyRunningException | IOException | RuntimeException e) {
      channel.close();
      throw e;
    }
  }

  /**
   * Tells the app where to find this daemon. Separate from {@link #start}, so the caller can
   * register its shutdown hook first: a signal right after the file appears must still remove it.
   */
  public void publish() throws IOException {
    synchronized (daemonFileLock) {
      // A stop can already have run, and it would not come back to delete this file.
      if (!stopping.get()) {
        DaemonFile.write(dataDir, contents);
      }
    }
  }

  /**
   * Applies to the next check at once, and to every later start through the file. The file is
   * written first: a fingerprint the daemon honors but the file lost would come back as a finding
   * after a restart, while the app still believed it allowed. Serialized, so two adds at once
   * cannot write a file that lacks one of them.
   */
  private boolean allow(String fingerprint) throws IOException {
    synchronized (allowLock) {
      if (allowlist.contains(fingerprint)) {
        return false;
      }
      Set<String> next = new HashSet<>(allowlist.snapshot());
      next.add(fingerprint);
      allowlistFile.save(next);
      allowlist.add(fingerprint);
      return true;
    }
  }

  private static String newToken() {
    byte[] raw = new byte[32];
    new SecureRandom().nextBytes(raw);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
  }

  static String version() {
    Properties properties = new Properties();
    try (InputStream in = Daemon.class.getResourceAsStream("version.properties")) {
      if (in != null) {
        properties.load(in);
      }
    } catch (IOException e) {
      LOG.log(System.Logger.Level.WARNING, "cannot read the version");
    }
    return properties.getProperty("version", "unknown");
  }

  /** Stops everything. Safe to call twice and from a shutdown hook; later calls wait for it. */
  public void stop() {
    if (!stopping.compareAndSet(false, true)) {
      awaitStopped();
      return;
    }
    try {
      events.close();
      server.stop(1);
      requests.shutdownNow();
      checker.close();
      closeAudit();
      deleteDaemonFile();
    } finally {
      release();
      stopped.countDown();
    }
  }

  private void closeAudit() {
    try {
      audit.close();
    } catch (IOException e) {
      LOG.log(System.Logger.Level.WARNING, "cannot close the audit log: " + e.getClass().getName());
    }
  }

  private void deleteDaemonFile() {
    try {
      synchronized (daemonFileLock) {
        DaemonFile.delete(dataDir);
      }
    } catch (IOException e) {
      LOG.log(System.Logger.Level.WARNING, "cannot delete daemon.json: " + e.getClass().getName());
    }
  }

  private void release() {
    try {
      lock.release();
      lockChannel.close();
    } catch (IOException e) {
      LOG.log(System.Logger.Level.WARNING, "cannot release the lock: " + e.getClass().getName());
    }
  }

  /** Returns once {@link #stop()} has finished. */
  public void awaitStopped() {
    boolean interrupted = false;
    while (true) {
      try {
        stopped.await();
        break;
      } catch (InterruptedException e) {
        interrupted = true;
      }
    }
    if (interrupted) {
      Thread.currentThread().interrupt();
    }
  }
}
