package dev.tinted.daemon;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Everything the daemon emitted during the integration suite: logs, stdout, stderr, error bodies,
 * event streams, and audit files. {@link NoSecretsLeakIT} runs last and searches all of it.
 */
final class Captured {
  private static final StringBuilder TEXT = new StringBuilder();
  private static final ByteArrayOutputStream CONSOLE = new ByteArrayOutputStream();

  static {
    Logger root = Logger.getLogger("");
    root.setLevel(Level.ALL);
    root.addHandler(
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            add(record.getLevel() + " " + record.getLoggerName() + " " + record.getMessage());
            if (record.getThrown() != null) {
              add(record.getThrown().toString());
            }
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        });
    System.setOut(tee(System.out));
    System.setErr(tee(System.err));
  }

  private Captured() {}

  /** Loading this class is what starts the capture. */
  static void start() {}

  static synchronized void add(String text) {
    TEXT.append(text).append('\n');
  }

  static synchronized String all() {
    return TEXT + CONSOLE.toString(StandardCharsets.UTF_8);
  }

  private static PrintStream tee(PrintStream original) {
    return new PrintStream(
        new java.io.OutputStream() {
          @Override
          public void write(int b) {
            synchronized (Captured.class) {
              CONSOLE.write(b);
            }
            original.write(b);
          }

          @Override
          public void write(byte[] b, int off, int len) {
            synchronized (Captured.class) {
              CONSOLE.write(b, off, len);
            }
            original.write(b, off, len);
          }
        },
        true,
        StandardCharsets.UTF_8);
  }
}
